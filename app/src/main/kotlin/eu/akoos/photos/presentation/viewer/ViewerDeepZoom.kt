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

package eu.akoos.photos.presentation.viewer

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import eu.akoos.photos.data.localcrypto.LocalFiles
import eu.akoos.photos.util.ExifHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

/** Zoom past which a photo's own pixels are drawn over the screen-sized decode. */
internal const val DEEP_ZOOM_THRESHOLD = 1.2f

/** The zoom ceiling for a photo the deep zoom can read: 8x the fit or 400 % of the photo's pixels, whichever
 *  is further, the same rule as the desktop viewer. */
internal fun deepZoomMaxScale(imageSize: IntSize, container: IntSize): Float {
    val fit = fitScaleOf(imageSize, container)
    if (fit <= 0f) return DEFAULT_MAX_SCALE
    return max(8f, 4f / fit)
}

/** The zoom ceiling for everything the deep zoom does not read: videos, and photos it cannot open. */
internal const val DEFAULT_MAX_SCALE = 6f

/** Screen pixels per photo pixel when [imageSize] is fitted into [container]. */
internal fun fitScaleOf(imageSize: IntSize, container: IntSize): Float {
    if (imageSize.width <= 0 || imageSize.height <= 0 || container.width <= 0 || container.height <= 0) return 0f
    return min(container.width.toFloat() / imageSize.width, container.height.toFloat() / imageSize.height)
}

/**
 * The part of the photo (in its upright pixels) on screen at [scale] and [offset], widened by [margin] of its
 * size on each side and clamped to the photo. The photo is fitted and centred in [container] and then scaled
 * about the container's centre and moved by [offset], as the viewer's graphics layer does. Null when none of it
 * is on screen.
 */
internal fun visibleImageRegion(
    imageSize: IntSize,
    container: IntSize,
    scale: Float,
    offset: Offset,
    margin: Float = 0f,
): IntRect? {
    val fit = fitScaleOf(imageSize, container)
    if (fit <= 0f || scale <= 0f) return null
    val cx = container.width / 2f
    val cy = container.height / 2f
    val left = cx - imageSize.width * fit / 2f
    val top = cy - imageSize.height * fit / 2f
    fun imageX(screenX: Float) = ((cx + (screenX - cx - offset.x) / scale) - left) / fit
    fun imageY(screenY: Float) = ((cy + (screenY - cy - offset.y) / scale) - top) / fit
    val x0 = imageX(0f)
    val x1 = imageX(container.width.toFloat())
    val y0 = imageY(0f)
    val y1 = imageY(container.height.toFloat())
    val padX = (x1 - x0) * margin
    val padY = (y1 - y0) * margin
    val l = floor(x0 - padX).toInt().coerceIn(0, imageSize.width)
    val t = floor(y0 - padY).toInt().coerceIn(0, imageSize.height)
    val r = ceil(x1 + padX).toInt().coerceIn(0, imageSize.width)
    val b = ceil(y1 + padY).toInt().coerceIn(0, imageSize.height)
    if (r <= l || b <= t) return null
    return IntRect(l, t, r, b)
}

/**
 * The power-of-two subsample to read a [region] at, so it lands at no fewer pixels than the screen shows it
 * at ([screenPerImagePixel]) while staying within [maxPixels].
 */
internal fun deepZoomSampleSize(region: IntSize, screenPerImagePixel: Float, maxPixels: Long): Int {
    var sample = 1
    if (screenPerImagePixel > 0f) {
        while (sample * 2 * screenPerImagePixel <= 1f) sample *= 2
    }
    while (region.width.toLong() / sample * (region.height.toLong() / sample) > maxPixels) sample *= 2
    return sample
}

/** Where [region] of a photo in upright pixels lies in the file's stored pixels, for an EXIF [orientation]. */
internal fun storedRegion(region: IntRect, orientation: Int, stored: IntSize): IntRect {
    val w = stored.width
    val h = stored.height
    return when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> IntRect(w - region.right, region.top, w - region.left, region.bottom)
        ExifInterface.ORIENTATION_ROTATE_180 -> IntRect(w - region.right, h - region.bottom, w - region.left, h - region.top)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> IntRect(region.left, h - region.bottom, region.right, h - region.top)
        ExifInterface.ORIENTATION_TRANSPOSE -> IntRect(region.top, region.left, region.bottom, region.right)
        ExifInterface.ORIENTATION_ROTATE_90 -> IntRect(region.top, h - region.right, region.bottom, h - region.left)
        ExifInterface.ORIENTATION_TRANSVERSE -> IntRect(w - region.bottom, h - region.right, w - region.top, h - region.left)
        ExifInterface.ORIENTATION_ROTATE_270 -> IntRect(w - region.bottom, region.left, w - region.top, region.right)
        else -> region
    }
}

/** The upright size of a photo stored at [stored] with EXIF [orientation]. */
internal fun uprightSize(stored: IntSize, orientation: Int): IntSize = when (orientation) {
    ExifInterface.ORIENTATION_TRANSPOSE, ExifInterface.ORIENTATION_ROTATE_90,
    ExifInterface.ORIENTATION_TRANSVERSE, ExifInterface.ORIENTATION_ROTATE_270 -> IntSize(stored.height, stored.width)
    else -> stored
}

/** A part of the photo read at full detail: [region] in upright pixels, drawn from [bitmap]. */
private class DeepZoomTile(val bitmap: ImageBitmap, val region: IntRect, val sample: Int)

/**
 * Reads parts of one photo at full detail. Only JPEG, PNG and WebP open, the formats whose stored pixels and
 * EXIF orientation the region decode reads alike; anything else, or a file that fails, gives no reader and the
 * viewer keeps its screen-sized decode.
 */
private class DeepZoomReader private constructor(
    private val decoder: BitmapRegionDecoder,
    private val orientation: Int,
) {
    private val lock = Mutex()
    private val stored = IntSize(decoder.width, decoder.height)
    val upright: IntSize = uprightSize(stored, orientation)

    suspend fun read(region: IntRect, sample: Int): Bitmap? = lock.withLock {
        if (decoder.isRecycled) return@withLock null
        val raw = storedRegion(region, orientation, stored)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = decoder.decodeRegion(Rect(raw.left, raw.top, raw.right, raw.bottom), options) ?: return@withLock null
        ExifHelper.applyOrientation(bitmap, orientation)
    }

    suspend fun close() = lock.withLock { decoder.recycle() }

    companion object {
        fun open(context: Context, source: Uri): DeepZoomReader? = try {
            val file = LocalFiles.fileOf(context, source)
            val plainPath = file?.takeUnless(LocalFiles::isEncrypted)?.path
                ?: source.path?.takeIf { source.scheme == "file" && file == null }
            val decoder = if (plainPath != null) {
                val readable = File(plainPath).inputStream().use { isRegionReadable(readHeader(it)) }
                @Suppress("DEPRECATION")
                if (readable) BitmapRegionDecoder.newInstance(plainPath, false) else null
            } else {
                // A content uri, or an encrypted file read through the provider that decrypts it.
                context.contentResolver.openInputStream(LocalFiles.readableUri(context, source))?.buffered()?.use {
                    it.mark(HEADER_BYTES)
                    val readable = isRegionReadable(readHeader(it))
                    it.reset()
                    when {
                        !readable -> null
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> BitmapRegionDecoder.newInstance(it)
                        else -> @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(it, false)
                    }
                }
            }
            decoder?.let {
                val orientation = if (plainPath != null) ExifHelper.readOrientation(File(plainPath))
                    else ExifHelper.readOrientation(context, source.toString())
                DeepZoomReader(it, orientation)
            }
        } catch (_: OutOfMemoryError) {
            null
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
}

/**
 * Draws the part of the photo at [source] that is on screen at its own detail while the viewer is zoomed past
 * [DEEP_ZOOM_THRESHOLD], over the screen-sized decode underneath. It follows the same [scale] and [offset] as
 * that decode, reads again once a pinch or pan has rested, and holds one part at a time, at most a few
 * screens of pixels. [onImageSize] receives the photo's upright size once the file opens.
 */
@Composable
internal fun DeepZoomLayer(
    source: Uri,
    container: IntSize,
    scale: Float,
    offset: Offset,
    onImageSize: (IntSize) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val reader by produceState<DeepZoomReader?>(null, source) {
        value = withContext(Dispatchers.IO) { DeepZoomReader.open(context.applicationContext, source) }
    }
    val opened = reader
    DisposableEffect(opened) {
        onDispose { if (opened != null) closeScope.launch { opened.close() } }
    }
    val reportSize by rememberUpdatedState(onImageSize)
    LaunchedEffect(opened) { opened?.let { reportSize(it.upright) } }

    var tile by remember(source) { mutableStateOf<DeepZoomTile?>(null) }
    val currentScale by rememberUpdatedState(scale)
    val currentOffset by rememberUpdatedState(offset)
    LaunchedEffect(opened, container) {
        val r = opened ?: return@LaunchedEffect
        snapshotFlow { currentScale to currentOffset }.collectLatest { (s, o) ->
            if (s <= DEEP_ZOOM_THRESHOLD) {
                tile = null
                return@collectLatest
            }
            delay(SETTLE_MS)
            val fit = fitScaleOf(r.upright, container)
            if (fit >= 1f) return@collectLatest
            val region = visibleImageRegion(r.upright, container, s, o, margin = 0.1f) ?: return@collectLatest
            val maxPixels = container.width.toLong() * container.height * MAX_SCREENS
            val sample = deepZoomSampleSize(IntSize(region.width, region.height), fit * s, maxPixels)
            val held = tile
            if (held != null && held.sample == sample && held.region.contains(region)) return@collectLatest
            val bitmap = try {
                withContext(Dispatchers.IO) { r.read(region, sample) }
            } catch (_: OutOfMemoryError) {
                null
            } ?: return@collectLatest
            tile = DeepZoomTile(bitmap.asImageBitmap(), region, sample)
        }
    }

    val shown = tile
    if (shown == null || scale <= DEEP_ZOOM_THRESHOLD || opened == null) return
    Canvas(modifier) {
        val fit = fitScaleOf(opened.upright, container)
        if (fit <= 0f) return@Canvas
        val cx = container.width / 2f
        val cy = container.height / 2f
        val left = cx - opened.upright.width * fit / 2f
        val top = cy - opened.upright.height * fit / 2f
        fun screenX(imageX: Int) = cx + (left + imageX * fit - cx) * scale + offset.x
        fun screenY(imageY: Int) = cy + (top + imageY * fit - cy) * scale + offset.y
        val x0 = screenX(shown.region.left)
        val y0 = screenY(shown.region.top)
        val x1 = screenX(shown.region.right)
        val y1 = screenY(shown.region.bottom)
        drawImage(
            image = shown.bitmap,
            dstOffset = IntOffset(x0.toInt(), y0.toInt()),
            dstSize = IntSize((x1 - x0).toInt(), (y1 - y0).toInt()),
            filterQuality = FilterQuality.High,
        )
    }
}

/** Whether a file starting with [header] is a JPEG, PNG or WebP. */
internal fun isRegionReadable(header: ByteArray): Boolean {
    fun at(i: Int) = header.getOrNull(i)?.toInt()?.and(0xFF)
    val jpeg = at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF
    val png = at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
    val webp = header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(header, 8, 4, Charsets.US_ASCII) == "WEBP"
    return jpeg || png || webp
}

private const val HEADER_BYTES = 12

private fun readHeader(input: java.io.InputStream): ByteArray {
    val buffer = ByteArray(HEADER_BYTES)
    var read = 0
    while (read < HEADER_BYTES) {
        val n = input.read(buffer, read, HEADER_BYTES - read)
        if (n < 0) break
        read += n
    }
    return buffer.copyOf(read)
}

private fun IntRect.contains(other: IntRect): Boolean =
    other.left >= left && other.top >= top && other.right <= right && other.bottom <= bottom

private const val SETTLE_MS = 120L

/** Most pixels one read may hold, in screens: the part on screen widened by a tenth on each side, read at up to
 *  twice the screen's detail along each edge. */
private const val MAX_SCREENS = 6L

/** Where a reader is closed once its page is gone, after any read still running on it. */
private val closeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
