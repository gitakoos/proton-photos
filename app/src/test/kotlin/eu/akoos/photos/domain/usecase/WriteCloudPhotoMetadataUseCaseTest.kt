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
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.repository.drive.UploadXAttrMetadata
import eu.akoos.photos.domain.entity.CloudPhoto
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Orchestration + safety test for [WriteCloudPhotoMetadataUseCase]. The pipeline TRASHES the cloud
 * original, so these pin the ordering (upload before trash) and the guard that the original is trashed
 * ONLY after the new link has joined every album the original was in. The byte-level EXIF write is
 * stubbed by [RecordingExifRewriter]; the risk being tested is the ordering and the album safety, both
 * exercised against the shared [FakeDrivePhotoRepository].
 */
/** A link check that finds every link live. */
internal fun liveLinks(live: Boolean = true): CloudLinkCheck = mockk {
    io.mockk.coEvery { isLive(any(), any()) } returns live
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WriteCloudPhotoMetadataUseCaseTest {

    private val userId = UserId("test-user")

    private lateinit var context: Context
    private lateinit var cloud: FakeDrivePhotoRepository
    private lateinit var accountManager: AccountManager
    private lateinit var rewriter: RecordingExifRewriter
    private lateinit var useCase: WriteCloudPhotoMetadataUseCase
    private lateinit var labelDb: TestDatabase
    private lateinit var labels: PhotoLabelRepository
    private lateinit var carryOver: CarryOverToReplacement
    private val faces: RekeyPhotoFacesUseCase = mockk(relaxed = true)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        cloud = FakeDrivePhotoRepository()
        accountManager = mockk()
        every { accountManager.getPrimaryUserId() } returns flowOf(userId)
        rewriter = RecordingExifRewriter()
        labelDb = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        labels = PhotoLabelRepository(labelDb.photoLabelDao(), accountManager)
        carryOver = CarryOverToReplacement(cloud, noListingRow(), labels, faces, mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true))
        useCase = WriteCloudPhotoMetadataUseCase(context, cloud, accountManager, rewriter, carryOver, liveLinks())
    }

    @After
    fun tearDown() = labelDb.close()

    private fun cloudPhoto(linkId: String, captureSec: Long = 1_600_000_000L) = CloudPhoto(
        linkId = linkId,
        shareId = "share",
        volumeId = "vol1",
        captureTime = captureSec,
        displayName = "IMG_1234.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 2048L,
        thumbnailUrl = null,
        revisionId = "rev-$linkId",
    )

    private fun videoCloudPhoto(linkId: String, durationMs: Long? = null) = CloudPhoto(
        linkId = linkId,
        shareId = "share",
        volumeId = "vol1",
        captureTime = 1_600_000_000L,
        displayName = "VID_1234.mp4",
        mimeType = "video/mp4",
        sizeBytes = 8192L,
        thumbnailUrl = null,
        revisionId = "rev-$linkId",
        durationMs = durationMs,
    )

    @Test
    fun `a correction re-adds the new link to every album, keeps the name, and trashes the original`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA", "albumB"))
        val newCaptureMs = 1_700_000_000_000L

        val result = useCase(original, newCaptureMs = newCaptureMs, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        val newLinkId = cloud.uploadedLinkIds.single()

        // 1. The new link joined EVERY album the original was a member of.
        assertEquals(listOf(newLinkId), cloud.albumMembers("albumA"))
        assertEquals(listOf(newLinkId), cloud.albumMembers("albumB"))

        // 2. uploadFile ran before deleteFiles, and the original was trashed on full success.
        assertTrue(
            "upload must precede trash",
            cloud.callLog.indexOf("UPLOAD") < cloud.callLog.indexOf("DELETE"),
        )
        assertTrue("original must be trashed", cloud.photos.value.none { it.linkId == "orig" })

        // 4. The chosen capture time reached the uploaded item, and the name was preserved.
        assertEquals(newCaptureMs, cloud.uploadedItems.single().dateTaken)
        assertEquals("IMG_1234.jpg", cloud.uploadedItems.single().displayName)
    }

    @Test
    fun `a failed album re-add leaves the original in place and reports failure`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA"))
        cloud.failAddPhotosOnce = true

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        // Safety invariant 2: any album re-add miss means the original stays put.
        assertTrue("must report failure", result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertTrue("original must NOT be trashed", cloud.photos.value.any { it.linkId == "orig" })
        assertFalse("deleteFiles must never run", cloud.callLog.contains("DELETE"))
        assertTrue("membership must not have landed", cloud.albumMembers("albumA").isEmpty())
        // The upload itself still happened (a recoverable duplicate is acceptable).
        assertEquals(1, cloud.uploadedItems.size)
    }

    @Test
    fun `a completed correction moves the original's labels to the new link`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        labels.setLabels("orig", listOf("Beach", "family"))

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        val newLinkId = cloud.uploadedLinkIds.single()
        assertEquals(listOf("Beach", "family"), labelDb.photoLabelDao().labelsOfPhoto(userId.id, newLinkId).map { it.label })
        assertTrue(labelDb.photoLabelDao().labelsOfPhoto(userId.id, "orig").isEmpty())
    }

    @Test
    fun `a completed correction keeps a favourite and moves the faces to the new copy`() = runTest {
        val original = cloudPhoto("orig").copy(tags = setOf(0))
        cloud.add(original)

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        val newLinkId = cloud.uploadedLinkIds.single()
        assertEquals(listOf(newLinkId to true), cloud.favoriteCalls)
        coVerify { faces.invoke(userId.id, "orig", newLinkId, any()) }
    }

    @Test
    fun `a correction of a photo that was no favourite sets none`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)

        useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertTrue(cloud.favoriteCalls.isEmpty())
    }

    @Test
    fun `a correction that keeps the original keeps its labels on it`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA"))
        cloud.failAddPhotosOnce = true
        labels.setLabels("orig", listOf("Beach"))

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertTrue(result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertEquals(listOf("Beach"), labelDb.photoLabelDao().labelsOfPhoto(userId.id, "orig").map { it.label })
    }

    @Test
    fun `a transient upload failure is flagged transient`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        // A network-level upload blip (IOException) is exactly the case a retry can clear.
        cloud.uploadErrorOnce = java.io.IOException("connection reset")

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertTrue("must report failure", result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertTrue(
            "a network blip must be flagged transient",
            (result as WriteCloudPhotoMetadataUseCase.Result.Failed).transient,
        )
    }

    @Test
    fun `a permanent upload failure is not flagged transient`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        // failUploadOnce throws an IllegalStateException: no network signal, so it stays permanent.
        cloud.failUploadOnce = true

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertTrue("must report failure", result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertFalse(
            "a non-network failure stays permanent",
            (result as WriteCloudPhotoMetadataUseCase.Result.Failed).transient,
        )
    }

    @Test
    fun `an unverifiable album enumeration aborts before upload and never trashes`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA"))
        cloud.failVerifiedAlbumIdsOnce = true

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        // The album set could not be verified complete, so the save fails BEFORE any upload and the
        // original is left completely untouched: a partial album read can never silently drop the photo.
        assertTrue("must report failure", result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertTrue("nothing may be uploaded", cloud.uploadedItems.isEmpty())
        assertFalse("deleteFiles must never run", cloud.callLog.contains("DELETE"))
        assertTrue("original must survive", cloud.photos.value.any { it.linkId == "orig" })
    }

    @Test
    fun `a removed place left in the file fails the edit and keeps the original`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        rewriter.failWith = PlaceLeftInFileException("the removed place could not be taken out of the file")

        val result = useCase(original, newCaptureMs = null, location = LocationEdit.Clear)

        assertTrue("must report failure", result is WriteCloudPhotoMetadataUseCase.Result.Failed)
        assertFalse((result as WriteCloudPhotoMetadataUseCase.Result.Failed).transient)
        assertTrue("nothing may be uploaded", cloud.uploadedItems.isEmpty())
        assertTrue("original must survive", cloud.photos.value.any { it.linkId == "orig" })
    }

    @Test
    fun `a photo in no album is corrected and trashed`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)

        val result = useCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        assertEquals(1, cloud.uploadedItems.size)
        assertTrue("original must be trashed", cloud.photos.value.none { it.linkId == "orig" })
        assertTrue(cloud.callLog.contains("DELETE"))
    }

    @Test
    fun `no date and an unchanged place does nothing`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)

        val result = useCase(original, newCaptureMs = null, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.NothingToDo, result)
        assertTrue("nothing may be uploaded or trashed", cloud.callLog.isEmpty())
        assertTrue(cloud.photos.value.any { it.linkId == "orig" })
    }

    @Test
    fun `a place-only edit keeps the original capture time and passes the edit to the rewriter`() = runTest {
        val original = cloudPhoto("orig", captureSec = 1_600_000_000L)
        cloud.add(original)
        val place = LocationEdit.Set(47.5, 19.05)

        val result = useCase(original, newCaptureMs = null, location = place)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        val call = rewriter.calls.single()
        assertNull("date tags must not be rewritten on a place-only edit", call.writeCaptureMs)
        assertEquals("the xAttr keeps the original capture time", 1_600_000_000_000L, call.xAttrCaptureMs)
        assertEquals(place, call.location)
        // The upload item inherits the original capture time so the copy sorts where the original did.
        assertEquals(1_600_000_000_000L, cloud.uploadedItems.single().dateTaken)
    }

    @Test
    fun `a text-only edit rewrites the working file, uploads, and trashes the original`() = runTest {
        val original = cloudPhoto("orig", captureSec = 1_600_000_000L)
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA"))

        val result = useCase(
            original,
            newCaptureMs = null,
            location = LocationEdit.Unchanged,
            artist = "Ansel Adams",
        )

        // A text-only edit is NOT NothingToDo: the working file is rewritten and the corrected copy uploaded.
        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        val call = rewriter.calls.single()
        assertNull("date tags must not be rewritten on a text-only edit", call.writeCaptureMs)
        assertEquals(LocationEdit.Unchanged, call.location)
        assertEquals("the artist reaches the rewriter", "Ansel Adams", call.artist)
        assertNull("an untouched tag is left null", call.description)
        assertNull("an untouched tag is left null", call.copyright)
        // The original capture time is inherited so the corrected copy sorts where the original did.
        assertEquals("the xAttr keeps the original capture time", 1_600_000_000_000L, call.xAttrCaptureMs)
        assertEquals(1_600_000_000_000L, cloud.uploadedItems.single().dateTaken)

        // Trash safety is unchanged: the new link joined the album, upload precedes trash, original gone.
        assertEquals(listOf(cloud.uploadedLinkIds.single()), cloud.albumMembers("albumA"))
        assertTrue(
            "upload must precede trash",
            cloud.callLog.indexOf("UPLOAD") < cloud.callLog.indexOf("DELETE"),
        )
        assertTrue("original must be trashed", cloud.photos.value.none { it.linkId == "orig" })
    }

    @Test
    fun `a resume with a recorded new link skips upload, re-adds only the not-yet-joined albums, and trashes the original`() = runTest {
        val original = cloudPhoto("orig")
        cloud.add(original)
        // The original is in two albums; a prior run already uploaded the corrected copy and joined it
        // to albumA before the process was killed, so only albumB still needs the new link.
        cloud.albumIdsByPhoto = mapOf(
            "orig" to setOf("albumA", "albumB"),
            "existing-new-link" to setOf("albumA"),
        )

        val result = useCase(
            original,
            newCaptureMs = 1_700_000_000_000L,
            location = LocationEdit.Unchanged,
            resumeUploadedLinkId = "existing-new-link",
        )

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        // A resume never re-uploads: the corrected copy already exists.
        assertTrue("a resume must not download or rewrite", rewriter.calls.isEmpty())
        assertTrue("a resume must not upload a second copy", cloud.uploadedItems.isEmpty())
        assertTrue(cloud.uploadedLinkIds.isEmpty())
        // Only the album the new link had NOT yet joined is re-added; the already-joined one is skipped.
        assertEquals(listOf("existing-new-link"), cloud.albumMembers("albumB"))
        assertTrue("an already-joined album is not re-added", cloud.albumMembers("albumA").isEmpty())
        assertTrue(cloud.callLog.contains("ADD:albumB"))
        assertFalse("albumA must not be re-added", cloud.callLog.contains("ADD:albumA"))
        // The original is trashed once the remaining album has joined.
        assertTrue("original must be trashed", cloud.photos.value.none { it.linkId == "orig" })
        assertTrue(cloud.callLog.contains("DELETE"))
    }

    @Test
    fun `a video date correction writes the new date and carries the real duration and dimensions`() = runTest {
        val original = videoCloudPhoto("orig")
        cloud.add(original)
        cloud.albumIdsByPhoto = mapOf("orig" to setOf("albumA"))
        // The rewriter reports the video's real stream dims + duration (its xAttr video branch), which the
        // use case must thread onto the upload item so the replaced copy is not a 0x0 / no-duration video.
        val videoRewriter = RecordingExifRewriter(
            UploadXAttrMetadata(displayWidth = 1920, displayHeight = 1080, durationMillis = 5_000L),
        )
        val videoUseCase = WriteCloudPhotoMetadataUseCase(context, cloud, accountManager, videoRewriter, carryOver, liveLinks())
        val newCaptureMs = 1_700_000_000_000L

        val result = videoUseCase(original, newCaptureMs = newCaptureMs, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        // The video's date is handed to the rewriter to stamp into the working file (its mvhd).
        val call = videoRewriter.calls.single()
        assertEquals("video/mp4", call.mimeType)
        assertEquals(newCaptureMs, call.writeCaptureMs)
        // The uploaded item carries the corrected date and the real duration + dimensions.
        val item = cloud.uploadedItems.single()
        assertEquals(newCaptureMs, item.dateTaken)
        assertEquals(5_000L, item.duration)
        assertEquals(1920, item.width)
        assertEquals(1080, item.height)
        // Trash safety is unchanged for a video: album re-added, upload precedes trash, original gone.
        assertEquals(listOf(cloud.uploadedLinkIds.single()), cloud.albumMembers("albumA"))
        assertTrue(
            "upload must precede trash",
            cloud.callLog.indexOf("UPLOAD") < cloud.callLog.indexOf("DELETE"),
        )
        assertTrue("original must be trashed", cloud.photos.value.none { it.linkId == "orig" })
    }

    @Test
    fun `a video whose container could not be probed falls back to the known cloud duration`() = runTest {
        val original = videoCloudPhoto("orig", durationMs = 12_000L)
        cloud.add(original)
        // The rewriter's xAttr carries no duration (the probe found none), so the item duration falls back
        // to the video's already-known cloud duration rather than landing at 0.
        val videoRewriter = RecordingExifRewriter(UploadXAttrMetadata(displayWidth = 1280, displayHeight = 720))
        val videoUseCase = WriteCloudPhotoMetadataUseCase(context, cloud, accountManager, videoRewriter, carryOver, liveLinks())

        val result = videoUseCase(original, newCaptureMs = 1_700_000_000_000L, location = LocationEdit.Unchanged)

        assertEquals(WriteCloudPhotoMetadataUseCase.Result.Success, result)
        assertEquals("the known cloud duration is the fallback", 12_000L, cloud.uploadedItems.single().duration)
    }

    /** Records the arguments each rewrite receives and returns a canned xAttr, so the orchestration is
     *  exercised without a real Android EXIF write. */
    private class RecordingExifRewriter(
        private val result: UploadXAttrMetadata = UploadXAttrMetadata(displayWidth = 4000, displayHeight = 3000),
    ) : CloudPhotoExifRewriter {

        var failWith: Exception? = null

        data class Call(
            val mimeType: String,
            val writeCaptureMs: Long?,
            val xAttrCaptureMs: Long,
            val location: LocationEdit,
            val description: String?,
            val artist: String?,
            val copyright: String?,
        )

        val calls = mutableListOf<Call>()

        override fun rewrite(
            file: File,
            mimeType: String,
            writeCaptureMs: Long?,
            xAttrCaptureMs: Long,
            location: LocationEdit,
            description: String?,
            artist: String?,
            copyright: String?,
        ): UploadXAttrMetadata {
            calls += Call(mimeType, writeCaptureMs, xAttrCaptureMs, location, description, artist, copyright)
            failWith?.let { throw it }
            return result
        }

        override fun xAttrFor(
            uri: String,
            mimeType: String,
            xAttrCaptureMs: Long,
            location: LocationEdit,
        ): UploadXAttrMetadata = result
    }
}
