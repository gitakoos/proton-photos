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
import java.nio.channels.FileChannel

/** Random access to the bytes of one file. */
interface SeekableBytes {
    val size: Long

    /** Reads up to [length] bytes at [position] into [dst] from [offset]; the count read, or -1 past the end. */
    fun read(position: Long, dst: ByteArray, offset: Int, length: Int): Int
}

class ByteArrayBytes(private val bytes: ByteArray) : SeekableBytes {
    override val size: Long get() = bytes.size.toLong()

    override fun read(position: Long, dst: ByteArray, offset: Int, length: Int): Int {
        if (position < 0 || position >= bytes.size) return -1
        val n = minOf(length.toLong(), bytes.size - position).toInt()
        System.arraycopy(bytes, position.toInt(), dst, offset, n)
        return n
    }
}

class FileChannelBytes(private val channel: FileChannel) : SeekableBytes {
    override val size: Long = channel.size()

    override fun read(position: Long, dst: ByteArray, offset: Int, length: Int): Int =
        channel.read(ByteBuffer.wrap(dst, offset, length), position)
}

/** [length] bytes at [position], or null when the file ends before them. */
internal fun SeekableBytes.readExactly(position: Long, length: Int): ByteArray? {
    if (position < 0 || length < 0 || position + length > size) return null
    val out = ByteArray(length)
    var done = 0
    while (done < length) {
        val n = read(position + done, out, done, length - done)
        if (n <= 0) return null
        done += n
    }
    return out
}

/** Where a RAW file keeps its largest embedded JPEG, its pixel size, and the EXIF orientation that turns it upright. */
data class RawPreviewLocation(
    val offset: Long,
    val length: Long,
    val width: Int,
    val height: Int,
    val orientation: Int,
)

/** Finds the JPEG preview stored in a TIFF-based RAW, RAF, CR3, CRW, MRW or X3F file, reading headers only. Pure. */
object RawPreview {

    private val RAF_MAGIC = "FUJIFILMCCD-RAW ".toByteArray(Charsets.US_ASCII)

    /** True when [header] (at least the first 16 bytes) starts a RAW container this reader knows. */
    fun isRawContainer(header: ByteArray): Boolean =
        tiffByteOrder(header) != null || isRaf(header) || isCr3(header) || isCrw(header) || isMrw(header) || isX3f(header)

    /** The largest decodable JPEG preview in [bytes], or null when there is none. */
    fun locate(bytes: SeekableBytes): RawPreviewLocation? {
        val header = bytes.readExactly(0, minOf(16L, bytes.size).toInt()) ?: return null
        return try {
            when {
                isRaf(header) -> locateRaf(bytes)
                isCr3(header) -> locateCr3(bytes)
                isCrw(header) -> locateCrw(bytes)
                isMrw(header) -> locateMrw(bytes)
                isX3f(header) -> locateX3f(bytes)
                tiffByteOrder(header) != null -> locateTiff(bytes, base = 0, minolta = false)
                else -> null
            }
        } catch (e: java.io.IOException) {
            null
        }
    }

    private fun isRaf(header: ByteArray): Boolean =
        header.size >= RAF_MAGIC.size && RAF_MAGIC.indices.all { header[it] == RAF_MAGIC[it] }

    private fun isCr3(header: ByteArray): Boolean =
        header.size >= 12 && ascii(header, 4, 4) == "ftyp" && ascii(header, 8, 4) == "crx "

    private fun isCrw(header: ByteArray): Boolean =
        header.size >= 14 && ascii(header, 0, 2) == "II" && ascii(header, 6, 8) == "HEAPCCDR"

    private fun isMrw(header: ByteArray): Boolean = header.size >= 8 && ascii(header, 0, 4) == "\u0000MRM"

    private fun isX3f(header: ByteArray): Boolean = header.size >= 4 && ascii(header, 0, 4) == "FOVb"

    /** True for little-endian, false for big-endian, null when [header] is no TIFF variant a RAW uses. */
    private fun tiffByteOrder(header: ByteArray): Boolean? {
        if (header.size < 8) return null
        val order = ascii(header, 0, 2)
        val little = when (order) {
            "II" -> true
            "MM" -> false
            else -> return null
        }
        val magic = if (little) u16le(header, 2) else u16be(header, 2)
        return if (magic in TIFF_MAGICS) little else null
    }

    /** The preview of the TIFF structure starting at [base]; [minolta] reads its maker note the Minolta way. */
    private fun locateTiff(bytes: SeekableBytes, base: Long, minolta: Boolean): RawPreviewLocation? {
        val header = bytes.readExactly(base, 8) ?: return null
        val little = tiffByteOrder(header) ?: return null
        val tiff = TiffReader(bytes, base, little, minolta)
        val candidates = mutableListOf<Pair<Long, Long>>()
        var ifd0Orientation: Int? = null
        val visited = HashSet<Long>()
        var ifd = tiff.u32(4) ?: return null
        var chain = 0
        while (ifd > 0 && chain < MAX_IFD_CHAIN) {
            val orientation = tiff.collect(ifd, depth = 0, candidates, visited) ?: break
            if (chain == 0) ifd0Orientation = orientation.takeIf { it in 1..8 }
            ifd = tiff.nextIfd(ifd) ?: break
            chain++
        }
        val best = largestJpeg(bytes, candidates) ?: return null
        return best.toLocation(ifd0Orientation ?: best.info.exifOrientation ?: 1)
    }

    private fun locateRaf(bytes: SeekableBytes): RawPreviewLocation? {
        val field = bytes.readExactly(RAF_JPEG_FIELD, 8) ?: return null
        val offset = u32be(field, 0)
        val length = u32be(field, 4)
        val best = largestJpeg(bytes, listOf(offset to length)) ?: return null
        return best.toLocation(best.info.exifOrientation ?: 1)
    }

    private fun locateCr3(bytes: SeekableBytes): RawPreviewLocation? {
        val candidates = mutableListOf<Pair<Long, Long>>()
        var orientation: Int? = null
        for (box in boxes(bytes, 0, bytes.size)) {
            when {
                box.type == "moov" -> for (inner in boxes(bytes, box.payload, box.end)) {
                    if (inner.type != "uuid" || uuidOf(bytes, inner) != CR3_METADATA_UUID) continue
                    for (tag in boxes(bytes, inner.payload + UUID_BYTES, inner.end)) {
                        when (tag.type) {
                            "CMT1" -> orientation = TiffReader.orientationOf(bytes, tag.payload)
                            "THMB" -> jpegInBox(bytes, tag)?.let(candidates::add)
                        }
                    }
                }
                box.type == "uuid" && uuidOf(bytes, box) == CR3_PREVIEW_UUID -> {
                    for (inner in boxes(bytes, box.payload + UUID_BYTES + CR3_PREVIEW_SKIP, box.end)) {
                        if (inner.type == "PRVW") jpegInBox(bytes, inner)?.let(candidates::add)
                    }
                }
            }
        }
        val best = largestJpeg(bytes, candidates) ?: return null
        return best.toLocation(orientation ?: best.info.exifOrientation ?: 1)
    }

    /** A Canon CRW: the JPEG and thumbnail records of its CIFF heaps, turned by the rotation it records. */
    private fun locateCrw(bytes: SeekableBytes): RawPreviewLocation? {
        val head = bytes.readExactly(0, 6) ?: return null
        val candidates = mutableListOf<Pair<Long, Long>>()
        var rotation: Int? = null
        ciffHeap(bytes, u32le(head, 2), bytes.size, 0, candidates) { rotation = it }
        val best = largestJpeg(bytes, candidates) ?: return null
        return best.toLocation(rotation?.let(::orientationOfRotation) ?: best.info.exifOrientation ?: 1)
    }

    private fun ciffHeap(
        bytes: SeekableBytes,
        start: Long,
        end: Long,
        depth: Int,
        into: MutableList<Pair<Long, Long>>,
        onRotation: (Int) -> Unit,
    ) {
        if (end - start < 6 || depth > MAX_SUB_IFD_DEPTH) return
        val tableAt = start + u32le(bytes.readExactly(end - 4, 4) ?: return, 0)
        val count = u16le(bytes.readExactly(tableAt, 2) ?: return, 0)
        if (count == 0 || count > MAX_IFD_ENTRIES) return
        val table = bytes.readExactly(tableAt + 2, count * 10) ?: return
        for (i in 0 until count) {
            val tag = u16le(table, i * 10)
            val size = u32le(table, i * 10 + 2)
            val data = start + u32le(table, i * 10 + 6)
            if (tag and CIFF_IN_RECORD != 0 || data + size > end) continue
            val id = tag and CIFF_ID_MASK
            when {
                tag and CIFF_KIND_MASK in CIFF_SUB_HEAPS -> ciffHeap(bytes, data, data + size, depth + 1, into, onRotation)
                id == CIFF_JPG_FROM_RAW || id == CIFF_THUMBNAIL -> into += data to size
                id == CIFF_IMAGE_INFO && size >= 16 -> bytes.readExactly(data + 12, 4)?.let { onRotation(u32le(it, 0).toInt()) }
            }
        }
    }

    /** The EXIF orientation of an image to be turned [degrees] clockwise, or null for none. */
    private fun orientationOfRotation(degrees: Int): Int? = when (((degrees % 360) + 360) % 360) {
        90 -> 6
        180 -> 3
        270 -> 8
        else -> null
    }

    /** A Minolta MRW: its TTW block is a TIFF holding the preview in its maker note. */
    private fun locateMrw(bytes: SeekableBytes): RawPreviewLocation? {
        val head = bytes.readExactly(0, 8) ?: return null
        val end = minOf(8 + u32be(head, 4), bytes.size)
        var pos = 8L
        var blocks = 0
        while (pos + 8 <= end && blocks++ < MAX_BOXES) {
            val block = bytes.readExactly(pos, 8) ?: return null
            if (ascii(block, 0, 4) == "\u0000TTW") return locateTiff(bytes, base = pos + 8, minolta = true)
            pos += 8 + u32be(block, 4)
        }
        return null
    }

    /** A Sigma X3F: the JPEG image sections its directory at the end of the file lists. */
    private fun locateX3f(bytes: SeekableBytes): RawPreviewLocation? {
        val directory = u32le(bytes.readExactly(bytes.size - 4, 4) ?: return null, 0)
        val head = bytes.readExactly(directory, 12) ?: return null
        if (ascii(head, 0, 4) != "SECd") return null
        val count = u32le(head, 8)
        if (count == 0L || count > MAX_BOXES) return null
        val table = bytes.readExactly(directory + 12, count.toInt() * 12) ?: return null
        val candidates = mutableListOf<Pair<Long, Long>>()
        for (i in 0 until count.toInt()) {
            val offset = u32le(table, i * 12)
            val length = u32le(table, i * 12 + 4)
            val type = ascii(table, i * 12 + 8, 4)
            if ((type != "IMAG" && type != "IMA2") || length <= X3F_IMAGE_HEADER) continue
            val section = bytes.readExactly(offset, X3F_IMAGE_HEADER) ?: continue
            if (ascii(section, 0, 4) == "SECi" && u32le(section, 12) == X3F_FORMAT_JPEG) {
                candidates += (offset + X3F_IMAGE_HEADER) to (length - X3F_IMAGE_HEADER)
            }
        }
        val best = largestJpeg(bytes, candidates) ?: return null
        return best.toLocation(best.info.exifOrientation ?: 1)
    }

    private class Box(val type: String, val payload: Long, val end: Long)

    /** The ISO-BMFF boxes laid end to end between [start] and [end]. */
    private fun boxes(bytes: SeekableBytes, start: Long, end: Long): List<Box> {
        val out = mutableListOf<Box>()
        var pos = start
        while (pos + 8 <= end && out.size < MAX_BOXES) {
            val head = bytes.readExactly(pos, 8) ?: break
            var size = u32be(head, 0)
            val type = ascii(head, 4, 4)
            var payload = pos + 8
            if (size == 1L) {
                val large = bytes.readExactly(pos + 8, 8) ?: break
                size = (u32be(large, 0) shl 32) or u32be(large, 4)
                payload = pos + 16
            } else if (size == 0L) {
                size = end - pos
            }
            if (size < payload - pos || pos + size > end) break
            out += Box(type, payload, pos + size)
            pos += size
        }
        return out
    }

    private fun uuidOf(bytes: SeekableBytes, box: Box): String? =
        bytes.readExactly(box.payload, UUID_BYTES)?.joinToString("") { "%02x".format(it) }

    /** The JPEG a CR3 preview box carries: from its start-of-image marker, found in the box's short header, to the box end. */
    private fun jpegInBox(bytes: SeekableBytes, box: Box): Pair<Long, Long>? {
        val head = bytes.readExactly(box.payload, minOf(BOX_JPEG_SEARCH.toLong(), box.end - box.payload).toInt()) ?: return null
        for (i in 0 until head.size - 2) {
            if (head[i] == 0xFF.toByte() && head[i + 1] == 0xD8.toByte() && head[i + 2] == 0xFF.toByte()) {
                val start = box.payload + i
                return start to (box.end - start)
            }
        }
        return null
    }

    private class Jpeg(val offset: Long, val length: Long, val info: JpegInfo) {
        fun toLocation(orientation: Int) =
            RawPreviewLocation(offset, length, info.width, info.height, orientation.takeIf { it in 1..8 } ?: 1)
    }

    /** The candidate with the most pixels among those that are whole, baseline or progressive JPEGs. */
    private fun largestJpeg(bytes: SeekableBytes, candidates: List<Pair<Long, Long>>): Jpeg? {
        var best: Jpeg? = null
        for ((offset, length) in candidates.distinct()) {
            if (offset <= 0 || length < MIN_JPEG_BYTES || offset + length > bytes.size) continue
            val info = JpegInfo.read(bytes, offset, length) ?: continue
            val area = info.width.toLong() * info.height
            val bestArea = best?.let { it.info.width.toLong() * it.info.height } ?: -1L
            if (area > bestArea || (area == bestArea && length > best!!.length)) best = Jpeg(offset, length, info)
        }
        return best
    }

    /** Reads one TIFF structure whose offsets count from [base]. */
    internal class TiffReader(
        private val bytes: SeekableBytes,
        private val base: Long,
        private val little: Boolean,
        private val minolta: Boolean = false,
    ) {

        fun u16(position: Long): Int? = bytes.readExactly(base + position, 2)?.let { if (little) u16le(it, 0) else u16be(it, 0) }

        fun u32(position: Long): Long? = bytes.readExactly(base + position, 4)?.let { if (little) u32le(it, 0) else u32be(it, 0) }

        private class Entry(val tag: Int, val type: Int, val count: Long, val field: Long)

        private fun entries(ifd: Long): List<Entry>? {
            val count = u16(ifd) ?: return null
            if (count == 0 || count > MAX_IFD_ENTRIES) return null
            val raw = bytes.readExactly(base + ifd + 2, count * 12) ?: return null
            return List(count) { i ->
                val p = i * 12
                val tag = if (little) u16le(raw, p) else u16be(raw, p)
                val type = if (little) u16le(raw, p + 2) else u16be(raw, p + 2)
                val n = if (little) u32le(raw, p + 4) else u32be(raw, p + 4)
                Entry(tag, type, n, ifd + 2 + p + 8)
            }
        }

        fun nextIfd(ifd: Long): Long? {
            val count = u16(ifd) ?: return null
            return u32(ifd + 2 + count * 12L)
        }

        /** Where an entry's values start: in the entry itself when they fit in four bytes, else at the offset it holds. */
        private fun dataOf(entry: Entry): Long? {
            val bytesNeeded = (TYPE_SIZES[entry.type] ?: return null) * entry.count
            return if (bytesNeeded <= 4) entry.field else u32(entry.field)
        }

        private fun valueAt(entry: Entry, index: Int): Long? {
            if (index >= entry.count) return null
            val data = dataOf(entry) ?: return null
            return when (entry.type) {
                TYPE_SHORT -> u16(data + index * 2L)?.toLong()
                TYPE_LONG, TYPE_IFD -> u32(data + index * 4L)
                else -> null
            }
        }

        /** Adds the JPEGs of [ifd] and its SubIFDs to [into]; returns its orientation (0 for none), null if unreadable. */
        fun collect(ifd: Long, depth: Int, into: MutableList<Pair<Long, Long>>, visited: MutableSet<Long>): Int? {
            if (!visited.add(ifd)) return null
            val entries = entries(ifd) ?: return null
            var compression = 0L
            var orientation = 0
            var stripOffset: Long? = null
            var stripLength: Long? = null
            var jpegOffset: Long? = null
            var jpegLength: Long? = null
            for (e in entries) {
                when (e.tag) {
                    TAG_COMPRESSION -> compression = valueAt(e, 0) ?: 0L
                    TAG_ORIENTATION -> orientation = valueAt(e, 0)?.toInt() ?: 0
                    TAG_STRIP_OFFSETS -> if (e.count == 1L) stripOffset = valueAt(e, 0)
                    TAG_STRIP_BYTE_COUNTS -> if (e.count == 1L) stripLength = valueAt(e, 0)
                    TAG_JPEG_OFFSET -> jpegOffset = valueAt(e, 0)
                    TAG_JPEG_LENGTH -> jpegLength = valueAt(e, 0)
                    TAG_JPG_FROM_RAW -> if (e.type == TYPE_UNDEFINED || e.type == TYPE_BYTE) {
                        dataOf(e)?.let { into += (base + it) to e.count }
                    }
                    TAG_EXIF_IFD -> if (depth < MAX_SUB_IFD_DEPTH) valueAt(e, 0)?.let { collect(it, depth + 1, into, visited) }
                    TAG_MAKER_NOTE -> makerNote(e, into)
                    TAG_SUB_IFDS -> if (depth < MAX_SUB_IFD_DEPTH) {
                        for (i in 0 until minOf(e.count, MAX_SUB_IFDS.toLong()).toInt()) {
                            val sub = valueAt(e, i) ?: continue
                            collect(sub, depth + 1, into, visited)
                        }
                    }
                }
            }
            if (jpegOffset != null && jpegLength != null) into += (base + jpegOffset) to jpegLength
            if (stripOffset != null && stripLength != null && compression in JPEG_COMPRESSIONS) {
                into += (base + stripOffset) to stripLength
            }
            return orientation
        }

        /** Adds the preview an Olympus or Minolta maker note points at; other makers keep theirs elsewhere. */
        private fun makerNote(entry: Entry, into: MutableList<Pair<Long, Long>>) {
            if (entry.count < MAKER_NOTE_HEAD) return
            val at = dataOf(entry) ?: return
            val head = bytes.readExactly(base + at, MAKER_NOTE_HEAD) ?: return
            val text = ascii(head, 0, MAKER_NOTE_HEAD)
            when {
                text.startsWith("OLYMPUS\u0000") -> olympusPreview(base + at, 12, byteOrderAt(head, 8), into)
                text.startsWith("OM SYSTEM\u0000") -> olympusPreview(base + at, 16, byteOrderAt(head, 12), into)
                text.startsWith("OLYMP\u0000") -> pointedPreview(at + 8, into)
                minolta -> pointedPreview(at, into)
            }
        }

        private fun byteOrderAt(head: ByteArray, at: Int): Boolean = when (ascii(head, at, 2)) {
            "II" -> true
            "MM" -> false
            else -> little
        }

        /** The preview a newer Olympus note records in its camera settings, offsets counted from the note. */
        private fun olympusPreview(start: Long, ifd: Long, noteLittle: Boolean, into: MutableList<Pair<Long, Long>>) {
            val note = TiffReader(bytes, start, noteLittle)
            val settings = note.entries(ifd)?.firstOrNull { it.tag == OLYMPUS_CAMERA_SETTINGS } ?: return
            val sub = note.offsetOf(settings) ?: return
            val tags = note.entries(sub) ?: return
            val begin = tags.firstOrNull { it.tag == OLYMPUS_PREVIEW_START }?.let { note.valueAt(it, 0) } ?: return
            val length = tags.firstOrNull { it.tag == OLYMPUS_PREVIEW_LENGTH }?.let { note.valueAt(it, 0) } ?: return
            into += (start + begin) to length
        }

        /** The preview and thumbnail a maker note IFD at [ifd] points at, offsets counted from this structure. */
        private fun pointedPreview(ifd: Long, into: MutableList<Pair<Long, Long>>) {
            val tags = entries(ifd) ?: return
            val begin = tags.firstOrNull { it.tag == NOTE_PREVIEW_START }?.let { valueAt(it, 0) }
            val length = tags.firstOrNull { it.tag == NOTE_PREVIEW_LENGTH }?.let { valueAt(it, 0) }
            if (begin != null && length != null) into += (base + begin) to length
            val thumbnail = tags.firstOrNull { it.tag == NOTE_THUMBNAIL && (it.type == TYPE_UNDEFINED || it.type == TYPE_BYTE) }
            thumbnail?.let { e -> dataOf(e)?.let { into += (base + it) to e.count } }
        }

        /** Where a directory entry points: its value for a LONG or IFD entry, else the start of its data block. */
        private fun offsetOf(entry: Entry): Long? =
            if (entry.type == TYPE_LONG || entry.type == TYPE_IFD) valueAt(entry, 0) else dataOf(entry)

        companion object {
            /** The orientation in IFD0 of the TIFF structure starting at [start], or null when it names none. */
            fun orientationOf(bytes: SeekableBytes, start: Long): Int? {
                val header = bytes.readExactly(start, 8) ?: return null
                val little = tiffByteOrder(header) ?: return null
                val reader = TiffReader(bytes, start, little)
                val ifd0 = reader.u32(4) ?: return null
                return reader.collect(ifd0, MAX_SUB_IFD_DEPTH, mutableListOf(), HashSet())?.takeIf { it in 1..8 }
            }
        }
    }

    /** The size of a JPEG and the orientation its own EXIF names, read from its markers up to the first frame header. */
    internal class JpegInfo(val width: Int, val height: Int, val exifOrientation: Int?) {
        companion object {
            fun read(bytes: SeekableBytes, offset: Long, length: Long): JpegInfo? {
                val soi = bytes.readExactly(offset, 2) ?: return null
                if (!startsJpeg(soi)) return null
                val end = offset + length
                var pos = offset + 2
                var orientation: Int? = null
                var segments = 0
                while (pos + 4 <= end && segments++ < MAX_JPEG_SEGMENTS) {
                    val head = bytes.readExactly(pos, 4) ?: return null
                    if (head[0] != 0xFF.toByte()) return null
                    val marker = head[1].toInt() and 0xFF
                    if (marker == 0xFF) { pos++; continue }
                    val segmentLength = u16be(head, 2)
                    if (segmentLength < 2) return null
                    when (marker) {
                        in BASELINE_FRAMES -> {
                            val frame = bytes.readExactly(pos + 4, 5) ?: return null
                            val height = u16be(frame, 1)
                            val width = u16be(frame, 3)
                            return if (width > 0 && height > 0) JpegInfo(width, height, orientation) else null
                        }
                        in OTHER_FRAMES, MARKER_SOS -> return null
                        MARKER_APP1 -> if (orientation == null) orientation = exifOrientation(bytes, pos + 4, segmentLength - 2)
                    }
                    pos += 2 + segmentLength
                }
                return null
            }

            private fun exifOrientation(bytes: SeekableBytes, start: Long, length: Int): Int? {
                val tag = bytes.readExactly(start, 6) ?: return null
                if (length < 14 || ascii(tag, 0, 4) != "Exif") return null
                return TiffReader.orientationOf(bytes, start + 6)
            }
        }
    }

    /** A JPEG start-of-image marker; some Minolta previews store its first byte as zero. */
    internal fun startsJpeg(b: ByteArray): Boolean =
        b.size >= 2 && (b[0] == 0xFF.toByte() || b[0] == 0.toByte()) && b[1] == 0xD8.toByte()

    private fun ascii(b: ByteArray, at: Int, n: Int) = String(b, at, n, Charsets.ISO_8859_1)
    private fun u16le(b: ByteArray, at: Int) = (b[at].toInt() and 0xFF) or ((b[at + 1].toInt() and 0xFF) shl 8)
    private fun u16be(b: ByteArray, at: Int) = ((b[at].toInt() and 0xFF) shl 8) or (b[at + 1].toInt() and 0xFF)
    private fun u32le(b: ByteArray, at: Int) = u16le(b, at).toLong() or (u16le(b, at + 2).toLong() shl 16)
    private fun u32be(b: ByteArray, at: Int) = (u16be(b, at).toLong() shl 16) or u16be(b, at + 2).toLong()

    /** TIFF 42, Olympus "RO" and "RS" (read in the file's byte order), Panasonic 0x55. */
    private val TIFF_MAGICS = setOf(42, 0x4F52, 0x5352, 0x55)

    private const val TAG_JPG_FROM_RAW = 0x002E
    private const val TAG_COMPRESSION = 0x0103
    private const val TAG_STRIP_OFFSETS = 0x0111
    private const val TAG_ORIENTATION = 0x0112
    private const val TAG_STRIP_BYTE_COUNTS = 0x0117
    private const val TAG_SUB_IFDS = 0x014A
    private const val TAG_JPEG_OFFSET = 0x0201
    private const val TAG_JPEG_LENGTH = 0x0202
    private const val TAG_EXIF_IFD = 0x8769
    private const val TAG_MAKER_NOTE = 0x927C

    private const val MAKER_NOTE_HEAD = 16
    private const val OLYMPUS_CAMERA_SETTINGS = 0x2020
    private const val OLYMPUS_PREVIEW_START = 0x0101
    private const val OLYMPUS_PREVIEW_LENGTH = 0x0102
    private const val NOTE_THUMBNAIL = 0x0081
    private const val NOTE_PREVIEW_START = 0x0088
    private const val NOTE_PREVIEW_LENGTH = 0x0089

    private const val CIFF_IN_RECORD = 0xC000
    private const val CIFF_KIND_MASK = 0x3800
    private val CIFF_SUB_HEAPS = setOf(0x2800, 0x3000)
    private const val CIFF_ID_MASK = 0x3FFF
    private const val CIFF_JPG_FROM_RAW = 0x2007
    private const val CIFF_THUMBNAIL = 0x2008
    private const val CIFF_IMAGE_INFO = 0x1810

    private const val X3F_IMAGE_HEADER = 28
    private const val X3F_FORMAT_JPEG = 18L

    private const val TYPE_BYTE = 1
    private const val TYPE_SHORT = 3
    private const val TYPE_LONG = 4
    private const val TYPE_UNDEFINED = 7
    private const val TYPE_IFD = 13
    private val TYPE_SIZES = mapOf(1 to 1L, 2 to 1L, 3 to 2L, 4 to 4L, 5 to 8L, 6 to 1L, 7 to 1L, 8 to 2L, 9 to 4L, 10 to 8L, 11 to 4L, 12 to 8L, 13 to 4L)

    /** New-style and old-style JPEG compression. Lossless sensor data uses the same codes and is told apart by its frame header. */
    private val JPEG_COMPRESSIONS = setOf(6L, 7L)

    /** SOF0 to SOF2: the frames Android's JPEG decoder reads. */
    private val BASELINE_FRAMES = setOf(0xC0, 0xC1, 0xC2)
    private val OTHER_FRAMES = setOf(0xC3, 0xC5, 0xC6, 0xC7, 0xC9, 0xCA, 0xCB, 0xCD, 0xCE, 0xCF)
    private const val MARKER_SOS = 0xDA
    private const val MARKER_APP1 = 0xE1

    private const val RAF_JPEG_FIELD = 84L
    private const val UUID_BYTES = 16
    private const val CR3_PREVIEW_SKIP = 8
    private const val CR3_METADATA_UUID = "85c0b687820f11e08111f4ce462b6a48"
    private const val CR3_PREVIEW_UUID = "eaf42b5e1c984b88b9fbb7dc406e4d16"
    private const val BOX_JPEG_SEARCH = 48

    private const val MAX_IFD_CHAIN = 8
    private const val MAX_IFD_ENTRIES = 1024
    private const val MAX_SUB_IFDS = 8
    private const val MAX_SUB_IFD_DEPTH = 3
    private const val MAX_BOXES = 256
    private const val MAX_JPEG_SEGMENTS = 64
    private const val MIN_JPEG_BYTES = 128L
}
