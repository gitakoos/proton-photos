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
import androidx.exifinterface.media.ExifInterface
import eu.akoos.photos.data.localcrypto.VaultFiles
import eu.akoos.photos.data.upload.UploadImageCompressor
import java.io.ByteArrayOutputStream
import java.io.File

/** A share copy and the file name the receiving app is told; a null [name] keeps the caller's. */
internal class ShareCopy(val file: File, val name: String?)

/** The metadata a share was to lose could not be taken out, so the file stays out of the share. */
class ShareStripBlockedException(message: String) : java.io.IOException(message)

/** The image container a share strip works on, read from the file's first bytes, never its name or mime. */
internal enum class ImageContainer(val extension: String) {
    JPEG(".jpg"), PNG(".png"), WEBP(".webp"), HEIF(".heic"), GIF(".gif"), OTHER(".bin");

    companion object {
        fun of(file: File): ImageContainer {
            val head = runCatching { file.inputStream().use { input -> ByteArray(12).let { it.copyOf(readUpTo(input, it)) } } }
                .getOrDefault(ByteArray(0))
            return when {
                ImagePlaceParts.isJpeg(head) -> JPEG
                head.ascii(1, "PNG") && head[0] == 0x89.toByte() -> PNG
                head.ascii(0, "RIFF") && head.ascii(8, "WEBP") -> WEBP
                head.ascii(0, "GIF8") -> GIF
                HeifExifStrip.isHeif(file) -> HEIF
                else -> OTHER
            }
        }

        private fun readUpTo(input: java.io.InputStream, into: ByteArray): Int {
            var read = 0
            while (read < into.size) {
                val n = input.read(into, read, into.size - read)
                if (n < 0) break
                read += n
            }
            return read
        }

        private fun ByteArray.ascii(at: Int, text: String): Boolean =
            at + text.length <= size && text.indices.all { this[at + it] == text[it].code.toByte() }
    }
}

/** A photo's share copy: stripped in place where the format allows, else re-encoded as a JPEG, handed out only once read back clean. */
internal object ShareImageStrip {

    private const val MAX_READ_BYTES = 128L shl 20

    /** The clean copy of [sourceUri]; null when it holds nothing [config] strips; throws [ShareStripBlockedException] when no clean copy can be made. */
    fun strip(
        context: Context,
        sourceUri: String,
        displayName: String?,
        config: MetadataStripConfig,
        work: File,
        transcode: (File) -> File? = { UploadImageCompressor.transcodeStrippedJpeg(context, Uri.fromFile(it).toString(), config) },
    ): ShareCopy? {
        val source = materialize(context, sourceUri, work)
        try {
            val container = ImageContainer.of(source)
            lossless(context, source, container, config, work)?.let { out ->
                if (holdsNone(out, config)) return ShareCopy(out, displayName)
                out.delete()
            }
            runCatching { transcode(source) }.getOrNull()?.let { out ->
                if (holdsNone(out, config)) return ShareCopy(out, displayName?.let(::jpegName))
                out.delete()
            }
            if (holdsNone(source, config)) return null
            throw ShareStripBlockedException("metadata left in a ${container.name} photo")
        } finally {
            source.delete()
        }
    }

    /** [name] with a `.jpg` extension, for a photo re-encoded as a JPEG. */
    internal fun jpegName(name: String): String = name.substringBeforeLast('.', name) + ".jpg"

    /** A plain copy of [sourceUri] in [work], named with the extension of the container its bytes are. */
    private fun materialize(context: Context, sourceUri: String, work: File): File {
        val raw = File.createTempFile("source_", ".bin", work)
        try {
            val input = context.contentResolver.openInputStream(VaultFiles.readableUri(context, Uri.parse(sourceUri)))
                ?: throw java.io.IOException("source not readable")
            input.use { inp -> raw.outputStream().use { inp.copyTo(it) } }
            val container = ImageContainer.of(raw)
            if (container == ImageContainer.OTHER) return raw
            val named = File.createTempFile("source_", container.extension, work)
            if (!raw.renameTo(named)) {
                named.delete()
                return raw
            }
            return named
        } catch (e: Exception) {
            raw.delete()
            throw e
        }
    }

    private fun lossless(context: Context, source: File, container: ImageContainer, config: MetadataStripConfig, work: File): File? =
        runCatching {
            when (container) {
                ImageContainer.JPEG, ImageContainer.PNG, ImageContainer.WEBP ->
                    ExifHelper.stripToTempFile(context, Uri.fromFile(source).toString(), config, work)
                ImageContainer.HEIF -> stripHeif(source, config, work)
                ImageContainer.GIF -> stripGif(source, work)
                ImageContainer.OTHER -> null
            }
        }.getOrNull()

    private fun stripHeif(source: File, config: MetadataStripConfig, work: File): File? {
        val out = File.createTempFile("stripped_", ".heic", work)
        try {
            source.copyTo(out, overwrite = true)
            if (HeifExifStrip.strip(out, config) is HeifExifStrip.Result.Unsupported) {
                out.delete()
                return null
            }
            if (config.stripGps) eraseClipPlace(out)
            return out
        } catch (e: Exception) {
            out.delete()
            throw e
        }
    }

    /** Blanks the location atoms of the motion clip appended to [file], in place and without moving a byte. */
    private fun eraseClipPlace(file: File) {
        val start = MotionPhotoUtil.detect(file)?.videoOffset ?: return
        if (file.length() > MAX_READ_BYTES) return
        val bytes = file.readBytes()
        if (start < bytes.size && MovieLocation.process(bytes, start.toInt(), bytes.size, erase = true) > 0) file.writeBytes(bytes)
    }

    private fun stripGif(source: File, work: File): File? {
        if (source.length() > MAX_READ_BYTES) return null
        val stripped = GifMetadataStrip.strip(source.readBytes()) ?: return null
        return File.createTempFile("stripped_", ".gif", work).apply { writeBytes(stripped) }
    }

    /** True when [file] provably holds none of what [config] strips; an unreadable file or unknown container counts as holding it. */
    fun holdsNone(file: File, config: MetadataStripConfig): Boolean = runCatching {
        val container = ImageContainer.of(file)
        if (container == ImageContainer.OTHER || file.length() > MAX_READ_BYTES) return false
        val bytes = file.readBytes()
        if (config.stripGps && placeLeft(file, bytes)) return false
        if (config.stripCameraInfo && ImagePlaceParts.holdsCameraIdXmp(bytes)) return false
        if ((config.stripGps || config.stripCameraInfo) && PngCompressedXmp.holdsCompressed(bytes)) return false
        if (container == ImageContainer.HEIF && !heifHoldsNone(file, config)) return false
        val exif = ExifInterface(file)
        ExifHelper.strippedTags(config).none { exif.getAttribute(it) != null }
    }.getOrDefault(false)

    private fun placeLeft(file: File, bytes: ByteArray): Boolean {
        if (PlaceLeftovers.holdsPlace(bytes)) return true
        val clip = MotionPhotoUtil.detect(file)?.videoOffset ?: return false
        return clip < bytes.size && MovieLocation.holdsPlace(bytes, clip.toInt(), bytes.size)
    }

    private fun heifHoldsNone(file: File, config: MetadataStripConfig): Boolean {
        if (config.stripGps && HeifExifStrip.gpsEntryCount(file) != 0) return false
        return HeifExifStrip.presentTags(file, HeifExifStrip.tagsFor(config)) == emptySet<Int>()
    }
}

/** Rebuilds a GIF without its comments and the application blocks that carry metadata (XMP, IPTC). */
internal object GifMetadataStrip {

    // Looping, the older looping block and the colour profile; every other application block is dropped.
    private val KEPT_APPLICATIONS = setOf("NETSCAPE2.0", "ANIMEXTS1.0", "ICCRGBG1012")

    /** [gif] without its metadata blocks, or null when it is not a GIF this can walk to its end. */
    fun strip(gif: ByteArray): ByteArray? {
        if (gif.size < 13 || String(gif, 0, 4, Charsets.ISO_8859_1) != "GIF8") return null
        var at = 13 + colorTableSize(gif[10])
        if (at > gif.size) return null
        val out = ByteArrayOutputStream(gif.size)
        out.write(gif, 0, at)
        while (at < gif.size) {
            when (gif[at].toInt() and 0xFF) {
                0x3B -> {
                    out.write(0x3B)
                    return out.toByteArray()
                }
                0x2C -> {
                    if (at + 10 > gif.size) return null
                    val end = subBlocksEnd(gif, at + 10 + colorTableSize(gif[at + 9]) + 1) ?: return null
                    out.write(gif, at, end - at)
                    at = end
                }
                0x21 -> {
                    if (at + 2 > gif.size) return null
                    val end = subBlocksEnd(gif, at + 2) ?: return null
                    if (keeps(gif, at)) out.write(gif, at, end - at)
                    at = end
                }
                else -> return null
            }
        }
        return null
    }

    private fun keeps(gif: ByteArray, at: Int): Boolean = when (gif[at + 1].toInt() and 0xFF) {
        0xFE -> false
        0xFF -> at + 14 <= gif.size && gif[at + 2] == 11.toByte() &&
            String(gif, at + 3, 11, Charsets.ISO_8859_1) in KEPT_APPLICATIONS
        else -> true
    }

    private fun colorTableSize(packed: Byte): Int =
        if (packed.toInt() and 0x80 != 0) 3 * (2 shl (packed.toInt() and 7)) else 0

    /** The position after the sub-block chain starting at [from], or null when it runs past the end. */
    private fun subBlocksEnd(b: ByteArray, from: Int): Int? {
        var pos = from
        while (pos < b.size) {
            val length = b[pos].toInt() and 0xFF
            pos++
            if (length == 0) return pos
            pos += length
        }
        return null
    }
}
