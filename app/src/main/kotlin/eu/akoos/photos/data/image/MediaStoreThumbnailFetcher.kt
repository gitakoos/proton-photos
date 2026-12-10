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

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.provider.MediaStore
import android.util.Size
import androidx.core.graphics.drawable.toDrawable
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.DecodeUtils
import coil.fetch.DrawableResult
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.request.ImageRequest
import coil.request.Options
import coil.size.Dimension
import coil.size.Scale
import kotlinx.coroutines.job
import kotlin.coroutines.cancellation.CancellationException
import kotlin.coroutines.coroutineContext
import kotlin.math.roundToInt

/** Serves an opted-in tile of an on-device still from the system thumbnail store, sized as Coil's own decode would be; null falls through. */
class MediaStoreThumbnailFetcher(
    private val uri: Uri,
    private val options: Options,
    private val store: ThumbnailStore,
) : Fetcher {

    interface ThumbnailStore {
        fun mimeType(uri: Uri): String?
        fun load(uri: Uri, width: Int, height: Int, signal: CancellationSignal): Bitmap
    }

    override suspend fun fetch(): FetchResult? {
        val mime = runCatching { store.mimeType(uri) }.getOrNull()?.lowercase() ?: return null
        if (mime !in THUMBNAILED_TYPES) return null
        val dstWidth = (options.size.width as? Dimension.Pixels)?.px ?: return null
        val dstHeight = (options.size.height as? Dimension.Pixels)?.px ?: return null
        // A cropped tile needs its short side at full size, so ask for a larger box than the tile.
        val ask = if (options.scale == Scale.FILL) 2 else 1
        val signal = CancellationSignal()
        val cancelOnCompletion = coroutineContext.job.invokeOnCompletion { signal.cancel() }
        val loaded = try {
            store.load(uri, dstWidth * ask, dstHeight * ask, signal)
        } catch (e: CancellationException) {
            throw e
        } catch (e: OperationCanceledException) {
            throw CancellationException("thumbnail load cancelled", e)
        } catch (e: Exception) {
            return null
        } finally {
            cancelOnCompletion.dispose()
        }
        val sized = scaledLikeCoil(loaded, dstWidth, dstHeight, options.scale)
        val drawn = if (options.config == Bitmap.Config.HARDWARE && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            sized.copy(Bitmap.Config.HARDWARE, false)?.also { sized.recycle() } ?: sized
        } else {
            sized
        }
        return DrawableResult(
            drawable = drawn.toDrawable(options.context.resources),
            isSampled = true,
            dataSource = DataSource.DISK,
        )
    }

    class Factory(
        private val sdkInt: Int = Build.VERSION.SDK_INT,
        private val store: ((Options) -> ThumbnailStore)? = null,
    ) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            if (sdkInt < Build.VERSION_CODES.Q) return null
            if (options.parameters.value<Boolean>(PARAM_PREFER_THUMBNAIL) != true) return null
            if (data.scheme != ContentResolver.SCHEME_CONTENT || data.authority != MediaStore.AUTHORITY) return null
            if ("video" in data.pathSegments) return null
            val width = (options.size.width as? Dimension.Pixels)?.px ?: return null
            val height = (options.size.height as? Dimension.Pixels)?.px ?: return null
            if (width > MAX_TILE_PX || height > MAX_TILE_PX) return null
            val source = store?.invoke(options) ?: ResolverThumbnailStore(options.context.contentResolver)
            return MediaStoreThumbnailFetcher(data, options, source)
        }
    }

    private class ResolverThumbnailStore(private val resolver: ContentResolver) : ThumbnailStore {
        override fun mimeType(uri: Uri): String? = resolver.getType(uri)
        override fun load(uri: Uri, width: Int, height: Int, signal: CancellationSignal): Bitmap {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) throw UnsupportedOperationException("no system thumbnails")
            return resolver.loadThumbnail(uri, Size(width, height), signal)
        }
    }

    companion object {
        const val PARAM_PREFER_THUMBNAIL = "eu.akoos.photos.preferMediaStoreThumbnail"

        /** Largest requested side served from the system thumbnail; larger requests decode the file. */
        const val MAX_TILE_PX = 512

        // GIF keeps its animation, and RAW, JPEG XL and AVIF keep the app's own decoders.
        private val THUMBNAILED_TYPES = setOf(
            "image/jpeg", "image/png", "image/webp", "image/heic", "image/heif", "image/bmp",
        )

        internal fun scaledLikeCoil(bitmap: Bitmap, dstWidth: Int, dstHeight: Int, scale: Scale): Bitmap {
            val multiplier = DecodeUtils.computeSizeMultiplier(bitmap.width, bitmap.height, dstWidth, dstHeight, scale)
            val width = (bitmap.width * multiplier).roundToInt().coerceAtLeast(1)
            val height = (bitmap.height * multiplier).roundToInt().coerceAtLeast(1)
            if (width == bitmap.width && height == bitmap.height) return bitmap
            return Bitmap.createScaledBitmap(bitmap, width, height, true).also {
                if (it !== bitmap) bitmap.recycle()
            }
        }
    }
}

/** Lets a small tile of an on-device still come from the system thumbnail; see [MediaStoreThumbnailFetcher]. */
fun ImageRequest.Builder.preferMediaStoreThumbnail(): ImageRequest.Builder =
    setParameter(MediaStoreThumbnailFetcher.PARAM_PREFER_THUMBNAIL, true, memoryCacheKey = null)
