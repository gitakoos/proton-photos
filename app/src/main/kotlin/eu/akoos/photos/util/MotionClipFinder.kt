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

import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Where the clip of a motion photo sits in its file, as the bytes [start] up to [end]. */
data class MotionClip(val start: Long, val end: Long)

/** Random access to the bytes of one file, read a piece at a time. */
interface ByteSource : Closeable {
    val size: Long

    /** Up to [length] bytes from [position]; fewer at the end of the file. */
    fun read(position: Long, length: Int): ByteArray
}

/** A [ByteSource] over [channel]; closing it closes [owner], which holds the channel open. */
class FileChannelSource(private val channel: FileChannel, private val owner: Closeable) : ByteSource {
    override val size: Long = channel.size()

    override fun read(position: Long, length: Int): ByteArray {
        if (position < 0 || position >= size || length <= 0) return ByteArray(0)
        val buffer = ByteBuffer.allocate(minOf(length.toLong(), size - position).toInt())
        while (buffer.hasRemaining()) {
            if (channel.read(buffer, position + buffer.position()) < 0) break
        }
        return if (buffer.position() == buffer.capacity()) buffer.array() else buffer.array().copyOf(buffer.position())
    }

    override fun close() = owner.close()
}

/**
 * Finds the short clip inside a motion photo, by the same rule as the desktop client.
 *
 * The decision reads only the head and the tail of the file:
 *  - A JPEG's XMP (in its first [XMP_SCAN_BYTES]) gives the clip's length, counted back from the end
 *    of the file: the Motion Photo container item whose semantic is MotionPhoto, or the older
 *    MicroVideo offset.
 *  - A HEIC, HEIF or AVIF is a run of boxes; their headers alone lead to the top-level `mpvd` box
 *    that holds the clip, and its XMP item is found through the `meta` box.
 *  - A Samsung SEF trailer at the end of the file (in a JPEG, or in the HEIF `sefd` box) indexes its
 *    `MotionPhoto_Data` record: the clip itself, or the offset and size of the clip.
 *  - An MP4 whose closing `moov` box ends the file (or ends where a Samsung trailer starts) shows a clip
 *    appended with no metadata at all.
 * The rest of a JPEG is searched for the clip's first `ftyp` box only when one of these says a clip
 * is there but its declared place holds none.
 *
 * A declared length or offset counts only when an MP4 really starts there, so a photo whose clip was
 * trimmed off is not a motion photo. No read holds more than [CHUNK_BYTES], except the XMP packet
 * ([XMP_PACKET_BYTES]), the HEIF `meta` box ([META_MAX_BYTES]) and the file's tail ([TAIL_BYTES]).
 */
object MotionClipFinder {

    /** How much of a JPEG's head is searched for the XMP packet. */
    private const val XMP_SCAN_BYTES = 512L * 1024

    /** How much of an XMP packet is read once its start is found. */
    private const val XMP_PACKET_BYTES = 256 * 1024

    /** The largest HEIF `meta` box read whole to find the XMP item. */
    private const val META_MAX_BYTES = 1024 * 1024

    /** How much of the file's end is searched for the closing `moov` box of an appended clip. */
    internal const val TAIL_BYTES = 256 * 1024

    /** The largest piece of the file held in memory by a search. */
    internal const val CHUNK_BYTES = 64 * 1024

    /** How many blocks of a Samsung trailer are stepped over from the end to reach its directory. */
    private const val SEF_MAX_BLOCKS = 16

    private val MOTION_MEDIA = setOf(
        "image/jpeg",
        "image/heic",
        "image/heif",
        "image/heic-sequence",
        "image/heif-sequence",
        "image/avif",
    )

    private val HEIF_BRANDS = setOf("heic", "heix", "heim", "heis", "hevc", "hevx", "mif1", "msf1", "avif", "avis")

    private val FTYP = latin1("ftyp")
    private val MOOV = latin1("moov")
    private val XMP_OPEN = latin1("<x:xmpmeta")
    private const val XMP_CLOSE = "</x:xmpmeta>"
    private const val SAMSUNG_CLIP_RECORD = "MotionPhoto_Data"

    // Each property is read in its attribute form (`Item:Length="123"`) and its element form (`<Item:Length>123</Item:Length>`).
    private val CONTAINER_ITEM = Regex("""<Container:Item\b[^>]*?(?:/>|>[\s\S]*?</Container:Item>)""")
    private val SEMANTIC_MOTION = Regex("""Item:Semantic(?:\s*=\s*["']|>\s*)MotionPhoto(?:["']|\s*<)""")
    private val ITEM_LENGTH = Regex("""Item:Length(?:\s*=\s*["']|>\s*)(\d+)""")
    private val MICRO_VIDEO_OFFSET = Regex("""MicroVideoOffset(?:\s*=\s*["']|>\s*)(\d+)""")
    private val MOTION_FLAG = Regex("""(?:MotionPhoto|MicroVideo)(?:\s*=\s*["']?|>\s*)1\b""")

    /** Whether a file of [mimeType] can hold a motion clip: a JPEG, HEIC, HEIF or AVIF. */
    fun mayHoldClip(mimeType: String): Boolean = mimeType.lowercase() in MOTION_MEDIA

    /** Where the clip of [source] sits, or null when the file holds none. Only a JPEG, HEIC, HEIF or AVIF carries one. */
    fun find(source: ByteSource): MotionClip? = when {
        isJpeg(source) -> jpegClip(source)
        isHeif(source) -> heifClip(source)
        else -> null
    }

    /** The length of the clip a JPEG's XMP declares, or null when it declares none. */
    internal fun declaredClipLength(source: ByteSource): Long? = declaredLength(jpegXmp(source))

    private fun jpegClip(source: ByteSource): MotionClip? {
        val xmp = jpegXmp(source)
        val declared = declaredLength(xmp)
        declaredClip(source, declared, source.size)?.let { return it }
        val trailer = samsungTrailer(source, imageStart = 2)
        trailer?.clip?.let { return it }
        val contentEnd = trailer?.start ?: source.size
        if (trailer != null) declaredClip(source, declared, contentEnd)?.let { return it }
        val clipSaysThere = declared != null || flagsMotion(xmp) || mp4EndsAt(source, contentEnd)
        if (!clipSaysThere) return null
        return scanForClip(source, contentEnd)?.let { MotionClip(it, contentEnd) }
    }

    private fun heifClip(source: ByteSource): MotionClip? {
        val imageStart = boxAt(source, 0)?.end ?: return null
        var meta: Box? = null
        var at = 0L
        while (at < source.size) {
            val box = boxAt(source, at) ?: break
            if (box.type == "mpvd" && startsMp4(source, box.body)) return MotionClip(box.body, box.end)
            if (at > 0 && box.type == "ftyp" && startsMp4(source, at)) return MotionClip(at, source.size)
            if (box.type == "meta" && meta == null) meta = box
            at = box.end
        }
        val trailer = samsungTrailer(source, imageStart)
        trailer?.clip?.let { return it }
        val declared = declaredLength(meta?.let { heifXmp(source, it) })
        declaredClip(source, declared, source.size)?.let { return it }
        return if (trailer != null) declaredClip(source, declared, trailer.start) else null
    }

    // ── XMP ──────────────────────────────────────────────────────────────────────────────────────

    /** The XMP packet in a JPEG's first [XMP_SCAN_BYTES], or null. */
    private fun jpegXmp(source: ByteSource): String? {
        val from = indexOf(source, XMP_OPEN, 0, minOf(source.size, XMP_SCAN_BYTES))
        if (from < 0) return null
        return packetAt(source.read(from, XMP_PACKET_BYTES), 0)
    }

    /** The XMP packet that starts at [from] in [bytes], cut at its closing tag. */
    private fun packetAt(bytes: ByteArray, from: Int): String {
        val text = String(bytes, from, minOf(bytes.size - from, XMP_PACKET_BYTES), Charsets.ISO_8859_1)
        val close = text.indexOf(XMP_CLOSE)
        return if (close < 0) text else text.substring(0, close)
    }

    /** Whether [packet] says the photo is a motion photo: a motion flag set to 1, or a MotionPhoto container item. */
    private fun flagsMotion(packet: String?): Boolean =
        packet != null && (MOTION_FLAG.containsMatchIn(packet) || SEMANTIC_MOTION.containsMatchIn(packet))

    /** The clip length [packet] declares: the container item first, the MicroVideo offset second. */
    private fun declaredLength(packet: String?): Long? {
        if (packet == null) return null
        for (item in CONTAINER_ITEM.findAll(packet)) {
            if (!SEMANTIC_MOTION.containsMatchIn(item.value)) continue
            val length = ITEM_LENGTH.find(item.value)?.let { decimal(it.groupValues[1]) }
            if (length != null && length > 0) return length
        }
        val micro = MICRO_VIDEO_OFFSET.find(packet)?.let { decimal(it.groupValues[1]) }
        return micro?.takeIf { it > 0 }
    }

    /** The clip that ends at [end] and is [length] long, when an MP4 really starts there. */
    private fun declaredClip(source: ByteSource, length: Long?, end: Long): MotionClip? {
        if (length == null || length >= end) return null
        val start = end - length
        return if (startsMp4(source, start)) MotionClip(start, end) else null
    }

    /**
     * The XMP packet of a HEIF: inside its `meta` box (the `idat` data), or in the item of mime type
     * `application/rdf+xml` that the `iinf` and `iloc` boxes place elsewhere in the file.
     */
    private fun heifXmp(source: ByteSource, meta: Box): String? {
        val length = meta.end - meta.body
        if (length <= 4 || length > META_MAX_BYTES) return null
        val bytes = source.read(meta.body, length.toInt())
        val inMeta = indexIn(bytes, XMP_OPEN, 0)
        if (inMeta >= 0) return packetAt(bytes, inMeta)
        val itemId = xmpItemId(bytes) ?: return null
        val (position, extentLength) = itemExtent(bytes, meta.body, itemId) ?: return null
        val item = source.read(position, minOf(extentLength, XMP_PACKET_BYTES.toLong()).toInt())
        val start = indexIn(item, XMP_OPEN, 0)
        return if (start >= 0) packetAt(item, start) else null
    }

    /** The children of a full box's body held in [bytes] from [from] to [to], as (type, body, end) within [bytes]. */
    private fun childBoxes(bytes: ByteArray, from: Int, to: Int): List<Triple<String, Int, Int>> {
        val boxes = mutableListOf<Triple<String, Int, Int>>()
        var at = from
        while (at + 8 <= to) {
            val size = u32(bytes, at)
            if (size < 8 || at + size > to) break
            boxes += Triple(String(bytes, at + 4, 4, Charsets.ISO_8859_1), at + 8, (at + size).toInt())
            at += size.toInt()
        }
        return boxes
    }

    /** The id of the `mime` item whose content type is `application/rdf+xml`, from the `iinf` box of a `meta` body. */
    private fun xmpItemId(meta: ByteArray): Long? {
        val iinf = childBoxes(meta, 4, meta.size).firstOrNull { it.first == "iinf" } ?: return null
        val version = meta[iinf.second].toInt() and 0xFF
        val entriesAt = iinf.second + 4 + if (version == 0) 2 else 4
        for ((type, body, end) in childBoxes(meta, entriesAt, iinf.third)) {
            if (type != "infe" || body + 4 > end) continue
            val infeVersion = meta[body].toInt() and 0xFF
            if (infeVersion < 2) continue
            var at = body + 4
            val id = if (infeVersion == 2) u16(meta, at).also { at += 2 } else u32(meta, at).also { at += 4 }
            at += 2
            if (at + 4 > end || String(meta, at, 4, Charsets.ISO_8859_1) != "mime") continue
            at += 4
            at = skipCString(meta, at, end)
            val contentType = String(meta, at, (cStringEnd(meta, at, end) - at), Charsets.ISO_8859_1)
            if (contentType.startsWith("application/rdf+xml")) return id
        }
        return null
    }

    /** Where the first extent of item [itemId] sits in the file, and its length, from the `iloc` box of a `meta` body that starts at [metaBody]. */
    private fun itemExtent(meta: ByteArray, metaBody: Long, itemId: Long): Pair<Long, Long>? {
        val children = childBoxes(meta, 4, meta.size)
        val iloc = children.firstOrNull { it.first == "iloc" } ?: return null
        val idat = children.firstOrNull { it.first == "idat" }
        val version = meta[iloc.second].toInt() and 0xFF
        var at = iloc.second + 4
        if (at + 2 > iloc.third) return null
        val offsetSize = (meta[at].toInt() and 0xFF) ushr 4
        val lengthSize = meta[at].toInt() and 0x0F
        val baseOffsetSize = (meta[at + 1].toInt() and 0xFF) ushr 4
        val indexSize = if (version >= 1) meta[at + 1].toInt() and 0x0F else 0
        at += 2
        val count = if (version < 2) u16(meta, at).also { at += 2 } else u32(meta, at).also { at += 4 }
        for (i in 0 until count) {
            if (at + 8 > iloc.third) return null
            val id = if (version < 2) u16(meta, at).also { at += 2 } else u32(meta, at).also { at += 4 }
            val method = if (version >= 1) (u16(meta, at) and 0x0F).also { at += 2 } else 0L
            at += 2
            val base = sized(meta, at, baseOffsetSize).also { at += baseOffsetSize }
            val extents = u16(meta, at).also { at += 2 }
            var first: Pair<Long, Long>? = null
            for (e in 0 until extents) {
                at += indexSize
                val offset = sized(meta, at, offsetSize).also { at += offsetSize }
                val length = sized(meta, at, lengthSize).also { at += lengthSize }
                if (first == null) first = (base + offset) to length
            }
            if (at > iloc.third) return null
            if (id != itemId || first == null) continue
            val (offset, length) = first
            val readLength = if (length > 0) length else XMP_PACKET_BYTES.toLong()
            return when (method) {
                0L -> offset to readLength
                1L -> idat?.let { metaBody + it.second + offset to readLength }
                else -> null
            }
        }
        return null
    }

    private fun sized(bytes: ByteArray, at: Int, size: Int): Long = when (size) {
        4 -> u32(bytes, at)
        8 -> u64(bytes, at)
        else -> 0L
    }

    private fun cStringEnd(bytes: ByteArray, from: Int, to: Int): Int {
        var at = from
        while (at < to && bytes[at] != 0.toByte()) at++
        return at
    }

    private fun skipCString(bytes: ByteArray, from: Int, to: Int): Int = minOf(cStringEnd(bytes, from, to) + 1, to)

    // ── Samsung trailer ──────────────────────────────────────────────────────────────────────────

    /** A Samsung SEF trailer: where its data starts, and the clip its `MotionPhoto_Data` record gives, if any. */
    private class SamsungTrailer(val start: Long, val clip: MotionClip?)

    /**
     * The Samsung SEF trailer that ends the file. It ends with an 8-byte footer, a little-endian
     * length and `SEFT`, after the `SEFH` directory it closes; each directory entry gives a record's
     * distance back from the directory and its size. A record is a 4-byte type, a little-endian name
     * length, the name, then the data. The `MotionPhoto_Data` record holds the clip itself, or 12 bytes
     * `mpv2`, offset, size (big-endian) placing it elsewhere in the file at or past [imageStart].
     */
    private fun samsungTrailer(source: ByteSource, imageStart: Long): SamsungTrailer? {
        if (source.size < 14) return null
        val last = String(source.read(source.size - 6, 6), Charsets.ISO_8859_1)
        var blockEnd = when (last) {
            "\u0000\u0000SEFT" -> source.size
            "QDIOBS" -> source.size - 2
            else -> return null
        }
        repeat(SEF_MAX_BLOCKS) {
            if (blockEnd < 8) return null
            val footer = source.read(blockEnd - 8, 8)
            if (footer.size < 8) return null
            val type = String(footer, 4, 4, Charsets.ISO_8859_1)
            val length = u32le(footer, 0)
            if (!type.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' } || length < 4 || length >= 0x10000 || length + 8 >= blockEnd) return null
            blockEnd -= length + 8
            if (type == "SEFT") return samsungDirectory(source, blockEnd, length.toInt(), imageStart)
        }
        return null
    }

    private fun samsungDirectory(source: ByteSource, dirPos: Long, length: Int, imageStart: Long): SamsungTrailer? {
        val dir = source.read(dirPos, length)
        if (dir.size < 12 || String(dir, 0, 4, Charsets.ISO_8859_1) != "SEFH") return null
        val count = u32le(dir, 8)
        if (12 + 12 * count > dir.size) return null
        var firstBlock = 0L
        var clip: MotionClip? = null
        for (i in 0 until count.toInt()) {
            val entry = 12 + 12 * i
            val back = u32le(dir, entry + 4)
            val size = u32le(dir, entry + 8)
            if (back > dirPos || size > back || size < 8) return null
            firstBlock = maxOf(firstBlock, back)
            if (clip == null) clip = samsungClip(source, dirPos - back, size, imageStart)
        }
        return SamsungTrailer(dirPos - firstBlock, clip)
    }

    private fun samsungClip(source: ByteSource, record: Long, size: Long, imageStart: Long): MotionClip? {
        val head = source.read(record, 8 + SAMSUNG_CLIP_RECORD.length)
        if (head.size < 8) return null
        val nameLength = u32le(head, 4)
        if (nameLength != SAMSUNG_CLIP_RECORD.length.toLong() || 8 + nameLength > size) return null
        if (String(head, 8, SAMSUNG_CLIP_RECORD.length, Charsets.ISO_8859_1) != SAMSUNG_CLIP_RECORD) return null
        val data = record + 8 + nameLength
        val dataSize = size - 8 - nameLength
        if (dataSize == 12L) {
            val pointer = source.read(data, 12)
            if (pointer.size == 12 && String(pointer, 0, 4, Charsets.ISO_8859_1) == "mpv2") {
                val start = u32(pointer, 4)
                val length = u32(pointer, 8)
                if (start < imageStart || length == 0L || start + length > source.size || !startsMp4(source, start)) return null
                return MotionClip(start, start + length)
            }
        }
        return if (data >= imageStart && startsMp4(source, data)) MotionClip(data, data + dataSize) else null
    }

    // ── MP4 and box structure ────────────────────────────────────────────────────────────────────

    private fun isJpeg(source: ByteSource): Boolean {
        if (source.size <= 4) return false
        val head = source.read(0, 2)
        return head.size == 2 && head[0] == 0xFF.toByte() && head[1] == 0xD8.toByte()
    }

    /** Whether [at] holds the size and `ftyp` of an MP4 file's first box. */
    private fun startsMp4(source: ByteSource, at: Long): Boolean {
        if (at < 0 || at + 12 > source.size) return false
        val head = source.read(at, 8)
        if (head.size < 8 || !matchesAt(head, 4, FTYP)) return false
        val size = u32(head, 0)
        return size in 16..256 && at + size <= source.size
    }

    /** Whether a `moov` box in the last [TAIL_BYTES] before [end] closes exactly at [end], as an appended clip's does. */
    private fun mp4EndsAt(source: ByteSource, end: Long): Boolean {
        val from = maxOf(0L, end - TAIL_BYTES)
        var at = indexOf(source, MOOV, from + 4, end)
        while (at >= 0) {
            val size = u32(source.read(at - 4, 4).takeIf { it.size == 4 } ?: return false, 0)
            if (size >= 8 && at - 4 + size == end) return true
            at = indexOf(source, MOOV, at + 1, end)
        }
        return false
    }

    /** The first MP4 start in the file past its first four bytes and before [end]. */
    private fun scanForClip(source: ByteSource, end: Long): Long? {
        var at = indexOf(source, FTYP, 4, end)
        while (at >= 0) {
            if (startsMp4(source, at - 4)) return at - 4
            at = indexOf(source, FTYP, at + 4, end)
        }
        return null
    }

    private class Box(val type: String, val body: Long, val end: Long)

    /** The ISO box at [at], its end held to the file's end, or null when the bytes there are no box. */
    private fun boxAt(source: ByteSource, at: Long): Box? {
        if (at < 0 || at + 8 > source.size) return null
        val head = source.read(at, 16)
        if (head.size < 8) return null
        for (i in 4 until 8) {
            val c = head[i].toInt() and 0xFF
            if (c < 0x20 || c > 0x7E) return null
        }
        val type = String(head, 4, 4, Charsets.ISO_8859_1)
        var size = u32(head, 0)
        var body = at + 8
        if (size == 1L) {
            if (at + 16 > source.size || head.size < 16) return null
            size = u64(head, 8)
            body = at + 16
        } else if (size == 0L) {
            size = source.size - at
        }
        // A 64-bit size past Long.MAX_VALUE reads as negative: it is held to the file's end like any other overlong box.
        if (size >= 0 && size < body - at) return null
        val end = if (size < 0 || size > source.size - at) source.size else at + size
        return Box(type, body, end)
    }

    /** Whether the file opens with an `ftyp` box naming a HEIF or AVIF brand. */
    private fun isHeif(source: ByteSource): Boolean {
        val ftyp = boxAt(source, 0) ?: return false
        if (ftyp.type != "ftyp" || ftyp.end - ftyp.body < 8) return false
        if (brandIn(source.read(8, 4), 0)) return true
        var at = ftyp.body + 8
        while (at + 4 <= ftyp.end) {
            val piece = source.read(at, minOf(CHUNK_BYTES.toLong(), ftyp.end - at).toInt())
            if (piece.size < 4) return false
            var i = 0
            while (i + 4 <= piece.size) {
                if (brandIn(piece, i)) return true
                i += 4
            }
            at += i
        }
        return false
    }

    private fun brandIn(bytes: ByteArray, at: Int): Boolean =
        at + 4 <= bytes.size && String(bytes, at, 4, Charsets.ISO_8859_1) in HEIF_BRANDS

    // ── byte helpers ─────────────────────────────────────────────────────────────────────────────

    /** The first position in `[from, until)` where [pattern] starts and fits whole, or -1. */
    internal fun indexOf(source: ByteSource, pattern: ByteArray, from: Long, until: Long): Long {
        var pos = maxOf(from, 0L)
        val limit = minOf(until, source.size)
        while (pos + pattern.size <= limit) {
            val piece = source.read(pos, minOf(CHUNK_BYTES.toLong(), limit - pos).toInt())
            if (piece.size < pattern.size) return -1
            val hit = indexIn(piece, pattern, 0)
            if (hit >= 0) return pos + hit
            if (pos + piece.size >= limit) return -1
            pos += piece.size - pattern.size + 1
        }
        return -1
    }

    private fun indexIn(bytes: ByteArray, pattern: ByteArray, from: Int): Int {
        for (i in from..bytes.size - pattern.size) if (matchesAt(bytes, i, pattern)) return i
        return -1
    }

    private fun matchesAt(bytes: ByteArray, at: Int, pattern: ByteArray): Boolean {
        if (at < 0 || at + pattern.size > bytes.size) return false
        for (j in pattern.indices) if (bytes[at + j] != pattern[j]) return false
        return true
    }

    /** A decimal too long for a Long still counts as a length, one longer than any file. */
    private fun decimal(digits: String): Long = digits.toLongOrNull() ?: Long.MAX_VALUE

    private fun u16(b: ByteArray, at: Int): Long =
        if (at + 2 > b.size) 0L else ((b[at].toLong() and 0xFF) shl 8) or (b[at + 1].toLong() and 0xFF)

    private fun u32(b: ByteArray, at: Int): Long =
        if (at + 4 > b.size) 0L
        else ((b[at].toLong() and 0xFF) shl 24) or ((b[at + 1].toLong() and 0xFF) shl 16) or
            ((b[at + 2].toLong() and 0xFF) shl 8) or (b[at + 3].toLong() and 0xFF)

    private fun u32le(b: ByteArray, at: Int): Long =
        if (at + 4 > b.size) 0L
        else (b[at].toLong() and 0xFF) or ((b[at + 1].toLong() and 0xFF) shl 8) or
            ((b[at + 2].toLong() and 0xFF) shl 16) or ((b[at + 3].toLong() and 0xFF) shl 24)

    private fun u64(b: ByteArray, at: Int): Long = (u32(b, at) shl 32) or u32(b, at + 4)

    private fun latin1(text: String): ByteArray = text.toByteArray(Charsets.ISO_8859_1)
}
