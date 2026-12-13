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
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.localcrypto.CachedOriginal
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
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

/** A pin moves to the photo that replaced its photo only once the new photo's offline copy is in place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflinePinMoverTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val userId = UserId("u")
    private val cloud = mockk<DrivePhotoRepository>()
    private val store = mockk<OfflineStorageManager>(relaxed = true)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val mover = OfflinePinMover(context, cloud, store, scope)

    private val replacement = CloudPhoto(
        linkId = "new", shareId = "s", volumeId = "v", captureTime = 1L, displayName = "a.jpg",
        mimeType = "image/jpeg", sizeBytes = 0L, thumbnailUrl = null, revisionId = "",
    )

    @Before
    fun setUp(): Unit = runBlocking {
        context.settingsDataStore.edit { it.remove(SettingsKeys.OFFLINE_PIN_IDS) }
        every { store.isOffline(any()) } returns false
    }

    @After
    fun tearDown() = scope.cancel()

    private suspend fun pins(): Set<String> = context.settingsDataStore.data.first()[SettingsKeys.OFFLINE_PIN_IDS].orEmpty()

    private suspend fun pin(vararg linkIds: String) {
        context.settingsDataStore.edit { it[SettingsKeys.OFFLINE_PIN_IDS] = linkIds.toSet() }
    }

    @Test
    fun `a pinned photo's pin moves to its replacement with the new offline copy, and the old copy goes`() = runBlocking {
        pin("old", "other")
        val fetched = File("fetched")
        coEvery { cloud.downloadFullResPhoto(userId, replacement, any(), any()) } returns CachedOriginal(fetched)

        val moved = mover.move(userId, "old", replacement)

        assertTrue(moved)
        assertEquals(setOf("new", "other"), pins())
        coVerify { store.store("new", fetched) }
        verify { store.delete("old") }
    }

    @Test
    fun `a photo that is not pinned moves nothing and fetches nothing`() = runBlocking {
        pin("other")

        val moved = mover.move(userId, "old", replacement)

        assertFalse(moved)
        assertEquals(setOf("other"), pins())
        coVerify(exactly = 0) { cloud.downloadFullResPhoto(any(), any(), any(), any()) }
        verify(exactly = 0) { store.delete(any()) }
    }

    @Test
    fun `a failed fetch keeps the old pin and its copy`() = runBlocking {
        pin("old")
        coEvery { cloud.downloadFullResPhoto(any(), any(), any(), any()) } throws IOException("offline")

        val moved = mover.move(userId, "old", replacement)

        assertFalse(moved)
        assertEquals(setOf("old"), pins())
        verify(exactly = 0) { store.delete(any()) }
    }

    @Test
    fun `a pin taken away during the fetch is not brought back, and the fetched copy goes`() = runBlocking {
        pin("old")
        coEvery { cloud.downloadFullResPhoto(any(), any(), any(), any()) } coAnswers {
            pin()
            CachedOriginal(File("fetched"))
        }

        val moved = mover.move(userId, "old", replacement)

        assertFalse(moved)
        assertEquals(emptySet<String>(), pins())
        verify { store.delete("new") }
    }

    @Test
    fun `a replacement already held offline is not fetched again`() = runBlocking {
        pin("old", "new")
        every { store.isOffline("new") } returns true

        val moved = mover.move(userId, "old", replacement)

        assertTrue(moved)
        assertEquals(setOf("new"), pins())
        coVerify(exactly = 0) { cloud.downloadFullResPhoto(any(), any(), any(), any()) }
        verify { store.delete("old") }
    }

    @Test
    fun `the background move starts only for a pinned photo`() = runBlocking {
        pin("other")

        mover.moveInBackground(userId, "old", replacement)

        coVerify(exactly = 0) { cloud.downloadFullResPhoto(any(), any(), any(), any()) }
        assertEquals(setOf("other"), pins())
    }
}
