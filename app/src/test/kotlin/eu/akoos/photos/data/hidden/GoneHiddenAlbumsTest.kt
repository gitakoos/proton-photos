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

import androidx.datastore.preferences.core.mutablePreferencesOf
import eu.akoos.photos.data.preferences.SettingsKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** A hidden album that is gone leaves the hidden list, its photos kept hidden one by one when they stay in the library. */
class GoneHiddenAlbumsTest {

    @Test
    fun `the last photos of a gone hidden album become hidden photos`() {
        val prefs = mutablePreferencesOf(SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip", "pets"))

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("p1", "p2"), keepMembersHidden = true)
        applyGoneHiddenAlbumEdit(prefs, edit!!, at = 5_000L)

        assertEquals(setOf("p1", "p2"), prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS])
        assertEquals(setOf("p1|5000", "p2|5000"), prefs[SettingsKeys.HIDDEN_PHOTO_HIDE_TIMES])
    }

    @Test
    fun `a gone hidden album leaves the hidden albums with a shown time`() {
        val prefs = mutablePreferencesOf(
            SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip", "pets"),
            SettingsKeys.HIDDEN_ALBUM_HIDE_TIMES to setOf("trip|1000", "pets|1000"),
        )

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("p1"), keepMembersHidden = true)
        applyGoneHiddenAlbumEdit(prefs, edit!!, at = 5_000L)

        assertEquals(setOf("pets"), prefs[SettingsKeys.HIDDEN_ALBUM_IDS])
        assertEquals(setOf("pets|1000"), prefs[SettingsKeys.HIDDEN_ALBUM_HIDE_TIMES])
        assertEquals(setOf("trip|5000"), prefs[SettingsKeys.HIDDEN_ALBUM_SHOW_TIMES])
    }

    @Test
    fun `a photo already hidden on its own keeps its own hide time`() {
        val prefs = mutablePreferencesOf(
            SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip"),
            SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS to setOf("p1"),
            SettingsKeys.HIDDEN_PHOTO_HIDE_TIMES to setOf("p1|1000"),
        )

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("p1", "p2"), keepMembersHidden = true)
        applyGoneHiddenAlbumEdit(prefs, edit!!, at = 5_000L)

        assertEquals(setOf("p1", "p2"), prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS])
        assertEquals(setOf("p1|1000", "p2|5000"), prefs[SettingsKeys.HIDDEN_PHOTO_HIDE_TIMES])
    }

    @Test
    fun `a photo the vault holds is not added to the hidden cloud photos`() {
        val prefs = mutablePreferencesOf(
            SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip"),
            SettingsKeys.HIDDEN_URI_CLOUD_ID_MAP to setOf("content://vault/1|p1"),
        )

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("p1", "p2"), keepMembersHidden = true)

        assertEquals(setOf("p2"), edit?.photosToHide)
    }

    @Test
    fun `a member of another hidden album is still hidden on its own`() {
        val prefs = mutablePreferencesOf(SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip", "pets"))

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("in-both"), keepMembersHidden = true)

        assertEquals(setOf("in-both"), edit?.photosToHide)
    }

    @Test
    fun `a gone album whose photos went with it only leaves the hidden albums`() {
        val prefs = mutablePreferencesOf(SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip"))

        val edit = goneHiddenAlbumEdit("trip", prefs, listOf("p1"), keepMembersHidden = false)
        applyGoneHiddenAlbumEdit(prefs, edit!!, at = 5_000L)

        assertNull(prefs[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS])
        assertEquals(emptySet<String>(), prefs[SettingsKeys.HIDDEN_ALBUM_IDS])
        assertEquals(setOf("trip|5000"), prefs[SettingsKeys.HIDDEN_ALBUM_SHOW_TIMES])
    }

    @Test
    fun `a gone album that was not hidden changes nothing`() {
        val prefs = mutablePreferencesOf(SettingsKeys.HIDDEN_ALBUM_IDS to setOf("pets"))

        assertNull(goneHiddenAlbumEdit("trip", prefs, listOf("p1"), keepMembersHidden = true))
    }

    @Test
    fun `with nothing hidden a gone album changes nothing`() {
        val prefs = mutablePreferencesOf()

        assertNull(goneHiddenAlbumEdit("trip", prefs, listOf("p1"), keepMembersHidden = true))
    }

    @Test
    fun `a gone hidden album with no known photos still leaves the hidden albums`() {
        val prefs = mutablePreferencesOf(SettingsKeys.HIDDEN_ALBUM_IDS to setOf("trip"))

        val edit = goneHiddenAlbumEdit("trip", prefs, emptyList(), keepMembersHidden = true)

        assertEquals(GoneHiddenAlbumEdit("trip", emptySet()), edit)
    }
}
