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

package eu.akoos.photos.data.upload

import android.util.Log
import eu.akoos.photos.data.hidden.CopyNotHiddenException
import eu.akoos.photos.data.notification.EditUploadFailedNotifier
import eu.akoos.photos.data.offline.ReplaceFollowSource
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.ChangedCopyReplaceStore
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.PendingChangedCopy
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.domain.usecase.CarryOverToReplacement
import eu.akoos.photos.domain.usecase.CloudLinkCheck
import eu.akoos.photos.domain.usecase.CloudPhotoReplacement
import eu.akoos.photos.domain.usecase.DriveLinkFacts
import eu.akoos.photos.domain.usecase.requeueChangedDeviceCopy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import me.proton.core.domain.entity.UserId
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ChangedCopyReplacer"

/** Drive PhotoTags of a photo whose video would be lost to a still put in its place: Live (3) and Motion (4). */
private val KEEPS_A_VIDEO_TAGS = setOf(3, 4)

/** What became of a device file another app changed, as the user is told. */
enum class ChangedCopyOutcome { REPLACED, KEPT_AS_COPY, NOT_UPLOADED }

/** How the upload of a changed device file goes, decided before anything is sent. */
sealed interface ChangedCopyPlan {
    /** The upload takes [oldLinkId]'s place under its Drive [name] and capture time [captureMs] (0 when unknown). */
    data class Replace(val oldLinkId: String, val name: String?, val captureMs: Long) : ChangedCopyPlan

    /** The Drive photo cannot take another in its place: nothing goes up and the file stays paired to it. */
    data object Refused : ChangedCopyPlan

    /** The Drive photo is in the trash or gone, so the file counts as removed from Drive. */
    data object Gone : ChangedCopyPlan
}

/** Whether a device file of [deviceMimeType] may not take the place of the Drive photo [facts] describe. Pure. */
internal fun refusesReplace(facts: DriveLinkFacts, deviceMimeType: String): Boolean {
    if (facts.keepsOthers || facts.tags.any { it in KEEPS_A_VIDEO_TAGS }) return true
    val held = facts.mimeType?.lowercase().orEmpty()
    if (held.isEmpty() || held == "application/octet-stream") return false
    return held.startsWith("video/") != deviceMimeType.lowercase().startsWith("video/")
}

/** The name a replacing upload goes up under: [driveName] with the extension of [uploadName], the bytes sent. Pure. */
internal fun replacementName(driveName: String, uploadName: String): String {
    val uploadExt = uploadName.substringAfterLast('.', "")
    val driveExt = driveName.substringAfterLast('.', "")
    if (uploadExt.isEmpty() || uploadExt.equals(driveExt, ignoreCase = true)) return driveName
    val stem = if (driveExt.isEmpty()) driveName else driveName.substringBeforeLast('.')
    return "$stem.$uploadExt"
}

/** Puts an uploaded changed device file in its Drive copy's place; the old copy goes to the trash last. */
@Singleton
class ChangedCopyReplacer @Inject constructor(
    private val cloudRepo: DrivePhotoRepository,
    private val syncStateRepo: SyncStateRepository,
    private val store: ChangedCopyReplaceStore,
    private val carryOver: CarryOverToReplacement,
    private val linkCheck: CloudLinkCheck,
    private val notifier: EditUploadFailedNotifier,
    private val marks: ReplaceFollowSource? = null,
) {
    /** Null when [deviceUri] replaces nothing. Throws when Drive cannot be asked, so the upload waits. */
    suspend fun planFor(userId: UserId, deviceUri: String, deviceMimeType: String): ChangedCopyPlan? {
        val entry = store.pendingFor(deviceUri) ?: return null
        val facts = linkCheck.facts(userId, entry.oldLinkId)
        if (facts == null || !facts.live) return ChangedCopyPlan.Gone
        if (refusesReplace(facts, deviceMimeType)) return ChangedCopyPlan.Refused
        val listed = quietly(null) { cloudRepo.cloudPhotosByLinkIds(userId, listOf(entry.oldLinkId)).firstOrNull() }
        val captureSec = listed?.captureTime?.takeIf { it > 0L } ?: facts.captureTimeSec
        return ChangedCopyPlan.Replace(
            entry.oldLinkId,
            listed?.displayName?.takeIf { it.isNotBlank() },
            captureSec.coerceAtLeast(0L) * 1000L,
        )
    }

    /** The upload of [row]'s file was refused ([ChangedCopyPlan.Refused]): it stays paired to its Drive photo, unstamped. */
    suspend fun refused(userId: UserId, row: SyncState) {
        val entry = store.pendingFor(row.localUri) ?: return
        keepOnOldLink(userId, row, entry.oldLinkId)
        store.remove(row.localUri)
        notifier.notifyChangedCopy(ChangedCopyOutcome.NOT_UPLOADED)
    }

    /** The Drive photo [deviceUri] was to replace is gone ([ChangedCopyPlan.Gone]); its claimed row is back at LOCAL_ONLY. */
    suspend fun gone(deviceUri: String) {
        syncStateRepo.markRemovedFromDrive(deviceUri)
        store.remove(deviceUri)
    }

    /** [deviceUri]'s changed bytes are up as [newLinkId], and its row is SYNCED on it: the old link's place goes to it. */
    suspend fun replaced(userId: UserId, deviceUri: String, newLinkId: String) {
        quietly(Unit) {
            val entry = store.pendingFor(deviceUri) ?: return@quietly
            if (newLinkId.isBlank() || newLinkId == entry.oldLinkId) {
                store.remove(deviceUri)
                return@quietly
            }
            if (!CloudPhotoReplacement.Claims.tryClaim(entry.oldLinkId)) return@quietly
            try {
                finish(userId, entry, newLinkId)
            } finally {
                CloudPhotoReplacement.Claims.release(entry.oldLinkId)
            }
        }
    }

    /** [row]'s file changed after its upload read it: queued again to take the place of the copy just uploaded. */
    suspend fun requeueAfterUpload(userId: UserId, row: SyncState, sha1: String, sizeBytes: Long) {
        syncStateRepo.requeueChangedDeviceCopy(userId, row, sha1, sizeBytes, store, emptySet())
    }

    /** Settles each recorded replace by its row ([rowOf]): finished once up, dropped once moot. */
    suspend fun retryPending(userId: UserId, rowOf: suspend (String) -> SyncState?) {
        for (entry in quietly(emptyList()) { store.all() }) {
            quietly(Unit) {
                val row = rowOf(entry.deviceUri)
                val link = row?.cloudFileId
                when {
                    row == null || row.status == SyncStatus.CLOUD_ONLY || row.status == SyncStatus.HIDDEN ->
                        store.remove(entry.deviceUri)
                    row.status == SyncStatus.SYNCED && link == entry.oldLinkId -> store.remove(entry.deviceUri)
                    row.status == SyncStatus.SYNCED && link != null && row.backedUpAtMs != null &&
                        row.linkBasis == LinkBasis.PROVEN -> replaced(userId, entry.deviceUri, link)
                    row.status == SyncStatus.SYNCED && link != null && marksReplace(userId, link, entry.oldLinkId) ->
                        replaced(userId, entry.deviceUri, link)
                    row.status == SyncStatus.LOCAL_ONLY && !row.queued -> {
                        if (row.queueSource != QueueSource.REMOVED_FROM_DRIVE) keepOnOldLink(userId, row, entry.oldLinkId)
                        store.remove(entry.deviceUri)
                    }
                }
            }
        }
    }

    /** Whether [linkId] is live on Drive and carries the replaces mark naming [oldLinkId]. */
    private suspend fun marksReplace(userId: UserId, linkId: String, oldLinkId: String): Boolean {
        if (linkId == oldLinkId) return false
        val facts = marks?.facts(userId, listOf(linkId))?.get(linkId) ?: return false
        return facts.live && facts.mark == oldLinkId
    }

    private suspend fun finish(userId: UserId, entry: PendingChangedCopy, newLinkId: String) {
        val oldLinkId = entry.oldLinkId
        if (!linkCheck.isLive(userId, oldLinkId)) {
            CloudPhotoReplacement.Replaced.record(oldLinkId, newLinkId)
            if (dropStalled(userId, entry, newLinkId)) store.remove(entry.deviceUri)
            return
        }
        if (syncStateRepo.syncedCloudIdsAmong(userId, listOf(oldLinkId)).isNotEmpty()) {
            Log.w(TAG, "another device file is backed up by the old copy; it stays")
            dropStalled(userId, entry, newLinkId)
            store.remove(entry.deviceUri)
            notifier.notifyChangedCopy(ChangedCopyOutcome.KEPT_AS_COPY)
            return
        }
        val memberships = cloudRepo.getVerifiedAlbumIdsByPhoto(userId)
        val toAdd = memberships[oldLinkId].orEmpty() - memberships[newLinkId].orEmpty()
        if (!hidden { carryOver.hideCopy(oldLinkId, newLinkId) }) return takeBack(userId, entry, newLinkId)
        val refused = ArrayList<String>()
        var unsure = false
        for (album in toAdd) {
            val joined = try {
                cloudRepo.addPhotosToAlbum(userId, album, listOf(newLinkId))
                    .let { newLinkId in it.succeededLinkIds || newLinkId in it.alreadyLinkIds }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                unsure = true
                false
            }
            if (!joined) refused += album
        }
        if (refused.isNotEmpty()) {
            // Only an answer from Drive that it did not take the copy keeps it as a copy; a failed call is tried again.
            if (unsure) return
            if (!hidden { carryOver.keepCopyHidden(oldLinkId, newLinkId, refused) }) return takeBack(userId, entry, newLinkId)
            Log.w(TAG, "the new copy missed ${refused.size} album(s); the old copy stays")
            dropStalled(userId, entry, newLinkId)
            store.remove(entry.deviceUri)
            notifier.notifyChangedCopy(ChangedCopyOutcome.KEPT_AS_COPY)
            return
        }
        withContext(NonCancellable) { carryOver(userId, oldLinkId, newLinkId) }
        val trashed = oldLinkId in cloudRepo.deleteFiles(userId, listOf(oldLinkId)).trashedLinkIds
        if (!trashed && linkCheck.isLive(userId, oldLinkId)) return
        CloudPhotoReplacement.Replaced.record(oldLinkId, newLinkId)
        notifier.notifyChangedCopy(ChangedCopyOutcome.REPLACED)
        if (dropStalled(userId, entry, newLinkId)) store.remove(entry.deviceUri)
    }

    /** Trashes [entry]'s stalled uploads that [newLinkId] supersedes; false when one is left to try again. */
    private suspend fun dropStalled(userId: UserId, entry: PendingChangedCopy, newLinkId: String): Boolean {
        val stalled = entry.stalledLinkIds - newLinkId - entry.oldLinkId
        if (stalled.isEmpty()) return true
        return try {
            val facts = marks?.facts(userId, stalled) ?: return true
            val memberships = cloudRepo.getVerifiedAlbumIdsByPhoto(userId)
            val covered = memberships[entry.oldLinkId].orEmpty() + memberships[newLinkId].orEmpty()
            val inUse = syncStateRepo.syncedCloudIdsAmong(userId, stalled)
            val superseded = stalled.filter { id ->
                val f = facts[id]
                f != null && f.live && f.mark == entry.oldLinkId && id !in inUse && covered.containsAll(memberships[id].orEmpty())
            }
            if (superseded.isEmpty()) return true
            val trashed = cloudRepo.deleteFiles(userId, superseded).trashedLinkIds
            superseded.forEach { if (it in trashed) CloudPhotoReplacement.Replaced.record(it, newLinkId) }
            trashed.containsAll(superseded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "stalled uploads not trashed yet: ${e::class.simpleName}")
            false
        }
    }

    /** The new copy could not be kept hidden like the old one: the file goes back to the old link, the copy to the trash. */
    private suspend fun takeBack(userId: UserId, entry: PendingChangedCopy, newLinkId: String) {
        withContext(NonCancellable) {
            val row = syncStateRepo.getByUri(entry.deviceUri)
            if (row != null && row.cloudFileId == newLinkId) keepOnOldLink(userId, row, entry.oldLinkId)
            runCatching { cloudRepo.deleteFiles(userId, listOf(newLinkId)) }
            store.remove(entry.deviceUri)
        }
        notifier.notifyChangedCopy(ChangedCopyOutcome.NOT_UPLOADED)
    }

    private suspend fun keepOnOldLink(userId: UserId, row: SyncState, oldLinkId: String) {
        syncStateRepo.upsert(
            row.copy(
                status = SyncStatus.SYNCED,
                cloudFileId = oldLinkId,
                backedUpAtMs = null,
                lastSyncSuccessMs = System.currentTimeMillis(),
                linkBasis = LinkBasis.PROVEN,
            ),
            userId,
        )
        syncStateRepo.clearQueuedForSynced(row.localUri)
    }

    private suspend fun hidden(hide: suspend () -> Unit): Boolean = try {
        hide()
        true
    } catch (_: CopyNotHiddenException) {
        false
    }

    private suspend fun <T> quietly(fallback: T, block: suspend () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "${e::class.simpleName}")
        fallback
    }
}
