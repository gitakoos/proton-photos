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
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.CancellationSignal
import coil.ImageLoader
import coil.fetch.DrawableResult
import coil.request.Options
import coil.request.Parameters
import coil.size.Scale
import coil.size.Size
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MediaStoreThumbnailFetcherTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val imageLoader = ImageLoader(context)

    private val photo = Uri.parse("content://media/external/images/media/42")
    private val video = Uri.parse("content://media/external/video/media/42")

    private class FakeStore(
        private val mime: String? = "image/jpeg",
        private val thumbnail: () -> Bitmap = { Bitmap.createBitmap(640, 480, Bitmap.Config.ARGB_8888) },
    ) : MediaStoreThumbnailFetcher.ThumbnailStore {
        var askedWidth = 0
        var askedHeight = 0
        override fun mimeType(uri: Uri): String? = mime
        override fun load(uri: Uri, width: Int, height: Int, signal: CancellationSignal): Bitmap {
            askedWidth = width
            askedHeight = height
            return thumbnail()
        }
    }

    @After
    fun shutDownLoader() {
        imageLoader.shutdown()
    }

    private fun options(size: Size = Size(320, 320), optedIn: Boolean = true, scale: Scale = Scale.FILL) = Options(
        context = context,
        size = size,
        scale = scale,
        parameters = if (optedIn) {
            Parameters.Builder().set(MediaStoreThumbnailFetcher.PARAM_PREFER_THUMBNAIL, true).build()
        } else {
            Parameters.EMPTY
        },
    )

    private fun factory(store: FakeStore = FakeStore(), sdkInt: Int = 34) =
        MediaStoreThumbnailFetcher.Factory(sdkInt = sdkInt, store = { store })

    @Test
    fun `claims a tile-sized request for an on-device photo`() {
        assertNotNull(factory().create(photo, options(), imageLoader))
    }

    @Test
    fun `claims the tiny hidden-tile request`() {
        assertNotNull(factory().create(photo, options(size = Size(24, 24)), imageLoader))
    }

    @Test
    fun `declines a request larger than a tile`() {
        assertNull(factory().create(photo, options(size = Size(1080, 1080)), imageLoader))
    }

    @Test
    fun `declines a full-size request`() {
        assertNull(factory().create(photo, options(size = Size.ORIGINAL), imageLoader))
    }

    @Test
    fun `declines a request that did not opt in`() {
        assertNull(factory().create(photo, options(optedIn = false), imageLoader))
    }

    @Test
    fun `declines an on-device video`() {
        assertNull(factory().create(video, options(), imageLoader))
    }

    @Test
    fun `declines a file and another provider's content uri`() {
        assertNull(factory().create(Uri.parse("file:///data/user/0/app/cache/thumbnails/a.jpg"), options(), imageLoader))
        assertNull(factory().create(Uri.parse("content://com.example.files/images/42"), options(), imageLoader))
    }

    @Test
    fun `falls back to the file decode below Android 10`() {
        assertNull(factory(sdkInt = 28).create(photo, options(), imageLoader))
    }

    @Test
    fun `a cropped tile comes back at the size Coil's own decode gives`() = runTest {
        val result = factory().create(photo, options(), imageLoader)!!.fetch() as DrawableResult

        val bitmap = (result.drawable as BitmapDrawable).bitmap
        assertEquals(427, bitmap.width)
        assertEquals(320, bitmap.height)
    }

    @Test
    fun `a cropped tile asks the system for twice the tile box`() = runTest {
        val store = FakeStore()

        factory(store).create(photo, options(), imageLoader)!!.fetch()

        assertEquals(640, store.askedWidth)
        assertEquals(640, store.askedHeight)
    }

    @Test
    fun `a fitted tile asks for the tile box and fits inside it`() = runTest {
        val store = FakeStore()

        val result = factory(store).create(photo, options(scale = Scale.FIT), imageLoader)!!.fetch() as DrawableResult

        val bitmap = (result.drawable as BitmapDrawable).bitmap
        assertEquals(320, store.askedWidth)
        assertEquals(320, bitmap.width)
        assertEquals(240, bitmap.height)
    }

    @Test
    fun `a GIF falls through so it keeps its animation`() = runTest {
        assertNull(factory(FakeStore(mime = "image/gif")).create(photo, options(), imageLoader)!!.fetch())
    }

    @Test
    fun `a JPEG XL and a RAW file fall through to the app's own decoders`() = runTest {
        assertNull(factory(FakeStore(mime = "image/jxl")).create(photo, options(), imageLoader)!!.fetch())
        assertNull(factory(FakeStore(mime = "image/x-sony-arw")).create(photo, options(), imageLoader)!!.fetch())
    }

    @Test
    fun `a system thumbnail failure falls through to the file decode`() = runTest {
        val failing = FakeStore(thumbnail = { throw java.io.IOException("no thumbnail") })

        assertNull(factory(failing).create(photo, options(), imageLoader)!!.fetch())
    }
}
