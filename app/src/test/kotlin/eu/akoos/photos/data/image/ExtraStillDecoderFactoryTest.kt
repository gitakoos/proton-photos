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
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.fetch.SourceResult
import coil.request.Options
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The Coil factories claim only the files their decoders read, and leave the bytes for the next decoder. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ExtraStillDecoderFactoryTest {

    private val context: Context = RuntimeEnvironment.getApplication()
    private val imageLoader = ImageLoader(context)

    @After
    fun shutDownLoader() {
        imageLoader.shutdown()
    }

    private fun result(vararg b: Int) =
        SourceResult(ImageSource(Buffer().write(ByteArray(b.size) { b[it].toByte() }), context), null, DataSource.DISK)

    private val jxl = intArrayOf(0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87, 0x0A, 0, 0, 0, 0x14, 0x6A, 0x78)
    private val tiff = intArrayOf(0x49, 0x49, 0x2A, 0x00, 0x08, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0)
    private val jpeg = intArrayOf(0xFF, 0xD8, 0xFF, 0xE0, 0, 0x10, 0x4A, 0x46, 0x49, 0x46, 0, 1, 1, 0, 0, 1, 0, 1)

    @Test
    fun `the JPEG XL factory takes a JPEG XL file`() {
        assertNotNull(JxlStillDecoder.Factory().create(result(*jxl), Options(context), imageLoader))
    }

    @Test
    fun `the JPEG XL factory leaves a JPEG and a RAW to the others`() {
        assertNull(JxlStillDecoder.Factory().create(result(*jpeg), Options(context), imageLoader))
        assertNull(JxlStillDecoder.Factory().create(result(*tiff), Options(context), imageLoader))
    }

    @Test
    fun `the JPEG XL factory leaves a file shorter than its signature`() {
        assertNull(JxlStillDecoder.Factory().create(result(0, 0, 0, 0x0C), Options(context), imageLoader))
    }

    @Test
    fun `the RAW preview factory takes a TIFF-based file`() {
        assertNotNull(RawPreviewDecoder.Factory().create(result(*tiff), Options(context), imageLoader))
    }

    @Test
    fun `the RAW preview factory leaves a JPEG and a JPEG XL file`() {
        assertNull(RawPreviewDecoder.Factory().create(result(*jpeg), Options(context), imageLoader))
        assertNull(RawPreviewDecoder.Factory().create(result(*jxl), Options(context), imageLoader))
    }

    @Test
    fun `a factory reads the header without taking it from the next decoder`() {
        val source = result(*jpeg)

        JxlStillDecoder.Factory().create(source, Options(context), imageLoader)

        assertEquals(18, source.source.source().readByteArray().size)
    }
}
