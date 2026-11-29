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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The embedded preview of each RAW layout, found in small files built here byte by byte. */
class RawPreviewTest {

    @Test
    fun `the largest JPEG across IFD0 and its SubIFDs is picked, turned by IFD0`() {
        val found = RawPreview.locate(ByteArrayBytes(tiffWithSubIfds()))

        assertEquals(RawPreviewLocation(offset = 560, length = 200, width = 640, height = 480, orientation = 6), found)
    }

    @Test
    fun `a lossless JPEG strip is passed over for a smaller baseline one`() {
        val found = RawPreview.locate(ByteArrayBytes(tiffWithLosslessStrip()))

        assertEquals(RawPreviewLocation(offset = 360, length = 200, width = 160, height = 120, orientation = 1), found)
    }

    @Test
    fun `a big-endian file reads its JPEG pointer in that order`() {
        val found = RawPreview.locate(ByteArrayBytes(bigEndianTiff()))

        assertEquals(RawPreviewLocation(offset = 64, length = 200, width = 4288, height = 2848, orientation = 1), found)
    }

    @Test
    fun `a Panasonic JpgFromRaw preview is found and turned by its own EXIF`() {
        val found = RawPreview.locate(ByteArrayBytes(rw2WithJpgFromRaw()))

        assertEquals(RawPreviewLocation(offset = 32, length = 200, width = 1920, height = 1440, orientation = 8), found)
    }

    @Test
    fun `a Fujifilm preview is read from the offset in its header`() {
        val found = RawPreview.locate(ByteArrayBytes(raf()))

        assertEquals(RawPreviewLocation(offset = 148, length = 200, width = 1920, height = 1280, orientation = 6), found)
    }

    @Test
    fun `a CR3 shows its PRVW preview over the thumbnail, turned by CMT1`() {
        val found = RawPreview.locate(ByteArrayBytes(cr3()))

        assertEquals(RawPreviewLocation(offset = 362, length = 200, width = 1620, height = 1080, orientation = 3), found)
    }

    @Test
    fun `a TIFF with only uncompressed strips has no preview`() {
        assertNull(RawPreview.locate(ByteArrayBytes(tiffWithoutPreview())))
    }

    @Test
    fun `a JPEG pointer past the end of the file is ignored`() {
        assertNull(RawPreview.locate(ByteArrayBytes(tiffPointingPastEnd())))
    }

    @Test
    fun `a file cut short inside its header has no preview`() {
        assertNull(RawPreview.locate(ByteArrayBytes(byteArrayOf(0x49, 0x49, 0x2A))))
    }

    @Test
    fun `an Olympus preview is found through the camera settings of its maker note`() {
        val found = RawPreview.locate(ByteArrayBytes(orfWithMakerNote()))

        assertEquals(RawPreviewLocation(offset = 160, length = 200, width = 3200, height = 2400, orientation = 8), found)
    }

    @Test
    fun `an OM System maker note is read like the Olympus one`() {
        val found = RawPreview.locate(ByteArrayBytes(orfWithOmSystemNote()))

        assertEquals(RawPreviewLocation(offset = 160, length = 200, width = 3200, height = 2400, orientation = 1), found)
    }

    @Test
    fun `an older Olympus maker note points at its preview from the file start`() {
        val found = RawPreview.locate(ByteArrayBytes(orfWithOldMakerNote()))

        assertEquals(RawPreviewLocation(offset = 100, length = 200, width = 1600, height = 1200, orientation = 1), found)
    }

    @Test
    fun `a CRW shows its JpgFromRaw record over the thumbnail, turned by its recorded rotation`() {
        val found = RawPreview.locate(ByteArrayBytes(crw()))

        assertEquals(RawPreviewLocation(offset = 26, length = 200, width = 2048, height = 1360, orientation = 6), found)
    }

    @Test
    fun `an MRW preview is found in the maker note of its TTW block, even with a zero first byte`() {
        val found = RawPreview.locate(ByteArrayBytes(mrw()))

        assertEquals(RawPreviewLocation(offset = 148, length = 200, width = 1280, height = 960, orientation = 1), found)
    }

    @Test
    fun `an X3F preview is the JPEG image section its directory lists`() {
        val found = RawPreview.locate(ByteArrayBytes(x3f()))

        assertEquals(RawPreviewLocation(offset = 92, length = 200, width = 1536, height = 1024, orientation = 1), found)
    }

    @Test
    fun `the RAW containers are told by their first bytes`() {
        assertTrue(RawPreview.isRawContainer(header(0x49, 0x49, 0x2A, 0x00, 0x08, 0, 0, 0)))
        assertTrue(RawPreview.isRawContainer(header(0x4D, 0x4D, 0x00, 0x2A, 0, 0, 0, 0x08)))
        assertTrue(RawPreview.isRawContainer(header(0x49, 0x49, 0x52, 0x4F, 0x08, 0, 0, 0)))
        assertTrue(RawPreview.isRawContainer(header(0x49, 0x49, 0x55, 0x00, 0x08, 0, 0, 0)))
        assertTrue(RawPreview.isRawContainer(raf().copyOf(16)))
        assertTrue(RawPreview.isRawContainer(cr3().copyOf(16)))
        assertTrue(RawPreview.isRawContainer(crw().copyOf(16)))
        assertTrue(RawPreview.isRawContainer(mrw().copyOf(16)))
        assertTrue(RawPreview.isRawContainer(x3f().copyOf(16)))
    }

    @Test
    fun `other formats are not RAW containers`() {
        assertFalse(RawPreview.isRawContainer(header(0xFF, 0xD8, 0xFF, 0xE1, 0, 0x10, 0x45, 0x78)))
        assertFalse(RawPreview.isRawContainer(header(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertFalse(RawPreview.isRawContainer(ftyp("isom")))
        assertFalse(RawPreview.isRawContainer(ftyp("heic")))
        assertFalse(RawPreview.isRawContainer(header(0x49, 0x49)))
    }

    private fun header(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun ftyp(brand: String) = box("ftyp", brand.toByteArray(Charsets.US_ASCII) + ByteArray(8))

    private fun tiffWithSubIfds() = Fixture(760, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_ORIENTATION, SHORT, 1, 6), Entry(TAG_SUB_IFDS, LONG, 2, 62), Entry(TAG_JPEG_OFFSET, LONG, 1, 160), Entry(TAG_JPEG_LENGTH, LONG, 1, 200))
        put32(62, 70)
        put32(66, 112)
        ifd(70, Entry(TAG_COMPRESSION, SHORT, 1, 7), Entry(TAG_STRIP_OFFSETS, LONG, 1, 360), Entry(TAG_STRIP_BYTE_COUNTS, LONG, 1, 200))
        ifd(112, Entry(TAG_COMPRESSION, SHORT, 1, 7), Entry(TAG_STRIP_OFFSETS, LONG, 1, 560), Entry(TAG_STRIP_BYTE_COUNTS, LONG, 1, 200))
        put(160, jpeg(320, 240))
        put(360, jpeg(160, 120))
        put(560, jpeg(640, 480))
    }.bytes

    private fun tiffWithLosslessStrip() = Fixture(560, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_SUB_IFDS, LONG, 1, 70), Entry(TAG_JPEG_OFFSET, LONG, 1, 360), Entry(TAG_JPEG_LENGTH, LONG, 1, 200))
        ifd(70, Entry(TAG_COMPRESSION, SHORT, 1, 7), Entry(TAG_STRIP_OFFSETS, LONG, 1, 160), Entry(TAG_STRIP_BYTE_COUNTS, LONG, 1, 200))
        put(160, jpeg(4000, 3000, frame = 0xC3))
        put(360, jpeg(160, 120))
    }.bytes

    private fun bigEndianTiff() = Fixture(264, ByteOrder.BIG_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_JPEG_OFFSET, LONG, 1, 64), Entry(TAG_JPEG_LENGTH, LONG, 1, 200))
        put(64, jpeg(4288, 2848))
    }.bytes

    private fun rw2WithJpgFromRaw() = Fixture(232, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 0x55)
        ifd(8, Entry(TAG_JPG_FROM_RAW, UNDEFINED, 200, 32))
        put(32, jpeg(1920, 1440, orientation = 8))
    }.bytes

    private fun tiffWithoutPreview() = Fixture(400, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_COMPRESSION, SHORT, 1, 1), Entry(TAG_STRIP_OFFSETS, LONG, 1, 64), Entry(TAG_STRIP_BYTE_COUNTS, LONG, 1, 200))
        put(64, jpeg(640, 480))
    }.bytes

    private fun tiffPointingPastEnd() = Fixture(264, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_JPEG_OFFSET, LONG, 1, 64), Entry(TAG_JPEG_LENGTH, LONG, 1, 5000))
        put(64, jpeg(640, 480))
    }.bytes

    private fun raf() = Fixture(348, ByteOrder.BIG_ENDIAN).apply {
        put(0, "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII))
        put32(84, 148)
        put32(88, 200)
        put(148, jpeg(1920, 1280, orientation = 6))
    }.bytes

    private fun cr3(): ByteArray {
        val ftyp = box("ftyp", "crx ".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 1) + "crx isom".toByteArray(Charsets.US_ASCII))
        val metadata = box("uuid", hex(CR3_METADATA_UUID) + box("CMT1", exifTiff(orientation = 3)) + box("THMB", ByteArray(16) + jpeg(160, 120)))
        val preview = box("uuid", hex(CR3_PREVIEW_UUID) + ByteArray(8) + box("PRVW", ByteArray(8) + jpeg(1620, 1080)))
        return ftyp + box("moov", metadata) + preview
    }

    private fun orfWithMakerNote() = Fixture(360, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 0x4F52)
        ifd(8, Entry(TAG_ORIENTATION, SHORT, 1, 8), Entry(TAG_EXIF_IFD, LONG, 1, 40))
        ifd(40, Entry(TAG_MAKER_NOTE, UNDEFINED, 300, 60))
        put(60, ascii("OLYMPUS\u0000II") + byteArrayOf(3, 0))
        ifd(72, Entry(OLYMPUS_CAMERA_SETTINGS, IFD, 1, 32))
        ifd(92, Entry(OLYMPUS_PREVIEW_START, LONG, 1, 100), Entry(OLYMPUS_PREVIEW_LENGTH, LONG, 1, 200))
        put(160, jpeg(3200, 2400))
    }.bytes

    private fun orfWithOmSystemNote() = Fixture(360, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 0x4F52)
        ifd(8, Entry(TAG_EXIF_IFD, LONG, 1, 30))
        ifd(30, Entry(TAG_MAKER_NOTE, UNDEFINED, 300, 60))
        put(60, ascii("OM SYSTEM\u0000\u0000\u0000II") + byteArrayOf(4, 0))
        ifd(76, Entry(OLYMPUS_CAMERA_SETTINGS, IFD, 1, 40))
        ifd(100, Entry(OLYMPUS_PREVIEW_START, LONG, 1, 100), Entry(OLYMPUS_PREVIEW_LENGTH, LONG, 1, 200))
        put(160, jpeg(3200, 2400))
    }.bytes

    private fun orfWithOldMakerNote() = Fixture(300, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 0x4F52)
        ifd(8, Entry(TAG_EXIF_IFD, LONG, 1, 26))
        ifd(26, Entry(TAG_MAKER_NOTE, UNDEFINED, 40, 44))
        put(44, ascii("OLYMP\u0000") + byteArrayOf(1, 0))
        ifd(52, Entry(NOTE_PREVIEW_START, LONG, 1, 100), Entry(NOTE_PREVIEW_LENGTH, LONG, 1, 200))
        put(100, jpeg(1600, 1200))
    }.bytes

    private fun crw() = Fixture(506, ByteOrder.LITTLE_ENDIAN).apply {
        put(0, ascii("II"))
        put32(2, 26)
        put(6, ascii("HEAPCCDR"))
        put(26, jpeg(2048, 1360))
        put(226, jpeg(160, 120))
        put32(426 + 12, 90)
        ciffTable(454, CiffRecord(CIFF_IMAGE_INFO, 28, 0))
        put32(466, 28)
        ciffTable(470, CiffRecord(CIFF_JPG_FROM_RAW, 200, 0), CiffRecord(CIFF_THUMBNAIL, 200, 200), CiffRecord(CIFF_IMAGE_PROPS, 44, 400))
        put32(502, 444)
    }.bytes

    private fun mrw() = Fixture(548, ByteOrder.BIG_ENDIAN).apply {
        put(0, ascii("\u0000MRM"))
        put32(4, 540)
        put(8, ascii("\u0000PRD"))
        put32(12, 24)
        put(40, ascii("\u0000TTW"))
        put32(44, 500)
        put(48, Fixture(500, ByteOrder.BIG_ENDIAN).apply {
            tiffHeader(magic = 42)
            ifd(8, Entry(TAG_EXIF_IFD, LONG, 1, 26))
            ifd(26, Entry(TAG_MAKER_NOTE, UNDEFINED, 40, 44))
            ifd(44, Entry(NOTE_PREVIEW_START, LONG, 1, 100), Entry(NOTE_PREVIEW_LENGTH, LONG, 1, 200), Entry(NOTE_THUMBNAIL, UNDEFINED, 200, 300))
            put(100, jpeg(1280, 960).also { it[0] = 0 })
            put(300, jpeg(160, 120))
        }.bytes)
    }.bytes

    private fun x3f() = Fixture(392, ByteOrder.LITTLE_ENDIAN).apply {
        put(0, ascii("FOVb"))
        put(64, ascii("SECi"))
        put32(72, 2)
        put32(76, 18)
        put(92, jpeg(1536, 1024))
        put(292, ascii("SECi"))
        put32(300, 2)
        put32(304, 3)
        put(352, ascii("SECd"))
        put32(360, 2)
        put32(364, 64)
        put32(368, 228)
        put(372, ascii("IMA2"))
        put32(376, 292)
        put32(380, 60)
        put(384, ascii("IMAG"))
        put32(388, 352)
    }.bytes

    private fun ascii(s: String) = s.toByteArray(Charsets.ISO_8859_1)

    private class CiffRecord(val tag: Int, val size: Long, val offset: Long)

    private fun Fixture.ciffTable(at: Int, vararg records: CiffRecord) {
        put16(at, records.size)
        records.forEachIndexed { i, r ->
            put16(at + 2 + i * 10, r.tag)
            put32(at + 4 + i * 10, r.size)
            put32(at + 8 + i * 10, r.offset)
        }
    }

    private fun box(type: String, payload: ByteArray): ByteArray =
        ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray(Charsets.US_ASCII)).put(payload).array()

    private fun hex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    /** A little-endian TIFF of 26 bytes whose IFD0 names only [orientation]. */
    private fun exifTiff(orientation: Int) = Fixture(26, ByteOrder.LITTLE_ENDIAN).apply {
        tiffHeader(magic = 42)
        ifd(8, Entry(TAG_ORIENTATION, SHORT, 1, orientation.toLong()))
    }.bytes

    /** A 200-byte JPEG that reads up to its [frame] header, with an EXIF block when [orientation] is given. */
    private fun jpeg(width: Int, height: Int, frame: Int = 0xC0, orientation: Int? = null): ByteArray {
        val out = ByteBuffer.allocate(200).order(ByteOrder.BIG_ENDIAN)
        out.put(0xFF.toByte()).put(0xD8.toByte())
        if (orientation != null) {
            val exif = "Exif".toByteArray(Charsets.US_ASCII) + ByteArray(2) + exifTiff(orientation)
            out.put(0xFF.toByte()).put(0xE1.toByte()).putShort((2 + exif.size).toShort()).put(exif)
        }
        out.put(0xFF.toByte()).put(frame.toByte()).putShort(17).put(8).putShort(height.toShort()).putShort(width.toShort()).put(3)
        out.put(ByteArray(9))
        out.put(0xFF.toByte()).put(0xDA.toByte()).putShort(12)
        out.put(198, 0xFF.toByte()).put(199, 0xD9.toByte())
        return out.array()
    }

    private class Entry(val tag: Int, val type: Int, val count: Long, val value: Long)

    private class Fixture(size: Int, order: ByteOrder) {
        private val buffer = ByteBuffer.allocate(size).order(order)
        val bytes: ByteArray get() = buffer.array()

        fun tiffHeader(magic: Int) {
            val mark = (if (buffer.order() == ByteOrder.LITTLE_ENDIAN) 0x49 else 0x4D).toByte()
            buffer.put(0, mark).put(1, mark)
            buffer.putShort(2, magic.toShort())
            put32(4, 8)
        }

        fun ifd(at: Int, vararg entries: Entry) {
            buffer.putShort(at, entries.size.toShort())
            entries.forEachIndexed { i, e ->
                val p = at + 2 + i * 12
                buffer.putShort(p, e.tag.toShort())
                buffer.putShort(p + 2, e.type.toShort())
                buffer.putInt(p + 4, e.count.toInt())
                if (e.type == SHORT && e.count == 1L) buffer.putShort(p + 8, e.value.toShort()) else buffer.putInt(p + 8, e.value.toInt())
            }
            buffer.putInt(at + 2 + entries.size * 12, 0)
        }

        fun put16(at: Int, value: Int) {
            buffer.putShort(at, value.toShort())
        }

        fun put32(at: Int, value: Long) {
            buffer.putInt(at, value.toInt())
        }

        fun put(at: Int, data: ByteArray) {
            data.copyInto(buffer.array(), at)
        }
    }

    private companion object {
        const val SHORT = 3
        const val LONG = 4
        const val UNDEFINED = 7
        const val IFD = 13
        const val TAG_EXIF_IFD = 0x8769
        const val TAG_MAKER_NOTE = 0x927C
        const val OLYMPUS_CAMERA_SETTINGS = 0x2020
        const val OLYMPUS_PREVIEW_START = 0x0101
        const val OLYMPUS_PREVIEW_LENGTH = 0x0102
        const val NOTE_THUMBNAIL = 0x0081
        const val NOTE_PREVIEW_START = 0x0088
        const val NOTE_PREVIEW_LENGTH = 0x0089
        const val CIFF_JPG_FROM_RAW = 0x2007
        const val CIFF_THUMBNAIL = 0x2008
        const val CIFF_IMAGE_INFO = 0x1810
        const val CIFF_IMAGE_PROPS = 0x300A
        const val TAG_JPG_FROM_RAW = 0x002E
        const val TAG_COMPRESSION = 0x0103
        const val TAG_STRIP_OFFSETS = 0x0111
        const val TAG_ORIENTATION = 0x0112
        const val TAG_STRIP_BYTE_COUNTS = 0x0117
        const val TAG_SUB_IFDS = 0x014A
        const val TAG_JPEG_OFFSET = 0x0201
        const val TAG_JPEG_LENGTH = 0x0202
        const val CR3_METADATA_UUID = "85c0b687820f11e08111f4ce462b6a48"
        const val CR3_PREVIEW_UUID = "eaf42b5e1c984b88b9fbb7dc406e4d16"
    }
}
