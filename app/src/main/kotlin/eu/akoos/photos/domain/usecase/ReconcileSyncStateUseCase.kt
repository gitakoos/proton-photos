/*
 * Photos for Proton
 * Copyright (C) 2026 Akoos <https://akoos.eu>
 *
 * Source:  https://github.com/gitakoos/proton-photos
 * Website: https://www.photosforproton.eu
 *
 * This file is part of Photos for Proton.
 *
 * Photos for Proton is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 3 as
 * published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package eu.akoos.photos.domain.usecase

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.completeWith
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoPairingRow
import eu.akoos.photos.data.preferences.BackupScope
import eu.akoos.photos.data.preferences.BackupScopeChanges
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.upload.LocalRewrites
import eu.akoos.photos.di.AppScope
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.SyncProgress
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.util.BackgroundJob
import eu.akoos.photos.util.BackgroundWorkDiagnostics
import eu.akoos.photos.util.PerfDiagnostics
import eu.akoos.photos.util.SQL_CHUNK_SIZE
import eu.akoos.photos.data.preferences.ShortCloudCopyStoreImpl
import eu.akoos.photos.domain.repository.DriveCopyClaimedSize
import eu.akoos.photos.domain.repository.ShortCloudCopyStore
import eu.akoos.photos.domain.repository.ChangedCopyReplaceStore
import eu.akoos.photos.data.upload.OwnWriteJournal
import eu.akoos.photos.data.upload.UnchangedCheckStore
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ReconcileUseCase"

/** A just-uploaded photo is marked SYNCED before the cloud listing has caught up, so its cloud
 *  linkId is briefly absent from the local cloud DB. Don't demote such a row (which would re-queue
 *  it for a duplicate upload and drop the green "backed up" badge) until it has been missing past
 *  this window; by then the listing has refreshed and a true cloud-side delete is real. */
private const val CLOUD_ABSENCE_GRACE_MS = 15 * 60 * 1000L

/** Failed reads of the cloud listing retried, after a growing pause, before a pass gives up. A
 *  whole-library read that lands mid-write can fail on a window refill the next read gets past. */
private const val CLOUD_READ_RETRIES = 5L

/** Backed-up files whose size changed that one pass re-hashes, and the bytes it reads for them. The
 *  rest keep their old stored size, so a later pass still sees the change. */
internal const val DEVICE_CHANGE_HASHES_PER_PASS = 256
internal const val DEVICE_CHANGE_HASH_BYTES_PER_PASS = 1L shl 30

/** How much later than its backup a file's modified time must be to read as changed at the same size. */
internal const val DEVICE_CHANGE_MODIFIED_SLACK_MS = 2_000L

/** Most same-size checks kept between passes; past it they are all dropped and later passes hash again. */
internal const val UNCHANGED_CHECKS_MAX = 20_000

/** Drops the same-size checks of files not in [presentUris] (null when the scan did not see the whole device), and all of them past [max]. */
internal fun pruneUnchangedChecks(checks: MutableMap<String, String>, presentUris: Set<String>?, max: Int = UNCHANGED_CHECKS_MAX) {
    if (presentUris != null) checks.keys.retainAll(presentUris)
    if (checks.size > max) checks.clear()
}

/**
 * Pairs the device's photos with their cloud copies and records the outcome in sync_state.
 *
 * One instance serves the whole app and runs one pass at a time. Callers for the same account share
 * a [SharedRunGate], so the callers a cold start fires together cost the pass already under way plus
 * at most one more, and passes for different accounts take turns. A caller returns once a pass that
 * began after it asked has finished.
 */
@Singleton
class ReconcileSyncStateUseCase @Inject constructor(
    private val localRepo: LocalMediaRepository,
    private val cloudRepo: DrivePhotoRepository,
    private val syncStateRepo: SyncStateRepository,
    private val photoListingDao: PhotoListingDao,
    @ApplicationContext private val context: Context,
    @AppScope private val appScope: CoroutineScope,
    private val shortCopies: ShortCloudCopyStore = ShortCloudCopyStoreImpl(context),
    private val claimedSizes: DriveCopyClaimedSize? = null,
    private val staleClaims: StaleUploadClaims = StaleUploadClaims(syncStateRepo),
    private val changedCopies: ChangedCopyReplaceStore? = null,
    private val ownWrites: OwnWriteJournal? = null,
    private val unchangedChecks: UnchangedCheckStore? = null,
) {
    private val gates = ConcurrentHashMap<String, SharedRunGate<Int>>()

    /** `size:modified` of each file the same-size check hashed and found unchanged, so it is read once per change. */
    private val unchangedAt = ConcurrentHashMap<String, String>()

    /** What [unchangedChecks] holds as of the last read or write, or null before the first pass took it back. */
    private var savedUnchanged: Map<String, String>? = null

    private val passTurns = Mutex()

    /** Rows one read of sync_state returns at most. Every read of the table a pass makes is a page of
     *  this many rows or a lookup of this many uris, so no read holds the whole table. At most
     *  [SQL_CHUNK_SIZE], the width of a lookup's uri list. */
    internal var readPageRows: Int = SQL_CHUNK_SIZE

    /** Emits a running mark at once, then the finished totals of a pass that began after this call.
     *  Throws what that pass threw. */
    suspend operator fun invoke(userId: UserId): Flow<SyncProgress> = flow {
        emit(SyncProgress(total = 0, done = 0, running = true))
        val gate = gates.computeIfAbsent(userId.id) {
            SharedRunGate(appScope, passTurns) { reconcile(userId) }
        }
        val total = gate.run()
        emit(SyncProgress(total, total, false))
    }

    /** One pass for [userId]. Returns how many device and cloud items it weighed. */
    private suspend fun reconcile(userId: UserId): Int {
        // A pass runs on every app start whatever the backup settings, and nothing below reads an
        // UPLOADING row, so a claim a dead process left (an interrupted editor upload) is freed here
        // first; the shared gate keeps a live claim made since the start from being taken for one.
        staleClaims.recoverOnce()
        while (true) {
            BackupScopeChanges.awaitSettled()
            val startNs = System.nanoTime()
            try {
                return reconcilePass(userId).also {
                    BackgroundWorkDiagnostics.record(BackgroundJob.RECONCILE, (System.nanoTime() - startNs) / 1_000_000L, it)
                }
            } catch (e: BackupScopeChanged) {
                Log.i(TAG, "backup folders changed during the pass; starting over on the new choice")
            }
        }
    }

    /** Throws [BackupScopeChanged] when the backup scope is no longer [scope], before a pass writes what it computed for it. */
    private suspend fun requireScope(scope: BackupScope) {
        if (BackupScope.of(context.settingsDataStore.data.first()) != scope) throw BackupScopeChanged()
    }

    /** Takes back, once per process, the same-size checks an earlier process found unchanged. */
    private fun restoreUnchangedChecks() {
        val store = unchangedChecks ?: return
        if (savedUnchanged != null) return
        val saved = store.read()
        saved.forEach { (uri, key) -> unchangedAt.putIfAbsent(uri, key) }
        savedUnchanged = saved
    }

    /** Writes the same-size checks out when this pass changed them. */
    private fun saveUnchangedChecks() {
        val store = unchangedChecks ?: return
        val now = HashMap(unchangedAt)
        if (now == savedUnchanged) return
        store.write(now)
        savedUnchanged = now
    }

    private suspend fun reconcilePass(userId: UserId): Int {
        // Read folder filter from settings.
        // null (key absent) = first run, backup nothing; non-null set = backup only listed folders.
        // BACKUP_EVERYTHING short-circuits the folder filter entirely: every MediaStore
        // image/video goes through reconcile, regardless of bucket. That's the "auto-back
        // up like Google Photos" mode, opt-in via Settings.
        val prefs: Preferences = context.settingsDataStore.data.first()
        val scope = BackupScope.of(prefs)
        val backupEverything = scope.backupEverything
        val selectedFolders: Set<String>? = scope.selectedFolders
        // Backup-everything carve-outs. Only consulted while [backupEverything] is true;
        // when the per-folder picker is in charge, exclusions don't apply (the user picked
        // an explicit allow-list; we don't second-guess it with a parallel deny-list).
        val excludedFolders: Set<String> = scope.excludedFolders

        // Has the cloud library been listed end-to-end at least once? The content-hash recompute
        // below only runs when it has; a missing hash match against a half-walked listing would be
        // a wasted file read (the twin may simply be unlisted so far). Mirrors the upload-time gate.
        val initialListingComplete = prefs.asMap().any { (k, v) ->
            k.name.startsWith("photo_listing_ever_complete_${userId.id}_") && v == true
        }
        // Strip-on-upload and compress-on-upload both rewrite a photo's bytes before it reaches
        // Drive, so its cloud copy can't content-hash-match the untouched local original. When
        // either is on, the name/date match stays the fallback for those; when both are off, the
        // bytes are identical and a content-hash match is REQUIRED before pairing, so a different
        // file that merely shares a name (Drive allows that) can't be taken for a backup.
        val stripOnUpload = prefs[SettingsKeys.STRIP_ON_UPLOAD] ?: false
        val compressOnUpload = prefs[SettingsKeys.COMPRESS_ON_UPLOAD] ?: false
        // Videos have their own compression switch; reading only the photo one left a compressed
        // video unable to re-pair after a reinstall (its bytes no longer hash-match the original).
        val compressVideosOnUpload = prefs[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] ?: false

        // A scan that saw the device as it is now: the demotions and the gone-file drop below act on what the
        // device no longer holds, which a list kept from before could still show. Those steps also
        // need the scan to have seen the whole device, and leave alone a row written since it began (or
        // since this pass asked, if that was earlier); see [deviceFileGone]. The pairing itself works with
        // whatever the scan found.
        val askedAtMs = System.currentTimeMillis()
        restoreUnchangedChecks()
        val scan = localRepo.freshScan()
        val scanStartMs = if (scan.startedAtMs > 0L) minOf(askedAtMs, scan.startedAtMs) else askedAtMs
        val allLocalItems = scan.items
        if (!scan.complete) {
            Log.w(TAG, "device scan incomplete (${allLocalItems.size} items): gone-file steps skipped this pass")
        }
        PerfDiagnostics.mark("reconcile:start", allLocalItems.size)

        val localItems = if (backupEverything) {
            // Backup-everything mode: skip the folder selection entirely. Every local
            // image/video flows into reconcile and gets either marked SYNCED (already
            // on Drive) or LOCAL_ONLY (needs upload). Excluded buckets are dropped here
            // so the user can keep Screenshots / Movies / WhatsApp-Status out of Drive
            // without abandoning the everything-else guarantee. Items with a null bucket
            // (rare, usually orphan rows) bypass the exclusion since we can't match.
            if (excludedFolders.isNotEmpty()) {
                val kept = allLocalItems.filter { it.bucketName == null || it.bucketName !in excludedFolders }
                Log.d(TAG, "Backup-everything ON, ${excludedFolders.size} excluded: " +
                    "${kept.size}/${allLocalItems.size} items eligible")
                kept
            } else {
                Log.d(TAG, "Backup-everything ON: ${allLocalItems.size} items eligible (no folder filter)")
                allLocalItems
            }
        } else if (selectedFolders == null) {
            // Key absent → first run, user hasn't selected any folders yet; backup nothing.
            Log.d(TAG, "No backup folders configured (first-run default), nothing to upload")
            emptyList()
        } else if (selectedFolders.isEmpty()) {
            // Explicit empty set → user disabled backup for all folders
            Log.d(TAG, "No folders selected for backup, nothing to upload")
            emptyList()
        } else {
            // Keep items whose bucket is in the selected set (or has no bucket name)
            allLocalItems.filter { it.bucketName == null || it.bucketName in selectedFolders }
                .also { Log.d(TAG, "Folder filter applied: ${it.size}/${allLocalItems.size} items") }
        }

        // Before the pairing reads the table, so the copies it finds are already out of the match.
        checkEditorCopies(userId, allLocalItems, scan.complete, askedAtMs)

        val recorded = pairAndRecord(
            userId, allLocalItems, localItems + editorRetryItems(userId, allLocalItems, localItems),
            initialListingComplete, stripOnUpload, compressOnUpload, compressVideosOnUpload, scan.complete, scanStartMs, scope,
        )
        clearQueue(userId, recorded.allLocalUris, recorded.inScopeUris, scan.complete, scanStartMs)
        pruneUnchangedChecks(unchangedAt, recorded.allLocalUris.takeIf { scan.complete })
        saveUnchangedChecks()

        // This pass paired against a complete cloud listing, so any still-LOCAL_ONLY row is genuinely
        // new and safe for the bulk upload to drain. Flip the gate UNCONDITIONALLY (even with zero
        // cloud photos: a fresh account must still let its locals upload). The upload defers until
        // this is set, so the post-completion reconcile always runs the content-hash pairing first.
        if (initialListingComplete) {
            context.settingsDataStore.edit { p ->
                p[SettingsKeys.pairingSettledKey(userId.id)] = true
                // Same condition, same moment: this pass checked sync_state against the full cloud
                // set, so anything whose twin had gone has been demoted by now. The automatic
                // free-up sweep reads this to decide whether its picture of the cloud is recent
                // enough to delete a device copy against.
                p[SettingsKeys.cloudVerifiedAtKey(userId.id)] = System.currentTimeMillis()
            }
        }

        return recorded.total
    }

    /**
     * The one-time look for the photo editor's short Drive copies, over every backed-up device file the scan
     * found, in or out of the backup folders. Each suspect ([maybeShortEditorCopy]) is told apart by its Drive
     * copy's declared size ([editorCopyVerdict]): a short one is recorded and its device file queued to be
     * backed up again whole, a whole one is left as it is, one whose length cannot be known is recorded as
     * unverifiable (never freed), and one whose size or file cannot be read now waits for a later pass.
     *
     * It waits for a pass that starts with backed-up rows: on a fresh install or after cleared data the
     * pairing that follows backs the files up again, and a later pass looks at them. Marked done once every
     * suspect was told apart and the scan saw the whole device, or saw the file of every row backed up in the
     * window; until then free-up checks each suspect itself ([FreeUpSpaceUseCase]).
     */
    private suspend fun checkEditorCopies(
        userId: UserId,
        allLocalItems: List<LocalMediaItem>,
        scanComplete: Boolean,
        checkStartedMs: Long,
    ) {
        if (shortCopies.editorCopiesChecked(userId.id)) return
        val byUri = allLocalItems.associateBy { it.uri }
        val suspects = ArrayList<SyncState>()
        // Backup times of the rows in the window whose file this scan did not return.
        val unseen = ArrayList<Long>()
        var synced = 0
        forEachRowAt(userId, SyncStatus.SYNCED) { row ->
            synced++
            val file = byUri[row.localUri]
            if (file == null) {
                row.backedUpAtMs?.takeIf { it >= EDITOR_SHORT_COPIES_SINCE_MS }?.let { unseen += it }
            } else if (maybeShortEditorCopy(row, file.displayName, file.mimeType, Long.MAX_VALUE)) {
                suspects += row
            }
        }
        if (synced == 0) return
        // Fixed at the first look, so a copy the corrected editor uploads while the look waits for a whole
        // scan is never taken for an old one.
        val since = shortCopies.editorCopiesCheckStartedMs(userId.id, checkStartedMs)
        var unresolved = 0
        val unverifiable = ArrayList<String>()
        var short = 0
        for (row in suspects) {
            if ((row.backedUpAtMs ?: Long.MAX_VALUE) >= since) continue
            val linkId = row.cloudFileId ?: continue
            val claimed = claimedSizes?.claimedSize(userId, linkId, fetchIfUncached = true)
            val sha1 = if (claimed == null) null else localRepo.sha1(row.localUri)
            // The file's own length: the scan's size can predate the editor's EXIF write through a descriptor.
            val deviceBytes = if (sha1 == null) 0L else localRepo.fileStamp(row.localUri)?.sizeBytes ?: 0L
            when (editorCopyVerdict(row, claimed, sha1, deviceBytes)) {
                EditorCopyVerdict.SHORT -> {
                    shortCopies.recordShortAndRequeue(syncStateRepo, userId, row)
                    short++
                }
                EditorCopyVerdict.WHOLE -> Unit
                EditorCopyVerdict.UNVERIFIABLE -> unverifiable += linkId
                EditorCopyVerdict.UNRESOLVED -> unresolved++
            }
        }
        shortCopies.addUnverifiable(unverifiable)
        if (short > 0) Log.w(TAG, "reconcile: $short edited copies short on Drive, queued to be backed up again whole")
        if (unresolved == 0 && (scanComplete || unseen.none { it < since })) {
            shortCopies.markEditorCopiesChecked(userId.id)
        }
    }

    /** What [pairAndRecord] leaves for the queue clean-up after it. */
    private class Recorded(
        val total: Int,
        val allLocalUris: Set<String>,
        val inScopeUris: Set<String>,
    )

    /**
     * Pairs every in-scope device file, demotes the rows whose cloud or device copy has gone, and
     * writes the outcome. Everything it holds is dropped when it returns, before the queue clean-up
     * reads the table again.
     */
    private suspend fun pairAndRecord(
        userId: UserId,
        allLocalItems: List<LocalMediaItem>,
        localItems: List<LocalMediaItem>,
        initialListingComplete: Boolean,
        stripOnUpload: Boolean,
        compressOnUpload: Boolean,
        compressVideosOnUpload: Boolean,
        scanComplete: Boolean,
        scanStartMs: Long,
        scope: BackupScope,
    ): Recorded {
        // Previously SYNCED entries whose cloud counterpart was deleted → LOCAL_ONLY (still on device,
        // no longer in Drive). The first loop already covers items in selected folders; this catches
        // items in non-selected folders or edge cases where the file wasn't in localItems.
        //
        // We also catch the inverse: SYNCED rows whose LOCAL file is gone (user deleted from the
        // gallery, or Free up space ran). Those need to flip to CLOUD_ONLY so the UI stops painting
        // a green "downloaded" indicator on a photo that no longer exists on this device.
        //
        // IMPORTANT: this check uses [allLocalItems] (every file MediaStore sees), NOT the
        // backup-filtered [localItems]. A photo downloaded into `DCIM/<AlbumName>/` is
        // still on the device even though that folder typically isn't in the backup selection
        // (the user doesn't want their downloads loop-uploaded). Using the filtered set would
        // demote every just-downloaded SyncState to CLOUD_ONLY on the next reconcile, breaking
        // the green "downloaded" indicator in album detail views (which rely solely on SyncState
        // unlike the main gallery, which also has a contentHash fallback).
        //
        // The same set of every device uri serves the gone-file checks of the queue clean-up.
        val allLocalUris: Set<String> = allLocalItems.mapTo(HashSet(allLocalItems.size)) { it.uri }

        // Unpacked, so each part can go after its last use below instead of living through every write.
        val matched = matchLocals(
            userId, localItems, initialListingComplete, stripOnUpload, compressOnUpload, compressVideosOnUpload,
            allLocalUris, scanComplete, scanStartMs, scope,
        )
        requireScope(scope)
        val (total, plainWrites, guardedDemotions, freshAutoFolderUris, pairedSyncedUris, cloudAbsent, goneCandidates, shortPaired, falseNameLinks) =
            matched
        val changedFiles = matched.changedFiles
        PerfDiagnostics.mark("reconcile:end", localItems.size)

        val nowMs = System.currentTimeMillis()
        // Rows this pass marked removed from Drive. The match above already counted them as unmatched
        // in-scope locals up for the folder backup; the stamp below must leave them out, or it would
        // overwrite the mark and upload the photo straight back.
        val removedFromDrive = HashSet<String>()
        for (state in cloudAbsent) {
            // A photo just uploaded is SYNCED before the listing catches up, so demoting it now would
            // re-queue it for a duplicate upload and drop its green badge. Only demote once it has been
            // missing past the grace window; by then a true cloud-side delete is real.
            if (nowMs - (state.lastSyncSuccessMs ?: 0L) <= CLOUD_ABSENCE_GRACE_MS) continue
            // Demote only while the row still carries the cloud id the scan saw: a twin genuinely gone
            // still matches and is demoted, but one an upload re-promoted mid-pass now carries a
            // different id and is left alone (its pairing survives).
            val demoted = syncStateRepo.demoteToLocalIfCloudIdMatches(state.localUri, state.cloudFileId!!)
            // The cloud copy is genuinely gone (past the grace window): removed from Drive here, on
            // another device or on the web. The row is marked so, which spends its prior upload intent:
            // without it the folder backup (a null or AUTO_FOLDER source) or the stranded-intent
            // recovery below (a MANUAL one) would upload the photo straight back on the next pass, a
            // deleted photo coming back.
            if (demoted > 0) {
                syncStateRepo.markRemovedFromDrive(state.localUri)
                removedFromDrive += state.localUri
            }
        }
        // The scan's word alone is not proof: a torn read can skip a row, and a trashed file is still
        // restorable. Only a file a lookup by id no longer finds is demoted.
        if (goneCandidates.isNotEmpty()) {
            val confirmed = localRepo.confirmedGone(goneCandidates.keys.toList())
            for (state in goneCandidates.values) {
                if (state.localUri in confirmed) {
                    syncStateRepo.upsert(state.copy(status = SyncStatus.CLOUD_ONLY), userId)
                }
            }
        }

        val localOnlyCount = guardedDemotions.size + plainWrites.count { it.status == SyncStatus.LOCAL_ONLY }
        val syncedCount    = plainWrites.count { it.status == SyncStatus.SYNCED }
        Log.d(TAG, "reconcile done: $syncedCount SYNCED, $localOnlyCount LOCAL_ONLY (will upload)")
        // The batch comes split (see [Matched]) so a row an upload promoted to SYNCED+cloudFileId after
        // the pairing read it is never clobbered back to LOCAL_ONLY: the guarded update no-ops on a row
        // now finished uploading, while a genuinely new row (which must still INSERT) and every
        // SYNCED/promote write go through the plain batch.
        // A name link the bytes disproved is unlinked first, while it still links the photo the pass saw, so
        // the guarded write below then finds the row no longer SYNCED and makes it a queued device file.
        for (state in falseNameLinks) syncStateRepo.unlinkNameLink(userId, state.localUri, state.cloudFileId!!)
        syncStateRepo.upsertAll(plainWrites, userId)
        // A guarded update that changed no row means the row is SYNCED now (the upload won the race),
        // so its uri must not be re-queued below: a finished upload is never queued for a duplicate.
        val skippedDemotionUris = syncStateRepo.updateDomainColumnsIfNotSyncedWithCloudAll(guardedDemotions, userId)
        // Now that the fresh rows are durable, stamp each newly-unmatched in-scope local as
        // queued=AUTO_FOLDER (why it is up for backup + when). The stamp is an UPDATE of existing rows, so it
        // must run AFTER the upsert that created the row. The processor selects on LOCAL_ONLY AND
        // queued, so this stamp is what makes a folder-selected backup upload.
        val autoFolderNow = System.currentTimeMillis()
        syncStateRepo.markQueuedAll(
            freshAutoFolderUris.filter { it !in skippedDemotionUris && it !in removedFromDrive },
            eu.akoos.photos.domain.entity.QueueSource.AUTO_FOLDER,
            autoFolderNow,
        )
        // RULE 1: clear the queued flag on every row paired to a cloud copy this pass. Unguarded
        // (clearQueuedForSynced) because these rows are known backed up; a still-pending upload's
        // intent is never touched here (those rows are LOCAL_ONLY, not in this set).
        syncStateRepo.clearQueuedForSyncedAll(pairedSyncedUris)

        // A Drive copy found short: recorded so nothing pairs with it again, and its device file queued to
        // be backed up again whole. The device file stays.
        if (shortPaired.isNotEmpty()) {
            shortPaired.forEach { shortCopies.recordShortAndRequeue(syncStateRepo, userId, it) }
            Log.w(TAG, "reconcile: ${shortPaired.size} Drive copies shorter than their device file; queued again")
        }

        // A file another app changed goes up again to take its Drive copy's place.
        for (changed in changedFiles) {
            syncStateRepo.requeueChangedDeviceCopy(
                userId, changed.row, changed.sha1, changed.sizeBytes, changedCopies, emptySet(),
                eu.akoos.photos.domain.entity.QueueSource.AUTO_FOLDER,
            )
        }
        if (changedFiles.isNotEmpty()) Log.w(TAG, "reconcile: ${changedFiles.size} files changed by another app; queued to replace their Drive copy")

        // Every in-scope local this pass wrote a row for; the out-of-scope de-queue below spares these.
        val inScopeUris = HashSet<String>(plainWrites.size + guardedDemotions.size + shortPaired.size + changedFiles.size)
        plainWrites.mapTo(inScopeUris) { it.localUri }
        guardedDemotions.mapTo(inScopeUris) { it.localUri }
        shortPaired.mapTo(inScopeUris) { it.localUri }
        changedFiles.mapTo(inScopeUris) { it.row.localUri }
        return Recorded(total, allLocalUris, inScopeUris)
    }

    /**
     * What the pairing loop hands on: the rows it computed, in device order, and the SYNCED rows whose
     * cloud or device copy it found gone. The lookups it builds are dropped when it returns.
     *
     * The computed rows come in two batches. [guardedDemotions] holds each computed-LOCAL_ONLY row that
     * already existed when the pairing read it, the only kind an upload could have promoted to
     * SYNCED+cloudFileId since (an upload cannot claim a sync_state row that does not exist yet).
     * [plainWrites] holds the rest: genuinely new rows and every SYNCED write.
     */
    private data class Matched(
        val total: Int,
        val plainWrites: List<SyncState>,
        val guardedDemotions: List<SyncState>,
        val freshAutoFolderUris: List<String>,
        val pairedSyncedUris: List<String>,
        /** SYNCED rows whose cloud copy the listing lacks, in table order; the grace window still applies. */
        val cloudAbsent: List<SyncState>,
        /** SYNCED rows whose device file the scan did not find, by uri, in table order; not yet confirmed. */
        val goneCandidates: Map<String, SyncState>,
        /** Backed-up rows paired to a Drive copy that holds fewer bytes than their device file. */
        val shortPaired: List<SyncState>,
        /** SYNCED rows linked by name whose device file the bytes showed to be another photo. */
        val falseNameLinks: List<SyncState>,
        /** Backed-up rows whose device file another app changed, whose Drive copy the change goes up to replace. */
        val changedFiles: List<ChangedFile>,
    )

    /** A backed-up [row] whose device file now holds [sha1], [sizeBytes] long. */
    private class ChangedFile(val row: SyncState, val sha1: String, val sizeBytes: Long)

    /** Matches each in-scope device file to its cloud copy and computes the row it gets. */
    private suspend fun matchLocals(
        userId: UserId,
        localItems: List<LocalMediaItem>,
        initialListingComplete: Boolean,
        stripOnUpload: Boolean,
        compressOnUpload: Boolean,
        compressVideosOnUpload: Boolean,
        allLocalUris: Set<String>,
        scanComplete: Boolean,
        scanStartMs: Long,
        scope: BackupScope,
    ): Matched {
        // Cloud DB was already refreshed by the caller (GalleryViewModel.refresh / doSync).
        // Avoid calling refreshCloudPhotosIncremental here: it can replay old "add" events
        // and re-insert photos the caller just deleted from the cloud DB.
        val cloudItems = cloudPairingRows(userId)
        val appUpdatedAtMs = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
        }.getOrDefault(0L)

        val total = localItems.size + cloudItems.size

        // Four lookups, queried in priority order:
        //   1. byId            direct cloud-linkId (most reliable after a successful upload).
        //   2. byHash          content-hash match (definitive: same SHA-256 = same bytes).
        //   3. byNameAndDate   displayName + capture time. Survives metadata-stripping (which
        //                      changes size but not name/captureTime) AND survives a full app
        //                      reinstall / "Clear app data" because it doesn't depend on
        //                      existingSync. captureTime is recorded at upload-time from the
        //                      original local file's DATE_TAKEN, so for any photo our app
        //                      uploaded the cloud side has the matching value to 1-second
        //                      precision (item.dateTaken / 1000 in PhotoUploadService).
        //   4. byName          last-resort name+size, only for a cloud copy with no captureTime.
        //                      One that has a capture time and disagrees on the second is another
        //                      photo as far as a name can tell: a same-named, same-sized file of other
        //                      bytes linked on it would never be backed up.
        // One walk in listing order fills all four, a later row replacing an earlier one under the
        // same key, so each lookup keeps the same row a per-lookup associateBy would.
        val cloudByLinkId = HashMap<String, PhotoPairingRow>()
        val cloudByHash = HashMap<String, PhotoPairingRow>()
        val cloudByNameAndDate = HashMap<NameKey, PhotoPairingRow>()
        val cloudByNameSize = HashMap<NameKey, PhotoPairingRow>()
        // Drive copies holding fewer bytes than their device file. Their content hash names the whole file,
        // so they pair with nothing by hash or name; a row paired to one by id is queued to be backed up
        // again. Grows during the pass as more are found.
        val shortIds: MutableSet<String> = HashSet(shortCopies.all())
        // Drive copies a changed device file goes up to replace: only their own file may pair with them, by id.
        val heldIds: Set<String> = heldLinkIds()
        val baselineMs: Long? = changedBaselineMs()
        for (cloud in cloudItems) {
            cloudByLinkId[cloud.linkId] = cloud
            if (cloud.linkId in shortIds || cloud.linkId in heldIds) continue
            val hash = cloud.contentHash
            if (!hash.isNullOrEmpty()) cloudByHash[hash] = cloud
            if (cloud.captureTime > 0) cloudByNameAndDate[NameKey(cloud.displayName, cloud.captureTime)] = cloud
            if (cloud.captureTime <= 0) cloudByNameSize[NameKey(cloud.displayName, cloud.sizeBytes)] = cloud
        }
        Log.d(TAG, "reconcile: ${localItems.size} local, ${cloudItems.size} cloud " +
            "(${cloudByHash.size} with hash, ${cloudByNameAndDate.size} with captureTime)")

        // The SYNCED rows as they stand before the pairing, the only ones this pass demotes: it writes
        // nothing until the pairing is done, and a row another writer makes SYNCED while it runs waits for
        // the next pass. Read a page at a time, keeping only the rows to act on. Keyed by uri, so a row
        // read twice is acted on once.
        val cloudAbsent = LinkedHashMap<String, SyncState>()
        val goneCandidates = LinkedHashMap<String, SyncState>()
        forEachRowAt(userId, SyncStatus.SYNCED) { state ->
            val cloudId = state.cloudFileId ?: return@forEachRowAt
            when {
                // Cloud counterpart absent from the local cloud listing: demoted after the pairing, once
                // past the grace window.
                cloudId !in cloudByLinkId -> cloudAbsent.putIfAbsent(state.localUri, state)
                // Local file removed from MediaStore → demote to CLOUD_ONLY so we stop telling the
                // user the photo is "on this device" when it actually isn't. Only on a scan that saw
                // the whole device, and only for a row that predates it: a download saved while this
                // pass ran is recorded SYNCED, yet the scan, begun before it, could not list its file.
                deviceFileGone(state, scanComplete, allLocalUris, scanStartMs) ->
                    goneCandidates.putIfAbsent(state.localUri, state)
            }
        }

        val plainWrites = ArrayList<SyncState>(localItems.size)
        val guardedDemotions = ArrayList<SyncState>()
        // Backed-up rows whose Drive copy this pass found short: queued to be backed up again once the
        // pairing is written.
        val shortPaired = ArrayList<SyncState>()
        // In-scope local URIs that need an AUTO_FOLDER queue stamp this pass. Covers TWO cases: a
        // freshly-created LOCAL_ONLY row (unmatched, no row before), AND an already-LOCAL_ONLY row that
        // is not yet queued (or is queued AUTO_FOLDER), the latter re-queuing a row after its folder is
        // re-selected. A row carrying an explicit MANUAL / ALBUM_ADD source is deliberately left out so
        // that intent is never relabelled AUTO_FOLDER. Stamped via markQueued after the bulk upsert.
        val freshAutoFolderUris = mutableListOf<String>()
        // Local URIs paired to a cloud copy this pass (status SYNCED). Their queued flag is cleared
        // after the bulk upsert (RULE 1) so a just-paired row can't be re-queued for a duplicate.
        val pairedSyncedUris = mutableListOf<String>()
        // Name links the bytes showed to be false (see [nameLinkDisproved]): each row, with the cloud id it
        // linked, is unlinked before the writes so its file is backed up as a photo of its own.
        val falseNameLinks = ArrayList<SyncState>()

        // A compressed or strip-transcoded photo went up as JPEG (IMG.heic as IMG.jpg), a compressed
        // video as MP4 (clip.mov as clip.mp4), so while that rewrite is on, look for that name too.
        // captureTime in the cloud listing is Unix seconds; LocalMediaItem.dateTaken is ms.
        fun nameDateTwinOf(local: LocalMediaItem): PhotoPairingRow? {
            val localCaptureTimeSec = local.dateTaken / 1000L
            val rewritesFormat =
                if (local.mimeType.startsWith("video/")) compressVideosOnUpload else compressOnUpload || stripOnUpload
            return cloudByNameAndDate[NameKey(local.displayName, localCaptureTimeSec)]
                ?: UploadFormatNaming.reencodedName(local.displayName, local.mimeType)
                    ?.takeIf { rewritesFormat }
                    ?.let { cloudByNameAndDate[NameKey(it, localCaptureTimeSec)] }
        }

        // The rows of the device files a lookup at a time, [readPageRows] files each, instead of one
        // read of the whole table: only the current chunk's rows are held. Nothing is written until the
        // pairing is done, so every lookup sees the table as the first one did.
        var existingByUri: Map<String, SyncState> = emptyMap()
        val changedFiles = ArrayList<ChangedFile>()
        // Cloud twins already paired to a local file this install, among the current chunk's twins. The
        // name+date re-pair below rescues only an UNCLAIMED twin, so it can never steal a cloud copy that
        // already belongs to another local. After a reinstall nothing is claimed (the rows were wiped),
        // which is exactly when a downloaded file needs to re-pair instead of re-uploading a duplicate.
        var claimedCloudIds: Set<String> = emptySet()
        var changeHashes = 0
        var changeHashBytes = 0L

        for ((index, local) in localItems.withIndex()) {
            if (index % readPageRows == 0) {
                requireScope(scope)
                val chunk = localItems.subList(index, minOf(index + readPageRows, localItems.size))
                // This chunk's own rows. A row another account holds on the same uri counts as no row.
                existingByUri = syncStateRepo.getOwnByUris(userId, chunk.map { it.uri }).associateBy { it.localUri }
                // Asked only for the twins the re-pair can weigh: those of files no cloud id pairs yet.
                val repairTwins = chunk.mapNotNullTo(HashSet()) { file ->
                    // A link made by name may be dropped below, so its file's twin is asked about too.
                    val row = existingByUri[file.uri]
                    val pairedById = row?.cloudFileId?.let { cloudByLinkId[it] } != null && row?.linkBasis != LinkBasis.NAME
                    if (pairedById) null else nameDateTwinOf(file)?.linkId
                }
                claimedCloudIds =
                    if (repairTwins.isEmpty()) emptySet() else syncStateRepo.syncedCloudIdsAmong(userId, repairTwins)
            }
            val existingSync = existingByUri[local.uri]
            // HIDDEN rows belong to a photo the user moved into the Hidden vault: the local
            // MediaStore copy is gone (or about to be), so reconcile must NOT generate a new
            // SyncState entry that would overwrite the HIDDEN status with LOCAL_ONLY/SYNCED.
            // Without this skip the next reconcile after a hide would flip the row back to a
            // regular cloud entry and the hidden marker would be lost (manifesting as the
            // hidden photo reappearing as cloud-only after a refresh).
            if (existingSync?.status == SyncStatus.HIDDEN) continue
            // UPLOADING means an editor save's cloud-fanout is in flight against this URI.
            // The editor owns the row until its upload finishes; touching it here would
            // race the editor and produce a duplicate Drive entry. Same skip shape as HIDDEN.
            if (existingSync?.status == SyncStatus.UPLOADING) continue
            val rewritesBytes = uploadRewritesBytes(local.mimeType, stripOnUpload, compressOnUpload, compressVideosOnUpload)
            val pairedCloud = existingSync?.cloudFileId?.let { cloudByLinkId[it] }
            // A Drive copy that claims this file's bytes by hash yet stores fewer bytes than the file holds
            // is not its backup. Only a file still at the size its row recorded is measured so: the row's
            // hash is then of these bytes, while a file that changed size is the device-change check's. The
            // content hash is looked up only once the sizes already disagree.
            if (pairedCloud != null && existingSync != null && existingSync.status == SyncStatus.SYNCED && (
                    pairedCloud.linkId in shortIds || (
                        existingSync.sizeBytes == local.sizeBytes &&
                            driveCopyShortOf(pairedCloud.sizeBytes, local.sizeBytes) &&
                            hashStandsForDeviceBytes(existingSync) &&
                            !pairedCloud.contentHash.isNullOrEmpty() &&
                            cloudRepo.cloudContentHash(existingSync.localHash) == pairedCloud.contentHash
                        )
                    )
            ) {
                shortIds += pairedCloud.linkId
                shortPaired += existingSync
                continue
            }
            val byId = pairedCloud

            // A backed-up file another app edited in place keeps its uri and so its pairing; only its size
            // shows the change. Such a file is re-hashed: bytes that match the stored hash or the cloud
            // copy, or a rewrite this app made (noted in this process, or recorded on the row as the bytes it
            // left, which outlives a restart), keep the backup stamp, anything else loses it so free-up
            // space never deletes bytes Drive does not hold. Nothing is re-uploaded. A file this pass does
            // not hash keeps its old stored size, so a later pass looks again.
            val sizeChanged = byId != null && existingSync != null && sizeChangedSinceBackup(existingSync, local.sizeBytes)
            val unchangedKey = "${local.sizeBytes}:${local.dateModified}"
            val modifiedChanged = !sizeChanged && byId != null && existingSync != null &&
                modifiedSinceBackup(existingSync, local.dateModified, baselineMs) && unchangedAt[local.uri] != unchangedKey
            val changeCheck = sizeChanged || modifiedChanged
            val hashChangeNow = changeCheck && changeHashes < DEVICE_CHANGE_HASHES_PER_PASS &&
                (changeHashes == 0 || changeHashBytes + local.sizeBytes <= DEVICE_CHANGE_HASH_BYTES_PER_PASS)
            if (hashChangeNow) {
                changeHashes++
                changeHashBytes += local.sizeBytes
            }
            val deviceHash: String? = if (hashChangeNow) localRepo.sha1(local.uri) else null
            val keepStoredSize = changeCheck && deviceHash == null
            val deviceChanged = deviceHash != null &&
                !LocalRewrites.consume(local.uri, local.sizeBytes) &&
                deviceHash != existingSync?.localHash &&
                !deviceHash.equals(existingSync?.originalHash, ignoreCase = true) &&
                cloudRepo.cloudContentHash(deviceHash)?.let { it == byId?.contentHash } != true
            if (modifiedChanged && deviceHash != null && !deviceChanged) unchangedAt[local.uri] = unchangedKey
            if (deviceChanged && changedCopies != null && existingSync != null &&
                replaceableChangedCopy(existingSync, shortIds) && !ownWritePending(local)
            ) {
                changedFiles += ChangedFile(existingSync, deviceHash!!, local.sizeBytes)
                continue
            }

            // Content hash is the AUTHORITATIVE matcher: it compares the actual file bytes (the local
            // bare SHA-1 converted to Drive's HMAC ContentHash), so it pairs the same photo whatever
            // its name and (unlike name+size) can't be fooled into pairing two DIFFERENT files that
            // share a name (Drive allows duplicate names). Use the stored hash; if a reinstall wiped
            // it, recompute from the file once (persisted below) when the cloud library is fully
            // listed so there's a complete set to match against. This also pairs a renamed cloud copy.
            val storedHash = existingSync?.localHash?.takeIf { it.isNotEmpty() }
            // A row its cloud id already pairs, and already stamped backed up, comes out the same whatever the
            // hash match says (the id wins the match and the stamp is kept), so its hash is not looked up:
            // turning a hash into the Drive form is a keyed HMAC per photo, every pass. Nor is a missing hash
            // recomputed for it: adopting the file's hash as the row's would vouch for whatever the file holds
            // (a download row records its bytes apart, and an older version linked some by name and size
            // alone), and a new hash would drop the bytes the row recorded.
            val hashDecides = byId == null || existingSync?.backedUpAtMs == null
            var recomputedHash: String? = null
            val localHashHex: String? = storedHash
                ?: if (hashDecides && initialListingComplete && cloudByHash.isNotEmpty())
                    localRepo.sha1(local.uri).also { recomputedHash = it } else null
            val localDriveHash = localHashHex?.takeIf { hashDecides }?.let { cloudRepo.cloudContentHash(it) }
            val byContentHash = localDriveHash?.let { cloudByHash[it] }
                ?.takeUnless { it.linkId in shortIds }
            // A link made by name whose file holds other bytes than the photo, and that no longer agrees
            // with it on the exact name and capture second either, is another photo: it loses the link and
            // is backed up as its own. One that agrees keeps it (a download this app stamped).
            val falseNameLink = byId != null && existingSync != null &&
                existingSync.status == SyncStatus.SYNCED &&
                existingSync.linkBasis == LinkBasis.NAME &&
                nameLinkDisproved(
                    existingSync.linkBasis, localDriveHash, byId.contentHash,
                    linkShowsAsOne(existingSync.linkBasis, local, byId.displayName, byId.captureTime),
                )
            if (falseNameLink) {
                Log.w(TAG, "reconcile: ${local.displayName} holds other bytes than the Drive photo it was linked to by name; unlinked")
                falseNameLinks += existingSync!!
            }
            val linkedById = byId.takeUnless { falseNameLink }
            val falseLinkId = byId?.linkId?.takeIf { falseNameLink }

            val localCaptureTimeSec = local.dateTaken / 1000L
            val nameDateTwin = nameDateTwinOf(local)?.takeUnless { it.linkId in shortIds || it.linkId == falseLinkId }
            val nameCandidate = nameDateTwin
                ?: cloudByNameSize[NameKey(local.displayName, local.sizeBytes)]
                    ?.takeIf { it.sizeBytes > 0 && it.linkId !in shortIds && it.linkId != falseLinkId }
            // Trust a name+date / name+size match ONLY when a content hash can't settle it: the cloud
            // photo carries no ContentHash to check, or strip-on-upload / compress-on-upload changed
            // the bytes so the same photo can't hash-match its rewritten cloud copy. When the cloud
            // photo HAS a hash and neither strip nor compress was on, byContentHash above is the only
            // thing that may pair it; trusting the name alone could mark a different same-named file
            // as backed up, and Free-up-space could then delete a local that was never really
            // uploaded. (No name-only fallback either: a recurring camera name like IMG_0001.jpg must
            // never pair on its own.)
            val byNameUnverifiable = nameCandidate?.takeIf {
                it.contentHash.isNullOrEmpty() || rewritesBytes
            }
            // Last resort, downloads-only: re-pair to a still-present cloud twin by name + EXACT capture
            // second even when that twin HAS a hash. A download stamps the twin's own capture time into
            // the file and rewrites the bytes for date/GPS, so the hash no longer matches yet the second
            // is identical. Restricted to an UNCLAIMED twin, and it deliberately stays out of
            // [contentCertain] below, so it suppresses a duplicate re-upload after a reinstall WITHOUT
            // ever letting free-up-space delete the local on this looser proof.
            val byNameDateRepair = repairTwinLinkId(
                strong = linkedById != null || byContentHash != null,
                hasLegacyNameMatch = byNameUnverifiable != null,
                nameDateTwinLinkId = nameDateTwin?.linkId,
                claimedTwinLinkIds = claimedCloudIds,
            )?.let { cloudByLinkId[it] }
            val matchedCloud = linkedById ?: byContentHash ?: byNameUnverifiable ?: byNameDateRepair
            if (matchedCloud == null) {
                Log.d(TAG, "LOCAL_ONLY: ${local.displayName} (size=${local.sizeBytes}, " +
                    "captureSec=$localCaptureTimeSec, existingCloudId=${existingSync?.cloudFileId})")
            }

            val status = if (matchedCloud != null) SyncStatus.SYNCED else SyncStatus.LOCAL_ONLY
            // Free-up-space only deletes the local copy of a row that carries a backedUpAtMs stamp.
            // The upload path sets it; a reconcile pairing must set it too so a photo that's provably
            // on Drive (e.g. paired after a reinstall) becomes reclaimable, but ONLY for a
            // content-certain match (direct cloud id or content-hash). A name/date-only match is not
            // proof the bytes are on Drive, so its stamp stays null and free-up-space leaves it alone.
            // A direct cloud id counts only for a row with no stored hash to check it by (a download);
            // a stored hash must itself match a cloud copy, so a name-paired row or a file whose stamp
            // was taken off above never earns one through its cloud id alone.
            val contentCertain = byContentHash != null || (linkedById != null && storedHash == null)
            val computed = SyncState(
                linkBasis = linkBasisOf(
                    matchedLinkId = matchedCloud?.linkId,
                    byIdLinkId = linkedById?.linkId,
                    byContentHashLinkId = byContentHash?.linkId,
                    byNameUnverifiable = byNameUnverifiable != null,
                    rewritesBytes = uploadRewritesBytes(local.mimeType, stripOnUpload, compressOnUpload, compressVideosOnUpload),
                    existingBasis = existingSync?.linkBasis.takeUnless { falseNameLink },
                ),
                localUri = local.uri,
                cloudFileId = matchedCloud?.linkId,
                localHash = deviceHash ?: recomputedHash ?: existingSync?.localHash.orEmpty(),
                cloudHash = matchedCloud?.contentHash,
                status = status,
                lastSyncAttemptMs = System.currentTimeMillis(),
                lastSyncSuccessMs = if (status == SyncStatus.SYNCED) System.currentTimeMillis() else null,
                backedUpAtMs = if (deviceChanged) null
                    else existingSync?.backedUpAtMs ?: (if (contentCertain) System.currentTimeMillis() else null),
                sizeBytes = existingSync?.takeIf { keepStoredSize }?.sizeBytes ?: local.sizeBytes,
            )
            if (status == SyncStatus.LOCAL_ONLY && existingSync != null) guardedDemotions += computed else plainWrites += computed
            // An in-scope local that needs backing up gets an AUTO_FOLDER queue stamp (after the upsert
            // below). This fires for a brand-new LOCAL_ONLY row AND for an existing LOCAL_ONLY row whose
            // source is null or already AUTO_FOLDER, re-queuing a folder-backup row once its folder is
            // re-selected. Any other source (MANUAL / ALBUM_ADD / EDITOR) is left untouched so
            // an explicit or editor intent is never relabelled AUTO_FOLDER (those rows are already
            // queued, so the selector still picks them up). A file kept off the queue as unuploadable
            // is stamped again once it changed since (see [unuploadableRetryDue]).
            if (status == SyncStatus.LOCAL_ONLY) {
                val src = existingSync?.queueSource
                val stampable = src == null || src == eu.akoos.photos.domain.entity.QueueSource.AUTO_FOLDER ||
                    (src == eu.akoos.photos.domain.entity.QueueSource.UNUPLOADABLE &&
                        unuploadableRetryDue(existingSync, local, appUpdatedAtMs))
                if (stampable) freshAutoFolderUris += local.uri
            }
            // RULE 1: every row that lands SYNCED has its queued flag cleared (after the upsert below),
            // so a photo paired here can't be re-queued for a duplicate by a later grace-window demotion.
            if (status == SyncStatus.SYNCED) pairedSyncedUris += local.uri
        }

        return Matched(
            total, plainWrites, guardedDemotions, freshAutoFolderUris, pairedSyncedUris,
            cloudAbsent.values.toList(), goneCandidates, shortPaired, falseNameLinks, changedFiles,
        )
    }

    private suspend fun heldLinkIds(): Set<String> = try {
        changedCopies?.heldLinkIds().orEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        emptySet()
    }

    /** Null, so no same-size change is looked for, when the moment changes count from cannot be read. */
    private suspend fun changedBaselineMs(): Long? = try {
        changedCopies?.baselineMs(System.currentTimeMillis())
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    /** Whether this app's own rewrite of [local]'s file may still be unrecorded, so its change is not another app's. */
    private fun ownWritePending(local: LocalMediaItem): Boolean {
        val at = ownWrites?.startedAt(local.uri) ?: return false
        return local.dateModified <= 0L || local.dateModified * 1000L <= at + OwnWriteJournal.WINDOW_MS
    }

    /**
     * The device files outside the backup scope whose saved edit still waits to reach Drive (a LOCAL_ONLY row
     * queued by the editor). They are paired like the files in scope, so an edit whose upload landed just
     * before the process died is found on Drive and never uploaded a second time.
     */
    private suspend fun editorRetryItems(
        userId: UserId,
        allLocalItems: List<LocalMediaItem>,
        inScope: List<LocalMediaItem>,
    ): List<LocalMediaItem> {
        val waiting = HashSet<String>()
        forEachRowAt(userId, SyncStatus.LOCAL_ONLY) {
            if (it.queued && it.queueSource == eu.akoos.photos.domain.entity.QueueSource.EDITOR) waiting += it.localUri
        }
        if (waiting.isEmpty()) return emptyList()
        val inScopeUris = inScope.mapTo(HashSet()) { it.uri }
        return allLocalItems.filter { it.uri in waiting && it.uri !in inScopeUris }
    }

    /** Hands each of [userId]'s rows at [status] to [action], in table order, one page held at a time. */
    private suspend fun forEachRowAt(userId: UserId, status: SyncStatus, action: (SyncState) -> Unit) {
        var afterKey = Long.MIN_VALUE
        do {
            val page = syncStateRepo.pageByStatus(userId, status, afterKey, readPageRows)
            page.rows.forEach(action)
            afterKey = page.lastKey
        } while (page.rows.size >= readPageRows)
    }

    /**
     * The cloud listing as [PhotoPairingRow]s: the rows and order of the timeline stream, in one read.
     * A failed read is retried after a growing pause, and the failure after the last retry is thrown.
     */
    private suspend fun cloudPairingRows(userId: UserId): List<PhotoPairingRow> {
        var attempt = 0L
        while (true) {
            try {
                return photoListingDao.getOwnStreamPairingRows(userId.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "cloud listing read failed (attempt $attempt), retrying: ${e.message}")
                delay((300L * (attempt + 1)).coerceAtMost(3_000L))
                if (attempt >= CLOUD_READ_RETRIES) throw e
                attempt++
            }
        }
    }

    /**
     * The queue clean-up after the pairing writes. Each step reads the table again, so it acts on
     * the rows as the writes before it left them, this pass's own included.
     */
    private suspend fun clearQueue(
        userId: UserId,
        allLocalUris: Set<String>,
        inScopeUris: Set<String>,
        scanComplete: Boolean,
        scanStartMs: Long,
    ) {
        // A queued photo the user deleted from the device before it uploaded leaves an orphaned
        // LOCAL_ONLY row. The folder-scope cleanup below deliberately spares an explicit MANUAL /
        // ALBUM_ADD / EDITOR intent, and the stranded-intent recovery further down would re-queue such
        // a row every pass, so its now-missing file keeps the queue count from ever completing. Drop
        // any QUEUED LOCAL_ONLY row whose file is gone from the WHOLE device (checked against
        // allLocalItems, every file MediaStore sees, NOT the folder-filtered inScopeUris, so an
        // out-of-folder photo that still exists is untouched), whatever queued it. deleteLocalOnlyByUris
        // is status-guarded, so a row another pass just claimed to UPLOADING is left alone. The delete
        // takes an explicit intent with it, so it runs only on a scan that saw the whole device, and
        // never on a row queued since the scan began (a "back up now" on a photo taken mid-pass).
        // The scan's word is then checked by a lookup by id, which alone drops the row: a torn read can
        // skip a file, and a trashed one is still restorable.
        // Each step below reads the LOCAL_ONLY rows a page at a time and keeps only the ones it acts on,
        // then writes; a uri read twice is acted on once.
        val goneQueuedUris = LinkedHashSet<String>()
        forEachRowAt(userId, SyncStatus.LOCAL_ONLY) {
            if (it.queued && deviceFileGone(it, scanComplete, allLocalUris, scanStartMs)) goneQueuedUris += it.localUri
        }
        val goneQueued = goneQueuedUris.toList()
        val confirmedGone = if (goneQueued.isEmpty()) emptySet() else localRepo.confirmedGone(goneQueued)
        if (confirmedGone.isNotEmpty()) {
            syncStateRepo.deleteLocalOnlyByUris(goneQueued.filter { it in confirmedGone })
            Log.d(TAG, "reconcile: dropped ${confirmedGone.size} queued LOCAL_ONLY rows whose file is gone")
        }

        // One post-delete scan serves both this out-of-scope de-queue and the stranded-intent
        // recovery below. Their row sets are disjoint (this pass is queued rows with a null/AUTO_FOLDER
        // source, the next is un-queued rows with a MANUAL/ALBUM_ADD/EDITOR source), so the clearQueued
        // writes here never fall into that filter and a single read is enough.
        //
        // De-queue stale LOCAL_ONLY entries for items no longer in scope (e.g. the user unchecked
        // their folder/album from the backup selection). The queue is the source of truth, so clearing
        // their queued flag is enough to drop them from the pending set while the row survives, not
        // deleted. It is still a real local-not-backed-up file, so a later
        // re-select can re-queue it (case (a) above) instead of having to rediscover a deleted row.
        // clearQueued carries an AND status='LOCAL_ONLY' guard, so it can never touch a row that a
        // concurrent upload has already flipped to UPLOADING (a live claim) or SYNCED.
        // HIDDEN rows are excluded by the status filter: they never have a corresponding MediaStore
        // file anyway, so they look "out of scope" by every other heuristic.
        // Only an ordinary folder backup is de-queued by scope cleanup: a row whose queueSource is
        // AUTO_FOLDER (reconcile put it there because its folder was selected) or null (a legacy row
        // with no recorded source). An explicit intent is NEVER de-queued here: a MANUAL "back up
        // now", an ALBUM_ADD (the photo must upload to join its album), or an EDITOR save is out of
        // the normal folder scope by design, and clearing its queued flag would make the very next
        // upload pass skip it so the explicit upload would silently never run.
        //
        // Stranded-intent recovery. An explicit intent (MANUAL / ALBUM_ADD / EDITOR) can lose its
        // queued flag yet keep its source and never get picked up again, seen on-device as a manual
        // "back up now" row stuck at LOCAL_ONLY, queued=0, queueSource=MANUAL with no cloud copy.
        // Re-queue any such row under its ORIGINAL source so it retries. A null source is deliberately
        // left alone: it means either a plain out-of-scope local that was never queued, or a MANUAL
        // upload the user cancelled via clearManualQueue (which nulls the source on purpose), both
        // must stay un-queued. Reads only LOCAL_ONLY rows, so it never touches an UPLOADING claim; a
        // row that flips to UPLOADING between this scan and markQueued is harmless (claimForUpload
        // guards on status, and a queued flag on an UPLOADING row is cleared when it reaches SYNCED).
        val staleLocalOnly = LinkedHashSet<String>()
        val strandedIntent = LinkedHashMap<String, String>()
        forEachRowAt(userId, SyncStatus.LOCAL_ONLY) {
            val source = it.queueSource
            if (it.queued) {
                if (it.localUri !in inScopeUris &&
                    (source == null || source == eu.akoos.photos.domain.entity.QueueSource.AUTO_FOLDER)
                ) {
                    staleLocalOnly += it.localUri
                }
            } else if (
                // The file must still be on the device: a deleted intent has nothing to upload, and
                // re-queuing it would loop forever against a gone file (the gone-file drop above
                // clears the queued ones; this stops the un-queued survivors coming back).
                it.localUri in allLocalUris &&
                // A stranded upload has no cloud copy by definition. Requiring cloudFileId == null
                // stops a backed-up photo whose cloud copy was later removed (it demotes to
                // LOCAL_ONLY) from being re-queued into an endless re-upload of a deletion.
                it.cloudFileId == null &&
                (source == eu.akoos.photos.domain.entity.QueueSource.MANUAL ||
                    source == eu.akoos.photos.domain.entity.QueueSource.ALBUM_ADD ||
                    source == eu.akoos.photos.domain.entity.QueueSource.EDITOR)
            ) {
                strandedIntent.putIfAbsent(it.localUri, source!!)
            }
        }
        if (staleLocalOnly.isNotEmpty()) {
            for (uri in staleLocalOnly) syncStateRepo.clearQueued(uri)
            Log.d(TAG, "reconcile: de-queued ${staleLocalOnly.size} out-of-scope LOCAL_ONLY entries")
        }
        val recoverNow = System.currentTimeMillis()
        if (strandedIntent.isNotEmpty()) {
            for ((uri, source) in strandedIntent) syncStateRepo.markQueued(uri, source, recoverNow)
            Log.d(TAG, "reconcile: re-queued ${strandedIntent.size} stranded explicit-intent LOCAL_ONLY entries")
        }
    }
}

private class BackupScopeChanged : Exception()

/** A display name with a capture second or a byte size: the name matchers' lookup key. Equal exactly
 *  when both parts are, as a Pair of the two is, without boxing the number. */
private data class NameKey(val name: String, val value: Long)

/**
 * What a row reconcile pairs rests on, a [LinkBasis] value. A link the content hash makes is proven. A link
 * the stored cloud id makes keeps the mark the row carries, so a name link stays one on every later pass
 * until the content hash proves it. A link a name rule makes is marked by name: [LinkBasis.NAME_REWRITTEN]
 * where the upload rewrites the bytes ([rewritesBytes]) and the name and capture second are all a match can
 * have, else [LinkBasis.NAME]. An unpaired row has no link to mark.
 */
internal fun linkBasisOf(
    matchedLinkId: String?,
    byIdLinkId: String?,
    byContentHashLinkId: String?,
    byNameUnverifiable: Boolean,
    rewritesBytes: Boolean,
    existingBasis: Int?,
): Int = when {
    matchedLinkId == null -> LinkBasis.PROVEN
    matchedLinkId == byContentHashLinkId -> LinkBasis.PROVEN
    matchedLinkId == byIdLinkId -> existingBasis ?: LinkBasis.PROVEN
    byNameUnverifiable && rewritesBytes -> LinkBasis.NAME_REWRITTEN
    else -> LinkBasis.NAME
}

/**
 * Whether the upload may have rewritten this file's bytes, so its cloud copy can't hash-match the
 * local original and a name match has to be trusted. Photos and videos have separate compression switches.
 */
internal fun uploadRewritesBytes(
    mimeType: String,
    stripOnUpload: Boolean,
    compressPhotosOnUpload: Boolean,
    compressVideosOnUpload: Boolean,
): Boolean = stripOnUpload ||
    if (mimeType.startsWith("video/")) compressVideosOnUpload else compressPhotosOnUpload

/**
 * Whether a device file kept off the queue as `QueueSource.UNUPLOADABLE` is worth another try: its size
 * moved from the one its row recorded, its modified time (seconds) passed the moment it was set aside
 * ([SyncState.queuedAt]), or the app was updated since ([appUpdatedAtMs]). A row with no such moment
 * recorded is tried again.
 */
internal fun unuploadableRetryDue(state: SyncState, local: LocalMediaItem, appUpdatedAtMs: Long): Boolean {
    val setAsideAt = state.queuedAt ?: return true
    return local.sizeBytes != state.sizeBytes ||
        local.dateModified * 1000L > setAsideAt ||
        appUpdatedAtMs > setAsideAt
}

/** Whether the device file was written after both its backup and [baselineMs]; a null [baselineMs] means no. */
internal fun modifiedSinceBackup(state: SyncState, deviceModifiedSec: Long, baselineMs: Long?): Boolean {
    val backedUpAtMs = state.backedUpAtMs ?: return false
    if (baselineMs == null || deviceModifiedSec <= 0L) return false
    return state.status == SyncStatus.SYNCED &&
        state.localHash.isNotEmpty() &&
        deviceModifiedSec * 1000L > maxOf(backedUpAtMs, baselineMs) + DEVICE_CHANGE_MODIFIED_SLACK_MS
}

/** Whether a backed-up row with a stored hash names a device file whose size changed, the cheap sign of an in-place rewrite. */
internal fun sizeChangedSinceBackup(state: SyncState, deviceSizeBytes: Long): Boolean =
    state.status == SyncStatus.SYNCED &&
        state.backedUpAtMs != null &&
        state.localHash.isNotEmpty() &&
        state.sizeBytes > 0L &&
        deviceSizeBytes > 0L &&
        state.sizeBytes != deviceSizeBytes

/**
 * Pure gate for reconcile's downloads-only name+date re-pair. Returns the cloud twin's linkId to
 * suppress a duplicate re-upload, or null to leave the file LOCAL_ONLY.
 *
 * Refuses in three cases so it can only ever RESCUE a downloaded file, never mislabel a real local:
 *  - [strong]: a direct cloud-id or content-hash match already settled it (authoritative), or
 *  - [hasLegacyNameMatch]: the existing name matcher already applied (no-hash / strip / compress), or
 *  - the name+exact-second twin is already [claimedTwinLinkIds] by another local this install.
 * The caller keeps the result out of its content-certain set, so a match here never makes the row
 * free-up-space deletable; it only stops the re-upload.
 */
internal fun repairTwinLinkId(
    strong: Boolean,
    hasLegacyNameMatch: Boolean,
    nameDateTwinLinkId: String?,
    claimedTwinLinkIds: Set<String>,
): String? = if (strong || hasLegacyNameMatch) null
    else nameDateTwinLinkId?.takeUnless { it in claimedTwinLinkIds }

/**
 * Whether [state] was written at or after [scanStartMs], the moment a pass asked for its device scan.
 * The paths that save a new file and record it (a download, a "back up now", an editor save) stamp
 * one of these times as they write, so a row stamped this late may name a file the scan could not
 * have seen yet. At or after, not after: a write in the same millisecond is as unknown as a later one.
 */
internal fun writtenSinceScan(state: SyncState, scanStartMs: Long): Boolean =
    state.lastSyncAttemptMs >= scanStartMs ||
        (state.lastSyncSuccessMs ?: Long.MIN_VALUE) >= scanStartMs ||
        (state.queuedAt ?: Long.MIN_VALUE) >= scanStartMs

/**
 * Whether reconcile may take [state]'s device file as gone, the one judgement behind its gone-file
 * steps (the demotion to CLOUD_ONLY and the drop of a queued row). It needs a scan that saw the whole
 * device ([scanComplete]) and found something ([deviceUris], every uri it returned, is not empty), no
 * trace of the file in it, and a row that predates the scan ([writtenSinceScan]). Short of any of
 * these the step leaves the row for a later pass to judge on a scan of its own. A row that passes is
 * a candidate only: the step acts on it once [LocalMediaRepository.confirmedGone] agrees.
 */
internal fun deviceFileGone(
    state: SyncState,
    scanComplete: Boolean,
    deviceUris: Set<String>,
    scanStartMs: Long,
): Boolean =
    scanComplete &&
        deviceUris.isNotEmpty() &&
        state.localUri !in deviceUris &&
        !writtenSinceScan(state, scanStartMs)

/**
 * Runs [block] for its callers one run at a time, and answers each caller with a run that began
 * after it asked.
 *
 * A run begins when it starts [block], which it does only once it holds [turns], so the runs of
 * every gate sharing that mutex take turns too. A caller joins the current run while that run has
 * not begun. Otherwise, with no run under way it starts one, and with a run under way it waits for
 * the next, which starts once the current one has ended and is shared by every caller that asks
 * before it begins. A burst of callers costs the run already under way plus one more.
 *
 * Runs execute on [scope], not in a caller. A caller that stops waiting leaves the run to the
 * callers still waiting; a run is cancelled once no caller is left, and a run every caller left
 * before it began never begins. A failed run throws to exactly the callers that shared it, and the
 * next call starts a new run.
 */
internal class SharedRunGate<T>(
    private val scope: CoroutineScope,
    private val turns: Mutex,
    private val block: suspend () -> T,
) {
    private inner class Run {
        val outcome = CompletableDeferred<T>()
        var waiting = 0
        var begun = false

        /** Every caller has left and the run is being cancelled, so no caller may join it. */
        var abandoned = false
        var job: Job? = null
    }

    private val lock = Any()

    /** The run started last, from its start until it has finished. */
    private var current: Run? = null

    /** The run that starts once [current] has finished. */
    private var next: Run? = null

    suspend fun run(): T {
        var startNow = false
        val joined = synchronized(lock) {
            val started = current
            val run = when {
                started == null -> Run().also {
                    current = it
                    startNow = true
                }
                !started.begun && !started.abandoned -> started
                else -> next ?: Run().also { next = it }
            }
            run.waiting++
            run
        }
        if (startNow) start(joined)
        try {
            return joined.outcome.await()
        } finally {
            leave(joined)
        }
    }

    private fun start(run: Run) {
        val job = scope.launch {
            val result = runCatching {
                turns.withLock {
                    if (!begin(run)) throw CancellationException("no caller waits for this run")
                    block()
                }
            }
            run.outcome.completeWith(result)
        }
        job.invokeOnCompletion { cause ->
            // A run cancelled before it began, or while it ran, still releases whoever waits on it.
            if (cause != null) run.outcome.completeExceptionally(cause)
            finish(run)
        }
        // Every caller of a next run can leave between its promotion and this point.
        val abandoned = synchronized(lock) {
            run.job = job
            if (run.waiting == 0) run.abandoned = true
            run.abandoned
        }
        if (abandoned) job.cancel()
    }

    /** Marks [run] begun, from which point no caller joins it, unless every caller has left it. */
    private fun begin(run: Run): Boolean = synchronized(lock) {
        if (!run.abandoned) run.begun = true
        run.begun
    }

    private fun finish(run: Run) {
        val following = synchronized(lock) {
            if (current !== run) return
            current = next
            next = null
            current
        }
        if (following != null) start(following)
    }

    private fun leave(run: Run) {
        val job = synchronized(lock) {
            run.waiting--
            if (run.waiting > 0 || run.outcome.isCompleted) return
            if (run === next) {
                next = null
                return
            }
            // A run whose job is not assigned yet is cancelled by [start] once it is.
            run.abandoned = true
            run.job
        }
        job?.cancel()
    }
}
