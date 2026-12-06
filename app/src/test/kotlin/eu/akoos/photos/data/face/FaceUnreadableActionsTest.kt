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

package eu.akoos.photos.data.face

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.BuildConfig
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.entity.FaceScanEntity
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
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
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
 * Skip and Try again on the list of files the face scan could not read, for the guest's device photos:
 * Skip settles a waiting photo for good with a reason the list can show, Try again makes a skipped one
 * pending again, and the waiting photos are the ones the last process saved.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FaceUnreadableActionsTest {

    @get:Rule
    val files = TemporaryFolder()

    private val guest = PhotoLocationEntity.LOCAL_USER
    private lateinit var db: AppDatabase
    private lateinit var scheduler: FaceIndexingScheduler

    private fun walkFile() = File(File(files.root, "ml_state"), "face_walk.bin")

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val context = mockk<Context>(relaxed = true)
        every { context.filesDir } returns files.root
        every { context.applicationContext } returns context
        InMemoryPreferencesDataStore.install(context, InMemoryPreferencesDataStore())
        val network = mockk<NetworkObserver>(relaxed = true)
        every { network.isUnmetered } returns MutableStateFlow(false)
        MlWalkStateStore(walkFile(), BuildConfig.VERSION_CODE).write(
            MlWalkState(
                account = guest,
                retries = listOf(
                    RetryRecord("content://media/1", attempts = 2, dueEpochMs = System.currentTimeMillis() + 60_000L),
                    RetryRecord("content://media/2", attempts = 1, dueEpochMs = System.currentTimeMillis() + 60_000L),
                ),
            ),
        )
        scheduler = FaceIndexingScheduler(
            context = context,
            faceDao = db.faceDao(),
            faceScanDao = db.faceScanDao(),
            personDao = db.personDao(),
            personManualPhotoDao = db.personManualPhotoDao(),
            notPersonDao = db.notPersonDao(),
            photoListingDao = db.photoListingDao(),
            thumbnailScheduler = mockk(relaxed = true),
            photoDownloadService = mockk(relaxed = true),
            networkObserver = network,
            galleryItemsProvider = Provider { mockk(relaxed = true) },
            clusterFacesUseCase = mockk(relaxed = true),
            autoMergePeople = mockk(relaxed = true),
            migrateGuestFaceData = mockk(relaxed = true),
            rekeyPhotoFaces = mockk(relaxed = true),
            deviceHealth = mockk(relaxed = true),
            mlWalkGate = mockk(relaxed = true),
            appDatabase = db,
            accountManager = Provider { mockk(relaxed = true) },
            cloudVideoOriginals = mockk(relaxed = true),
        )
    }

    @After
    fun tearDown() {
        runBlocking { scheduler.stopForTest() }
        InMemoryPreferencesDataStore.uninstall()
        db.close()
    }

    @Test
    fun `the photos the last process left waiting are listed as waiting`() = runBlocking {
        assertEquals(setOf("content://media/1", "content://media/2"), scheduler.waitingRetryKeys(null))
    }

    @Test
    fun `skip settles a waiting photo for good as could not be read`() = runBlocking {
        scheduler.skipUnreadable(null, "content://media/1")

        assertEquals(
            listOf(SkippedMarker("content://media/1", SourceSkipReason.UNREADABLE.code, null)),
            db.faceScanDao().skippedMarkers(guest),
        )
        assertEquals(setOf("content://media/2"), scheduler.waitingRetryKeys(null))
    }

    @Test
    fun `a skipped Drive photo keeps its revision so a new one is read again`() = runBlocking {
        scheduler.skipUnreadable(null, "link-1", revision = "rev-a")

        assertEquals(listOf(SkippedMarker("link-1", SourceSkipReason.UNREADABLE.code, "rev-a")), db.faceScanDao().skippedMarkers(guest))
    }

    @Test
    fun `a skipped photo stays off the waiting list in the next process`() = runBlocking {
        scheduler.skipUnreadable(null, "content://media/1")

        val saved = MlWalkStateStore(walkFile(), BuildConfig.VERSION_CODE).read(guest)

        assertEquals(listOf("content://media/2"), saved?.retries?.map { it.key })
    }

    @Test
    fun `skip leaves the marker of a photo the scan has read`() = runBlocking {
        db.faceScanDao().upsert(listOf(FaceScanEntity(guest, "content://media/1")))

        scheduler.skipUnreadable(null, "content://media/1")

        assertEquals(emptyList<SkippedMarker>(), db.faceScanDao().skippedMarkers(guest))
        assertEquals(true, db.faceScanDao().isScanned(guest, "content://media/1"))
    }

    @Test
    fun `try again makes a skipped photo pending again`() = runBlocking {
        db.faceScanDao().upsert(
            listOf(FaceScanEntity(guest, "content://media/9", skipped = true, skipReason = SourceSkipReason.NO_PICTURE.code)),
        )

        assertTrue(scheduler.retryUnreadable(null, "content://media/9"))

        assertEquals(emptyList<SkippedMarker>(), db.faceScanDao().skippedMarkers(guest))
        assertEquals(false, db.faceScanDao().isScanned(guest, "content://media/9"))
    }

    @Test
    fun `try again leaves a photo that was read alone`() = runBlocking {
        db.faceScanDao().upsert(listOf(FaceScanEntity(guest, "content://media/8")))

        scheduler.retryUnreadable(null, "content://media/8")

        assertEquals(true, db.faceScanDao().isScanned(guest, "content://media/8"))
    }

    @Test
    fun `try again on a waiting photo drops its wait`() = runBlocking {
        scheduler.retryUnreadable(null, "content://media/2")

        assertEquals(setOf("content://media/1"), scheduler.waitingRetryKeys(null))
    }
}
