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

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.hidden.HiddenCloudCarry
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.CloudPhoto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** What an edited copy takes from its original, with the original left as it was. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class CarryOverToCopyTest {

    private val userId = UserId("u")
    private lateinit var context: Context
    private val cloud = FakeDrivePhotoRepository()
    private val listing: PhotoListingDao = mockk(relaxed = true)
    private val labels: PhotoLabelRepository = mockk(relaxed = true)
    private val hidden: HiddenCloudCarry = mockk(relaxed = true)
    private lateinit var carry: CarryOverToCopy

    private val original = CloudPhoto("old", "s", "v", 1L, "a.jpg", "image/jpeg", 1L, null, "r")

    @Before
    fun setUp() = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        clearSettings()
        coEvery { listing.getByLinkId(any()) } returns null
        carry = CarryOverToCopy(context, cloud, listing, labels, hidden)
    }

    @After
    fun tearDown() = runBlocking { clearSettings() }

    private suspend fun clearSettings() {
        runCatching { context.settingsDataStore.edit { it.clear() } }
        Unit
    }

    private suspend fun favourites(): Set<String> =
        context.settingsDataStore.data.first()[SettingsKeys.FAVORITE_IDS] ?: emptySet()

    private fun listed(linkId: String, tagsCsv: String) = PhotoListingEntity(
        linkId = linkId, shareId = "s", volumeId = "v", userId = "u", captureTime = 1L, displayName = "a.jpg",
        mimeType = "image/jpeg", sizeBytes = 1L, revisionId = "r", tagsCsv = tagsCsv,
    )

    @Test
    fun `the copy joins every album the original is in`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1", "a2"))

        val joinedAll = carry.toDriveCopy(userId, original, "new")

        assertTrue(joinedAll)
        assertEquals(listOf("ADD:a1", "ADD:a2"), cloud.callLog.sorted())
    }

    @Test
    fun `the album the editor was opened from is joined even when the listing does not name it`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1"))

        carry.toDriveCopy(userId, original, "new", openedFromAlbum = "opened")

        assertEquals(listOf("ADD:a1", "ADD:opened"), cloud.callLog.sorted())
    }

    @Test
    fun `an album the copy is already in is not added again`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1"), "new" to setOf("a1"))

        val joinedAll = carry.toDriveCopy(userId, original, "new")

        assertTrue(joinedAll)
        assertTrue(cloud.callLog.isEmpty())
    }

    @Test
    fun `an album that refuses the copy is reported as missed`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1", "shared"))
        cloud.refusingAlbums += "shared"

        val joinedAll = carry.toDriveCopy(userId, original, "new")

        assertFalse(joinedAll)
    }

    @Test
    fun `an album list that cannot be read is reported as missed`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1"))
        cloud.failVerifiedAlbumIdsOnce = true

        val joinedAll = carry.toDriveCopy(userId, original, "new")

        assertFalse(joinedAll)
    }

    @Test
    fun `a favourite read from the listing is set on the copy`() = runTest {
        coEvery { listing.getByLinkId("old") } returns listed("old", "0")

        carry.toDriveCopy(userId, original, "new")

        assertEquals(listOf("new" to true), cloud.favoriteCalls)
    }

    @Test
    fun `an original that is no favourite leaves the copy unfavoured`() = runTest {
        coEvery { listing.getByLinkId("old") } returns listed("old", "")

        carry.toDriveCopy(userId, original, "new")

        assertTrue(cloud.favoriteCalls.isEmpty())
    }

    @Test
    fun `the labels are copied to the Drive copy, not moved`() = runTest {
        carry.toDriveCopy(userId, original, "new")

        coVerify { labels.copyLabels(listOf("old"), "new") }
        coVerify(exactly = 0) { labels.rekeyFor(any(), any(), any()) }
    }

    @Test
    fun `labels already on the device copy are not copied again`() = runTest {
        carry.toDriveCopy(userId, original, "new", labels = false)

        coVerify(exactly = 0) { labels.copyLabels(any(), any()) }
    }

    @Test
    fun `the hide follows the copy`() = runTest {
        carry.toDriveCopy(userId, original, "new")

        coVerify { hidden.carry("old", "new") }
    }

    @Test
    fun `a failing part does not stop the others`() = runTest {
        cloud.albumIdsByPhoto = mapOf("old" to setOf("a1"))
        coEvery { hidden.carry(any(), any()) } throws IllegalStateException("locked")
        coEvery { listing.getByLinkId("old") } returns listed("old", "0")

        val joinedAll = carry.toDriveCopy(userId, original, "new")

        assertTrue(joinedAll)
        assertEquals(listOf("new" to true), cloud.favoriteCalls)
        coVerify { labels.copyLabels(listOf("old"), "new") }
    }

    @Test
    fun `a device copy of a favourite becomes a favourite and the original stays one`() = runTest {
        context.settingsDataStore.edit { it[SettingsKeys.FAVORITE_IDS] = setOf("content://media/1") }

        carry.toDeviceCopy(listOf("content://media/1"), "content://media/2")

        assertEquals(setOf("content://media/1", "content://media/2"), favourites())
    }

    @Test
    fun `a device copy of a photo that is no favourite stays unfavoured`() = runTest {
        carry.toDeviceCopy(listOf("content://media/1"), "content://media/2")

        assertEquals(emptySet<String>(), favourites())
    }

    @Test
    fun `a device copy gets the labels of the device file and its Drive counterpart`() = runTest {
        carry.toDeviceCopy(listOf("content://media/1", "link-1"), "content://media/2")

        coVerify { labels.copyLabels(listOf("content://media/1", "link-1"), "content://media/2") }
    }
}
