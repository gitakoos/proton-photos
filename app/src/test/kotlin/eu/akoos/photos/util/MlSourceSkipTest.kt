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

package eu.akoos.photos.util

import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * How a photo the ML walks could not read is settled: a Drive video with no thumbnail falls back to a
 * frame of its original, and what that gives decides whether the photo is skipped for good (with the
 * reason the list shows) or waits for another try.
 */
class MlSourceSkipTest {

    private val mib = 1024L * 1024L

    private fun cloud(linkId: String, mimeType: String = "video/mp4", revisionId: String = "rev1") = CloudPhoto(
        linkId = linkId,
        shareId = "share1",
        volumeId = "vol1",
        captureTime = 1_700_000_000L,
        displayName = "clip.mp4",
        mimeType = mimeType,
        sizeBytes = 1_024L,
        thumbnailUrl = null,
        revisionId = revisionId,
    )

    private fun local(uri: String) = LocalMediaItem(
        uri = uri,
        dateTaken = 1_700_000_000_000L,
        displayName = "clip.mp4",
        mimeType = "video/mp4",
        sizeBytes = 1_000,
        bucketName = "Camera",
    )

    @Test
    fun `a video with a thumbnail in Drive keeps waiting for another try`() {
        assertEquals(VideoOriginalPlan.WAIT, videoOriginalPlan(VideoThumbnailProbe.HAS_THUMBNAIL, 10 * mib))
    }

    @Test
    fun `no answer about the thumbnail keeps the video waiting`() {
        assertEquals(VideoOriginalPlan.WAIT, videoOriginalPlan(VideoThumbnailProbe.UNKNOWN, 10 * mib))
    }

    @Test
    fun `a video with no thumbnail and an unknown size keeps waiting`() {
        assertEquals(VideoOriginalPlan.WAIT, videoOriginalPlan(VideoThumbnailProbe.NO_THUMBNAIL, null))
    }

    @Test
    fun `a video with no thumbnail and a zero size keeps waiting`() {
        assertEquals(VideoOriginalPlan.WAIT, videoOriginalPlan(VideoThumbnailProbe.NO_THUMBNAIL, 0L))
    }

    @Test
    fun `a video with no thumbnail of exactly 500 MB fetches its original`() {
        assertEquals(VideoOriginalPlan.FETCH, videoOriginalPlan(VideoThumbnailProbe.NO_THUMBNAIL, 500 * mib))
    }

    @Test
    fun `a one byte video with no thumbnail fetches its original`() {
        assertEquals(VideoOriginalPlan.FETCH, videoOriginalPlan(VideoThumbnailProbe.NO_THUMBNAIL, 1L))
    }

    @Test
    fun `a video with no thumbnail over 500 MB is too large`() {
        assertEquals(VideoOriginalPlan.TOO_LARGE, videoOriginalPlan(VideoThumbnailProbe.NO_THUMBNAIL, 500 * mib + 1))
    }

    @Test
    fun `an original giving no frame is skipped for good as having no picture`() {
        assertEquals(
            SourceMiss.PERMANENT to SourceSkipReason.NO_PICTURE,
            sourceMissForVideoFrame(VideoFrameGrab.NoFrame, fileReadable = true),
        )
    }

    @Test
    fun `an original the decoder will not open is skipped for good as undecodable`() {
        assertEquals(
            SourceMiss.PERMANENT to SourceSkipReason.UNDECODABLE,
            sourceMissForVideoFrame(VideoFrameGrab.Unopenable, fileReadable = true),
        )
    }

    @Test
    fun `an original that did not arrive readable waits for another try`() {
        assertEquals(SourceMiss.TRANSIENT to null, sourceMissForVideoFrame(VideoFrameGrab.Unopenable, fileReadable = false))
    }

    @Test
    fun `a network failure on the download stays transient`() {
        assertEquals(SourceMiss.TRANSIENT, sourceMissForDownloadFailure(java.io.IOException("reset")))
    }

    @Test
    fun `the reason noted by the load wins when the photo is settled`() {
        assertEquals(SourceSkipReason.TOO_LARGE, settledSkipReason(SourceSkipReason.TOO_LARGE, loadTimedOut = true))
    }

    @Test
    fun `a settled photo whose load wedged reads as undecodable`() {
        assertEquals(SourceSkipReason.UNDECODABLE, settledSkipReason(null, loadTimedOut = true))
    }

    @Test
    fun `a settled photo with no noted reason reads as unreadable`() {
        assertEquals(SourceSkipReason.UNREADABLE, settledSkipReason(null, loadTimedOut = false))
    }

    @Test
    fun `a stored code maps back to its reason`() {
        assertEquals(SourceSkipReason.NO_PICTURE, SourceSkipReason.fromCode(1))
        assertEquals(SourceSkipReason.TOO_LARGE, SourceSkipReason.fromCode(2))
        assertEquals(SourceSkipReason.UNDECODABLE, SourceSkipReason.fromCode(3))
        assertEquals(SourceSkipReason.UNREADABLE, SourceSkipReason.fromCode(4))
    }

    @Test
    fun `a missing or unknown code reads as unreadable`() {
        assertEquals(SourceSkipReason.UNREADABLE, SourceSkipReason.fromCode(null))
        assertEquals(SourceSkipReason.UNREADABLE, SourceSkipReason.fromCode(99))
    }

    @Test
    fun `a miss note keeps the known skip reason when a later step knows none`() {
        val note = SourceMissNote()
        note.giveUp(SourceMiss.PERMANENT, SourceSkipReason.NO_PICTURE)

        note.giveUp(SourceMiss.TRANSIENT)

        assertEquals(SourceMiss.TRANSIENT, note.reason)
        assertEquals(SourceSkipReason.NO_PICTURE, note.skip)
    }

    @Test
    fun `a fresh miss note has no skip reason`() {
        assertNull(SourceMissNote().skip)
    }

    @Test
    fun `a skipped photo whose Drive revision changed is reopened`() {
        val markers = listOf(SkippedMarker("v1", SourceSkipReason.NO_PICTURE.code, "rev1"))

        assertEquals(listOf("v1"), skippedPhotosToRetry(markers, mapOf("v1" to "rev2"), emptySet()))
    }

    @Test
    fun `a skipped photo on the same revision stays skipped`() {
        val markers = listOf(SkippedMarker("v1", SourceSkipReason.NO_PICTURE.code, "rev1"))

        assertEquals(emptyList<String>(), skippedPhotosToRetry(markers, mapOf("v1" to "rev1"), setOf("v1")))
    }

    @Test
    fun `a Drive video skipped before reasons were kept is reopened and a photo is not`() {
        val markers = listOf(SkippedMarker("v1", null, null), SkippedMarker("p1", null, null))

        assertEquals(listOf("v1"), skippedPhotosToRetry(markers, mapOf("v1" to "rev1", "p1" to "rev1"), setOf("v1")))
    }

    @Test
    fun `a skipped photo no longer in the library is left alone`() {
        val markers = listOf(SkippedMarker("gone", SourceSkipReason.UNREADABLE.code, "rev1"))

        assertEquals(emptyList<String>(), skippedPhotosToRetry(markers, emptyMap(), emptySet()))
    }

    @Test
    fun `revisions come from the Drive part of each item`() {
        val video = GalleryItem.CloudOnly(cloud("v1", revisionId = "rev-v"))
        val photo = GalleryItem.Synced(cloud("p1", mimeType = "image/jpeg", revisionId = "rev-p"), local("content://media/1"))
        val deviceOnly = GalleryItem.LocalOnly(local("content://media/2"))

        assertEquals(mapOf("v1" to "rev-v", "p1" to "rev-p"), cloudRevisions(listOf(video, photo, deviceOnly)))
    }

    @Test
    fun `only Drive videos count as video keys`() {
        val video = GalleryItem.CloudOnly(cloud("v1"))
        val photo = GalleryItem.CloudOnly(cloud("p1", mimeType = "image/jpeg"))
        val deviceVideo = GalleryItem.LocalOnly(local("content://media/2"))

        assertEquals(setOf("v1"), cloudVideoKeys(listOf(video, photo, deviceVideo)))
    }

    @Test
    fun `a blank revision counts as none`() {
        assertNull(cloudRevisionOf(GalleryItem.CloudOnly(cloud("v1", revisionId = ""))))
    }

    @Test
    fun `a video the other walk found too large is settled the same way for that revision`() {
        val markers = listOf(SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, "rev1"))

        assertEquals(SourceSkipReason.TOO_LARGE, lastingVideoSkip(markers, "rev1"))
    }

    @Test
    fun `a video with no picture or undecodable is settled the same way`() {
        val noPicture = listOf(SkippedMarker("v1", SourceSkipReason.NO_PICTURE.code, "rev1"))
        val undecodable = listOf(SkippedMarker("v1", SourceSkipReason.UNDECODABLE.code, "rev1"))

        assertEquals(SourceSkipReason.NO_PICTURE, lastingVideoSkip(noPicture, "rev1"))
        assertEquals(SourceSkipReason.UNDECODABLE, lastingVideoSkip(undecodable, "rev1"))
    }

    @Test
    fun `a skip of an older revision is not reused`() {
        val markers = listOf(SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, "rev1"))

        assertNull(lastingVideoSkip(markers, "rev2"))
    }

    @Test
    fun `a skip for a reason that may pass is not reused`() {
        val markers = listOf(
            SkippedMarker("v1", SourceSkipReason.UNREADABLE.code, "rev1"),
            SkippedMarker("v1", null, "rev1"),
        )

        assertNull(lastingVideoSkip(markers, "rev1"))
    }

    @Test
    fun `no revision to compare reuses nothing`() {
        val markers = listOf(SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, null))

        assertNull(lastingVideoSkip(markers, null))
        assertNull(lastingVideoSkip(markers, ""))
    }

    @Test
    fun `the cache takes an original with 256 MB to spare`() {
        assertTrue(cacheHasRoomFor(100 * mib, 356 * mib))
    }

    @Test
    fun `the cache refuses an original that would leave less than 256 MB`() {
        assertFalse(cacheHasRoomFor(100 * mib, 356 * mib - 1))
    }

    @Test
    fun `a small original gets the usual timeout`() {
        assertEquals(120_000L, videoOriginalDownloadTimeoutMs(1 * mib, 120_000L))
    }

    @Test
    fun `a large original gets time for a slow connection`() {
        assertEquals(400_000L, videoOriginalDownloadTimeoutMs(200 * mib, 120_000L))
    }

    @Test
    fun `the download timeout never passes twenty minutes`() {
        assertEquals(1_200_000L, videoOriginalDownloadTimeoutMs(5_000 * mib, 120_000L))
    }

    @Test
    fun `the original route's line names Drive's answer, the size, the plan and a frame`() {
        val line = videoOriginalOutcome(VideoThumbnailProbe.NO_THUMBNAIL, 7_340_032L, VideoOriginalPlan.FETCH, gotFrame = true, SourceMissNote())

        assertEquals("thumbnail NO_THUMBNAIL, size 7340032, plan FETCH, frame", line)
    }

    @Test
    fun `the original route's line names why a video still waits`() {
        val miss = SourceMissNote().apply { giveUp(SourceMiss.TRANSIENT) }

        val line = videoOriginalOutcome(VideoThumbnailProbe.UNKNOWN, null, VideoOriginalPlan.WAIT, gotFrame = false, miss)

        assertEquals("thumbnail UNKNOWN, size unknown, plan WAIT, TRANSIENT (OTHER)", line)
    }

    @Test
    fun `the original route's line names the reason a video is settled with`() {
        val miss = SourceMissNote().apply { giveUp(SourceMiss.PERMANENT, SourceSkipReason.TOO_LARGE) }

        val line = videoOriginalOutcome(VideoThumbnailProbe.NO_THUMBNAIL, 600L, VideoOriginalPlan.TOO_LARGE, gotFrame = false, miss)

        assertEquals("thumbnail NO_THUMBNAIL, size 600, plan TOO_LARGE, PERMANENT (TOO_LARGE)", line)
    }

    @Test
    fun `the original route's line names a wait on the connection`() {
        val miss = SourceMissNote().apply { giveUp(SourceMiss.TRANSIENT, cause = RetryCause.CONNECTION) }

        val line = videoOriginalOutcome(VideoThumbnailProbe.UNKNOWN, null, VideoOriginalPlan.WAIT, gotFrame = false, miss)

        assertEquals("thumbnail UNKNOWN, size unknown, plan WAIT, TRANSIENT (CONNECTION)", line)
    }
}
