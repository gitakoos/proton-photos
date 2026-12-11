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
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The location strip of a shared video when the remux cannot run, on movies built in the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareVideoStripTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixtures = PlaceFixtures(context)
    private val work = File(context.cacheDir, "share_video_test").apply { mkdirs() }

    @After
    fun tearDown() {
        work.deleteRecursively()
    }

    private fun source(bytes: ByteArray): String = Uri.fromFile(File(work, "in.mov").apply { writeBytes(bytes) }).toString()

    @Test
    fun `a video with a QuickTime and user data location is shared without it`() {
        val copy = stripVideoLocation(context, source(fixtures.movieWithPlace()), "VID.mov", work)!!

        val bytes = copy.file.readBytes()
        assertEquals("VID.mov", copy.name)
        assertNull(Mp4LocationAtoms.readIso6709(copy.file))
        assertFalse(MovieLocation.holdsPlace(bytes, 0, bytes.size))
    }

    @Test
    fun `a remuxed video is named as an MP4`() {
        val copy = stripVideoLocation(context, source(fixtures.movieWithLoci()), "VID.MOV", work, remux = { _, out ->
            out.writeBytes(ByteArray(16))
            true
        })!!

        assertEquals("VID.mp4", copy.name)
    }

    @Test
    fun `a video with a 3GPP loci location is shared without it`() {
        val copy = stripVideoLocation(context, source(fixtures.movieWithLoci()), "VID.mp4", work)!!

        val bytes = copy.file.readBytes()
        assertFalse(MovieLocation.holdsPlace(bytes, 0, bytes.size))
    }

    @Test(expected = ShareStripBlockedException::class)
    fun `an MP4 whose boxes cannot be walked stays out of the share`() {
        val movie = fixtures.movieWithPlace()
        val broken = movie.copyOf(movie.size).also { it[27] = 0x7F }

        stripVideoLocation(context, source(broken), "VID.mp4", work)
    }

    @Test
    fun `a video in a container with no location goes out as it is`() {
        val webm = byteArrayOf(0x1A, 0x45, 0xDF.toByte(), 0xA3.toByte()) + ByteArray(64)

        assertNull(stripVideoLocation(context, source(webm), "VID.webm", work))
    }
}
