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
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.db.entity.AlbumPhotoMembershipEntity
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A copy made from a Drive photo, or one replacing it, is hidden exactly when, and the way, the photo it came from is. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenCloudCarryTest {

    private lateinit var context: Context
    private lateinit var db: TestDatabase
    private lateinit var carry: HiddenCloudCarry

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        db = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        carry = HiddenCloudCarry(context, db.albumPhotoMembershipDao())
    }

    @After
    fun tearDown() = db.close()

    private suspend fun hiddenIds() = context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty()

    private suspend fun inAlbum(albumLinkId: String, vararg photoLinkIds: String) =
        db.albumPhotoMembershipDao().upsertAll(photoLinkIds.map { AlbumPhotoMembershipEntity(albumLinkId, it) })

    @Test
    fun `the copy of a hidden photo is hidden, and the original stays hidden`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("old"))

        carry.carry("old", "new")

        assertEquals(setOf("old", "new"), hiddenIds())
    }

    @Test
    fun `the copy of a photo that is not hidden is left alone`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("other"))

        carry.carry("old", "new")

        assertEquals(setOf("other"), hiddenIds())
    }

    @Test
    fun `a copy that keeps the same link changes nothing`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("same"))

        carry.carry("same", "same")

        assertEquals(setOf("same"), hiddenIds())
    }

    @Test
    fun `a copy of a photo hidden on its own is hidden by link and joins no album`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("old"))
        inAlbum("shown", "old")
        val joined = mutableListOf<String>()

        val albums = carry.carryToCopy("old", "new", {}) { joined += it; true }

        assertEquals(emptySet<String>(), albums)
        assertEquals(emptyList<String>(), joined)
        assertEquals(setOf("old", "new"), hiddenIds())
    }

    @Test
    fun `a copy of a photo in a hidden album joins that album and is not hidden by link`() = runBlocking {
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))
        inAlbum("secret", "old")
        inAlbum("shown", "old")
        val joined = mutableListOf<String>()

        val albums = carry.carryToCopy("old", "new", {}) { joined += it; true }

        assertEquals(setOf("secret"), albums)
        assertEquals(listOf("secret"), joined)
        assertEquals(emptySet<String>(), hiddenIds())
    }

    @Test
    fun `a copy that could not join the hidden album is hidden by link`() = runBlocking {
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))
        inAlbum("secret", "old")

        carry.carryToCopy("old", "new", {}) { false }

        assertEquals(setOf("new"), hiddenIds())
    }

    @Test
    fun `a copy whose album join throws is hidden by link`() = runBlocking {
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))
        inAlbum("secret", "old")

        carry.carryToCopy("old", "new", {}) { error("offline") }

        assertEquals(setOf("new"), hiddenIds())
    }

    @Test
    fun `a copy of a photo that is not hidden is neither hidden nor sent to an album`() = runBlocking {
        inAlbum("shown", "old")
        val joined = mutableListOf<String>()

        val albums = carry.carryToCopy("old", "new", {}) { joined += it; true }

        assertEquals(emptySet<String>(), albums)
        assertEquals(emptyList<String>(), joined)
        assertEquals(emptySet<String>(), hiddenIds())
    }

    @Test
    fun `a photo is hidden by link or through a hidden album, and not through a shown one`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("byLink"))
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))
        inAlbum("secret", "inSecret")
        inAlbum("shown", "inShown")

        assertTrue(carry.isHidden("byLink"))
        assertTrue(carry.isHidden("inSecret"))
        assertFalse(carry.isHidden("inShown"))
    }

    @Test
    fun `a replacing copy that missed a hidden album is hidden by link`() = runBlocking {
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))

        carry.carryMissed("old", "new", listOf("shown", "secret"))

        assertEquals(setOf("new"), hiddenIds())
    }

    @Test
    fun `a replacing copy that missed only shown albums is left alone`() = runBlocking {
        HiddenCloudPhotos.hideAlbums(context, listOf("secret"))

        carry.carryMissed("old", "new", listOf("shown"))

        assertEquals(emptySet<String>(), hiddenIds())
    }

    @Test
    fun `a replacing copy of a photo hidden by link is hidden by link whatever album it missed`() = runBlocking {
        HiddenCloudPhotos.hide(context, listOf("old"))

        carry.carryMissed("old", "new", listOf("shown"))

        assertEquals(setOf("old", "new"), hiddenIds())
    }
}
