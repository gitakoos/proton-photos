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

package eu.akoos.photos.data.ml

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.entity.FaceScanEntity
import eu.akoos.photos.data.db.entity.ImageEmbeddingEntity
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.util.SourceSkipReason
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A Drive video one walk settled for good at a revision is settled the same way by the other walk, read
 *  from either table, without the other downloading it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedVideoSkipTest {

    private val account = "acct"
    private lateinit var db: AppDatabase
    private lateinit var originals: CloudVideoOriginals

    private fun video(revision: String) = CloudPhoto(
        linkId = "v1",
        shareId = "share1",
        volumeId = "vol1",
        captureTime = 1_700_000_000L,
        displayName = "clip.mp4",
        mimeType = "video/mp4",
        sizeBytes = 1_024L,
        thumbnailUrl = null,
        revisionId = revision,
    )

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(app, AppDatabase::class.java).allowMainThreadQueries().build()
        originals = CloudVideoOriginals(
            app, mockk(relaxed = true), db.faceScanDao(), db.imageEmbeddingDao(),
            db.photoListingDao(), mockk(relaxed = true), mockk(relaxed = true),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `the search walk reuses the face walk's too large`() = runBlocking {
        db.faceScanDao().upsert(
            listOf(FaceScanEntity(account, "v1", skipped = true, skipReason = SourceSkipReason.TOO_LARGE.code, skipRevision = "rev1")),
        )

        assertEquals(SourceSkipReason.TOO_LARGE, originals.lastingSkip(account, video("rev1")))
    }

    @Test
    fun `the face walk reuses the search walk's no picture`() = runBlocking {
        db.imageEmbeddingDao().upsert(
            ImageEmbeddingEntity(
                account, "v1", ByteArray(2048), 2, 1L, skipReason = SourceSkipReason.NO_PICTURE.code, skipRevision = "rev1",
            ),
        )

        assertEquals(SourceSkipReason.NO_PICTURE, originals.lastingSkip(account, video("rev1")))
    }

    @Test
    fun `a new revision is read again`() = runBlocking {
        db.faceScanDao().upsert(
            listOf(FaceScanEntity(account, "v1", skipped = true, skipReason = SourceSkipReason.TOO_LARGE.code, skipRevision = "rev1")),
        )

        assertNull(originals.lastingSkip(account, video("rev2")))
    }

    @Test
    fun `another account's skip is not reused`() = runBlocking {
        db.faceScanDao().upsert(
            listOf(FaceScanEntity("other", "v1", skipped = true, skipReason = SourceSkipReason.TOO_LARGE.code, skipRevision = "rev1")),
        )

        assertNull(originals.lastingSkip(account, video("rev1")))
    }
}
