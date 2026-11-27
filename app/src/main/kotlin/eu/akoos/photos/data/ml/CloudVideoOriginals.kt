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
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.storage.StorageManager
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.api.dto.BatchLinkDto
import eu.akoos.photos.data.db.dao.FaceScanDao
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.repository.drive.LinkDetailHelpers
import eu.akoos.photos.data.repository.drive.ThumbnailDecryptScheduler
import eu.akoos.photos.data.repository.drive.listedSizeBytes
import eu.akoos.photos.data.repository.drive.listedThumbnails
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.util.RetryCause
import eu.akoos.photos.util.SourceSkipReason
import eu.akoos.photos.util.VIDEO_ORIGINAL_SPARE_BYTES
import eu.akoos.photos.util.VideoFrameGrab
import eu.akoos.photos.util.VideoThumbnailProbe
import eu.akoos.photos.util.cacheHasRoomFor
import eu.akoos.photos.util.lastingVideoSkip
import eu.akoos.photos.util.retryCauseForFailure
import java.io.ByteArrayOutputStream
import java.io.File
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import me.proton.core.domain.entity.UserId
import javax.inject.Inject
import javax.inject.Singleton

/** What Drive answered about a video's thumbnails, and the size it gave for the file; [failure] is what the
 *  question failed on, when it failed. */
class VideoProbe(val thumbnail: VideoThumbnailProbe, val sizeBytes: Long?, val failure: Throwable? = null) {
    /** What a video that waits for another try after this answer waits on: the connection when the question
     *  failed on it, else nothing the list can name. */
    val waitCause: RetryCause
        get() = if (failure != null) retryCauseForFailure(failure) else RetryCause.OTHER
}

/**
 * What the face and search walks share to read a Drive video that has no thumbnail: the question to Drive
 * whether the video has one at all, the frame grab, one lock so at most one video original sits in the
 * cache at a time, the frame one walk took kept for the other ([VideoFrameStore]), the lasting skip
 * one walk settled the video with, so the other never downloads the same original again, and the video's
 * preview made of that frame ([VideoPreviewStore]).
 */
@Singleton
class CloudVideoOriginals @Inject constructor(
    @ApplicationContext private val context: Context,
    private val linkDetailHelpers: LinkDetailHelpers,
    private val faceScanDao: FaceScanDao,
    private val imageEmbeddingDao: ImageEmbeddingDao,
    private val photoListingDao: PhotoListingDao,
    private val previews: VideoPreviewStore,
    private val thumbnails: ThumbnailDecryptScheduler,
) {
    /** Held for a video original's whole download, frame grab and delete. */
    val originalLock = Mutex()

    /**
     * Runs [block] holding [originalLock], waiting while another video's original is read: a busy lock is
     * another video's turn, not a failure of this one, so it is never filed as a miss.
     */
    suspend inline fun <T> withOriginalTurn(block: () -> T): T = originalLock.withLock(action = block)

    private val frames by lazy { VideoFrameStore(File(context.cacheDir, "ml_video_frames")) }

    /**
     * Whether the cache volume can take an original of [sizeBytes] and keep [VIDEO_ORIGINAL_SPARE_BYTES]
     * free, asking the system to clear other apps' cache for it when that is what it takes.
     */
    fun reserveRoomFor(sizeBytes: Long): Boolean = runCatching {
        val storage = context.getSystemService(StorageManager::class.java)
        val volume = storage.getUuidForPath(context.cacheDir)
        if (!cacheHasRoomFor(sizeBytes, storage.getAllocatableBytes(volume))) return@runCatching false
        storage.allocateBytes(volume, sizeBytes + VIDEO_ORIGINAL_SPARE_BYTES)
        true
    }.getOrDefault(false)

    /** The frame the other walk kept of [photo]'s current revision, now used by [by]. */
    fun takeFrame(account: String, photo: CloudPhoto, by: MlWalkKind): Bitmap? {
        val key = frameKeyOf(account, photo) ?: return null
        val bytes = frames.take(key, by) ?: return null
        val frame = runCatching { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) }.getOrNull() ?: return null
        keepPreview(account, photo, frame)
        return frame
    }

    /** Keeps [frame] of [photo]'s current revision for the other walk, as used by [by], and as the video's preview. */
    fun keepFrame(account: String, photo: CloudPhoto, frame: Bitmap, by: MlWalkKind) {
        val key = frameKeyOf(account, photo) ?: return
        val jpeg = runCatching {
            ByteArrayOutputStream().use { out ->
                frame.compress(Bitmap.CompressFormat.JPEG, FRAME_JPEG_QUALITY, out)
                out.toByteArray()
            }
        }.getOrNull()
        if (jpeg != null) frames.put(key, jpeg, by)
        keepPreview(account, photo, frame)
    }

    /** Keeps a grid-sized preview of [frame] as [photo]'s thumbnail on this device, unless its revision has one. */
    private fun keepPreview(account: String, photo: CloudPhoto, frame: Bitmap) {
        val revision = photo.revisionId.takeIf { it.isNotBlank() } ?: return
        if (previews.has(account, photo.linkId, revision)) return
        val jpeg = videoPreviewJpeg(frame) ?: return
        previews.put(account, photo.linkId, revision, jpeg)
        thumbnails.showVideoPreview(photo.linkId, jpeg)
    }

    fun pruneFrames() = runCatching { frames.prune() }

    /** Drops [account]'s video previews of videos the library no longer lists at that revision. */
    suspend fun prunePreviews(account: String) = runCatching {
        previews.keepOnly(account, photoListingDao.videoRevisions(account).associate { it.linkId to it.revisionId })
    }

    /** Drops every kept frame, on a sign-out or a wipe. */
    fun clearFrames() = runCatching { frames.clear() }

    /** The lasting reason either walk settled [photo]'s current revision with, so this walk settles it the
     *  same way without a download. */
    suspend fun lastingSkip(account: String, photo: CloudPhoto): SourceSkipReason? {
        val markers = runCatching {
            listOfNotNull(
                faceScanDao.skippedMarker(account, photo.linkId),
                imageEmbeddingDao.skipMarker(account, photo.linkId),
            )
        }.getOrDefault(emptyList())
        return lastingVideoSkip(markers, photo.revisionId)
    }

    private fun frameKeyOf(account: String, photo: CloudPhoto): String? =
        photo.revisionId.takeIf { it.isNotBlank() }?.let { videoFrameKey(account, photo.linkId, it) }

    /** Asks Drive for [linkId]'s active revision. A failed request, or an answer without a revision, is
     *  [VideoThumbnailProbe.UNKNOWN]; never throws but for cancellation. */
    suspend fun probe(userId: UserId, volumeId: String, linkId: String): VideoProbe {
        val detail = try {
            linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(linkId), strict = true)[linkId]
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            return VideoProbe(VideoThumbnailProbe.UNKNOWN, null, failure = e)
        }
        return videoProbeOf(detail)
    }
}

/** [CloudVideoOriginals.probe]'s reading of one link's details: an active revision that lists no thumbnail
 *  is a definite none; a missing answer or revision says nothing. */
internal fun videoProbeOf(detail: BatchLinkDto?): VideoProbe {
    val listed = listedThumbnails(detail)
    val probe = when {
        listed == null -> VideoThumbnailProbe.UNKNOWN
        listed.isEmpty() -> VideoThumbnailProbe.NO_THUMBNAIL
        else -> VideoThumbnailProbe.HAS_THUMBNAIL
    }
    return VideoProbe(probe, listedSizeBytes(detail))
}

/**
 * One still frame of the video at [uri] (a uri the platform decoder can open, see LocalFiles.readableUri),
 * [atUs] in, or the first one when nothing is there, scaled down on the way out of the decoder by
 * [sampleFor] on API 27+. Blocking: the caller bounds it.
 */
fun grabVideoFrame(context: Context, uri: Uri, atUs: Long, sampleFor: (Int, Int) -> Int): VideoFrameGrab {
    val retriever = MediaMetadataRetriever()
    try {
        try {
            retriever.setDataSource(context, uri)
        } catch (e: Exception) {
            return VideoFrameGrab.Unopenable
        }
        val frame = runCatching {
            val vw = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull() ?: 0
            val vh = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull() ?: 0
            fun at(timeUs: Long): Bitmap? =
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1 && vw > 0 && vh > 0) {
                    val sample = sampleFor(vw, vh)
                    retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        (vw / sample).coerceAtLeast(1),
                        (vh / sample).coerceAtLeast(1),
                    )
                } else {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }
            at(atUs) ?: if (atUs > 0L) at(0L) else null
        }.getOrNull()
        return frame?.let { VideoFrameGrab.Frame(it) } ?: VideoFrameGrab.NoFrame
    } finally {
        runCatching { retriever.release() }
    }
}

private const val FRAME_JPEG_QUALITY = 90
