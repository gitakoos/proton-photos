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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import eu.akoos.photos.data.localcrypto.LocalFiles
import eu.akoos.photos.util.ExifHelper
import eu.akoos.photos.util.UltraHdrUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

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

    /** Adds [bitmap] and returns the tiles evicted to stay within the budget, never one in [keep]. */
    fun put(key: TileKey, bitmap: Bitmap, keep: Set<TileKey>): List<ImageBitmap> {
        val evicted = ArrayList<ImageBitmap>()
        tiles.put(key, bitmap.asImageBitmap())?.let { bytes -= it.byteCount(); evicted += it }
        bytes += bitmap.width.toLong() * bitmap.height * 4
        val eldest = tiles.entries.iterator()
        while (bytes > budgetBytes && eldest.hasNext()) {
            val entry = eldest.next()
            if (entry.key in keep) continue
            bytes -= entry.value.byteCount()
            evicted += entry.value
            eldest.remove()
        }
        return evicted
    }

    /** Empties the cache and returns every tile it held. */
    fun clear(): List<ImageBitmap> {
        val all = tiles.values.toList()
        tiles.clear()
        bytes = 0L
        return all
    }

    /** The tiles to draw, coarse under fine, so a finer read covers the coarser one it replaces. */
    fun snapshot(): List<Pair<TileKey, ImageBitmap>> =
        tiles.entries.map { it.key to it.value }.sortedByDescending { it.first.sample }

    private fun ImageBitmap.byteCount(): Long = width.toLong() * height * 4
}

/**
 * What the deep zoom needs to know about a photo before reading any of it: its upright size and EXIF
 * orientation, read from the file's header. Only the still formats the region decode reads qualify
 * ([isRegionReadable]); it hands back the stored pixels, which the EXIF orientation turns upright as it does the base.
 */
internal class DeepZoomInfo(
    val source: Uri,
    val plainPath: String?,
    val upright: IntSize,
    val orientation: Int,
)

/** The [DeepZoomInfo] of the photo at [source], or null when the deep zoom cannot read it. */
internal suspend fun readDeepZoomInfo(context: Context, source: Uri): DeepZoomInfo? = withContext(Dispatchers.IO) {
    try {
        val file = LocalFiles.fileOf(context, source)
        val plainPath = file?.takeUnless(LocalFiles::isEncrypted)?.path
            ?: source.path?.takeIf { source.scheme == "file" && file == null }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val readable = openStream(context, source, plainPath)?.buffered()?.use {
            it.mark(HEADER_BYTES)
            val header = readHeader(it)
            it.reset()
            isRegionReadable(header).also { ok -> if (ok) BitmapFactory.decodeStream(it, null, bounds) }
        } == true
        if (!readable || bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null
        val orientation = if (plainPath != null) ExifHelper.readOrientation(File(plainPath))
            else ExifHelper.readOrientation(context, source.toString())
        DeepZoomInfo(source, plainPath, uprightSize(IntSize(bounds.outWidth, bounds.outHeight), orientation), orientation)
    } catch (t: Throwable) {
        if (t is kotlinx.coroutines.CancellationException) throw t
        null
    }
}

private fun openStream(context: Context, source: Uri, plainPath: String?): java.io.InputStream? =
    if (plainPath != null) File(plainPath).inputStream()
    // A content uri, or an encrypted file read through the provider that decrypts it.
    else context.contentResolver.openInputStream(LocalFiles.readableUri(context, source))

/** Reads parts of one photo at full detail. It holds the compressed file in memory, so it lives only while zoomed. */
private class DeepZoomReader private constructor(
    private val decoder: BitmapRegionDecoder,
    private val orientation: Int,
) {
    private val lock = Mutex()
    private val stored = IntSize(decoder.width, decoder.height)

    /** [region] in upright pixels at [sample]; held in graphics memory alone unless [forSoftwareCanvas]. */
    suspend fun read(region: IntRect, sample: Int, forSoftwareCanvas: Boolean = false): Bitmap? = lock.withLock {
        if (decoder.isRecycled) return@withLock null
        val raw = storedRegion(region, orientation, stored)
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bitmap = decoder.decodeRegion(Rect(raw.left, raw.top, raw.right, raw.bottom), options) ?: return@withLock null
        val upright = ExifHelper.applyOrientation(bitmap, orientation)
        if (upright !== bitmap) bitmap.recycle()
        if (forSoftwareCanvas) upright else toGpuOnly(upright)
    }

    /** The tile held in graphics memory alone, so it is not kept twice once drawn; the decoded copy if that fails. */
    private fun toGpuOnly(bitmap: Bitmap): Bitmap {
        val gpu = try {
            bitmap.copy(Bitmap.Config.HARDWARE, false)
        } catch (_: RuntimeException) {
            null
        }
        if (gpu == null) return bitmap.also { it.prepareToDraw() }
        bitmap.recycle()
        return gpu
    }

    suspend fun close() = lock.withLock { decoder.recycle() }

    companion object {
        fun open(context: Context, info: DeepZoomInfo): DeepZoomReader? = try {
            val decoder = if (info.plainPath != null) {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(info.plainPath, false)
            } else {
                openStream(context, info.source, null)?.buffered()?.use {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BitmapRegionDecoder.newInstance(it)
                    else @Suppress("DEPRECATION") BitmapRegionDecoder.newInstance(it, false)
                }
            }
            decoder?.let { DeepZoomReader(it, info.orientation) }
        } catch (_: OutOfMemoryError) {
            null
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        }
    }
}

/**
 * The part [region] (in upright pixels) of the photo [info] describes, read at [sample], as a bitmap a software
 * canvas can draw. Null when the file cannot be read or the part does not fit in memory.
 */
internal suspend fun readDeepZoomPart(context: Context, info: DeepZoomInfo, region: IntRect, sample: Int): Bitmap? =
    withContext(Dispatchers.IO) {
        val reader = DeepZoomReader.open(context.applicationContext, info) ?: return@withContext null
        try {
            reader.read(region, sample, forSoftwareCanvas = true)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            null
        } finally {
            reader.close()
        }
    }

/** Bumped when the system asks the app to give memory back; every deep zoom layer then drops its tiles. */
private val trimGeneration = MutableStateFlow(0)

/** Drops the tiles of every deep zoom layer. */
internal fun trimDeepZoomMemory() {
    trimGeneration.value++
}

/**
 * Draws the photo at [source] at its own detail, tile by tile, while the viewer is zoomed past
 * [DEEP_ZOOM_THRESHOLD], over the screen-sized decode underneath. It follows the same [scale] and [offset] as
 * that decode and reads the missing tiles once a pinch or pan has rested, nearest the centre first, within a
 * fixed memory budget. The file is opened for reading only while zoomed in. [onImageSize] receives the photo's
 * upright size once its header is read.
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
    var info by remember(source) { mutableStateOf<DeepZoomInfo?>(null) }
    LaunchedEffect(source) { info = readDeepZoomInfo(context.applicationContext, source) }
    val known = info ?: return
    val reportSize by rememberUpdatedState(onImageSize)
    LaunchedEffect(known) { reportSize(known.upright) }
    DeepZoomTiles(known, container, scale, offset, modifier)
}

/**
 * The tiles of the photo [info] describes, drawn at [scale] and [offset] over a coarser decode of the whole
 * photo while the view is zoomed past [DEEP_ZOOM_THRESHOLD]. The missing tiles are read once the view has
 * rested for a moment, nearest the centre first, within a fixed memory budget, and all of them are freed when
 * the view zooms back out or this leaves the screen. With [steadyWhileSameTiles] a view that moves but still
 * wants the same tiles counts as resting, for one that seldom stands still, such as one the phone's tilt pans.
 */
@Composable
internal fun DeepZoomTiles(
    info: DeepZoomInfo,
    container: IntSize,
    scale: () -> Float,
    offset: () -> Offset,
    modifier: Modifier = Modifier,
    steadyWhileSameTiles: Boolean = false,
) {
    val context = LocalContext.current
    val budget = remember(container) { tileBudgetBytes(context, container) }
    val cache = remember(info, container) { TileCache(budget) }
    var drawn by remember(info, container) { mutableStateOf(emptyList<Pair<TileKey, ImageBitmap>>()) }
    val currentScale by rememberUpdatedState(scale)
    val currentOffset by rememberUpdatedState(offset)
    val rereadOnNextMove = remember(cache) { AtomicBoolean(false) }
    LaunchedEffect(cache) {
        trimGeneration.drop(1).collect {
            val gone = cache.clear()
            drawn = emptyList()
            recycleOnceUndrawn(gone)
            rereadOnNextMove.set(true)
        }
    }
    LaunchedEffect(info, cache) {
        val fit = fitScaleOf(info.upright, container)
        if (fit <= 0f || fit >= 1f) return@LaunchedEffect
        var reader: DeepZoomReader? = null
        fun release() {
            reader?.let { closeScope.launch { it.close() } }
            reader = null
            val gone = cache.clear()
            drawn = emptyList()
            recycleOnceUndrawn(gone)
        }
        try {
            snapshotFlow { currentScale() to currentOffset() }
                .map { (s, o) -> wantedTiles(info.upright, container, s, o, fit, budget) }
                .distinctUntilChanged { old, new ->
                    steadyWhileSameTiles && !rereadOnNextMove.get() && old?.toSet() == new?.toSet()
                }
                .collectLatest { wanted ->
                    delay(SETTLE_MS)
                    rereadOnNextMove.set(false)
                    if (wanted == null) {
                        release()
                        return@collectLatest
                    }
                    if (wanted.isEmpty()) return@collectLatest
                    val r = reader ?: withContext(Dispatchers.IO) { DeepZoomReader.open(context.applicationContext, info) }
                        ?.also { reader = it }
                    if (r == null) {
                        rereadOnNextMove.set(true)
                        return@collectLatest
                    }
                    val keep = wanted.toSet()
                    cache.touch(wanted)
                    for (key in wanted) {
                        if (cache.has(key)) continue
                        val bitmap = try {
                            withContext(Dispatchers.IO) { r.read(tileReadRegion(key, info.upright), key.sample) }
                        } catch (_: OutOfMemoryError) {
                            null
                        }
                        if (bitmap == null) {
                            rereadOnNextMove.set(true)
                            continue
                        }
                        val evicted = cache.put(key, bitmap, keep)
                        drawn = cache.snapshot()
                        recycleOnceUndrawn(evicted)
                    }
                }
        } finally {
            release()
        }
    }

    if (drawn.isEmpty()) return
    val tiles = drawn
    Canvas(modifier) {
        val s = scale()
        if (s <= DEEP_ZOOM_THRESHOLD) return@Canvas
        val o = offset()
        val fit = fitScaleOf(info.upright, container)
        if (fit <= 0f) return@Canvas
        val cx = container.width / 2f
        val cy = container.height / 2f
        val left = cx - info.upright.width * fit / 2f
        val top = cy - info.upright.height * fit / 2f
        fun screenX(imageX: Int) = (cx + (left + imageX * fit - cx) * s + o.x).roundToInt()
        fun screenY(imageY: Int) = (cy + (top + imageY * fit - cy) * s + o.y).roundToInt()
        for ((key, bitmap) in tiles) {
            val region = tileRegion(key, info.upright)
            val x0 = screenX(region.left)
            val y0 = screenY(region.top)
            val x1 = screenX(region.right)
            val y1 = screenY(region.bottom)
            if (x1 <= 0 || y1 <= 0 || x0 >= size.width || y0 >= size.height) continue
            val src = tileSource(region, tileReadRegion(key, info.upright), key.sample, IntSize(bitmap.width, bitmap.height))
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

/**
 * What the view at [scale] and [offset] wants of the tiles: null at or below [DEEP_ZOOM_THRESHOLD], where they
 * are let go, otherwise the ones [tilesWithin] picks, none when the photo is off screen.
 */
internal fun wantedTiles(
    image: IntSize,
    container: IntSize,
    scale: Float,
    offset: Offset,
    fit: Float,
    budgetBytes: Long,
): List<TileKey>? =
    if (scale <= DEEP_ZOOM_THRESHOLD) null
    else tilesWithin(image, container, scale, offset, fit, budgetBytes).orEmpty()

/**
 * The tiles to read for the view at [scale] and [offset]: those on screen plus a small margin, at the finest
 * sample whose tiles fit in [budgetBytes]. The margin goes first, then the sample coarsens, so the tiles on
 * screen never hold more than the budget. Null when none of the photo is on screen.
 */
internal fun tilesWithin(
    image: IntSize,
    container: IntSize,
    scale: Float,
    offset: Offset,
    fit: Float,
    budgetBytes: Long,
): List<TileKey>? {
    var sample = deepZoomSampleSize(fit * scale)
    while (true) {
        for (margin in floatArrayOf(PREFETCH_MARGIN, 0f)) {
            val region = visibleImageRegion(image, container, scale, offset, margin) ?: return null
            val tiles = tilesCovering(region, sample, image)
            if (tiles.sumOf { tileBytes(it, image) } <= budgetBytes) return tiles
        }
        if (TILE_SIZE * sample >= max(image.width, image.height)) return emptyList()
        sample *= 2
    }
}

/** The bytes a tile holds once read, its borrowed border included. */
internal fun tileBytes(key: TileKey, image: IntSize): Long {
    val read = tileReadRegion(key, image)
    val w = (read.width + key.sample - 1) / key.sample
    val h = (read.height + key.sample - 1) / key.sample
    return w.toLong() * h * 4
}

/**
 * Frees [tiles] once no frame draws them any more: the list they were drawn from has already been replaced, and
 * a frame or two later the last one that used them is on screen. Waiting for the collector would leave them in
 * graphics memory long after a zoom-out.
 */
private fun recycleOnceUndrawn(tiles: List<ImageBitmap>) {
    if (tiles.isEmpty()) return
    closeScope.launch(Dispatchers.Main) {
        delay(RECYCLE_DELAY_MS)
        tiles.forEach { it.asAndroidBitmap().recycle() }
    }
}

/** Well past the frames that may still draw a tile after its list was replaced. */
private const val RECYCLE_DELAY_MS = 500L

/** What the read tiles may hold: four screens of pixels, two on a phone the system marks as low on memory. */
private fun tileBudgetBytes(context: Context, container: IntSize): Long {
    val lowRam = (context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager)?.isLowRamDevice == true
    val screens = if (lowRam) 2L else 4L
    return container.width.toLong() * container.height * 4L * screens
}

/**
 * Whether a file starting with [header] is a still image the region decode reads on [sdk]: a JPEG, PNG or still
 * WebP, a still HEIF from Android 9 and a still AVIF from Android 14. An animated WebP or an image sequence is drawn
 * as it plays.
 */
internal fun isRegionReadable(header: ByteArray, sdk: Int = Build.VERSION.SDK_INT): Boolean {
    fun at(i: Int) = header.getOrNull(i)?.toInt()?.and(0xFF)
    val jpeg = at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF
    val png = at(0) == 0x89 && at(1) == 0x50 && at(2) == 0x4E && at(3) == 0x47
    val webp = header.size >= 12 && String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
        String(header, 8, 4, Charsets.US_ASCII) == "WEBP"
    val animated = webp && header.size >= 21 && String(header, 12, 4, Charsets.US_ASCII) == "VP8X" &&
        (at(20) ?: 0) and WEBP_ANIMATION_FLAG != 0
    val brand = if (header.size >= 12 && String(header, 4, 4, Charsets.US_ASCII) == "ftyp") {
        String(header, 8, 4, Charsets.US_ASCII)
    } else {
        ""
    }
    val heif = brand in HEIF_STILL_BRANDS && sdk >= Build.VERSION_CODES.P
    val avif = brand == AVIF_STILL_BRAND && sdk >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
    return jpeg || png || (webp && !animated) || heif || avif
}

/**
 * The [DeepZoomInfo] of a photo the panorama can draw in tiles, or null for one it decodes whole. A photo with a
 * gain map is left whole: its tiles could come out brighter than the base they are drawn over.
 */
internal suspend fun readPanoramaDeepZoomInfo(context: Context, source: Uri): DeepZoomInfo? {
    val info = readDeepZoomInfo(context, source) ?: return null
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return info
    val gainMap = withContext(Dispatchers.IO) {
        try {
            openStream(context, source, info.plainPath)?.buffered()?.use { UltraHdrUtil.hasGainMap(it) } ?: true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            true
        }
    }
    return info.takeUnless { gainMap }
}

/** The panorama strip in pixels: the photo at the container's height, as wide as that makes it. */
internal fun panoramaStripSize(image: IntSize, container: IntSize): IntSize {
    if (image.width <= 0 || image.height <= 0 || container.height <= 0) return IntSize.Zero
    val width = (image.width * container.height.toFloat() / image.height).roundToInt()
    return IntSize(max(width, 1), container.height)
}

/** The deep zoom scale at which the fitted photo fills the container's height, as the panorama strip does. */
internal fun panoramaScale(image: IntSize, container: IntSize): Float {
    val fit = fitScaleOf(image, container)
    if (fit <= 0f) return 1f
    return container.height.toFloat() / image.height / fit
}

/**
 * The deep zoom offset that puts the photo where the panorama strip scrolled by [scroll] pixels shows it. A
 * strip narrower than the container sits in its middle, unscrolled.
 */
internal fun panoramaOffset(image: IntSize, container: IntSize, scroll: Int): Offset {
    if (image.height <= 0) return Offset.Zero
    val stripWidth = image.width * container.height.toFloat() / image.height
    return Offset(max(stripWidth - container.width, 0f) / 2f - scroll, 0f)
}

/**
 * The size the whole panorama strip is decoded at under its tiles: the strip, the photo itself or
 * [PANORAMA_BASE_SCREENS] screens of pixels, whichever is least.
 */
internal fun panoramaBaseSize(image: IntSize, container: IntSize): IntSize {
    val strip = panoramaStripSize(image, container)
    if (strip.width <= 0 || container.width <= 0) return IntSize.Zero
    val budget = container.width.toDouble() * container.height * PANORAMA_BASE_SCREENS
    val shrink = minOf(
        1.0,
        image.height.toDouble() / strip.height,
        sqrt(budget / (strip.width.toDouble() * strip.height)),
    )
    return IntSize(max((strip.width * shrink).roundToInt(), 1), max((strip.height * shrink).roundToInt(), 1))
}

/** Whether the panorama base is coarse enough that the strip on screen needs the photo's tiles over it. */
internal fun panoramaNeedsTiles(image: IntSize, container: IntSize): Boolean {
    val base = panoramaBaseSize(image, container)
    val shown = min(panoramaStripSize(image, container).width, image.width)
    return base.width > 0 && base.width * DEEP_ZOOM_THRESHOLD < shown
}

/**
 * The most a panorama the tiles cannot read is decoded at: the container's height, so it stays as sharp as it
 * scrolls, and no wider than one bitmap may hold to be drawn.
 */
internal fun panoramaSingleDecodeSize(container: IntSize): IntSize {
    if (container.width <= 0 || container.height <= 0) return IntSize.Zero
    val byCanvas = MAX_DRAWN_BITMAP_BYTES / (4L * container.height)
    return IntSize(max(byCanvas, 1L).toInt(), container.height)
}

/** Screens of pixels the panorama base under the tiles may hold. */
private const val PANORAMA_BASE_SCREENS = 2


/** The largest bitmap a canvas draws; a bigger one throws. */
private const val MAX_DRAWN_BITMAP_BYTES = 100L * 1024 * 1024

/** The VP8X header bit that marks a WebP as animated. */
private const val WEBP_ANIMATION_FLAG = 0x02

/** Enough of the file to tell the format and, for a WebP, whether it is animated. */
private const val HEADER_BYTES = 21

/** The major brands of a still HEIF image; `msf1`, `hevc` and `avis` mark sequences. */
private val HEIF_STILL_BRANDS = setOf("heic", "heix", "mif1")
private const val AVIF_STILL_BRAND = "avif"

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
