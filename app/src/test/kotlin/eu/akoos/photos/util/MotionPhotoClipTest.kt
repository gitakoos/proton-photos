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

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import eu.akoos.photos.data.localcrypto.VaultFiles
import eu.akoos.photos.util.MotionPhotoFixtures.WHOLE_MP4
import eu.akoos.photos.util.MotionPhotoFixtures.box
import eu.akoos.photos.util.MotionPhotoFixtures.concat
import eu.akoos.photos.util.MotionPhotoFixtures.heif
import eu.akoos.photos.util.MotionPhotoFixtures.jpeg
import eu.akoos.photos.util.MotionPhotoFixtures.latin1
import eu.akoos.photos.util.MotionPhotoFixtures.mdat
import eu.akoos.photos.util.MotionPhotoFixtures.meta
import eu.akoos.photos.util.MotionPhotoFixtures.packet
import eu.akoos.photos.util.MotionPhotoFixtures.samsungJpegTail
import eu.akoos.photos.util.MotionPhotoFixtures.sefd
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File

/**
 * Pins what [MotionPhotoUtil] keeps as a motion photo and where it ends the clip, and the tag
 * detector's read of a real file.
 *
 * A photo is a motion photo when its clip is there, XMP or no XMP, the same rule the tag and the
 * desktop client use. The clip ends where the MP4 ends, inside the `mpvd` box that carries it in a
 * HEIF: the `sefd` box a Samsung HEIC adds after the clip, or inside the box, and the SEF trailer a
 * Samsung JPEG adds after it are never part of the extracted clip.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MotionPhotoClipTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun write(name: String, bytes: ByteArray): File = tmp.newFile(name).apply { writeBytes(bytes) }

    private fun extracted(source: File): ByteArray {
        val out = File(tmp.root, source.name + ".mp4")
        assertTrue(MotionPhotoUtil.extractVideo(source, out))
        return out.readBytes()
    }

    @Test
    fun `a Samsung HEIC clip ends before the sefd box that follows its mpvd box`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val start = head.size + 8
        val file = write("a.heic", concat(head, box("mpvd", WHOLE_MP4), sefd(start, WHOLE_MP4.size)))
        assertEquals(MotionPhotoInfo(start.toLong(), WHOLE_MP4.size.toLong()), MotionPhotoUtil.detect(file))
        assertArrayEquals(WHOLE_MP4, extracted(file))
    }

    @Test
    fun `a HEIC clip ends before a sefd box inside its mpvd box`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val start = head.size + 8
        val file = write("b.heic", head + box("mpvd", WHOLE_MP4 + sefd(start, WHOLE_MP4.size)))
        assertEquals(MotionPhotoInfo(start.toLong(), WHOLE_MP4.size.toLong()), MotionPhotoUtil.detect(file))
    }

    @Test
    fun `a HEIC clip never runs past its mpvd box`() {
        val head = heif("heic", listOf(meta(), mdat()))
        // An unknown box after the mpvd box would pass for one more MP4 box; the mpvd end holds the clip.
        val file = write("c.heic", concat(head, box("mpvd", WHOLE_MP4), box("abcd", ByteArray(20))))
        assertEquals(WHOLE_MP4.size.toLong(), MotionPhotoUtil.detect(file)?.videoLength)
    }

    @Test
    fun `a HEIC with its clip and no XMP at all is a motion photo`() {
        val head = heif("heic", listOf(box("meta", ByteArray(12)), mdat()))
        val file = write("d.heic", head + box("mpvd", WHOLE_MP4))
        assertEquals(MotionPhotoInfo(head.size + 8L, WHOLE_MP4.size.toLong()), MotionPhotoUtil.detect(file))
    }

    @Test
    fun `an older Samsung JPEG with no XMP keeps its clip, without the SEF trailer`() {
        val bare = jpeg(null, ByteArray(0))
        val file = write("e.jpg", bare + samsungJpegTail(WHOLE_MP4))
        assertEquals(
            MotionPhotoInfo(bare.size + 8L + "MotionPhoto_Data".length, WHOLE_MP4.size.toLong()),
            MotionPhotoUtil.detect(file),
        )
        assertArrayEquals(WHOLE_MP4, extracted(file))
    }

    @Test
    fun `a JPEG whose XMP length runs over a raw SEF trailer is cut at the end of the MP4`() {
        val sefTrailer = concat(latin1("SEFH"), ByteArray(12), latin1("MotionPhoto_Data"), ByteArray(8), latin1("SEFT"))
        val xmp = packet(
            """<rdf:Description Camera:MotionPhoto="1"/>""" +
                """<Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${WHOLE_MP4.size + sefTrailer.size}"/>""",
        )
        val file = write("f.jpg", jpeg(xmp, WHOLE_MP4 + sefTrailer))
        assertEquals(WHOLE_MP4.size.toLong(), MotionPhotoUtil.detect(file)?.videoLength)
        assertArrayEquals(WHOLE_MP4, extracted(file))
    }

    @Test
    fun `a JPEG whose appended bytes nothing points at is no motion photo`() {
        assertNull(MotionPhotoUtil.detect(write("g.jpg", jpeg(null, MotionPhotoFixtures.MP4))))
    }

    @Test
    fun `the tag detector reads a real file through its descriptor`() {
        val heic = write("f.heic", heif("heic", listOf(meta(), mdat(), box("mpvd", WHOLE_MP4))))
        val resolver = mockk<ContentResolver>()
        every { resolver.openFileDescriptor(any(), any()) } answers {
            ParcelFileDescriptor.open(heic, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val context = mockk<Context>()
        every { context.contentResolver } returns resolver
        assertEquals(listOf(4), PhotoTagDetector.detectTags(context, Uri.fromFile(heic), "image/heic", "f.heic", heic.length()))
    }

    @Test
    fun `the tag detector copies a piped file to staging and deletes the copy`() {
        val bytes = heif("heic", listOf(meta(), mdat(), box("mpvd", WHOLE_MP4)))
        val pipe = mockk<ParcelFileDescriptor>(relaxed = true)
        every { pipe.statSize } returns -1L
        val resolver = mockk<ContentResolver>()
        every { resolver.openFileDescriptor(any(), any()) } returns pipe
        every { resolver.openInputStream(any()) } answers { ByteArrayInputStream(bytes) }
        val context = mockk<Context>()
        every { context.contentResolver } returns resolver
        every { context.cacheDir } returns tmp.root
        val uri = Uri.parse("content://elsewhere/photo/1")
        assertEquals(listOf(4), PhotoTagDetector.detectTags(context, uri, "image/heic", "g.heic", bytes.size.toLong()))
        assertEquals(emptyList<String>(), File(tmp.root, VaultFiles.PLAIN_STAGING_DIR).list().orEmpty().toList())
    }
}
