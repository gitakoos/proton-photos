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

import eu.akoos.photos.util.MotionPhotoFixtures.JUNK
import eu.akoos.photos.util.MotionPhotoFixtures.MOOV_LAST_MP4
import eu.akoos.photos.util.MotionPhotoFixtures.MP4
import eu.akoos.photos.util.MotionPhotoFixtures.box
import eu.akoos.photos.util.MotionPhotoFixtures.concat
import eu.akoos.photos.util.MotionPhotoFixtures.heif
import eu.akoos.photos.util.MotionPhotoFixtures.heifWithXmpItem
import eu.akoos.photos.util.MotionPhotoFixtures.jpeg
import eu.akoos.photos.util.MotionPhotoFixtures.largeBox
import eu.akoos.photos.util.MotionPhotoFixtures.latin1
import eu.akoos.photos.util.MotionPhotoFixtures.mdat
import eu.akoos.photos.util.MotionPhotoFixtures.meta
import eu.akoos.photos.util.MotionPhotoFixtures.motionXmp
import eu.akoos.photos.util.MotionPhotoFixtures.packet
import eu.akoos.photos.util.MotionPhotoFixtures.samsungJpegTail
import eu.akoos.photos.util.MotionPhotoFixtures.sef
import eu.akoos.photos.util.MotionPhotoFixtures.sefRecord
import eu.akoos.photos.util.MotionPhotoFixtures.sefd
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.RandomAccessFile

/**
 * Pins [MotionClipFinder], which decides with the desktop client's rule whether a photo holds a motion
 * clip and where: the same files give the same clip, or none, on both. The cases follow the desktop's
 * own tests one for one: each known way phones store the clip, a clip that was trimmed off, and how
 * much of a large file the decision reads.
 */
class MotionClipFinderTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun find(bytes: ByteArray): MotionClip? = MotionClipFinder.find(ArraySource(bytes))

    private fun clipBytes(file: ByteArray, clip: MotionClip): ByteArray =
        file.copyOfRange(clip.start.toInt(), clip.end.toInt())

    // ── JPEG ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `finds the clip a Motion Photo container names`() {
        val xmp = packet(
            """<Container:Directory><rdf:Seq>""" +
                """<rdf:li><Container:Item Item:Mime="image/jpeg" Item:Semantic="Primary" Item:Length="0"/></rdf:li>""" +
                """<rdf:li><Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="${MP4.size}"/></rdf:li>""" +
                """</rdf:Seq></Container:Directory>""",
        )
        val file = jpeg(xmp, MP4)
        val clip = find(file)
        assertEquals(MotionClip((file.size - MP4.size).toLong(), file.size.toLong()), clip)
        assertArrayEquals(MP4, clipBytes(file, clip!!))
    }

    @Test
    fun `reads the container attributes in either order`() {
        val xmp = packet("""<Container:Item Item:Length="${MP4.size}" Item:Mime="video/mp4" Item:Semantic="MotionPhoto"/>""")
        assertNotNull(find(jpeg(xmp, MP4)))
    }

    @Test
    fun `finds the clip a MicroVideo offset names`() {
        val xmp = packet("""<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${MP4.size}"/>""")
        val file = jpeg(xmp, MP4)
        assertEquals((file.size - MP4.size).toLong(), find(file)?.start)
    }

    @Test
    fun `falls back to the first MP4 box when the XMP flags a motion photo without a length`() {
        val file = jpeg(packet("""<rdf:Description GCamera:MotionPhoto="1"/>"""), MP4)
        assertArrayEquals(MP4, clipBytes(file, find(file)!!))
    }

    @Test
    fun `reads a Motion Photo container written as elements`() {
        val xmp = packet(
            """<rdf:Description><GCamera:MotionPhoto>1</GCamera:MotionPhoto><Container:Directory><rdf:Seq>""" +
                """<rdf:li rdf:parseType="Resource"><Container:Item rdf:parseType="Resource">""" +
                """<Item:Mime>image/jpeg</Item:Mime><Item:Semantic>Primary</Item:Semantic><Item:Length>0</Item:Length></Container:Item></rdf:li>""" +
                """<rdf:li rdf:parseType="Resource"><Container:Item rdf:parseType="Resource">""" +
                """<Item:Mime>video/mp4</Item:Mime><Item:Semantic>MotionPhoto</Item:Semantic><Item:Length>${MP4.size}</Item:Length></Container:Item></rdf:li>""" +
                """</rdf:Seq></Container:Directory></rdf:Description>""",
        )
        val file = jpeg(xmp, MP4)
        assertEquals(MP4.size.toLong(), MotionClipFinder.declaredClipLength(ArraySource(file)))
        assertEquals(MotionClip((file.size - MP4.size).toLong(), file.size.toLong()), find(file))
    }

    @Test
    fun `reads a MicroVideo offset written as elements`() {
        val xmp = packet(
            """<rdf:Description><GCamera:MicroVideo>1</GCamera:MicroVideo>""" +
                """<GCamera:MicroVideoOffset>${MP4.size}</GCamera:MicroVideoOffset></rdf:Description>""",
        )
        val file = jpeg(xmp, MP4)
        assertEquals((file.size - MP4.size).toLong(), find(file)?.start)
    }

    @Test
    fun `falls back to the first MP4 box when an element flags a motion photo without a length`() {
        val file = jpeg(packet("""<rdf:Description><GCamera:MotionPhoto>1</GCamera:MotionPhoto></rdf:Description>"""), JUNK + MP4)
        assertEquals(MotionClip((file.size - MP4.size).toLong(), file.size.toLong()), find(file))
    }

    @Test
    fun `does not take a version number for the motion flag`() {
        val xmp = packet("""<rdf:Description Camera:MotionPhotoVersion="1"/><Camera:MotionPhotoVersion>1</Camera:MotionPhotoVersion>""")
        assertNull(find(jpeg(xmp, MP4)))
    }

    @Test
    fun `finds the clip of a JPEG whose XMP length counts up to a vendor trailer`() {
        val xmp = packet("""<Container:Item Item:Semantic="MotionPhoto" Item:Length="${MP4.size}"/>""")
        val file = jpeg(xmp, MP4 + latin1("{\"watermark\":1}") + latin1("jxrs") + byteArrayOf(24, 0, 0, 0))
        assertEquals(jpeg(xmp, ByteArray(0)).size.toLong(), find(file)?.start)
    }

    @Test
    fun `finds the clip of an older Samsung JPEG from its SEF trailer alone`() {
        val bare = jpeg(null, ByteArray(0))
        val file = bare + samsungJpegTail(MP4)
        val start = bare.size + 8 + "MotionPhoto_Data".length
        assertEquals(MotionClip(start.toLong(), (start + MP4.size).toLong()), find(file))
    }

    @Test
    fun `finds the clip of a newer Samsung JPEG whose XMP length leaves out its SEF trailer`() {
        val xmp = packet("""<Container:Item Item:Semantic="MotionPhoto" Item:Length="${MP4.size}"/>""")
        val bare = jpeg(xmp, ByteArray(0))
        val start = bare.size + 8 + "MotionPhoto_Data".length
        assertEquals(MotionClip(start.toLong(), (start + MP4.size).toLong()), find(bare + samsungJpegTail(MP4)))
    }

    @Test
    fun `finds a clip appended with no metadata when its moov box ends the file`() {
        val bare = jpeg(null, ByteArray(0))
        val file = bare + latin1("ctrace\u0000\u0000") + MOOV_LAST_MP4
        assertEquals(MotionClip(bare.size + 8L, file.size.toLong()), find(file))
    }

    @Test
    fun `finds nothing in a JPEG whose appended bytes nothing points at`() {
        assertNull(find(jpeg(null, MP4)))
    }

    @Test
    fun `finds nothing in a Samsung JPEG whose trailer holds no clip`() {
        assertNull(find(jpeg(null, sef(sefRecord("Image_UTC_Data", latin1("1700000000000"), 0x0a01)))))
    }

    @Test
    fun `falls back when the declared length points at no MP4`() {
        val file = jpeg(packet("""<rdf:Description GCamera:MicroVideoOffset="7"/>"""), MP4)
        assertArrayEquals(MP4, clipBytes(file, find(file)!!))
    }

    @Test
    fun `finds nothing in a plain JPEG`() {
        assertNull(find(jpeg(packet("<rdf:Description/>"), ByteArray(0))))
    }

    @Test
    fun `finds nothing when the JPEG flag says motion photo but the clip was trimmed off`() {
        val xmp = packet("""<rdf:Description GCamera:MicroVideo="1" GCamera:MicroVideoOffset="${MP4.size}"/>""")
        assertNull(find(jpeg(xmp, ByteArray(0))))
    }

    @Test
    fun `finds nothing in a file that is not a JPEG or a HEIF`() {
        assertNull(find(latin1("not a jpeg at all") + MP4))
        assertNull(find(ByteArray(0)))
    }

    @Test
    fun `ignores a ftyp whose box size is not an MP4 header`() {
        val fake = byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte()) + latin1("ftypisom") + ByteArray(32)
        assertNull(find(jpeg(packet("""<rdf:Description GCamera:MotionPhoto="1"/>"""), fake)))
    }

    @Test
    fun `a declared length too long for a number is no clip`() {
        val xmp = packet("""<Container:Item Item:Semantic="MotionPhoto" Item:Length="99999999999999999999999"/>""")
        assertEquals(Long.MAX_VALUE, MotionClipFinder.declaredClipLength(ArraySource(jpeg(xmp, ByteArray(0)))))
        assertNull(find(jpeg(xmp, ByteArray(0))))
    }

    // ── the declared length ──────────────────────────────────────────────────────────────────────

    @Test
    fun `the declared length is null without an XMP packet`() {
        assertNull(MotionClipFinder.declaredClipLength(ArraySource(jpeg(null, MP4))))
    }

    @Test
    fun `the container item wins over the legacy offset`() {
        val xmp = packet("""<rdf:Description GCamera:MicroVideoOffset="99"/><Container:Item Item:Semantic="MotionPhoto" Item:Length="42"/>""")
        assertEquals(42L, MotionClipFinder.declaredClipLength(ArraySource(jpeg(xmp, MP4))))
    }

    @Test
    fun `a JPEG's XMP is looked for only in its first 512 KiB`() {
        val xmp = packet("""<rdf:Description GCamera:MicroVideoOffset="${MP4.size}"/>""")
        val pad = ByteArray(512 * 1024 - 15)
        assertNull(MotionClipFinder.declaredClipLength(ArraySource(jpeg(null, pad + latin1(xmp) + MP4))))
    }

    // ── HEIF ─────────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `finds the clip in the mpvd box the Motion Photo format puts last`() {
        val head = heif("heic", listOf(meta(motionXmp(MP4.size)), mdat()))
        val file = head + box("mpvd", MP4)
        assertEquals(MotionClip(head.size + 8L, file.size.toLong()), find(file))
    }

    @Test
    fun `ends the clip at the mpvd box when a Samsung sefd box follows it`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val start = head.size + 8
        val file = concat(head, box("mpvd", MP4), sefd(start, MP4.size))
        val clip = find(file)
        assertEquals(MotionClip(start.toLong(), (start + MP4.size).toLong()), clip)
        assertArrayEquals(MP4, clipBytes(file, clip!!))
    }

    @Test
    fun `finds the clip when the sefd box sits inside the mpvd box`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val file = head + box("mpvd", MP4 + sefd(head.size + 8, MP4.size))
        assertEquals(head.size + 8L, find(file)?.start)
    }

    @Test
    fun `walks past image data written with a 64-bit box size`() {
        val head = heif("heic", listOf(meta(), largeBox("mdat", ByteArray(64))))
        assertEquals(head.size + 8L, find(head + box("mpvd", MP4))?.start)
    }

    @Test
    fun `reads an AVIF and a file naming HEIF only among its compatible brands`() {
        assertNotNull(find(heif("avif", listOf(meta(), mdat(), box("mpvd", MP4)))))
        assertNotNull(find(heif("abcd", listOf(meta(), mdat(), box("mpvd", MP4)), compatible = "msf1")))
    }

    @Test
    fun `finds an MP4 appended as a box of its own after the image`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val file = head + MP4
        assertEquals(MotionClip(head.size.toLong(), file.size.toLong()), find(file))
    }

    @Test
    fun `finds the clip the Samsung record places when no mpvd box holds it`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val start = head.size + JUNK.size
        val file = concat(head, JUNK, MP4, sefd(start, MP4.size))
        assertEquals(MotionClip(start.toLong(), (start + MP4.size).toLong()), find(file))
    }

    @Test
    fun `finds the clip the XMP item placed by the meta box gives, with the XMP in the image data`() {
        val file = heifWithXmpItem(motionXmp(MP4.size), JUNK + MP4)
        assertEquals(MotionClip((file.size - MP4.size).toLong(), file.size.toLong()), find(file))
    }

    @Test
    fun `finds the clip the XMP length places when no box or record holds it`() {
        val head = heif("heic", listOf(meta(motionXmp(MP4.size)), mdat()))
        val file = concat(head, JUNK, MP4)
        assertEquals(MotionClip((file.size - MP4.size).toLong(), file.size.toLong()), find(file))
    }

    @Test
    fun `finds nothing in a plain HEIC whose image data holds MP4-like bytes`() {
        assertNull(find(heif("heic", listOf(meta(), mdat()))))
    }

    @Test
    fun `finds nothing when the HEIC XMP says motion photo but the clip was stripped`() {
        assertNull(find(heif("heic", listOf(meta(motionXmp(MP4.size)), mdat()))))
    }

    @Test
    fun `finds nothing in an mpvd box that holds no MP4`() {
        assertNull(find(heif("heic", listOf(meta(), mdat(), box("mpvd", ByteArray(40))))))
    }

    @Test
    fun `finds nothing when the Samsung record points at no MP4`() {
        val head = heif("heic", listOf(meta(), mdat()))
        assertNull(find(head + sefd(head.size, MP4.size)))
    }

    @Test
    fun `finds nothing when the Samsung record points at the image's own ftyp`() {
        val file = heif("heic", listOf(meta(), mdat()))
        assertNull(find(file + sefd(0, file.size)))
    }

    @Test
    fun `finds nothing in a plain MP4 file`() {
        assertNull(find(MP4 + box("mdat", ByteArray(32))))
    }

    // ── reading in pieces ────────────────────────────────────────────────────────────────────────

    @Test
    fun `finds a HEIF clip whose XMP sits past the first 512 KiB`() {
        val head = heif("heic", listOf(box("mdat", ByteArray(600 * 1024)), meta(motionXmp(MP4.size))))
        val file = concat(head, JUNK, MP4)
        assertEquals((file.size - MP4.size).toLong(), find(file)?.start)
    }

    @Test
    fun `finds an mpvd box after many megabytes of image data without reading them`() {
        val head = heif("heic", listOf(meta(), box("mdat", ByteArray(3 * 1024 * 1024))))
        val source = ArraySource(head + box("mpvd", MP4))
        assertEquals(head.size + 8L, MotionClipFinder.find(source)?.start)
        assertTrue("read ${source.totalRead} bytes", source.totalRead <= 4 * 1024)
    }

    @Test
    fun `a plain HEIC of several megabytes is decided from its box headers and its tail`() {
        val source = ArraySource(heif("heic", listOf(meta(), box("mdat", ByteArray(3 * 1024 * 1024)))))
        assertNull(MotionClipFinder.find(source))
        assertTrue("read ${source.totalRead} bytes", source.totalRead <= 4 * 1024)
    }

    @Test
    fun `a plain JPEG of several megabytes is decided from its head and its tail`() {
        val source = ArraySource(jpeg(null, ByteArray(3 * 1024 * 1024)))
        assertNull(MotionClipFinder.find(source))
        assertTrue("asked for ${source.largestRead} bytes at once", source.largestRead <= MotionClipFinder.TAIL_BYTES)
        assertTrue("read ${source.totalRead} bytes", source.totalRead <= 512 * 1024 + MotionClipFinder.TAIL_BYTES + 1024)
    }

    @Test
    fun `an older Samsung JPEG of several megabytes is decided from its head and its tail`() {
        val source = ArraySource(jpeg(null, ByteArray(3 * 1024 * 1024)) + samsungJpegTail(MP4))
        assertNotNull(MotionClipFinder.find(source))
        assertTrue("read ${source.totalRead} bytes", source.totalRead <= 512 * 1024 + 1024)
    }

    @Test
    fun `a JPEG is read through only when its XMP says a clip is there`() {
        val flagged = ArraySource(jpeg(packet("""<rdf:Description GCamera:MotionPhoto="1"/>"""), ByteArray(3 * 1024 * 1024)))
        assertNull(MotionClipFinder.find(flagged))
        assertTrue("read ${flagged.totalRead} bytes", flagged.totalRead >= 3 * 1024 * 1024)
    }

    @Test
    fun `finds a JPEG clip whose ftyp is split across two pieces`() {
        val bare = jpeg(packet("""<rdf:Description GCamera:MotionPhoto="1"/>"""), ByteArray(0))
        // The search starts at byte 4, so its first piece ends at 4 + CHUNK_BYTES; "ftyp" (box start + 4) straddles it.
        val boxStart = MotionClipFinder.CHUNK_BYTES - 2
        val file = concat(bare, ByteArray(boxStart - bare.size), MP4)
        assertEquals(boxStart.toLong(), find(file)?.start)
    }

    @Test
    fun `finds an XMP opening split across two pieces`() {
        val xmp = latin1(packet("""<rdf:Description GCamera:MicroVideoOffset="${MP4.size}"/>"""))
        val bare = jpeg(null, ByteArray(0))
        val pad = ByteArray(MotionClipFinder.CHUNK_BYTES - 5 - bare.size)
        assertEquals(MP4.size.toLong(), MotionClipFinder.declaredClipLength(ArraySource(concat(bare, pad, xmp, MP4))))
    }

    // ── the media types and the file channel ─────────────────────────────────────────────────────

    @Test
    fun `only a JPEG, HEIC, HEIF or AVIF can hold a clip`() {
        listOf("image/jpeg", "IMAGE/HEIC", "image/heif", "image/heic-sequence", "image/heif-sequence", "image/avif")
            .forEach { assertTrue(it, MotionClipFinder.mayHoldClip(it)) }
        listOf("image/png", "image/webp", "video/mp4", "image/x-adobe-dng", "")
            .forEach { assertFalse(it, MotionClipFinder.mayHoldClip(it)) }
    }

    @Test
    fun `a file channel reads the same clip as the bytes in memory`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val start = head.size + 8
        val bytes = concat(head, box("mpvd", MP4), sefd(start, MP4.size))
        val path = tmp.newFile("motion.heic").apply { writeBytes(bytes) }
        val raf = RandomAccessFile(path, "r")
        FileChannelSource(raf.channel, raf).use { source ->
            assertEquals(MotionClip(start.toLong(), (start + MP4.size).toLong()), MotionClipFinder.find(source))
            assertEquals(0, source.read(bytes.size.toLong(), 8).size)
            assertEquals(3, source.read(bytes.size - 3L, 8).size)
        }
    }
}
