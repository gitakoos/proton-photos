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

package eu.akoos.photos.presentation.editor

import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.domain.usecase.StaleUploadClaims
import kotlinx.coroutines.CancellationException
import me.proton.core.domain.entity.UserId

/**
 * The UPLOADING row an editor save holds on the device copy of a backed-up photo while the editor
 * uploads that copy itself.
 *
 * Reconcile and the upload pass leave an UPLOADING row alone, so the row is what keeps the backup from
 * sending the same copy a second time. It is written as soon as the media index names the copy, while
 * the copy is still pending and no sync pass can list it, so no pass can see the file without the row.
 * The once-per-process reset of claims a dead process left runs before it ([StaleUploadClaims]), so
 * that reset can never take this live claim for a stale one.
 *
 * [queueForRetry] stamps the editor's upload intent on the row, so a failed upload that drops it back
 * to a device-only row is picked up by the background retry.
 */
internal class EditUploadClaim(
    private val repo: SyncStateRepository,
    private val staleClaims: StaleUploadClaims,
    private val userId: UserId,
    private val queueForRetry: Boolean,
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** The row [claim] wrote, or null before it ran or after [release]. */
    var placeholder: SyncState? = null
        private set

    /** Writes the UPLOADING row for [uri] and returns it. A row that cannot be written leaves the claim as it was:
     *  the backup then takes the copy, which costs a second upload and loses nothing. */
    suspend fun claim(uri: String, localHash: String = "", sizeBytes: Long = 0L): SyncState {
        staleClaims.recoverOnce()
        val row = SyncState(
            localUri = uri,
            cloudFileId = null,
            localHash = localHash,
            cloudHash = null,
            status = SyncStatus.UPLOADING,
            lastSyncAttemptMs = now(),
            lastSyncSuccessMs = null,
            backedUpAtMs = null,
            sizeBytes = sizeBytes,
        )
        attempt { repo.upsert(row, userId) }
        // A separate write: the upsert leaves the queue columns alone.
        if (queueForRetry) attempt { repo.markQueued(uri, QueueSource.EDITOR, now()) }
        placeholder = row
        return row
    }

    /** Drops the row [claim] wrote, for a copy whose save failed and whose media row is gone with it. */
    suspend fun release() {
        val row = placeholder ?: return
        placeholder = null
        attempt { repo.delete(row.localUri) }
    }

    private inline fun attempt(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
        }
    }
}
