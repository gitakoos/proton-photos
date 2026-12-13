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

package eu.akoos.photos.data.image

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.util.Log
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.decode.ContentMetadata
import coil.decode.DecodeResult
import coil.decode.DecodeUtils
import coil.decode.Decoder
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import coil.size.isOriginal
import com.awxkee.jxlcoder.JxlCoder
import com.awxkee.jxlcoder.PreferredColorConfig
import com.awxkee.jxlcoder.ScaleMode
import eu.akoos.photos.data.localcrypto.LocalFiles
import eu.akoos.photos.util.ExifHelper
import java.io.Closeable
import java.io.FileInputStream
import java.io.InputStream
import kotlin.math.roundToInt
import kotlinx.coroutines.runInterruptible

private const val TAG = "ExtraStillDecode"

/** Tells a JPEG XL file by its first bytes: the bare codestream or the ISO-BMFF container. Pure. */
object JxlFormat {
    private val CONTAINER = byteArrayOf(0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87.toByte(), 0x0A)

    fun isJxl(header: ByteArray): Boolean {
        val bare = header.size >= 2 && header[0] == 0xFF.toByte() && header[1] == 0x0A.toByte()
        return bare || (header.size >= CONTAINER.size && CONTAINER.indices.all { header[it] == CONTAINER[it] })
    }
}

/** The still formats Android's own decoders do not read, and what this app decodes them with. */
enum class ExtraStillKind { JXL, RAW_PREVIEW }

/** Upright decodes of the stills Android cannot read: JPEG XL through libjxl, a RAW through its stored JPEG preview. */
object ExtraStillDecode {

    /** Enough of a file to tell its format. */
    const val HEADER_BYTES = 16

    /** A requested original size is still capped here, so one huge file cannot take the heap. */
    private const val MAX_ORIGINAL_EDGE = 8192

    /** A file read whole because it cannot be read in place, or a preview, larger than this is skipped. */
    private const val MAX_IN_MEMORY_BYTES = 128L * 1024 * 1024

    /** The format of a file starting with [header], or null for one Android decodes or nothing here does. Pure. */
    fun kindOf(header: ByteArray): ExtraStillKind? = when {
        JxlFormat.isJxl(header) -> ExtraStillKind.JXL
        RawPreview.isRawContainer(header) -> ExtraStillKind.RAW_PREVIEW
        else -> null
    }

    /** The scale fitting [width] x [height] in the box and within [MAX_ORIGINAL_EDGE], never above 1. Pure. */
    fun fitScale(width: Int, height: Int, maxWidth: Int, maxHeight: Int): Double {
        if (width <= 0 || height <= 0) return 1.0
        val box = minOf(maxWidth.toDouble() / width, maxHeight.toDouble() / height)
        val cap = MAX_ORIGINAL_EDGE.toDouble() / maxOf(width, height)
        return minOf(1.0, box, cap)
    }

    /** The JPEG XL image in [bytes] decoded at [scale] of its size (1.0 for all of it). */
    fun decodeJxl(bytes: ByteArray, scale: (width: Int, height: Int) -> Double): Bitmap? {
        val size = JxlCoder.getSize(bytes) ?: return null
        if (size.width <= 0 || size.height <= 0) return null
        val s = scale(size.width, size.height).coerceAtMost(1.0)
        return if (s >= 1.0) {
            JxlCoder.decode(bytes, PreferredColorConfig.RGBA_8888, ScaleMode.FIT)
        } else {
            JxlCoder.decodeSampled(
                bytes,
                (size.width * s).roundToInt().coerceAtLeast(1),
                (size.height * s).roundToInt().coerceAtLeast(1),
                PreferredColorConfig.RGBA_8888,
                ScaleMode.FIT,
            )
        }
    }

    /** The RAW file's embedded preview, upright, reduced by the [sampleSize] picked from its upright size. */
    fun decodeRawPreview(bytes: SeekableBytes, sampleSize: (width: Int, height: Int) -> Int): Bitmap? {
        val preview = RawPreview.locate(bytes) ?: return null
        if (preview.length > MAX_IN_MEMORY_BYTES) return null
        val jpeg = bytes.readExactly(preview.offset, preview.length.toInt()) ?: return null
        jpeg[0] = 0xFF.toByte()
        val turned = preview.orientation in 5..8
        val uprightWidth = if (turned) preview.height else preview.width
        val uprightHeight = if (turned) preview.width else preview.height
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize(uprightWidth, uprightHeight).coerceAtLeast(1)
        }
        val decoded = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size, options) ?: return null
        val upright = ExifHelper.applyOrientation(decoded, preview.orientation)
        if (upright !== decoded) decoded.recycle()
        return upright
    }

    /** The JPEG XL or RAW still at [uri], upright and fitted inside [maxEdge]; null for any other file. */
    fun decodeUri(context: Context, uri: Uri, maxEdge: Int): Bitmap? = try {
        OpenedFile.open(context, uri)?.use { file ->
            val header = file.bytes.readExactly(0, minOf(HEADER_BYTES.toLong(), file.bytes.size).toInt())
            val decoded = when (header?.let(::kindOf)) {
                ExtraStillKind.JXL -> file.bytes.takeIf { it.size <= MAX_IN_MEMORY_BYTES }?.let { it.readExactly(0, it.size.toInt()) }?.let { all ->
                    decodeJxl(all) { w, h -> fitScale(w, h, maxEdge, maxEdge) }
                }
                ExtraStillKind.RAW_PREVIEW -> decodeRawPreview(file.bytes) { w, h -> sampleKeepingEdge(w, h, maxEdge) }
                null -> null
            }
            decoded?.let { fitInside(it, maxEdge) }
        }
    } catch (e: Exception) {
        Log.w(TAG, "decode failed for a ${uri.scheme} uri: ${e.javaClass.simpleName}")
        null
    }

    /** The largest power of two that keeps the longest side of [width] x [height] at or above [edge]. Pure. */
    fun sampleKeepingEdge(width: Int, height: Int, edge: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= edge) sample *= 2
        return sample
    }

    private fun fitInside(bitmap: Bitmap, maxEdge: Int): Bitmap {
        val longest = maxOf(bitmap.width, bitmap.height)
        if (longest <= maxEdge) return bitmap
        val scale = maxEdge.toFloat() / longest
        val scaled = Bitmap.createScaledBitmap(
            bitmap,
            (bitmap.width * scale).roundToInt().coerceAtLeast(1),
            (bitmap.height * scale).roundToInt().coerceAtLeast(1),
            true,
        )
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /** One file opened for reads at any position: in place when the descriptor can seek, else read whole. */
    internal class OpenedFile private constructor(val bytes: SeekableBytes, private val onClose: Closeable?) : Closeable {
        override fun close() {
            runCatching { onClose?.close() }
        }

        companion object {
            fun open(context: Context, uri: Uri): OpenedFile? {
                val readable = LocalFiles.readableUri(context, uri)
                val pfd = context.contentResolver.openFileDescriptor(readable, "r") ?: return null
                val stream = FileInputStream(pfd.fileDescriptor)
                val channel = stream.channel
                val size = runCatching { channel.size() }.getOrDefault(0L)
                val seekable = size > 0 && runCatching { channel.position(0); true }.getOrDefault(false)
                if (seekable) {
                    return OpenedFile(FileChannelBytes(channel)) {
                        runCatching { stream.close() }
                        pfd.close()
                    }
                }
                val all = try {
                    readCapped(stream)
                } finally {
                    runCatching { stream.close() }
                    runCatching { pfd.close() }
                }
                return all?.let { OpenedFile(ByteArrayBytes(it), null) }
            }

            fun of(bytes: SeekableBytes, onClose: Closeable?) = OpenedFile(bytes, onClose)

            internal fun readCapped(input: InputStream): ByteArray? {
                val out = java.io.ByteArrayOutputStream()
                val buffer = ByteArray(64 * 1024)
                var total = 0L
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_IN_MEMORY_BYTES) return null
                    out.write(buffer, 0, n)
                }
                return out.toByteArray()
            }
        }
    }
}

/** The first [count] bytes of this source, read without consuming them, or fewer when it is shorter. */
private fun ImageSource.peekHeader(count: Int): ByteArray? = try {
    val peek = source().peek()
    peek.request(count.toLong())
    peek.readByteArray(minOf(count.toLong(), peek.buffer.size))
} catch (e: Exception) {
    null
}

/** Coil's target size for a source of [srcWidth] x [srcHeight] under [options], as a scale of it, never above 1. */
private fun Options.scaleFor(srcWidth: Int, srcHeight: Int): Double {
    if (size.isOriginal) return ExtraStillDecode.fitScale(srcWidth, srcHeight, Int.MAX_VALUE, Int.MAX_VALUE)
    val dstWidth = size.targetWidth(scale) { srcWidth }
    val dstHeight = size.targetHeight(scale) { srcHeight }
    val multiplier = DecodeUtils.computeSizeMultiplier(srcWidth, srcHeight, dstWidth, dstHeight, scale)
    return minOf(multiplier, ExtraStillDecode.fitScale(srcWidth, srcHeight, Int.MAX_VALUE, Int.MAX_VALUE))
}

/** Decodes a JPEG XL still for every image surface that loads through Coil. */
class JxlStillDecoder(private val source: ImageSource, private val options: Options) : Decoder {

    override suspend fun decode(): DecodeResult? = runInterruptible {
        val bytes = source.source().readByteArray()
        var sampled = false
        val bitmap = ExtraStillDecode.decodeJxl(bytes) { w, h ->
            options.scaleFor(w, h).also { sampled = it < 1.0 }
        } ?: return@runInterruptible null
        DecodeResult(drawable = BitmapDrawable(options.context.resources, bitmap), isSampled = sampled)
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? {
            val header = result.source.peekHeader(ExtraStillDecode.HEADER_BYTES) ?: return null
            if (!JxlFormat.isJxl(header)) return null
            return JxlStillDecoder(result.source, options)
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }
}

/** Shows a RAW Android cannot decode through its stored JPEG preview; one Android reads goes on to Coil's decoder. */
class RawPreviewDecoder(private val source: ImageSource, private val options: Options) : Decoder {

    override suspend fun decode(): DecodeResult? = runInterruptible {
        if (platformReadsBounds()) return@runInterruptible null
        val file = openRandomAccess() ?: return@runInterruptible null
        val bitmap = file.use { opened ->
            ExtraStillDecode.decodeRawPreview(opened.bytes) { w, h ->
                if (options.size.isOriginal) {
                    1
                } else {
                    DecodeUtils.calculateInSampleSize(
                        w, h,
                        options.size.targetWidth(options.scale) { w },
                        options.size.targetHeight(options.scale) { h },
                        options.scale,
                    )
                }
            }
        } ?: return@runInterruptible null
        DecodeResult(drawable = BitmapDrawable(options.context.resources, bitmap), isSampled = true)
    }

    /** The same bounds read Coil's own decoder starts with, on a peek, so the bytes stay unread. */
    private fun platformReadsBounds(): Boolean = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeStream(source.source().peek().inputStream(), null, bounds)
        bounds.outWidth > 0 && bounds.outHeight > 0
    } catch (e: Exception) {
        false
    }

    @OptIn(ExperimentalCoilApi::class)
    private fun openRandomAccess(): ExtraStillDecode.OpenedFile? {
        source.fileOrNull()?.let { path ->
            val stream = FileInputStream(path.toFile())
            return ExtraStillDecode.OpenedFile.of(FileChannelBytes(stream.channel), stream)
        }
        (source.metadata as? ContentMetadata)?.let { meta ->
            return ExtraStillDecode.OpenedFile.open(options.context, meta.uri)
        }
        val all = ExtraStillDecode.OpenedFile.readCapped(source.source().inputStream()) ?: return null
        return ExtraStillDecode.OpenedFile.of(ByteArrayBytes(all), null)
    }

    class Factory : Decoder.Factory {
        override fun create(result: SourceResult, options: Options, imageLoader: ImageLoader): Decoder? {
            val header = result.source.peekHeader(ExtraStillDecode.HEADER_BYTES) ?: return null
            if (!RawPreview.isRawContainer(header)) return null
            return RawPreviewDecoder(result.source, options)
        }

        override fun equals(other: Any?) = other is Factory

        override fun hashCode() = javaClass.hashCode()
    }
}
