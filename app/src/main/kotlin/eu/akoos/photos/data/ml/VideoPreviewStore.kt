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
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.localcrypto.CacheFiles
import eu.akoos.photos.data.repository.drive.THUMBNAIL_DEFAULT_MAX_BYTES
import eu.akoos.photos.data.repository.drive.THUMBNAIL_DEFAULT_MAX_PX
import eu.akoos.photos.data.repository.drive.compressJpegToBudget
import java.io.File
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

/** How long a preview of a video the library stopped listing (trashed, maybe restored) is kept before it goes. */
const val UNLISTED_VIDEO_PREVIEW_GRACE_MS = 30L * 24L * 60L * 60L * 1000L

/** Grid-sized previews of Drive videos with no Drive thumbnail, per account and revision, kept encrypted out of the cache. */
@Singleton
class VideoPreviewStore internal constructor(
    private val root: File,
    private val write: (File, ByteArray) -> Unit = { file, bytes -> CacheFiles.write(file, bytes) },
    private val read: (File) -> ByteArray? = { CacheFiles.readBytesOrNull(it) },
    private val nowMs: () -> Long = System::currentTimeMillis,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(dirOf(context))

    /** Keeps [jpeg] as [linkId]'s preview at [revision], replacing another revision's; a failed write changes nothing. */
    @Synchronized
    fun put(account: String, linkId: String, revision: String, jpeg: ByteArray) {
        val dir = accountDir(account)
        val target = File(dir, fileName(linkId, revision))
        val written = runCatching {
            dir.mkdirs()
            write(target, jpeg)
        }.isSuccess
        if (!written) {
            target.delete()
            return
        }
        val ofLink = linkPart(linkId) + "."
        dir.listFiles()?.forEach { if (it.name.startsWith(ofLink) && it.name != target.name) it.delete() }
    }

    fun has(account: String, linkId: String, revision: String): Boolean =
        previewFile(account, linkId, revision).let { it.isFile && it.length() > 0L }

    // A preview that will not open now is left for the reader to judge: a key only slow to answer is no loss.
    @Synchronized
    fun read(account: String, linkId: String, revision: String): ByteArray? {
        val file = previewFile(account, linkId, revision)
        return if (file.isFile) read(file) else null
    }

    /** Drops previews [current] (linkId to revision) lists at another revision, or not for the grace; empty drops none. */
    @Synchronized
    fun keepOnly(account: String, current: Map<String, String>) {
        if (current.isEmpty()) return
        val dir = accountDir(account)
        val files = dir.listFiles() ?: return
        val wanted = current.entries.mapTo(HashSet()) { (linkId, revision) -> fileName(linkId, revision) }
        val listedLinks = current.keys.mapTo(HashSet()) { linkPart(it) }
        val now = nowMs()
        for (file in files) {
            val name = file.name
            if (!name.endsWith(".jpg")) {
                val ofPreview = name.removeSuffix(UNLISTED_MARK)
                if (name == ofPreview || !File(dir, ofPreview).isFile) file.delete()
                continue
            }
            val unlisted = File(dir, name + UNLISTED_MARK)
            when {
                name in wanted -> unlisted.delete()
                name.substringBefore('.') in listedLinks -> {
                    file.delete()
                    unlisted.delete()
                }
                !unlisted.exists() -> runCatching { unlisted.createNewFile() && unlisted.setLastModified(now) }
                now - unlisted.lastModified() > UNLISTED_VIDEO_PREVIEW_GRACE_MS -> {
                    file.delete()
                    unlisted.delete()
                }
            }
        }
    }

    private fun previewFile(account: String, linkId: String, revision: String) =
        File(accountDir(account), fileName(linkId, revision))

    private fun accountDir(account: String) = File(root, hashed(account, 32))

    private fun linkPart(linkId: String) = hashed(linkId, 32)

    private fun fileName(linkId: String, revision: String) = "${linkPart(linkId)}.${hashed(revision, 16)}.jpg"

    companion object {
        private const val UNLISTED_MARK = ".unlisted"

        fun dirOf(context: Context): File = File((context.applicationContext ?: context).filesDir, "video_previews")

        private fun hashed(value: String, hexChars: Int): String =
            MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
                .joinToString("") { "%02x".format(it) }
                .take(hexChars)
    }
}

/** A grid thumbnail's size for a [width] by [height] picture: the longer edge at most [THUMBNAIL_DEFAULT_MAX_PX]. */
internal fun gridThumbnailSize(width: Int, height: Int): Pair<Int, Int> {
    if (width <= THUMBNAIL_DEFAULT_MAX_PX && height <= THUMBNAIL_DEFAULT_MAX_PX) return width to height
    val scale = THUMBNAIL_DEFAULT_MAX_PX.toFloat() / maxOf(width, height)
    return (width * scale).toInt().coerceAtLeast(1) to (height * scale).toInt().coerceAtLeast(1)
}

/** [frame] scaled whole into a grid thumbnail JPEG, never cropped or turned so face boxes still fit it. */
internal fun videoPreviewJpeg(frame: Bitmap): ByteArray? = runCatching {
    val (width, height) = gridThumbnailSize(frame.width, frame.height)
    val scaled = if (width == frame.width && height == frame.height) frame else Bitmap.createScaledBitmap(frame, width, height, true)
    try {
        compressJpegToBudget(scaled, THUMBNAIL_DEFAULT_MAX_BYTES)
    } finally {
        if (scaled !== frame) scaled.recycle()
    }
}.getOrNull()
