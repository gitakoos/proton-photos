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

package eu.akoos.photos.data.offline

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.di.AppScope
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.proton.core.domain.entity.UserId
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "OfflinePinMover"

/**
 * Moves an offline pin from a photo to the photo that took its place on Drive, whether this phone made the
 * replacement or another device did. The new photo's full-size original is fetched into the offline store
 * first; only then is the new photo pinned and the old one unpinned with its blob, in one edit of the pin
 * set. A fetch that fails keeps the old pin and blob as they are, so the photo is never left with neither.
 * A pin taken away while the fetch ran (an un-pin, a sign-out) is not brought back, and its fetched blob goes.
 */
@Singleton
class OfflinePinMover @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cloudRepo: DrivePhotoRepository,
    private val offlineStore: OfflineStorageManager,
    @AppScope private val appScope: CoroutineScope,
) {
    private val moving = Mutex()

    suspend fun pinnedLinkIds(): Set<String> =
        context.settingsDataStore.data.first()[SettingsKeys.OFFLINE_PIN_IDS].orEmpty()

    /** Moves the pin of [oldLinkId] to [replacement]; true when the pin moved, false when there was none to move or the fetch failed. */
    suspend fun move(userId: UserId, oldLinkId: String, replacement: CloudPhoto): Boolean = moving.withLock {
        val newLinkId = replacement.linkId
        if (oldLinkId == newLinkId) return@withLock false
        val pins = pinnedLinkIds()
        if (oldLinkId !in pins) return@withLock false
        val alreadyHeld = newLinkId in pins && offlineStore.isOffline(newLinkId)
        if (!alreadyHeld) {
            try {
                val original = cloudRepo.downloadFullResPhoto(userId, replacement)
                offlineStore.store(newLinkId, original.storedFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "offline copy of the replacement could not be fetched; the old pin stays: ${e.message}")
                return@withLock false
            }
        }
        var moved = false
        context.settingsDataStore.edit { prefs ->
            val current = prefs[SettingsKeys.OFFLINE_PIN_IDS].orEmpty()
            if (oldLinkId in current) {
                prefs[SettingsKeys.OFFLINE_PIN_IDS] = current - oldLinkId + newLinkId
                moved = true
            }
        }
        if (moved) {
            offlineStore.delete(oldLinkId)
        } else if (newLinkId !in pinnedLinkIds()) {
            offlineStore.delete(newLinkId)
        }
        moved
    }

    /** [move] on the app's scope, so a replacement does not wait for the download; nothing starts when [oldLinkId] is not pinned. */
    suspend fun moveInBackground(userId: UserId, oldLinkId: String, replacement: CloudPhoto) {
        if (oldLinkId !in pinnedLinkIds()) return
        appScope.launch { move(userId, oldLinkId, replacement) }
    }
}
