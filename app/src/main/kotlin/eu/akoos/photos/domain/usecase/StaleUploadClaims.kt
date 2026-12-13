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

import android.util.Log
import eu.akoos.photos.domain.repository.SyncStateRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The once-per-process reset of upload claims a dead process left behind.
 *
 * A row left at UPLOADING with no cloud copy is skipped by reconcile and by the upload selection
 * alike, so after a process death it would never retry; the reset returns every such row to
 * LOCAL_ONLY. It is only safe while nothing in this process holds a claim, so everything that makes
 * one (the upload pass and an editor seeding the row of the copy it is about to upload) runs
 * [recoverOnce] first and waits for it: a claim made afterwards can never be reset, which would
 * hand a live editor upload to the backup and send the same copy to Drive twice.
 */
@Singleton
class StaleUploadClaims @Inject constructor(
    private val syncStateRepo: SyncStateRepository,
) {
    private val mutex = Mutex()

    @Volatile
    private var recovered = false

    /** Resets the stale claims the first time it runs in this process; every later call returns at once. A caller
     *  that arrives while the reset runs waits for it to finish. A failed reset is not retried. */
    suspend fun recoverOnce() {
        if (recovered) return
        mutex.withLock {
            if (recovered) return
            try {
                syncStateRepo.resetStaleUploadingClaims()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "Stale-claim recovery failed: ${e.message}")
            }
            recovered = true
        }
    }

    private companion object {
        const val TAG = "StaleUploadClaims"
    }
}
