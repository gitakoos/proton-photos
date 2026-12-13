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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.repository.drive.ThumbnailDecryptScheduler
import eu.akoos.photos.domain.entity.CloudPhoto
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.io.File

/** The frame a walk takes of a Drive video's original becomes its grid-sized preview, shown at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class VideoPreviewFromFrameTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val account = "acct"
    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var previews: VideoPreviewStore
    private lateinit var thumbnails: ThumbnailDecryptScheduler
    private lateinit var originals: CloudVideoOriginals

    private fun video(revision: String = "rev1") = CloudPhoto(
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

    private fun row(linkId: String, revision: String) = PhotoListingEntity(
        linkId = linkId, shareId = "share1", volumeId = "vol1", userId = account, captureTime = 1L,
        displayName = "clip.mp4", mimeType = "video/mp4", sizeBytes = 1_024L, revisionId = revision,
    )

    private fun frame() = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        previews = VideoPreviewStore(
            File(temp.root, "video_previews"),
            write = { file, bytes -> file.writeBytes(bytes) },
            read = { it.readBytes() },
        )
        thumbnails = mockk(relaxed = true)
        originals = CloudVideoOriginals(
            context, mockk(relaxed = true), db.faceScanDao(), db.imageEmbeddingDao(),
            db.photoListingDao(), previews, thumbnails,
        )
        originals.clearFrames()
    }

    @After
    fun tearDown() {
        originals.clearFrames()
        db.close()
    }

    @Test
    fun `a frame read from a video's original is kept as its grid-sized preview`() {
        originals.keepFrame(account, video(), frame(), MlWalkKind.FACES)

        val jpeg = previews.read(account, "v1", "rev1")
        assertNotNull(jpeg)
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg!!.size)
        assertEquals(512, decoded.width)
        assertEquals(288, decoded.height)
        assertTrue(jpeg.size <= 64 * 1024)
    }

    @Test
    fun `the preview is shown as the video's thumbnail as soon as it is kept`() {
        originals.keepFrame(account, video(), frame(), MlWalkKind.FACES)

        val shown = slot<ByteArray>()
        verify(exactly = 1) { thumbnails.showVideoPreview("v1", capture(shown)) }
        assertTrue(shown.captured.contentEquals(previews.read(account, "v1", "rev1")))
    }

    @Test
    fun `the walk's frame stays whole after its preview is made`() {
        val frame = frame()

        originals.keepFrame(account, video(), frame, MlWalkKind.FACES)

        assertFalse(frame.isRecycled)
        assertEquals(1920, frame.width)
        assertEquals(1080, frame.height)
    }

    @Test
    fun `a revision that has a preview is not made again by the other walk`() {
        originals.keepFrame(account, video(), frame(), MlWalkKind.FACES)

        originals.takeFrame(account, video(), MlWalkKind.SEARCH)

        verify(exactly = 1) { thumbnails.showVideoPreview("v1", any()) }
    }

    @Test
    fun `a frame kept before previews existed becomes the preview when the other walk takes it`() {
        val jpeg = ByteArrayOutputStream().use { out ->
            frame().compress(Bitmap.CompressFormat.JPEG, 90, out)
            out.toByteArray()
        }
        VideoFrameStore(File(context.cacheDir, "ml_video_frames"))
            .put(videoFrameKey(account, "v1", "rev1"), jpeg, MlWalkKind.FACES)

        assertNotNull(originals.takeFrame(account, video(), MlWalkKind.SEARCH))

        assertTrue(previews.has(account, "v1", "rev1"))
        verify(exactly = 1) { thumbnails.showVideoPreview("v1", any()) }
    }

    @Test
    fun `a preview of a video just gone from the library outlasts the next walk start`() = runBlocking {
        db.photoListingDao().insertAll(listOf(row("v2", "rev1")))
        originals.keepFrame(account, video(), frame(), MlWalkKind.FACES)

        originals.prunePreviews(account)

        assertTrue(previews.has(account, "v1", "rev1"))
    }

    @Test
    fun `a preview of an older revision goes once the library lists a new one`() = runBlocking {
        db.photoListingDao().insertAll(listOf(row("v1", "rev2")))
        originals.keepFrame(account, video("rev1"), frame(), MlWalkKind.FACES)

        originals.prunePreviews(account)

        assertFalse(previews.has(account, "v1", "rev1"))
    }

    @Test
    fun `a preview of a video the library still lists stays`() = runBlocking {
        db.photoListingDao().insertAll(listOf(row("v1", "rev1")))
        originals.keepFrame(account, video(), frame(), MlWalkKind.FACES)

        originals.prunePreviews(account)

        assertTrue(previews.has(account, "v1", "rev1"))
    }
}
