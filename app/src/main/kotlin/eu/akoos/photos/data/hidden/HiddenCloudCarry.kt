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

package eu.akoos.photos.data.hidden

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.R
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import javax.inject.Inject

/** A copy of a hidden photo that could not be marked hidden; [message] is the line shown to the user. */
class CopyNotHiddenException(message: String) : Exception(message)

/**
 * Runs [hide] up to [tries] times, waiting [waitMs] longer after each miss, and throws
 * [CopyNotHiddenException] with [notHiddenMessage] when the last try fails.
 */
internal suspend fun hideWithRetry(
    notHiddenMessage: String,
    tries: Int = 3,
    waitMs: Long = 500,
    hide: suspend () -> Unit,
) {
    for (attempt in 1..tries) {
        try {
            hide()
            return
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w("HiddenCloudCarry", "keeping a copy hidden failed (try $attempt of $tries): ${e.message}")
            if (attempt < tries) delay(waitMs * attempt)
        }
    }
    throw CopyNotHiddenException(notHiddenMessage)
}

/**
 * Keeps a hidden Drive photo's copy hidden. A copy made from it, or one that replaces it after a date,
 * place or text edit, gets a link of its own that the hidden set does not name, so without this the
 * copy lands on the timeline. A photo is hidden on its own (by link) or through a hidden album, and its
 * copy is hidden the same way. The original's link stays in the set, so an original that is not trashed
 * after all stays hidden too. A hide that still fails after three tries throws [CopyNotHiddenException],
 * so the caller keeps the original instead of leaving the copy on view.
 */
class HiddenCloudCarry @Inject constructor(
    @ApplicationContext private val context: Context,
    private val membership: AlbumPhotoMembershipDao,
) {

    /** Hides [toLinkId] by link when [fromLinkId] is hidden by link. */
    suspend fun carry(fromLinkId: String, toLinkId: String) {
        if (fromLinkId == toLinkId) return
        if (fromLinkId in hiddenLinkIds()) hideCopy(toLinkId)
    }

    /** Whether [linkId] is hidden, by link or through a hidden album. */
    suspend fun isHidden(linkId: String): Boolean =
        linkId in hiddenLinkIds() || hiddenAlbumsOf(linkId).isNotEmpty()

    /**
     * Hides a new copy [toLinkId] of [fromLinkId] the way the original is hidden: it joins every hidden
     * album the original is in through [joinAlbum], which answers whether the copy joined, and it is
     * hidden by link when the original is, or when it missed one of those albums. Returns the hidden
     * albums it was sent to, so the caller does not add it to one of them a second time. A copy that
     * cannot be hidden goes to [discardCopy] before the [CopyNotHiddenException] is thrown.
     */
    suspend fun carryToCopy(
        fromLinkId: String,
        toLinkId: String,
        discardCopy: suspend (String) -> Unit,
        joinAlbum: suspend (String) -> Boolean,
    ): Set<String> {
        if (fromLinkId == toLinkId) return emptySet()
        val albums = hiddenAlbumsOf(fromLinkId)
        val missed = albums.filterNot { albumId ->
            try {
                joinAlbum(albumId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                false
            }
        }
        if (fromLinkId in hiddenLinkIds() || missed.isNotEmpty()) {
            try {
                hideCopy(toLinkId)
            } catch (e: CopyNotHiddenException) {
                try {
                    discardCopy(toLinkId)
                } catch (c: CancellationException) {
                    throw c
                } catch (d: Exception) {
                    android.util.Log.w("HiddenCloudCarry", "discarding the copy that is not hidden failed: ${d.message}")
                }
                throw e
            }
        }
        return albums
    }

    /**
     * For a replacing copy left beside its original because it could not join [missedAlbums]: hidden by
     * link when the original is, or when one of those albums is hidden.
     */
    suspend fun carryMissed(fromLinkId: String, toLinkId: String, missedAlbums: Collection<String>) {
        if (fromLinkId == toLinkId) return
        val prefs = context.settingsDataStore.data.first()
        val hiddenAlbums = prefs[SettingsKeys.HIDDEN_ALBUM_IDS].orEmpty()
        if (fromLinkId in prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty() || missedAlbums.any { it in hiddenAlbums }) {
            hideCopy(toLinkId)
        }
    }

    private suspend fun hideCopy(linkId: String) =
        hideWithRetry(context.getString(R.string.hidden_copy_not_kept_hidden)) {
            HiddenCloudPhotos.hide(context, listOf(linkId))
        }

    private suspend fun hiddenLinkIds(): Set<String> =
        context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty()

    private suspend fun hiddenAlbumsOf(linkId: String): Set<String> {
        val hiddenAlbums = context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_ALBUM_IDS].orEmpty()
        if (hiddenAlbums.isEmpty()) return emptySet()
        return membership.observeAlbumIdsForPhotos(setOf(linkId)).first()
            .map { it.albumLinkId }
            .filterTo(mutableSetOf()) { it in hiddenAlbums }
    }
}
