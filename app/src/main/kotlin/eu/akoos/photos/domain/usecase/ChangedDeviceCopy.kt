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

import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.ChangedCopyReplaceStore
import eu.akoos.photos.domain.repository.PendingChangedCopy
import eu.akoos.photos.domain.repository.SyncStateRepository
import me.proton.core.domain.entity.UserId

/**
 * Takes [row]'s backup stamp and Drive pairing off and queues its device file to be backed up again,
 * for a device file that no longer holds what its backup read. [sha1] is the file's hash as it is now.
 * The Drive copy stays as it is.
 */
internal suspend fun SyncStateRepository.requeueChangedDeviceCopy(
    userId: UserId,
    row: SyncState,
    sha1: String,
    sizeBytes: Long,
    source: String = QueueSource.MANUAL,
) {
    upsert(
        row.copy(
            status = SyncStatus.LOCAL_ONLY,
            cloudFileId = null,
            cloudHash = null,
            localHash = sha1,
            backedUpAtMs = null,
            lastSyncSuccessMs = null,
            sizeBytes = sizeBytes.takeIf { it > 0L } ?: row.sizeBytes,
            linkBasis = LinkBasis.PROVEN,
        ),
        userId,
    )
    markQueued(row.localUri, source, System.currentTimeMillis())
}

/** Whether [row]'s Drive copy may be replaced by its changed device file: its own proven, whole link. */
internal fun replaceableChangedCopy(row: SyncState, shortLinkIds: Set<String>): Boolean =
    row.status == SyncStatus.SYNCED &&
        row.backedUpAtMs != null &&
        row.linkBasis == LinkBasis.PROVEN &&
        !row.cloudFileId.isNullOrEmpty() &&
        row.cloudFileId !in shortLinkIds

/** [requeueChangedDeviceCopy] that first records in [replaces] that the upload takes [row]'s Drive copy's place. */
internal suspend fun SyncStateRepository.requeueChangedDeviceCopy(
    userId: UserId,
    row: SyncState,
    sha1: String,
    sizeBytes: Long,
    replaces: ChangedCopyReplaceStore?,
    shortLinkIds: Set<String>,
    source: String = QueueSource.MANUAL,
) {
    val oldLinkId = row.cloudFileId
    val pending = replaces?.pendingFor(row.localUri)
    if (pending != null) {
        // A replace still waiting keeps the copy it was recorded for, so that copy is never left behind.
        val stalled = oldLinkId?.takeIf { it.isNotEmpty() && it != pending.oldLinkId }
        replaces.add(pending.copy(deviceSha1 = sha1, stalledLinkIds = pending.stalledLinkIds + listOfNotNull(stalled)))
    } else if (replaces != null && oldLinkId != null && replaceableChangedCopy(row, shortLinkIds)) {
        replaces.add(PendingChangedCopy(row.localUri, oldLinkId, sha1))
    }
    requeueChangedDeviceCopy(userId, row, sha1, sizeBytes, source)
}
