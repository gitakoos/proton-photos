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

import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.RandomAccessFile

private const val TAG = "MotionPhotoUtil"

/**
 * Offset and length of the MP4 trailer embedded in an Android Motion Photo.
 *
 * [videoOffset] is the byte position where the appended MP4 begins (the start of its first
 * `ftyp` box); [videoLength] is the clip's own byte count, which stops short of the end of the
 * file when a vendor trailer follows the clip.
 */
data class MotionPhotoInfo(val videoOffset: Long, val videoLength: Long)

/**
 * Detects motion photos and locates their embedded MP4 clip.
 *
 * Where the clip sits is decided by [MotionClipFinder], the same rule the tag detector and the desktop
 * client use, so a photo whose clip is really there is kept as a motion photo whether or not its XMP
 * says so, and one whose clip was trimmed off is not one.
 */
object MotionPhotoUtil {

    private const val SAMSUNG_DATA_BOX = "sefd"

    /**
     * Returns the offset + length of the embedded MP4 clip, or null if [file] is not a motion photo
     * (or can't be parsed). Reads the file's head and tail and the clip's box headers, never the
     * whole file unless its metadata says a clip is there. Any IO/parse error yields null.
     */
    fun detect(file: File): MotionPhotoInfo? {
        return try {
            if (!file.isFile || file.length() <= 0L) return null
            RandomAccessFile(file, "r").use { raf ->
                val clip = MotionClipFinder.find(FileChannelSource(raf.channel) {}) ?: return null
                if (clip.start <= 0L || clip.start >= clip.end) return null
                MotionPhotoInfo(videoOffset = clip.start, videoLength = clipLength(raf, clip.start, clip.end))
            }
        } catch (e: Exception) {
            Log.w(TAG, "detect failed for ${file.name}: ${e.message}")
            null
        }
    }

    /**
     * Copies the clip `[videoOffset, videoOffset + videoLength)` from [file] into [dest] as a standalone, playable .mp4, written through
     * [open] (the viewer's writes it encrypted). Returns false on any failure (not a Motion Photo, IO error).
     */
    fun extractVideo(file: File, dest: File, open: (File) -> java.io.OutputStream = { FileOutputStream(it) }): Boolean {
        val info = detect(file) ?: return false
        return try {
            RandomAccessFile(file, "r").use { raf ->
                raf.seek(info.videoOffset)
                open(dest).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    var remaining = info.videoLength
                    while (remaining > 0) {
                        val toRead = minOf(buffer.size.toLong(), remaining).toInt()
                        val read = raf.read(buffer, 0, toRead)
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        remaining -= read
                    }
                }
            }
            dest.length() > 0L
        } catch (e: Exception) {
            Log.w(TAG, "extractVideo failed for ${file.name}: ${e.message}")
            runCatching { if (dest.exists()) dest.delete() }
            false
        }
    }

    /**
     * Cheap screen for the Motion Photo XMP flag without copying the whole file: reads a bounded
     * prefix (the JPEG/HEIC XMP segment sits near the start of the primary) and scans it for the
     * motion markers. Lets a content URI be filtered before the full file is staged for [detect],
     * and catches vendors whose file names give no hint (e.g. Samsung's plain DCIM/Camera JPEGs).
     * The caller owns and closes [input].
     */
    fun hasMotionXmp(input: InputStream): Boolean = try {
        val prefix = ByteArray(PREFIX_SCAN_BYTES)
        var read = 0
        while (read < prefix.size) {
            val r = input.read(prefix, read, prefix.size - read)
            if (r < 0) break
            read += r
        }
        // Latin-1 maps every byte to a char, so the ASCII XMP markers are found verbatim in the
        // otherwise-binary prefix. "Camera:MotionPhoto" also matches the "GCamera:MotionPhoto" form.
        val text = String(prefix, 0, read, Charsets.ISO_8859_1)
        text.contains("Camera:MotionPhoto") ||
            text.contains("GCamera:MicroVideo") ||
            SEMANTIC_MOTION_REGEX.containsMatchIn(text)
    } catch (e: Exception) {
        false
    }

    // The primary's XMP segment lands within the first JPEG/HEIC APP segments; this window covers
    // it comfortably (the observed Samsung/Google motion flag sits well under 256 KB).
    private const val PREFIX_SCAN_BYTES = 512 * 1024
    private val SEMANTIC_MOTION_REGEX = Regex("""Semantic\s*=\s*["']MotionPhoto["']""")

    /**
     * The byte length of the clip that starts at [start] in [raf] and ends at [end] at the latest: the
     * MP4's own boxes. Samsung appends its own data after the clip, a `sefd` box in a HEIF and a
     * SEFH/SEFT trailer in a JPEG, and copying it along would leave the extracted clip unplayable.
     */
    internal fun clipLength(raf: RandomAccessFile, start: Long, end: Long): Long {
        val mp4Len = mp4ContentLength(raf, start, end)
        return if (mp4Len > 0L) mp4Len else end - start
    }

    /**
     * Walks the ISO-BMFF top-level boxes from [start] up to [limit] and returns the byte length of
     * the contiguous run of well-formed boxes. A box is `[4-byte big-endian size][4-char type]`;
     * size 1 means a 64-bit size follows the 8-byte header, size 0 means the box runs to [limit].
     * The walk stops at the first bytes that aren't a standard box (a type led by a lowercase
     * ASCII letter: ftyp/moov/mdat/free/skip/uuid...) and at a Samsung `sefd` box, so a vendor
     * trailer after the clip is excluded. Returns 0 when no valid box starts at [start].
     */
    private fun mp4ContentLength(raf: RandomAccessFile, start: Long, limit: Long): Long {
        var pos = start
        val header = ByteArray(8)
        while (pos + 8 <= limit) {
            raf.seek(pos)
            raf.readFully(header)
            val c0 = header[4].toInt() and 0xFF
            if (c0 < 'a'.code || c0 > 'z'.code) break
            var allPrintable = true
            for (j in 4..7) {
                val c = header[j].toInt() and 0xFF
                if (c < 0x20 || c > 0x7E) { allPrintable = false; break }
            }
            if (!allPrintable) break
            if (String(header, 4, 4, Charsets.ISO_8859_1) == SAMSUNG_DATA_BOX) break
            var size = ((header[0].toLong() and 0xFF) shl 24) or
                ((header[1].toLong() and 0xFF) shl 16) or
                ((header[2].toLong() and 0xFF) shl 8) or
                (header[3].toLong() and 0xFF)
            when {
                size == 0L -> return limit - start
                size == 1L -> {
                    if (pos + 16 > limit) break
                    val ext = ByteArray(8)
                    raf.seek(pos + 8)
                    raf.readFully(ext)
                    size = 0L
                    for (b in ext) size = (size shl 8) or (b.toLong() and 0xFF)
                }
            }
            if (size < 8 || pos + size > limit) break
            pos += size
        }
        return pos - start
    }
}
