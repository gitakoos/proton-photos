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

/** Motion photos built byte by byte, the same shapes the desktop client's tests build. */
internal object MotionPhotoFixtures {

    /** The head of an MP4 clip: an `ftyp` box, then bytes that are not a box. */
    val MP4: ByteArray = u32(0x18) + latin1("ftypisom") + ByteArray(4) + latin1("isommp41") +
        latin1("moov-and-the-rest-of-the-clip")

    /** A whole MP4 written the way a phone's recorder does it, closing with its `moov` box. */
    val MOOV_LAST_MP4: ByteArray = u32(0x18) + latin1("ftypmp42") + ByteArray(4) + latin1("isommp42") +
        box("mdat", ByteArray(64) { (it * 7).toByte() }) + box("moov", latin1("mvhd-trak-trak-udta"))

    /** A whole MP4 made of well-formed boxes: `ftyp`, `moov`, `mdat`. */
    val WHOLE_MP4: ByteArray = u32(0x18) + latin1("ftypisom") + ByteArray(4) + latin1("isommp41") +
        box("moov", latin1("mvhd-and-the-tracks")) + box("mdat", ByteArray(40) { it.toByte() })

    private val SCAN = byteArrayOf(0xFF.toByte(), 0xDA.toByte(), 0x00, 0x08, 1, 2, 3, 4, 5, 6, 0x11, 0x22, 0xFF.toByte(), 0xD9.toByte())

    /** A JPEG whose APP1 carries [xmp], with [tail] appended after the picture. */
    fun jpeg(xmp: String?, tail: ByteArray): ByteArray {
        var out = byteArrayOf(0xFF.toByte(), 0xD8.toByte())
        if (xmp != null) {
            val body = latin1("http://ns.adobe.com/xap/1.0/\u0000") + latin1(xmp)
            out += byteArrayOf(0xFF.toByte(), 0xE1.toByte()) + u16(body.size + 2) + body
        }
        return out + SCAN + tail
    }

    fun packet(inner: String) = """<x:xmpmeta xmlns:x="adobe:ns:meta/"><rdf:RDF>$inner</rdf:RDF></x:xmpmeta>"""

    /** An ISO box of [type] around [body]. */
    fun box(type: String, body: ByteArray): ByteArray = u32(body.size + 8) + latin1(type) + body

    /** A box with the 64-bit size form. */
    fun largeBox(type: String, body: ByteArray): ByteArray =
        u32(1) + latin1(type) + u32(0) + u32(body.size + 16) + body

    /** A HEIF file of [major] brand made of [boxes] after its `ftyp`. */
    fun heif(major: String, boxes: List<ByteArray>, compatible: String = "mif1"): ByteArray {
        val ftyp = box("ftyp", latin1("$major\u0000\u0000\u0000\u0000$compatible"))
        return boxes.fold(ftyp) { acc, b -> acc + b }
    }

    fun meta(xmp: String = ""): ByteArray = box("meta", latin1("iinf-iloc-iprp$xmp"))

    /**
     * A HEIF whose XMP item sits in its `mdat` box, placed there by the `iinf` and `iloc` boxes of
     * its `meta` box, followed by [tail].
     */
    fun heifWithXmpItem(xmp: String, tail: ByteArray): ByteArray {
        val ftyp = box("ftyp", latin1("heic\u0000\u0000\u0000\u0000mif1"))
        val contentType = latin1("application/rdf+xml\u0000")
        val infe = box("infe", byteArrayOf(2, 0, 0, 0) + u16(7) + u16(0) + latin1("mime") + latin1("XMP\u0000") + contentType)
        val iinf = box("iinf", byteArrayOf(0, 0, 0, 0) + u16(1) + infe)
        val xmpBytes = latin1(xmp)
        fun iloc(offset: Int) = box(
            "iloc",
            byteArrayOf(0, 0, 0, 0, 0x44, 0x00) + u16(1) + u16(7) + u16(0) + u16(1) + u32(offset) + u32(xmpBytes.size),
        )
        fun metaBox(offset: Int) = box("meta", byteArrayOf(0, 0, 0, 0) + box("hdlr", ByteArray(24)) + iinf + iloc(offset))
        val xmpAt = ftyp.size + metaBox(0).size + 8 + 16
        val mdat = box("mdat", latin1("hevc-tiles-here!") + xmpBytes + ByteArray(32))
        return concat(ftyp, metaBox(xmpAt), mdat, tail)
    }

    /** Image data that happens to hold the bytes of an MP4 box header. */
    fun mdat(): ByteArray = box("mdat", latin1("hevc-tiles") + MP4.copyOfRange(0, 24) + ByteArray(16))

    /** A Samsung SEF record: its type, the length of its name, the name, then [data]. */
    fun sefRecord(name: String, data: ByteArray, type: Int = 0x0a30): ByteArray =
        byteArrayOf(0, 0, type.toByte(), (type ushr 8).toByte()) + u32le(name.length) + latin1(name) + data

    /**
     * A Samsung SEF trailer: the [records], then the `SEFH` directory that indexes each by its
     * distance back from the directory, then the footer (directory length, `SEFT`).
     */
    fun sef(vararg records: ByteArray): ByteArray {
        val body = concat(*records)
        var entries = ByteArray(0)
        var at = 0
        for (record in records) {
            entries += record.copyOfRange(0, 4) + u32le(body.size - at) + u32le(record.size)
            at += record.size
        }
        val dir = latin1("SEFH") + u32le(101) + u32le(records.size) + entries
        return body + dir + u32le(dir.size) + latin1("SEFT")
    }

    /** The `MotionPhoto_Data` record of a Samsung HEIC: `mpv2`, then the clip's offset and size. */
    fun clipPointer(offset: Int, size: Int): ByteArray =
        sefRecord("MotionPhoto_Data", latin1("mpv2") + u32(offset) + u32(size))

    /** A Samsung `sefd` box whose `MotionPhoto_Data` record gives the clip's offset and size. */
    fun sefd(offset: Int, size: Int): ByteArray =
        box("sefd", sef(sefRecord("Image_UTC_Data", latin1("1700000000000"), 0x0a01), clipPointer(offset, size)))

    /** The trailer an older Samsung JPEG appends after its picture: the clip inside a SEF record. */
    fun samsungJpegTail(clip: ByteArray): ByteArray =
        sef(sefRecord("MotionPhoto_Data", clip), sefRecord("MotionPhoto_Version", latin1("mpv2"), 0x0a31))

    fun motionXmp(length: Int) = packet(
        """<rdf:Description Camera:MotionPhoto="1" Camera:MotionPhotoVersion="1"/>""" +
            """<Container:Item Item:Mime="image/heic" Item:Semantic="Primary" Item:Length="0" Item:Padding="8"/>""" +
            """<Container:Item Item:Mime="video/mp4" Item:Semantic="MotionPhoto" Item:Length="$length"/>""",
    )

    /** Junk bytes that are no box: a size field and a type that is not printable. */
    val JUNK = byteArrayOf(0xDE.toByte(), 0xAD.toByte(), 0xBE.toByte(), 0xEF.toByte(), 1, 2, 3, 4)

    fun concat(vararg parts: ByteArray): ByteArray = parts.fold(ByteArray(0)) { acc, b -> acc + b }

    fun latin1(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)

    fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())

    fun u32(v: Int) = byteArrayOf((v ushr 24).toByte(), (v ushr 16).toByte(), (v ushr 8).toByte(), v.toByte())

    fun u32le(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())
}

/** A [ByteSource] over bytes held in memory, counting how many bytes the code under test asked for at most at once. */
internal class ArraySource(private val bytes: ByteArray) : ByteSource {
    var largestRead = 0
        private set
    var totalRead = 0L
        private set
    var closed = false
        private set

    override val size: Long = bytes.size.toLong()

    override fun read(position: Long, length: Int): ByteArray {
        largestRead = maxOf(largestRead, length)
        if (position < 0 || position >= size || length <= 0) return ByteArray(0)
        val end = minOf(bytes.size.toLong(), position + length).toInt()
        totalRead += end - position
        return bytes.copyOfRange(position.toInt(), end)
    }

    override fun close() {
        closed = true
    }
}
