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

package eu.akoos.photos.data.semantic

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.BuildConfig
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.entity.ImageEmbeddingEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.preferences.InMemoryPreferencesDataStore
import eu.akoos.photos.util.MlWalkState
import eu.akoos.photos.util.MlWalkStateStore
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.RetryRecord
import eu.akoos.photos.util.SkippedMarker
import eu.akoos.photos.util.SourceSkipReason
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.inject.Provider

/**
 * Skip and Try again on the list of files that could not be read, on the search index's side, for the
 * guest's device photos: Skip settles a photo with a tombstone that keeps its reason and revision unless
 * the photo is already embedded, Try again drops only a tombstone, and the waiting photos are the ones the
 * last process saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SemanticUnreadableActionsTest {

    @get:Rule
    val files = TemporaryFolder()

    private val guest = PhotoLocationEntity.LOCAL_USER
    private val tombstone = ByteArray(512 * Float.SIZE_BYTES)
    private val vector = ByteArray(512 * Float.SIZE_BYTES) { 1 }
    private lateinit var db: AppDatabase
    private lateinit var scheduler: SemanticIndexingScheduler
    private val settings = InMemoryPreferencesDataStore()

    private fun walkFile() = File(File(files.root, "ml_state"), "semantic_walk.bin")

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns files.root
        every { context.applicationContext } returns context
        InMemoryPreferencesDataStore.install(context, settings)
        val network = mockk<NetworkObserver>(relaxed = true)
        every { network.isUnmetered } returns MutableStateFlow(false)
        MlWalkStateStore(walkFile(), BuildConfig.VERSION_CODE).write(
            MlWalkState(
                account = guest,
                retries = listOf(
                    RetryRecord("content://media/1", attempts = 1, dueEpochMs = System.currentTimeMillis() + 60_000L),
                    RetryRecord("content://media/2", attempts = 1, dueEpochMs = System.currentTimeMillis() + 60_000L),
                ),
            ),
        )
        scheduler = SemanticIndexingScheduler(
            context = context,
            imageEmbeddingDao = db.imageEmbeddingDao(),
            thumbnailScheduler = mockk(relaxed = true),
            photoDownloadService = mockk(relaxed = true),
            networkObserver = network,
            photoListingDao = db.photoListingDao(),
            galleryItemsProvider = Provider { mockk(relaxed = true) },
            deviceHealth = mockk(relaxed = true),
            mlWalkGate = mockk(relaxed = true),
            accountManager = Provider { mockk(relaxed = true) },
            photoTextDao = db.photoTextDao(),
            cloudVideoOriginals = mockk(relaxed = true),
        )
    }

    @After
    fun tearDown() {
        // The scheduler reads the settings store once from a background job; it must have done so before the store goes.
        runBlocking { withTimeout(5_000) { settings.subscriptionCount.first { it > 0 } } }
        InMemoryPreferencesDataStore.uninstall()
        db.close()
    }

    private suspend fun blobOf(photoKey: String): ByteArray? =
        db.imageEmbeddingDao().allEmbeddingsForUser(guest).firstOrNull { it.photoKey == photoKey }?.embedding

    @Test
    fun `the photos the last process left waiting are listed as waiting`() {
        assertEquals(setOf("content://media/1", "content://media/2"), scheduler.waitingRetryKeys(null))
    }

    @Test
    fun `skip settles a waiting photo with a tombstone keeping its reason and revision`() = runBlocking {
        scheduler.skipUnreadable(null, "content://media/1", revision = "rev-a")

        assertEquals(
            listOf(SkippedMarker("content://media/1", SourceSkipReason.UNREADABLE.code, "rev-a")),
            scheduler.observeSkippedMarkers(null).first(),
        )
        assertEquals(setOf("content://media/2"), scheduler.waitingRetryKeys(null))
    }

    @Test
    fun `skip leaves a photo the index already holds`() = runBlocking {
        db.imageEmbeddingDao().upsert(ImageEmbeddingEntity(guest, "content://media/1", vector, SEMANTIC_MODEL_VERSION, 1L))

        scheduler.skipUnreadable(null, "content://media/1")

        assertArrayEquals(vector, blobOf("content://media/1"))
    }

    @Test
    fun `try again drops the tombstone so the photo is read again`() = runBlocking {
        db.imageEmbeddingDao().upsert(
            ImageEmbeddingEntity(guest, "content://media/9", tombstone, SEMANTIC_MODEL_VERSION, 1L, skipReason = 1),
        )

        scheduler.retryUnreadable(null, "content://media/9")

        assertEquals(null, blobOf("content://media/9"))
    }

    @Test
    fun `try again leaves a photo the index already holds`() = runBlocking {
        db.imageEmbeddingDao().upsert(ImageEmbeddingEntity(guest, "content://media/8", vector, SEMANTIC_MODEL_VERSION, 1L))

        scheduler.retryUnreadable(null, "content://media/8")

        assertArrayEquals(vector, blobOf("content://media/8"))
    }

    @Test
    fun `try again on a waiting photo drops its wait`() = runBlocking {
        scheduler.retryUnreadable(null, "content://media/2")

        assertEquals(setOf("content://media/1"), scheduler.waitingRetryKeys(null))
    }
}
