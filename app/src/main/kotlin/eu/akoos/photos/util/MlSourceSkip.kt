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

/**
 * Why a background model walk settled a photo without a source, kept with its scan marker so the list of
 * files that could not be read can say it in plain words. Stored by [code]; a marker written without one
 * reads as [UNREADABLE].
 */
enum class SourceSkipReason(val code: Int) {
    /** A video with no thumbnail in Drive whose original gave no frame either. */
    NO_PICTURE(1),

    /** A video with no thumbnail in Drive whose original is over [VIDEO_ORIGINAL_MAX_BYTES]. */
    TOO_LARGE(2),

    /** The file opened and the decoder could make no picture of it, or the decode wedged. */
    UNDECODABLE(3),

    /** Gone, unavailable, or failed every attempt for a reason that never said more. */
    UNREADABLE(4),
    ;

    companion object {
        fun fromCode(code: Int?): SourceSkipReason = entries.firstOrNull { it.code == code } ?: UNREADABLE
    }
}

/**
 * The reason a photo settled without a source is stored with: the one its load noted ([noted]), else a
 * decode or decrypt that wedged ([loadTimedOut]) reads as undecodable and anything else as unreadable.
 */
fun settledSkipReason(noted: SourceSkipReason?, loadTimedOut: Boolean): SourceSkipReason =
    noted ?: if (loadTimedOut) SourceSkipReason.UNDECODABLE else SourceSkipReason.UNREADABLE

/** What a walk notes for a photo it settles: why, and the Drive revision it read, so a new revision is read again. */
class SkipNote(val reason: SourceSkipReason, val revision: String?)

/** One settled photo's stored marker, as the walks read it back: its key, reason code and the revision it read. */
data class SkippedMarker(val photoKey: String, val skipReason: Int?, val skipRevision: String?)

/** The reasons one walk settles a Drive video for good that hold for the other walk too, at the same revision. */
private val LASTING_VIDEO_SKIPS = setOf(SourceSkipReason.NO_PICTURE, SourceSkipReason.TOO_LARGE, SourceSkipReason.UNDECODABLE)

/**
 * The reason a Drive video at [revision] was settled for good by either walk ([markers] holds each walk's
 * marker for it), so the other walk settles it too without a download; null when neither settled this
 * revision for a lasting reason.
 */
fun lastingVideoSkip(markers: List<SkippedMarker>, revision: String?): SourceSkipReason? {
    if (revision.isNullOrBlank()) return null
    return markers.firstNotNullOfOrNull { marker ->
        val reason = SourceSkipReason.entries.firstOrNull { it.code == marker.skipReason }
        reason?.takeIf { marker.skipRevision == revision && it in LASTING_VIDEO_SKIPS }
    }
}

/**
 * The settled photos a walk reads again at the start of a pass: one whose Drive revision has changed since
 * it was settled ([currentRevisions] by photo key), and a Drive video settled with no reason stored
 * ([cloudVideoKeys]), whose original no walk has tried to read a frame from. A photo that is no longer in
 * the library is left alone.
 */
fun skippedPhotosToRetry(
    markers: List<SkippedMarker>,
    currentRevisions: Map<String, String>,
    cloudVideoKeys: Set<String>,
): List<String> = markers.mapNotNull { marker ->
    val current = currentRevisions[marker.photoKey]
    val revised = marker.skipRevision != null && current != null && current != marker.skipRevision
    val unreasonedVideo = marker.skipReason == null && marker.photoKey in cloudVideoKeys
    marker.photoKey.takeIf { revised || unreasonedVideo }
}

private fun GalleryItem.cloudPart(): CloudPhoto? = when (this) {
    is GalleryItem.CloudOnly -> cloud
    is GalleryItem.Synced -> cloud
    is GalleryItem.LocalOnly -> null
}

/** The Drive revision a walk reads for [item], or null for a photo only on the device. */
fun cloudRevisionOf(item: GalleryItem): String? = item.cloudPart()?.revisionId?.takeIf { it.isNotBlank() }

/** Each library photo's Drive revision, by photo key. */
fun cloudRevisions(items: List<GalleryItem>): Map<String, String> =
    items.mapNotNull { item -> cloudRevisionOf(item)?.let { item.stableId to it } }.toMap()

/** The keys of the library's Drive videos. */
fun cloudVideoKeys(items: List<GalleryItem>): Set<String> =
    items.filter { it.cloudPart()?.mimeType?.startsWith("video/") == true }.mapTo(HashSet()) { it.stableId }

/** A Drive video bigger than this is not downloaded to read a frame from it. */
const val VIDEO_ORIGINAL_MAX_BYTES = 500L * 1024L * 1024L

/** Free space a video original download leaves untouched in the cache, besides the file itself. */
const val VIDEO_ORIGINAL_SPARE_BYTES = 256L * 1024L * 1024L

/** The slowest download rate a video original is given time for before its download counts as stalled. */
private const val VIDEO_ORIGINAL_MIN_BYTES_PER_SECOND = 512L * 1024L

/** The longest a video original download may take, however large. */
const val VIDEO_ORIGINAL_MAX_DOWNLOAD_MS = 20L * 60_000L

/** How far into a video original the frame is taken, past a black or fading first frame. */
const val VIDEO_ORIGINAL_FRAME_AT_US = 1_000_000L

/** How long a frame grab from a downloaded original may take before it counts as wedged. */
const val VIDEO_ORIGINAL_FRAME_TIMEOUT_MS = 30_000L

/** What Drive says about a video's thumbnails, asked only once none could be decrypted. */
enum class VideoThumbnailProbe {
    /** The active revision lists a thumbnail, so the failure was something that can pass. */
    HAS_THUMBNAIL,

    /** The answer came and the active revision lists no thumbnail at all. */
    NO_THUMBNAIL,

    /** No answer, or one without a revision to look at. */
    UNKNOWN,
}

/** What a walk does with a Drive video whose thumbnail did not load. */
enum class VideoOriginalPlan { WAIT, TOO_LARGE, FETCH }

/**
 * A video with no thumbnail in Drive is read from its original when that is at most [maxBytes]; a bigger
 * one is too large. A video that has a thumbnail, or whose answer did not come, waits for another try, as
 * does one whose size is unknown.
 */
fun videoOriginalPlan(probe: VideoThumbnailProbe, sizeBytes: Long?, maxBytes: Long = VIDEO_ORIGINAL_MAX_BYTES): VideoOriginalPlan =
    when {
        probe != VideoThumbnailProbe.NO_THUMBNAIL -> VideoOriginalPlan.WAIT
        sizeBytes == null || sizeBytes <= 0L -> VideoOriginalPlan.WAIT
        sizeBytes > maxBytes -> VideoOriginalPlan.TOO_LARGE
        else -> VideoOriginalPlan.FETCH
    }

/** One line on what the original route made of a video: Drive's answer, the size, the plan and how it ended. */
fun videoOriginalOutcome(
    probe: VideoThumbnailProbe,
    sizeBytes: Long?,
    plan: VideoOriginalPlan,
    gotFrame: Boolean,
    miss: SourceMissNote,
): String {
    val ended = when {
        gotFrame -> "frame"
        miss.reason == SourceMiss.TRANSIENT -> "${miss.reason} (${miss.retryCause})"
        else -> "${miss.reason}" + (miss.skip?.let { " ($it)" } ?: "")
    }
    return "thumbnail $probe, size ${sizeBytes ?: "unknown"}, plan $plan, $ended"
}

/** Whether the cache has room for a [sizeBytes] original with [VIDEO_ORIGINAL_SPARE_BYTES] to spare. */
fun cacheHasRoomFor(sizeBytes: Long, usableBytes: Long): Boolean = usableBytes - sizeBytes >= VIDEO_ORIGINAL_SPARE_BYTES

/** How long a [sizeBytes] video original may take to download: never less than [floorMs], never more than
 *  [VIDEO_ORIGINAL_MAX_DOWNLOAD_MS]. */
fun videoOriginalDownloadTimeoutMs(sizeBytes: Long, floorMs: Long): Long =
    (sizeBytes / VIDEO_ORIGINAL_MIN_BYTES_PER_SECOND * 1_000L).coerceIn(floorMs, maxOf(floorMs, VIDEO_ORIGINAL_MAX_DOWNLOAD_MS))

/** How one frame grab from a video file went. */
sealed interface VideoFrameGrab {
    class Frame(val bitmap: android.graphics.Bitmap) : VideoFrameGrab

    /** The decoder opened the file and gave no frame. */
    data object NoFrame : VideoFrameGrab

    /** The decoder would not open the file. */
    data object Unopenable : VideoFrameGrab
}

/**
 * The miss for a downloaded video original that gave no frame: one whose stored copy could not be read
 * back ([fileReadable] false) waits for another try; one the decoder opened with no frame has no picture,
 * and one it would not open cannot be decoded, both for good.
 */
fun sourceMissForVideoFrame(grab: VideoFrameGrab, fileReadable: Boolean): Pair<SourceMiss, SourceSkipReason?> = when {
    !fileReadable -> SourceMiss.TRANSIENT to null
    grab is VideoFrameGrab.NoFrame -> SourceMiss.PERMANENT to SourceSkipReason.NO_PICTURE
    else -> SourceMiss.PERMANENT to SourceSkipReason.UNDECODABLE
}
