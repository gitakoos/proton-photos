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

package eu.akoos.photos.presentation.settings

import eu.akoos.photos.data.face.FaceIndexingState
import eu.akoos.photos.data.semantic.SemanticIndexingProgress
import eu.akoos.photos.data.semantic.SemanticIndexingState
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.util.HealthBlockReason
import eu.akoos.photos.util.RetryCause
import eu.akoos.photos.util.SkippedMarker
import eu.akoos.photos.util.SourceSkipReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * The face card's waiting line, and the list of files the face scan or the search index could not read:
 * which files it holds, in what order, with which reason and state, one row per file for both walks.
 */
class UnreadableFilesTest {

    private fun ui(state: FaceIndexingState, indexed: Int = 90, total: Int = 100, waitingRetry: Int = 3) =
        FaceIndexingUi(state, indexed, total, HealthBlockReason.NONE, actionEnabled = true, waitingRetry = waitingRetry)

    private fun cloud(linkId: String, name: String) = CloudPhoto(
        linkId = linkId,
        shareId = "share1",
        volumeId = "vol1",
        captureTime = 1_700_000_000L,
        displayName = name,
        mimeType = "video/mp4",
        sizeBytes = 1_024L,
        thumbnailUrl = null,
        revisionId = "rev1",
    )

    private fun local(uri: String, name: String) = LocalMediaItem(
        uri = uri,
        dateTaken = 1_700_000_000_000L,
        displayName = name,
        mimeType = "image/jpeg",
        sizeBytes = 1_000,
        bucketName = "Camera",
    )

    private val video = GalleryItem.CloudOnly(cloud("v1", "clip.mp4"))
    private val photo = GalleryItem.LocalOnly(local("content://media/2", "IMG_2.jpg"))
    private val synced = GalleryItem.Synced(cloud("s3", "IMG_3.jpg"), local("content://media/3", "IMG_3.jpg"))

    @Test
    fun `an idle scan with photos waiting for another try says so`() {
        assertTrue(faceScanWaitsForRetry(ui(FaceIndexingState.Idle)))
    }

    @Test
    fun `a bulk running scan shows its usual progress`() {
        assertFalse(faceScanWaitsForRetry(ui(FaceIndexingState.Running, indexed = 0, total = 100)))
    }

    @Test
    fun `a running scan over a small remainder says photos wait for another try`() {
        assertTrue(faceScanWaitsForRetry(ui(FaceIndexingState.Running, indexed = 97, total = 100)))
    }

    @Test
    fun `a running grouping shows its own progress`() {
        val grouping = ui(FaceIndexingState.Running, indexed = 97, total = 100).copy(grouping = true)

        assertFalse(faceScanWaitsForRetry(grouping))
    }

    @Test
    fun `a finished scan shows no waiting line`() {
        assertFalse(faceScanWaitsForRetry(ui(FaceIndexingState.Done, indexed = 100, total = 100)))
    }

    @Test
    fun `a paused scan shows its paused row`() {
        assertFalse(faceScanWaitsForRetry(ui(FaceIndexingState.Paused)))
    }

    @Test
    fun `an idle scan with nothing waiting reads as finished`() {
        assertFalse(faceScanWaitsForRetry(ui(FaceIndexingState.Idle, waitingRetry = 0)))
    }

    @Test
    fun `an idle scan with an empty library shows no waiting line`() {
        assertFalse(faceScanWaitsForRetry(ui(FaceIndexingState.Idle, indexed = 0, total = 0)))
    }

    @Test
    fun `nothing skipped and nothing waiting is an empty list`() {
        assertEquals(emptyList<UnreadableFileUi>(), unreadableFiles(listOf(video, photo), emptyList(), emptyMap()))
    }

    @Test
    fun `files are listed in library order`() {
        val skipped = listOf(SkippedMarker("content://media/2", SourceSkipReason.UNDECODABLE.code, null))

        val files = unreadableFiles(listOf(video, photo, synced), skipped, mapOf("s3" to RetryCause.OTHER, "v1" to RetryCause.OTHER))

        assertEquals(listOf("v1", "content://media/2", "s3"), files.map { it.photoKey })
    }

    @Test
    fun `a skipped video keeps the reason its marker holds`() {
        val skipped = listOf(SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, "rev1"))

        val file = unreadableFiles(listOf(video), skipped, emptyMap()).single()

        assertEquals(UnreadableReason.TOO_LARGE, file.reason)
        assertFalse(file.waiting)
        assertEquals("clip.mp4", file.name)
    }

    @Test
    fun `a skipped photo with no stored reason reads as could not be read`() {
        val skipped = listOf(SkippedMarker("content://media/2", null, null))

        assertEquals(UnreadableReason.UNREADABLE, unreadableFiles(listOf(photo), skipped, emptyMap()).single().reason)
    }

    @Test
    fun `a photo whose last try failed on the connection waits for the connection`() {
        val file = unreadableFiles(listOf(synced), emptyList(), mapOf("s3" to RetryCause.CONNECTION)).single()

        assertEquals(UnreadableReason.WAITS_FOR_CONNECTION, file.reason)
        assertTrue(file.waiting)
        assertEquals("IMG_3.jpg", file.name)
    }

    @Test
    fun `a photo whose last try failed on something else could not be read and still waits`() {
        val file = unreadableFiles(listOf(synced), emptyList(), mapOf("s3" to RetryCause.OTHER)).single()

        assertEquals(UnreadableReason.UNREADABLE, file.reason)
        assertTrue(file.waiting)
    }

    @Test
    fun `a file skipped by one walk and waiting in the other waits with the stored reason`() {
        val skipped = listOf(SkippedMarker("v1", SourceSkipReason.NO_PICTURE.code, "rev1"))

        val file = unreadableFiles(listOf(video), skipped, mapOf("v1" to RetryCause.CONNECTION)).single()

        assertEquals(UnreadableReason.NO_PICTURE, file.reason)
        assertTrue(file.waiting)
    }

    @Test
    fun `a file both walks skipped is one row`() {
        val faceMarker = SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, "rev1")
        val searchMarker = SkippedMarker("v1", SourceSkipReason.TOO_LARGE.code, "rev1")

        assertEquals(listOf("v1"), unreadableFiles(listOf(video), listOf(faceMarker, searchMarker), emptyMap()).map { it.photoKey })
    }

    @Test
    fun `the reason comes from whichever walk stored one`() {
        val faceMarker = SkippedMarker("v1", null, null)
        val searchMarker = SkippedMarker("v1", SourceSkipReason.UNDECODABLE.code, "rev1")

        val file = unreadableFiles(listOf(video), listOf(faceMarker, searchMarker), emptyMap()).single()

        assertEquals(UnreadableReason.UNDECODABLE, file.reason)
        assertFalse(file.waiting)
    }

    @Test
    fun `a waiting file whose marker keeps no reason shows what its wait is on`() {
        val file = unreadableFiles(listOf(synced), listOf(SkippedMarker("s3", null, null)), mapOf("s3" to RetryCause.CONNECTION)).single()

        assertEquals(UnreadableReason.WAITS_FOR_CONNECTION, file.reason)
        assertTrue(file.waiting)
    }

    @Test
    fun `a key the library no longer holds is left out`() {
        val skipped = listOf(SkippedMarker("gone", SourceSkipReason.UNREADABLE.code, null))

        assertEquals(emptyList<UnreadableFileUi>(), unreadableFiles(listOf(video), skipped, mapOf("also-gone" to RetryCause.OTHER)))
    }

    @Test
    fun `an idle search index with photos waiting for another try says so`() {
        assertTrue(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Idle, 97, 100), waitingRetry = 3))
    }

    @Test
    fun `a search index running over a small remainder says photos wait for another try`() {
        assertTrue(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Running, 97, 100), waitingRetry = 3))
    }

    @Test
    fun `a bulk running search index shows its usual progress`() {
        assertFalse(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Running, 0, 100), waitingRetry = 3))
    }

    @Test
    fun `a paused search index shows no waiting line`() {
        assertFalse(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Paused, 97, 100), waitingRetry = 3))
    }

    @Test
    fun `a search index with nothing waiting shows no waiting line`() {
        assertFalse(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Idle, 97, 100), waitingRetry = 0))
    }

    @Test
    fun `a search index with no library count shows no waiting line`() {
        assertFalse(semanticScanWaitsForRetry(SemanticIndexingProgress(SemanticIndexingState.Idle, 0, 0), waitingRetry = 3))
    }

    private val utcDate = SimpleDateFormat("M/d/yyyy", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

    @Test
    fun `a row's line holds the capture date, the reason and the state`() {
        val line = unreadableFileLine(1_795_737_600_000L, "No picture to read in this video", "Skipped", utcDate)

        assertEquals("11/27/2026 · No picture to read in this video · Skipped", line)
    }

    @Test
    fun `a row with no capture date leaves the date out`() {
        val line = unreadableFileLine(0L, "Waits for the connection", "Waits for another try", utcDate)

        assertEquals("Waits for the connection · Waits for another try", line)
    }

    @Test
    fun `only the connection reads as waiting for the connection`() {
        assertEquals(UnreadableReason.WAITS_FOR_CONNECTION, unreadableReasonOf(RetryCause.CONNECTION))
    }

    @Test
    fun `a video with no picture to read says so while it waits`() {
        assertEquals(UnreadableReason.NO_PICTURE, unreadableReasonOf(RetryCause.NO_PICTURE))
    }

    @Test
    fun `a video too large to fetch says so while it waits`() {
        assertEquals(UnreadableReason.TOO_LARGE, unreadableReasonOf(RetryCause.TOO_LARGE))
    }

    @Test
    fun `a file that could not be decoded says so while it waits`() {
        assertEquals(UnreadableReason.UNDECODABLE, unreadableReasonOf(RetryCause.UNDECODABLE))
    }

    @Test
    fun `any other cause could not be read`() {
        assertEquals(UnreadableReason.UNREADABLE, unreadableReasonOf(RetryCause.OTHER))
    }

    @Test
    fun `a reason found in the file wins over the connection across the walks`() {
        val merged = mergedWaitingCauses(mapOf("v1" to RetryCause.CONNECTION), mapOf("v1" to RetryCause.UNDECODABLE))

        assertEquals(mapOf("v1" to RetryCause.UNDECODABLE), merged)
    }

    @Test
    fun `the connection wins over an unknown cause across the walks`() {
        val merged = mergedWaitingCauses(mapOf("v1" to RetryCause.OTHER), mapOf("v1" to RetryCause.CONNECTION))

        assertEquals(mapOf("v1" to RetryCause.CONNECTION), merged)
    }

    @Test
    fun `a file waiting in one walk only keeps that walk's cause`() {
        val merged = mergedWaitingCauses(mapOf("v1" to RetryCause.OTHER), mapOf("s3" to RetryCause.CONNECTION))

        assertEquals(mapOf("v1" to RetryCause.OTHER, "s3" to RetryCause.CONNECTION), merged)
    }
}
