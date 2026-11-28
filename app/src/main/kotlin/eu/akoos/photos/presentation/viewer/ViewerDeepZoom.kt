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

import android.app.ActivityManager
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
import kotlin.math.roundToInt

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
 * The power-of-two subsample a part shown at [screenPerImagePixel] is read at: the coarsest that still gives at
 * least 0.8 of a read pixel per screen pixel, so a tile holds at most about 2.6 times the pixels it covers.
 */
internal fun deepZoomSampleSize(screenPerImagePixel: Float): Int {
    var sample = 1
    if (screenPerImagePixel > 0f) {
        while (sample * 2 * screenPerImagePixel <= MIN_DETAIL_INVERSE) sample *= 2
    }
    return sample
}

/** One square of the photo's tile grid at a subsample: [col] and [row] count tiles of [TILE_SIZE] read pixels. */
internal data class TileKey(val sample: Int, val col: Int, val row: Int)

/** The part of the photo, in upright pixels, that [key] covers, clamped to [image]. */
internal fun tileRegion(key: TileKey, image: IntSize): IntRect {
    val span = TILE_SIZE * key.sample
    return IntRect(
        key.col * span,
        key.row * span,
        min((key.col + 1) * span, image.width),
        min((key.row + 1) * span, image.height),
    )
}

/**
 * The part read for [key]: its region widened by one read pixel into each neighbour, so the smoothing at the
 * tile's edge blends with the next tile's pixels instead of repeating its own.
 */
internal fun tileReadRegion(key: TileKey, image: IntSize): IntRect {
    val region = tileRegion(key, image)
    return IntRect(
        max(region.left - key.sample, 0),
        max(region.top - key.sample, 0),
        min(region.right + key.sample, image.width),
        min(region.bottom + key.sample, image.height),
    )
}

/** The pixels of a tile read at [readSize] over [read] that show [region], leaving out the borrowed edge. */
internal fun tileSource(region: IntRect, read: IntRect, sample: Int, readSize: IntSize): IntRect {
    fun px(imagePixels: Int) = (imagePixels + sample - 1) / sample
    val left = px(region.left - read.left)
    val top = px(region.top - read.top)
    val right = max(readSize.width - px(read.right - region.right), left + 1)
    val bottom = max(readSize.height - px(read.bottom - region.bottom), top + 1)
    return IntRect(left, top, right, bottom)
}

/** The tiles at [sample] that [region] touches, the ones nearest its centre first. */
internal fun tilesCovering(region: IntRect, sample: Int, image: IntSize): List<TileKey> {
    if (region.width <= 0 || region.height <= 0) return emptyList()
    val span = TILE_SIZE * sample
    val c0 = region.left / span
    val r0 = region.top / span
    val c1 = (min(region.right, image.width) - 1) / span
    val r1 = (min(region.bottom, image.height) - 1) / span
    if (c1 < c0 || r1 < r0) return emptyList()
    val cx = (region.left + region.right) / 2f / span - 0.5f
    val cy = (region.top + region.bottom) / 2f / span - 0.5f
    val keys = ArrayList<TileKey>((c1 - c0 + 1) * (r1 - r0 + 1))
    for (row in r0..r1) for (col in c0..c1) keys += TileKey(sample, col, row)
    return keys.sortedBy { (it.col - cx) * (it.col - cx) + (it.row - cy) * (it.row - cy) }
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

/** Tiles read so far, least recently used first, held within [budgetBytes]. */
private class TileCache(private val budgetBytes: Long) {
    private val tiles = LinkedHashMap<TileKey, ImageBitmap>(64, 0.75f, true)
    private var bytes = 0L

    fun has(key: TileKey): Boolean = tiles.containsKey(key)

    fun touch(keys: List<TileKey>) = keys.forEach { tiles[it] }

    fun put(key: TileKey, bitmap: Bitmap, keep: Set<TileKey>) {
        tiles.put(key, bitmap.asImageBitmap())?.let { bytes -= it.byteCount() }
        bytes += bitmap.width.toLong() * bitmap.height * 4
        val eldest = tiles.entries.iterator()
        while (bytes > budgetBytes && eldest.hasNext()) {
            val entry = eldest.next()
            if (entry.key in keep) continue
            bytes -= entry.value.byteCount()
            eldest.remove()
        }
    }

    fun clear() {
        tiles.clear()
        bytes = 0L
    }

    /** The tiles to draw, coarse under fine, so a finer read covers the coarser one it replaces. */
    fun snapshot(): List<Pair<TileKey, ImageBitmap>> =
        tiles.entries.map { it.key to it.value }.sortedByDescending { it.first.sample }

    private fun ImageBitmap.byteCount(): Long = width.toLong() * height * 4
}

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
        ExifHelper.applyOrientation(bitmap, orientation).also { it.prepareToDraw() }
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
 * Draws the photo at [source] at its own detail, tile by tile, while the viewer is zoomed past
 * [DEEP_ZOOM_THRESHOLD], over the screen-sized decode underneath. It follows the same [scale] and [offset] as
 * that decode and reads the missing tiles once a pinch or pan has rested, nearest the centre first, keeping
 * read tiles within a few screens of pixels. [onImageSize] receives the photo's upright size once the file opens.
 */
@Composable
internal fun DeepZoomLayer(
    source: Uri,
    container: IntSize,
    scale: () -> Float,
    offset: () -> Offset,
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

    val cache = remember(source, container) { TileCache(tileBudgetBytes(context, container)) }
    var drawn by remember(source, container) { mutableStateOf(emptyList<Pair<TileKey, ImageBitmap>>()) }
    val currentScale by rememberUpdatedState(scale)
    val currentOffset by rememberUpdatedState(offset)
    LaunchedEffect(opened, cache) {
        val r = opened ?: return@LaunchedEffect
        val fit = fitScaleOf(r.upright, container)
        if (fit <= 0f || fit >= 1f) return@LaunchedEffect
        snapshotFlow { currentScale() to currentOffset() }.collectLatest { (s, o) ->
            delay(SETTLE_MS)
            if (s <= DEEP_ZOOM_THRESHOLD) {
                cache.clear()
                drawn = emptyList()
                return@collectLatest
            }
            val region = visibleImageRegion(r.upright, container, s, o, margin = PREFETCH_MARGIN) ?: return@collectLatest
            val wanted = tilesCovering(region, deepZoomSampleSize(fit * s), r.upright)
            val keep = wanted.toSet()
            cache.touch(wanted)
            for (key in wanted) {
                if (cache.has(key)) continue
                val bitmap = try {
                    withContext(Dispatchers.IO) { r.read(tileReadRegion(key, r.upright), key.sample) }
                } catch (_: OutOfMemoryError) {
                    null
                } ?: continue
                cache.put(key, bitmap, keep)
                drawn = cache.snapshot()
            }
        }
    }

    if (opened == null || drawn.isEmpty()) return
    val tiles = drawn
    Canvas(modifier) {
        val s = scale()
        if (s <= DEEP_ZOOM_THRESHOLD) return@Canvas
        val o = offset()
        val fit = fitScaleOf(opened.upright, container)
        if (fit <= 0f) return@Canvas
        val cx = container.width / 2f
        val cy = container.height / 2f
        val left = cx - opened.upright.width * fit / 2f
        val top = cy - opened.upright.height * fit / 2f
        fun screenX(imageX: Int) = (cx + (left + imageX * fit - cx) * s + o.x).roundToInt()
        fun screenY(imageY: Int) = (cy + (top + imageY * fit - cy) * s + o.y).roundToInt()
        for ((key, bitmap) in tiles) {
            val region = tileRegion(key, opened.upright)
            val x0 = screenX(region.left)
            val y0 = screenY(region.top)
            val x1 = screenX(region.right)
            val y1 = screenY(region.bottom)
            if (x1 <= 0 || y1 <= 0 || x0 >= size.width || y0 >= size.height) continue
            val src = tileSource(region, tileReadRegion(key, opened.upright), key.sample, IntSize(bitmap.width, bitmap.height))
            drawImage(
                image = bitmap,
                srcOffset = IntOffset(src.left, src.top),
                srcSize = IntSize(src.width, src.height),
                dstOffset = IntOffset(x0, y0),
                dstSize = IntSize(x1 - x0, y1 - y0),
                filterQuality = FilterQuality.Low,
            )
        }
    }
}

/** What the read tiles may hold: three screens of pixels, two on a phone the system marks as low on memory. */
private fun tileBudgetBytes(context: Context, container: IntSize): Long {
    val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    val screens = if (lowRam) 2L else 3L
    return container.width.toLong() * container.height * 4L * screens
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

private const val SETTLE_MS = 100L

/** Read pixels per side of a tile: small enough that one read is a short job and one upload a small one. */
internal const val TILE_SIZE = 512

/** How far past the screen tiles are read ahead, as a share of the part on screen. */
private const val PREFETCH_MARGIN = 0.05f

/** 1 / 0.8: a tile is read with no less than 0.8 of a pixel per screen pixel. */
private const val MIN_DETAIL_INVERSE = 1.25f

/** Where a reader is closed once its page is gone, after any read still running on it. */
private val closeScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
