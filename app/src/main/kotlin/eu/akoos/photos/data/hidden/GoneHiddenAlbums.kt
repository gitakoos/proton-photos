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
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** What leaving the hidden list does for one album that no longer exists. */
internal data class GoneHiddenAlbumEdit(val albumLinkId: String, val photosToHide: Set<String>)

/**
 * The edit for [albumLinkId], an album proven gone, or null when it was not hidden and nothing changes.
 *
 * With [keepMembersHidden] its [lastMembers] become individually hidden photos, so a photo hidden through
 * the album stays hidden once the album is no longer there to hide it. A member already hidden on its own,
 * as a cloud photo or through the vault, is left as it is. A member of another hidden album is still
 * converted: unhiding that album later must not reveal a photo this one hid.
 */
internal fun goneHiddenAlbumEdit(
    albumLinkId: String,
    prefs: Preferences,
    lastMembers: Collection<String>,
    keepMembersHidden: Boolean,
): GoneHiddenAlbumEdit? {
    if (albumLinkId !in prefs[SettingsKeys.HIDDEN_ALBUM_IDS].orEmpty()) return null
    if (!keepMembersHidden) return GoneHiddenAlbumEdit(albumLinkId, emptySet())
    val alreadyHidden = prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty() + HiddenSyncStore.vaultUriByLink(prefs).keys
    val photos = lastMembers.filterTo(LinkedHashSet()) { it.isNotBlank() && it !in alreadyHidden }
    return GoneHiddenAlbumEdit(albumLinkId, photos)
}

/**
 * Writes [edit] as of [at]. The photo hides land before the album leaves the set, both in the caller's
 * one DataStore edit, and the album gets the same shown time an unhide records, so the shared backup
 * tells the other devices it is no longer hidden.
 */
internal fun applyGoneHiddenAlbumEdit(prefs: MutablePreferences, edit: GoneHiddenAlbumEdit, at: Long) {
    if (edit.photosToHide.isNotEmpty()) {
        prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS] = prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty() + edit.photosToHide
        HiddenSyncTimes.photosHidden(prefs, edit.photosToHide, at)
    }
    prefs[SettingsKeys.HIDDEN_ALBUM_IDS] = prefs[SettingsKeys.HIDDEN_ALBUM_IDS].orEmpty() - edit.albumLinkId
    HiddenSyncTimes.albumsShown(prefs, listOf(edit.albumLinkId), at)
}

/**
 * Takes an album that no longer exists out of the hidden list. Called only on proof that it is gone: a
 * completed listing without it, Drive's not-found answer, or a delete that went through. Must run before
 * the album's membership edges are dropped, since they are the only record of what it held.
 */
@Singleton
class GoneHiddenAlbums @Inject constructor(
    @ApplicationContext private val context: Context,
    private val albumPhotoMembershipDao: AlbumPhotoMembershipDao,
) {

    suspend fun hiddenAlbumIds(): Set<String> = context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_ALBUM_IDS].orEmpty()

    /** Removes [albumLinkId] from the hidden albums, its last known photos hidden one by one when [keepMembersHidden]. */
    suspend fun albumGone(albumLinkId: String, keepMembersHidden: Boolean, at: Long = System.currentTimeMillis()) {
        if (albumLinkId !in hiddenAlbumIds()) return
        val lastMembers = if (keepMembersHidden) albumPhotoMembershipDao.getPhotoLinkIds(albumLinkId) else emptyList()
        context.settingsDataStore.edit { prefs ->
            val edit = goneHiddenAlbumEdit(albumLinkId, prefs, lastMembers, keepMembersHidden) ?: return@edit
            applyGoneHiddenAlbumEdit(prefs, edit, at)
        }
    }
}
