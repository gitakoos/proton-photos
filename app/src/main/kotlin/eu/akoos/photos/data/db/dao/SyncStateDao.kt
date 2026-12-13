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

package eu.akoos.photos.data.db.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow
import eu.akoos.photos.data.db.entity.SyncStateEntity
import eu.akoos.photos.domain.entity.SyncStatus

/** Lean projection: just the stored content hash per local uri, for callers that only pair by content
 *  (the duplicate finder). Blank-hash rows are excluded in SQL since an empty hash groups nothing, so
 *  the whole SyncState entity list never has to load just to read two columns. */
data class LocalHashRow(
    val localUri: String,
    val localHash: String,
)

/** Lean projection: a local uri and the cloud photo it is paired to. The query that fills it keeps
 *  only rows that have a cloud copy, so every row carries an id a client-side hide can filter by. */
data class CloudPairRow(
    val localUri: String,
    val cloudFileId: String,
)

/** Lean projection: the columns the gallery merge and the backup counts read of a row. The cloud
 *  hash, the size and the sync timestamps stay in the table, so a whole-library read carries a
 *  fraction of what the full entity list costs. */
data class SyncStateLite(
    val localUri: String,
    val cloudFileId: String?,
    val localHash: String,
    val status: SyncStatus,
    val queued: Boolean,
    /** What [cloudFileId] rests on, a [eu.akoos.photos.domain.entity.LinkBasis] value. */
    val linkBasis: Int = 0,
)

@Dao
interface SyncStateDao {

    /** Every column of every row [userId] holds, re-read in full on each write to the table. Legacy:
     *  a reader that needs only the pairing, the status or the queue flag takes
     *  [eu.akoos.photos.data.repository.SyncStateSnapshot], one lean read shared by the whole app.
     *  One transaction, so a table larger than one cursor window is read from one snapshot, for the
     *  reason [PhotoListingDao.getOwnStreamLite] gives. */
    @Transaction
    @Query("SELECT * FROM sync_state WHERE userId = :userId")
    fun observeAll(userId: String): Flow<List<SyncStateEntity>>

    /** Every row [userId] holds, as the [SyncStateLite] columns only. A one-shot read: the shared
     *  [eu.akoos.photos.data.repository.SyncStateSnapshot] decides when it runs, so a burst of writes
     *  costs one read instead of one per write. One transaction, like [observeAll]. */
    @Transaction
    @Query("SELECT localUri, cloudFileId, localHash, status, queued, linkBasis FROM sync_state WHERE userId = :userId")
    suspend fun getAllLite(userId: String): List<SyncStateLite>

    /** Callers pass at most `SQL_CHUNK_SIZE` uris. */
    @Query("SELECT localUri, cloudFileId, localHash, status, queued, linkBasis FROM sync_state WHERE userId = :userId AND localUri IN (:localUris)")
    suspend fun getLiteByUris(userId: String, localUris: List<String>): List<SyncStateLite>

    /** Callers pass at most `SQL_CHUNK_SIZE` ids. */
    @Query("SELECT localUri, cloudFileId, localHash, status, queued, linkBasis FROM sync_state WHERE userId = :userId AND cloudFileId IN (:cloudFileIds)")
    suspend fun getLiteByCloudIds(userId: String, cloudFileIds: List<String>): List<SyncStateLite>

    @Query("SELECT localUri, cloudFileId, localHash, status, queued, linkBasis FROM sync_state WHERE userId = :userId AND status = 'HIDDEN'")
    suspend fun getHiddenLite(userId: String): List<SyncStateLite>

    /** [userId]'s queued rows plus the rows of [localUris], every column, through the same userId index as
     *  [observeAll] so they come in the same order. [localUris] must fit the SQL host-variable limit. */
    @Transaction
    @Query("SELECT * FROM sync_state WHERE userId = :userId AND (queued = 1 OR localUri IN (:localUris))")
    suspend fun getQueuedOrIn(userId: String, localUris: List<String>): List<SyncStateEntity>

    /** Lean stream of local content hashes for the duplicate finder: two columns, blank hashes
     *  filtered out in SQL, so a 50k library does not materialise the full SyncState list just to build
     *  a uri -> hash lookup. */
    @Query("SELECT localUri, localHash FROM sync_state WHERE userId = :userId AND localHash != ''")
    fun observeLocalHashes(userId: String): Flow<List<LocalHashRow>>

    /** Live count of the photos actually waiting to upload: LOCAL_ONLY rows carrying a queued intent.
     *  Backs the gallery's pending badge so it means the same set as the upload processor's selector
     *  and the Activity screen's pending list (all three are "LOCAL_ONLY AND queued"). Counting in
     *  SQL keeps it off the merge/sort hot path that builds the gallery list. */
    @Query("SELECT COUNT(*) FROM sync_state WHERE userId = :userId AND status = 'LOCAL_ONLY' AND queued = 1")
    fun countPendingUploads(userId: String): Flow<Int>

    /**
     * Partial upsert that NEVER touches the queue columns (queued/queueSource/queuedAt) on an
     * existing row. The domain [SyncState] deliberately does not carry those columns, so a
     * round-tripped entity always arrives with their INSERT defaults; a plain REPLACE would then
     * wipe a live upload intent off an existing row (a lost upload). Instead this inserts a brand-new
     * row verbatim, or - when the row already exists - updates ONLY the domain columns and leaves the
     * queue columns exactly as they are; the enqueue paths set those via [markQueued].
     *
     * Insert-then-update rather than an ON CONFLICT ... DO UPDATE upsert on purpose: the two steps run
     * inside one [Transaction] (so they are atomic), and the plain INSERT/UPDATE statements work on
     * every SQLite version the app and its tests run on. The IGNORE insert no-ops when the row exists;
     * the domain-column UPDATE no-ops for the just-inserted new row and only bites on the existing one.
     */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(entity: SyncStateEntity): Long

    // Both domain-column updates keep originalHash only while the row keeps the same localHash and
    // cloudFileId (SQLite reads the old row on the right-hand side), so a hash recorded for one backup
    // never vouches for another; any other change of either clears it.
    @Query(
        """
        UPDATE sync_state SET
            userId = :userId,
            cloudFileId = :cloudFileId,
            localHash = :localHash,
            cloudHash = :cloudHash,
            status = :status,
            lastSyncAttemptMs = :lastSyncAttemptMs,
            lastSyncSuccessMs = :lastSyncSuccessMs,
            backedUpAtMs = :backedUpAtMs,
            sizeBytes = :sizeBytes,
            linkBasis = :linkBasis,
            originalHash = CASE WHEN localHash = :localHash AND cloudFileId IS :cloudFileId
                THEN originalHash ELSE NULL END
        WHERE localUri = :localUri
        """
    )
    suspend fun updateDomainColumns(
        localUri: String,
        userId: String,
        cloudFileId: String?,
        localHash: String,
        cloudHash: String?,
        status: SyncStatus,
        lastSyncAttemptMs: Long,
        lastSyncSuccessMs: Long?,
        backedUpAtMs: Long?,
        sizeBytes: Long,
        linkBasis: Int,
    )

    /**
     * Guarded twin of [updateDomainColumns]: writes the same domain columns UNLESS the row is
     * already a finished upload (SYNCED with a real cloudFileId), returning the rows changed.
     * Reconcile derives a row's new state from a snapshot that can be stale by the time it writes,
     * so a LOCAL_ONLY demotion it computed could otherwise clobber a row an upload promoted to
     * SYNCED in between, dropping the fresh cloud pairing. The guard leaves such a row untouched
     * (returns 0) while still rewriting a genuinely un-synced row (returns 1).
     */
    @Query(
        """
        UPDATE sync_state SET
            userId = :userId,
            cloudFileId = :cloudFileId,
            localHash = :localHash,
            cloudHash = :cloudHash,
            status = :status,
            lastSyncAttemptMs = :lastSyncAttemptMs,
            lastSyncSuccessMs = :lastSyncSuccessMs,
            backedUpAtMs = :backedUpAtMs,
            sizeBytes = :sizeBytes,
            linkBasis = :linkBasis,
            originalHash = CASE WHEN localHash = :localHash AND cloudFileId IS :cloudFileId
                THEN originalHash ELSE NULL END
        WHERE localUri = :localUri AND NOT (status = 'SYNCED' AND cloudFileId IS NOT NULL)
        """
    )
    suspend fun updateDomainColumnsIfNotSyncedWithCloud(
        localUri: String,
        userId: String,
        cloudFileId: String?,
        localHash: String,
        cloudHash: String?,
        status: SyncStatus,
        lastSyncAttemptMs: Long,
        lastSyncSuccessMs: Long?,
        backedUpAtMs: Long?,
        sizeBytes: Long,
        linkBasis: Int,
    ): Int

    @Transaction
    suspend fun upsert(entity: SyncStateEntity) {
        val inserted = insertIgnore(entity)
        if (inserted == -1L) {
            updateDomainColumns(
                localUri = entity.localUri,
                userId = entity.userId,
                cloudFileId = entity.cloudFileId,
                localHash = entity.localHash,
                cloudHash = entity.cloudHash,
                status = entity.status,
                lastSyncAttemptMs = entity.lastSyncAttemptMs,
                lastSyncSuccessMs = entity.lastSyncSuccessMs,
                backedUpAtMs = entity.backedUpAtMs,
                sizeBytes = entity.sizeBytes,
                linkBasis = entity.linkBasis,
            )
        }
    }

    /** Records [originalHash] (or clears it, when null) on [localUri]'s row; see [SyncStateEntity.originalHash]. */
    @Query("UPDATE sync_state SET originalHash = :originalHash WHERE localUri = :localUri")
    suspend fun setOriginalHash(localUri: String, originalHash: String?)

    /**
     * Records [after] as what [localUri]'s device file holds after this app rewrote it itself, on a row
     * backed up and paired to Drive whose recorded bytes are [before] only; see
     * [eu.akoos.photos.domain.repository.SyncStateRepository.recordOwnDeviceWrite].
     */
    @Query(
        "UPDATE sync_state SET originalHash = :after WHERE localUri = :localUri AND status = 'SYNCED' " +
            "AND cloudFileId IS NOT NULL AND backedUpAtMs IS NOT NULL " +
            "AND (lower(localHash) = lower(:before) OR lower(originalHash) = lower(:before))"
    )
    suspend fun recordOwnDeviceWrite(localUri: String, before: String, after: String)

    /**
     * Records [after] as what [localUri]'s device file holds after this app rewrote it itself, on a row
     * backed up and paired to Drive that recorded no device bytes and is still as it was read: its hash
     * [localHash] and backup stamp [backedUpAtMs]; see
     * [eu.akoos.photos.data.upload.OwnDeviceWriteRecorder].
     */
    @Query(
        "UPDATE sync_state SET originalHash = :after WHERE localUri = :localUri AND status = 'SYNCED' " +
            "AND cloudFileId IS NOT NULL AND backedUpAtMs = :backedUpAtMs AND localHash = :localHash " +
            "AND (originalHash IS NULL OR originalHash = '')"
    )
    suspend fun recordOwnDeviceWriteOverRow(localUri: String, after: String, localHash: String, backedUpAtMs: Long)

    @Transaction
    suspend fun upsertAll(entities: List<SyncStateEntity>) {
        for (entity in entities) upsert(entity)
    }

    /** [updateDomainColumnsIfNotSyncedWithCloud] for each of [entities] in one transaction; returns the uris
     *  it left untouched because the row is a finished upload by now. */
    @Transaction
    suspend fun updateDomainColumnsIfNotSyncedWithCloudAll(entities: List<SyncStateEntity>): List<String> {
        val untouched = ArrayList<String>()
        for (entity in entities) {
            val changed = updateDomainColumnsIfNotSyncedWithCloud(
                localUri = entity.localUri,
                userId = entity.userId,
                cloudFileId = entity.cloudFileId,
                localHash = entity.localHash,
                cloudHash = entity.cloudHash,
                status = entity.status,
                lastSyncAttemptMs = entity.lastSyncAttemptMs,
                lastSyncSuccessMs = entity.lastSyncSuccessMs,
                backedUpAtMs = entity.backedUpAtMs,
                sizeBytes = entity.sizeBytes,
                linkBasis = entity.linkBasis,
            )
            if (changed == 0) untouched += entity.localUri
        }
        return untouched
    }

    @Query("SELECT * FROM sync_state WHERE localUri = :localUri LIMIT 1")
    suspend fun getByUri(localUri: String): SyncStateEntity?

    /** The rows for [localUris], in one read. The caller keeps the list within the host-variable limit. */
    @Query("SELECT * FROM sync_state WHERE localUri IN (:localUris)")
    suspend fun getByUris(localUris: List<String>): List<SyncStateEntity>

    /** [markQueued] for every uri in [localUris] in one statement. The caller keeps the list within the
     *  host-variable limit. */
    @Query("UPDATE sync_state SET queued = 1, queueSource = :source, queuedAt = :at WHERE localUri IN (:localUris)")
    suspend fun markQueuedAll(localUris: List<String>, source: String, at: Long)

    /**
     * Seeds each of [entities] the way [upsert] does and marks it queued for [source] at [at], all in one
     * transaction, so a back-up of thousands of photos writes in a few steps rather than three per photo,
     * and the lists watching the table are told once per step.
     */
    @Transaction
    suspend fun seedAndMarkQueued(entities: List<SyncStateEntity>, source: String, at: Long) {
        // The rows are read again inside the transaction: one that has started uploading, reached Drive or been
        // hidden since the caller read it is left as it is, since seeding it would upload it a second time.
        val existing = getByUris(entities.map { it.localUri }).associateBy { it.localUri }
        val seeded = entities.filter { entity ->
            val row = existing[entity.localUri]
            row == null || (row.status != SyncStatus.UPLOADING && row.status != SyncStatus.HIDDEN && row.cloudFileId == null)
        }
        for (entity in seeded) upsert(entity)
        if (seeded.isNotEmpty()) markQueuedAll(seeded.map { it.localUri }, source, at)
    }

    @Query("SELECT * FROM sync_state WHERE cloudFileId = :cloudFileId LIMIT 1")
    suspend fun getByCloudId(cloudFileId: String): SyncStateEntity?

    /** Which of [localUris] this account already has a cloud copy of, and the cloud photo each is
     *  paired to. Answers "is this device file backed up, and by which cloud photo" for a bounded set
     *  of files without reading the whole table, so a caller acting on one folder pays for that
     *  folder. Bind [localUris] in chunks; SQLite caps host variables. */
    @Query("SELECT localUri, cloudFileId FROM sync_state WHERE userId = :userId AND cloudFileId IS NOT NULL AND localUri IN (:localUris)")
    suspend fun cloudPairs(userId: String, localUris: List<String>): List<CloudPairRow>

    /**
     * Atomically claim a row for upload: flip it to [uploading] only while it is still [localOnly],
     * returning the number of rows changed. Two upload passes running in parallel (the one-shot and
     * the content-observer WorkManager names) can both select the same LOCAL_ONLY row; whichever
     * claim commits first wins (returns 1), the loser sees 0 and skips, so a photo uploads once. A
     * claimed row reads as UPLOADING, which both the upload selector and reconcile already skip.
     * status is stored as the enum's .name, so the args are the plain string forms.
     */
    @Query("UPDATE sync_state SET status = :uploading WHERE localUri = :localUri AND status = :localOnly")
    suspend fun claimForUpload(localUri: String, uploading: String, localOnly: String): Int

    /**
     * Recover claims stranded by a process death: reset every row still marked [uploading] with no
     * cloud copy back to [localOnly]. Nothing is genuinely in flight in a fresh process, so a row
     * left UPLOADING (which reconcile skips forever) would otherwise never retry. Run once per
     * process before the first upload selection so it cannot clobber a live claim made afterwards.
     */
    @Query("UPDATE sync_state SET status = :localOnly WHERE status = :uploading AND cloudFileId IS NULL")
    suspend fun resetStaleUploadingClaims(uploading: String, localOnly: String)

    /** A cloud photo we just trashed is gone for good, so demote its SYNCED row to LOCAL_ONLY and drop
     *  the dead cloudFileId right away (no 15-minute grace-window wait). Re-adding the on-device copy
     *  to an album then uploads it fresh instead of trying to re-link the trashed id and doing nothing. */
    @Query(
        "UPDATE sync_state SET status = 'LOCAL_ONLY', cloudFileId = NULL, originalHash = NULL, queued = 0, " +
            "queueSource = 'REMOVED_FROM_DRIVE', queuedAt = NULL WHERE cloudFileId IN (:cloudFileIds) AND status = 'SYNCED'"
    )
    suspend fun demoteSyncedByCloudIds(cloudFileIds: List<String>)

    /**
     * Demote a SYNCED row to LOCAL_ONLY ONLY while its cloudFileId still equals [expectedCloudId] -
     * the id reconcile saw in its snapshot - returning the rows changed. A twin that genuinely
     * vanished still carries that id and is demoted (returns 1); a row an upload re-promoted in
     * between now carries a DIFFERENT id and is skipped (returns 0), so the newer pairing is not
     * dropped. Same demotion write as [demoteSyncedByCloudIds]: status + cloudFileId (and the
     * original hash, which belonged to that pairing) only.
     */
    @Query(
        "UPDATE sync_state SET status = 'LOCAL_ONLY', cloudFileId = NULL, originalHash = NULL " +
            "WHERE localUri = :localUri AND status = 'SYNCED' AND cloudFileId = :expectedCloudId"
    )
    suspend fun demoteToLocalIfCloudIdMatches(localUri: String, expectedCloudId: String): Int

    // Only rows this app actually uploaded carry a backedUpAtMs, so requiring it non-null keeps
    // Free-up-space from deleting a local file that was merely name/size-paired to a cloud photo
    // (such rows have a null backedUpAtMs). A hard floor against removing an un-backed-up original.
    // Account-scoped: a reclaim sweep only ever considers [userId]'s own rows, never those of
    // another signed-in account.
    @Query("SELECT * FROM sync_state WHERE userId = :userId AND status = 'SYNCED' AND backedUpAtMs IS NOT NULL AND backedUpAtMs < :timestampMs")
    suspend fun getSyncedBefore(userId: String, timestampMs: Long): List<SyncStateEntity>

    /** Every row [userId] holds at the vaulted status, the photos the hidden vault claims. The table
     *  is indexed on status and a vault holds a handful of photos beside a library of thousands, so
     *  this reads that handful rather than the library. Backs the startup sweep that returns a
     *  vaulted row to a live status when the device still holds its file. */
    @Query("SELECT * FROM sync_state WHERE userId = :userId AND status = 'HIDDEN'")
    suspend fun getVaulted(userId: String): List<SyncStateEntity>

    /** The cloud ids [userId] holds a live device-file row for: a SYNCED copy on the device, or a
     *  LOCAL_ONLY row still carrying its pairing. A vaulted row whose cloudFileId is in this set names
     *  a photo already back on the device under another row, so its own HIDDEN marker is a leftover
     *  that only keeps the Drive copy filtered. Backs the sweep's strand check. */
    @Query(
        "SELECT DISTINCT cloudFileId FROM sync_state " +
            "WHERE userId = :userId AND cloudFileId IS NOT NULL AND cloudFileId != '' " +
            "AND status IN ('SYNCED', 'LOCAL_ONLY')"
    )
    suspend fun cloudIdsWithLivePairing(userId: String): List<String>

    /** Record an explicit upload intent on a row: mark it queued, why ([source], a QueueSource
     *  constant), and when ([at], epoch millis). Does not touch status; a queued row can be
     *  LOCAL_ONLY (still to upload) or already claimed/synced; the queue flag is orthogonal. */
    @Query("UPDATE sync_state SET queued = 1, queueSource = :source, queuedAt = :at WHERE localUri = :localUri")
    suspend fun markQueued(localUri: String, source: String, at: Long)

    /**
     * Clear the queued flag ONLY while the row is still LOCAL_ONLY. The status guard is mandatory:
     * an UPLOADING row is a live claim and a SYNCED row is already backed up, so clearing queued on
     * either could drop an in-flight or just-finished upload's intent. The success/pairing path uses
     * the unguarded [clearQueuedForSynced] instead, exactly when the row is known to be done.
     */
    @Query("UPDATE sync_state SET queued = 0 WHERE localUri = :localUri AND status = 'LOCAL_ONLY'")
    suspend fun clearQueued(localUri: String)

    /** Unguarded intent clear for the success / pairing path, where the row is known to be backed up
     *  (or paired to an existing cloud copy) so its upload intent is genuinely satisfied. Clears the
     *  whole queue intent, source included: once a photo is backed up it has no pending intent, so if
     *  its cloud copy is later removed and the row demotes to LOCAL_ONLY it must not look like a
     *  stranded manual/album/editor upload and get re-queued. Do NOT use this to cancel a still-pending
     *  upload; that is [clearQueued]'s LOCAL_ONLY-guarded job. */
    @Query("UPDATE sync_state SET queued = 0, queueSource = NULL, queuedAt = NULL WHERE localUri = :localUri")
    suspend fun clearQueuedForSynced(localUri: String)

    /**
     * Drops the upload a device photo was given only to join an album (`QueueSource.ALBUM_ADD`), for when it
     * has no album left to join. The source is cleared with the flag, or reconcile would re-queue the row as a
     * stranded intent; a photo whose folder is backed up is queued again by that folder's backup. Only a still
     * pending LOCAL_ONLY row: an UPLOADING claim and a SYNCED row are left alone. Returns the rows changed.
     */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = NULL, queuedAt = NULL " +
            "WHERE localUri = :localUri AND status = 'LOCAL_ONLY' AND queueSource = 'ALBUM_ADD'"
    )
    suspend fun clearAlbumAddIntent(localUri: String): Int

    /** Marks a device photo whose Drive copy is gone as removed from Drive on purpose, so the folder
     *  backup does not upload it again (see `QueueSource.REMOVED_FROM_DRIVE`). Only a LOCAL_ONLY row. */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = 'REMOVED_FROM_DRIVE', queuedAt = NULL " +
            "WHERE localUri = :localUri AND status = 'LOCAL_ONLY'"
    )
    suspend fun markRemovedFromDrive(localUri: String)

    /** Takes a device file that cannot be backed up as it stands off the queue (see
     *  `QueueSource.UNUPLOADABLE`), recording [at] as when that was found. Only a LOCAL_ONLY row. */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = 'UNUPLOADABLE', queuedAt = :at " +
            "WHERE localUri = :localUri AND status = 'LOCAL_ONLY'"
    )
    suspend fun markUnuploadable(localUri: String, at: Long): Int

    /** [clearQueuedForSynced] for every uri in [localUris] in one statement, writing only a row that still
     *  carries some intent. The caller keeps the list within the host-variable limit. */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = NULL, queuedAt = NULL " +
            "WHERE localUri IN (:localUris) AND (queued != 0 OR queueSource IS NOT NULL OR queuedAt IS NOT NULL)"
    )
    suspend fun clearQueuedForSyncedAll(localUris: List<String>)

    /**
     * De-queue every not-yet-started MANUAL upload, returning the rows changed. Backs the user-cancel
     * path: a manual "back up now" the user cancelled must not resurface, so its queued intent is
     * cleared. ALBUM_ADD rows are left queued (an album-add must still upload to join its album),
     * AUTO_FOLDER rows are left queued (continuous folder backup resumes on the next pass, so cancel
     * is a pause for auto but a removal for manual), and EDITOR rows are left alone (the editor owns
     * that upload).
     *
     * The `status NOT IN ('UPLOADING','SYNCED')` guard is mandatory: an UPLOADING row is a live claim
     * (reconcile and a running batch execute concurrently, so de-queuing a claimed row would strand a
     * lost upload) and a SYNCED row is already backed up. Only a still-pending MANUAL row is touched.
     */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = NULL " +
            "WHERE queueSource = 'MANUAL' AND status NOT IN ('UPLOADING','SYNCED')"
    )
    suspend fun clearManualQueue(): Int

    /**
     * Takes the one "back up now" photo [localUri] the user cancelled off the queue and marks it
     * `QueueSource.CANCELLED`, claimed (UPLOADING) or not, so nothing queues it again until the user asks:
     * not the claim release, not a restart's claim recovery, not reconcile. A SYNCED row is left alone.
     */
    @Query(
        "UPDATE sync_state SET queued = 0, queueSource = 'CANCELLED' " +
            "WHERE localUri = :localUri AND queueSource = 'MANUAL' AND status != 'SYNCED'"
    )
    suspend fun cancelManualFor(localUri: String): Int

    /** Puts the `QueueSource.CANCELLED` mark back on [localUri] after a write that cleared the queue columns. */
    @Query("UPDATE sync_state SET queued = 0, queueSource = 'CANCELLED' WHERE localUri = :localUri AND status != 'SYNCED'")
    suspend fun keepCancelled(localUri: String): Int

    /** The reason a row was queued (a QueueSource constant), or null when it carries none. Read so a
     *  failure demotion can re-queue the row under its ORIGINAL source instead of guessing one. */
    @Query("SELECT queueSource FROM sync_state WHERE localUri = :localUri LIMIT 1")
    suspend fun getQueueSource(localUri: String): String?

    @Transaction
    @Query("UPDATE sync_state SET status = :newStatus WHERE localUri = :localUri")
    suspend fun updateStatus(localUri: String, newStatus: SyncStatus)

    /** [updateStatus] for many rows in one statement; callers pass at most `SQL_CHUNK_SIZE` URIs. */
    @Query("UPDATE sync_state SET status = :newStatus WHERE localUri IN (:localUris)")
    suspend fun updateStatusByLocalUris(localUris: List<String>, newStatus: SyncStatus): Int

    @Query("DELETE FROM sync_state WHERE localUri = :localUri")
    suspend fun delete(localUri: String)

    /** Drop every row still at HIDDEN for [cloudFileId]. A reveal re-pairs a photo by writing the
     *  live SYNCED row on the restored uri, but the table can hold more than one row for one cloud
     *  copy, and any HIDDEN one left behind goes on dropping that copy from every listing. Keyed on
     *  the cloud id the pairing is carried by, so no stale marker outlives the reveal whichever row
     *  [getByCloudId] happened to return. The re-paired row is SYNCED, so this never touches it. */
    @Query("DELETE FROM sync_state WHERE cloudFileId = :cloudFileId AND status = 'HIDDEN'")
    suspend fun deleteHiddenForCloudId(cloudFileId: String)

    @Query("DELETE FROM sync_state WHERE localUri IN (:localUris) AND status = 'LOCAL_ONLY'")
    suspend fun deleteLocalOnlyByUris(localUris: List<String>)

    /** Wipe a user's sync-state on sign-out so a re-login starts from a clean local↔cloud pairing. */
    @Query("DELETE FROM sync_state WHERE userId = :userId")
    suspend fun deleteAll(userId: String)

    /**
     * Up to [limit] of [userId]'s rows at [status] whose rowid is above [afterRowId], in rowid order, each
     * with its rowid. The order [observeAll] lists the rows in, read a page at a time: a walk passes the
     * last rowid of a page on as the next [afterRowId]. The table is never written with REPLACE, so a
     * row keeps its rowid for as long as it exists.
     */
    @Query(
        "SELECT rowid AS pageKey, * FROM sync_state " +
            "WHERE userId = :userId AND status = :status AND rowid > :afterRowId ORDER BY rowid LIMIT :limit"
    )
    suspend fun pageByStatus(userId: String, status: SyncStatus, afterRowId: Long, limit: Int): List<SyncStatePageRow>

    /** Which of [cloudFileIds] a SYNCED row of [userId]'s is paired to. The caller keeps the list within the
     *  host-variable limit. */
    @Query(
        "SELECT DISTINCT cloudFileId FROM sync_state " +
            "WHERE userId = :userId AND status = 'SYNCED' AND cloudFileId IN (:cloudFileIds)"
    )
    suspend fun syncedCloudIdsAmong(userId: String, cloudFileIds: List<String>): List<String>

    /** The SYNCED rows of [userId]'s paired to one of [cloudFileIds]: each device uri and its cloud id. The
     *  caller keeps the list within the host-variable limit. */
    @Query(
        "SELECT localUri, cloudFileId FROM sync_state " +
            "WHERE userId = :userId AND status = 'SYNCED' AND cloudFileId IN (:cloudFileIds)"
    )
    suspend fun syncedPairsForCloudIds(userId: String, cloudFileIds: List<String>): List<CloudPairRow>

    /** Marks a link reconcile made by name ([eu.akoos.photos.domain.entity.LinkBasis.NAME]) proven, once the
     *  device file was found to hold the Drive photo's bytes: records Drive's hash and the file's own SHA-1,
     *  and stamps the backup when none was. Only while the row still links [cloudFileId] at SYNCED. */
    @Query(
        "UPDATE sync_state SET linkBasis = 0, cloudHash = :cloudHash, originalHash = :originalHash, " +
            "backedUpAtMs = COALESCE(backedUpAtMs, :now) " +
            "WHERE userId = :userId AND localUri = :localUri AND cloudFileId = :cloudFileId " +
            "AND status = 'SYNCED' AND linkBasis = 1"
    )
    suspend fun markLinkProven(
        userId: String,
        localUri: String,
        cloudFileId: String,
        cloudHash: String,
        originalHash: String,
        now: Long,
    ): Int

    /** Drops a link made by name ([eu.akoos.photos.domain.entity.LinkBasis.NAME]) once the device file was
     *  found to hold other bytes than the Drive photo: the row goes back to LOCAL_ONLY with no cloud id, so
     *  the file is backed up as a photo of its own. Only while the row still links [cloudFileId] at SYNCED
     *  by name. */
    @Query(
        "UPDATE sync_state SET status = 'LOCAL_ONLY', cloudFileId = NULL, cloudHash = NULL, originalHash = NULL, " +
            "backedUpAtMs = NULL, linkBasis = 0 " +
            "WHERE userId = :userId AND localUri = :localUri AND cloudFileId = :cloudFileId " +
            "AND status = 'SYNCED' AND linkBasis = 1"
    )
    suspend fun unlinkNameLink(userId: String, localUri: String, cloudFileId: String): Int

    /** Links a device file's row to Drive photo [cloudFileId] only while the row is an unpaired LOCAL_ONLY row
     *  not queued for upload: no cloud id, so no link of any basis, and never an UPLOADING claim. The queue
     *  marks stay. See [eu.akoos.photos.domain.repository.SyncStateRepository.linkIfUnpaired]. */
    @Query(
        "UPDATE sync_state SET cloudFileId = :cloudFileId, localHash = :localHash, cloudHash = :cloudHash, " +
            "status = 'SYNCED', lastSyncAttemptMs = :now, lastSyncSuccessMs = :now, backedUpAtMs = :backedUpAtMs, " +
            "sizeBytes = :sizeBytes, linkBasis = :linkBasis, originalHash = NULL " +
            "WHERE userId = :userId AND localUri = :localUri AND status = 'LOCAL_ONLY' " +
            "AND (cloudFileId IS NULL OR cloudFileId = '') AND queued = 0"
    )
    suspend fun linkUnpaired(
        userId: String,
        localUri: String,
        cloudFileId: String,
        localHash: String,
        cloudHash: String?,
        backedUpAtMs: Long?,
        sizeBytes: Long,
        linkBasis: Int,
        now: Long,
    ): Int
}

/** A row of a [SyncStateDao.pageByStatus] page and its rowid, the key the next page starts after. */
data class SyncStatePageRow(
    @Embedded val row: SyncStateEntity,
    val pageKey: Long,
)
