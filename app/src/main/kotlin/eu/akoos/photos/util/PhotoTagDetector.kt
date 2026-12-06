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

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import eu.akoos.photos.data.localcrypto.VaultFiles
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.StandardCharsets

/**
 * Detects the Drive PhotoTag ids that apply to a single local file.
 *
 * Tags fall into three cost tiers:
 *   • Cheap tags read nothing off disk: Videos (mime), Raw (mime/extension), Screenshots
 *     (filename). These are always evaluated.
 *   • Motion Photo is given only to a JPEG, HEIC, HEIF or AVIF whose clip [MotionClipFinder] really
 *     finds in the file, whatever its size and whatever its XMP flag says, so a photo whose clip was
 *     trimmed off is not one. Only the file's head and tail are read to tell.
 *   • Panorama (GPano) lives in the file's XMP, read from a prefix of the file only when the file
 *     is larger than [XMP_SCAN_MIN_BYTES], because a wide stitch is a large file.
 *
 * Panorama is detected ONLY from a GPano XMP marker, never from aspect ratio, so a tall
 * screenshot or a long receipt scan is never mistaken for a panorama.
 *
 * Tag ids (subset of the Drive PhotoTag enum):
 *   1 Screenshots, 2 Videos, 4 MotionPhotos, 8 Panoramas, 9 Raw.
 */
object PhotoTagDetector {

    /**
     * Detection-logic version. Bump whenever [detectTags] changes how it classifies a file
     * (a new tag, a tightened rule, a fixed false positive). The background tag scanner clears
     * the persisted cache when this moves, so every on-device file is re-detected with the new
     * logic without a manual cache wipe. An unchanged version leaves the cache reads as-is.
     */
    const val DETECTOR_VERSION = 3

    /** XMP namespace marker for a Google Photo Sphere / panorama. */
    private const val MARKER_GPANO = "GPano:"

    /** Files at or below this size skip the panorama XMP read. */
    private const val XMP_SCAN_MIN_BYTES = 1_500_000L

    /** How many leading bytes of the file to scan for the panorama XMP packet. The packet sits
     *  near the head of the container, so a prefix is enough and avoids reading a multi-MB file whole. */
    private const val XMP_PREFIX_BYTES = 512 * 1024

    /**
     * Detect the tag ids for [uri]. [sizeBytes] gates the panorama XMP read (see
     * [XMP_SCAN_MIN_BYTES]); pass the MediaStore SIZE. Never throws: any read failure simply
     * yields no file-derived tag.
     */
    fun detectTags(
        context: Context,
        uri: Uri,
        mimeType: String,
        displayName: String,
        sizeBytes: Long,
    ): List<Int> = detectTags(mimeType, displayName, sizeBytes) { openSource(context, uri) }

    /** [detectTags] over the file [open] hands back, or null when it cannot be opened. */
    internal fun detectTags(
        mimeType: String,
        displayName: String,
        sizeBytes: Long,
        open: () -> ByteSource?,
    ): List<Int> {
        val tags = mutableListOf<Int>()
        val mime = mimeType.lowercase()
        val name = displayName.lowercase()

        // ── Cheap tags (no disk read) ────────────────────────────────────
        if (mime.startsWith("video/")) tags += 2
        if (MediaTypes.isRaw(mime, name)) tags += 9
        if (mime.startsWith("image/") &&
            (name.startsWith("screenshot") || name.startsWith("screen_shot"))
        ) {
            tags += 1
        }

        // ── File-derived tags ────────────────────────────────────────────
        val checkMotion = MotionClipFinder.mayHoldClip(mime)
        val checkPanorama = sizeBytes > XMP_SCAN_MIN_BYTES && mime.startsWith("image/")
        if (!checkMotion && !checkPanorama) return tags
        try {
            open()?.use { source ->
                if (checkMotion && MotionClipFinder.find(source) != null) tags += 4
                if (checkPanorama && xmpPrefix(source).contains(MARKER_GPANO)) tags += 8
            }
        } catch (_: Throwable) {
            // A file that cannot be read keeps only its cheap tags, and whatever was read before the failure.
        }
        return tags
    }

    /** Opens [uri] for reading at any position. */
    private fun openSource(context: Context, uri: Uri): ByteSource? {
        val descriptor = context.contentResolver.openFileDescriptor(uri, "r") ?: return null
        if (descriptor.statSize < 0) {
            descriptor.close()
            return stagedSource(context, uri)
        }
        val stream = ParcelFileDescriptor.AutoCloseInputStream(descriptor)
        return try {
            FileChannelSource(stream.channel, stream)
        } catch (e: Throwable) {
            stream.close()
            throw e
        }
    }

    /**
     * A provider that streams [uri] through a pipe gives no random access, so its bytes are copied
     * to a staging file first; closing the source deletes the copy.
     */
    private fun stagedSource(context: Context, uri: Uri): ByteSource? {
        val copy = File.createTempFile("tags_", ".bin", VaultFiles.plainStagingDir(context))
        try {
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                copy.outputStream().use { input.copyTo(it) }
            } != null
            if (!copied) {
                copy.delete()
                return null
            }
            val file = RandomAccessFile(copy, "r")
            return FileChannelSource(file.channel) {
                file.close()
                copy.delete()
            }
        } catch (e: Throwable) {
            copy.delete()
            throw e
        }
    }

    /**
     * Up to [XMP_PREFIX_BYTES] from the head of [source] as Latin-1 text, so the ASCII XMP markers
     * can be substring-matched without UTF-8 decode failures on the binary bytes around the packet.
     */
    private fun xmpPrefix(source: ByteSource): String =
        String(source.read(0, XMP_PREFIX_BYTES), StandardCharsets.ISO_8859_1)
}
