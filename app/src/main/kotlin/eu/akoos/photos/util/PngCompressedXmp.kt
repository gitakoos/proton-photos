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

import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import java.util.zip.Inflater

/** Rewrites a PNG's compressed XMP as plain text with the picked properties blanked; one that does not inflate is dropped. */
internal object PngCompressedXmp {

    private val SIGNATURE = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)
    private const val XMP_KEYWORD = "XML:com.adobe.xmp"
    private const val MAX_INFLATED = 4 shl 20
    private const val MAX_FILE_BYTES = 128L shl 20

    /** [png] with every compressed XMP chunk stored plain and [wanted] blanked in it, or null when it has none or is not a PNG. */
    fun rewrite(png: ByteArray, wanted: (String, String) -> Boolean): ByteArray? {
        if (png.size < 8 || !SIGNATURE.indices.all { png[it] == SIGNATURE[it] }) return null
        val out = ByteArrayOutputStream(png.size)
        out.write(png, 0, 8)
        var at = 8
        var changed = false
        while (at + 12 <= png.size) {
            val length = ImagePlaceParts.u32(png, at, false)
            if (length > png.size - at - 12) return null
            val type = String(png, at + 4, 4, Charsets.US_ASCII)
            val data = at + 8
            val end = data + length.toInt()
            val text = if (type == "iTXt") compressedXmpText(png, data, end) else -1
            if (text >= 0) {
                changed = true
                inflate(png, text, end - text)?.let { xml ->
                    ImagePlaceParts.xmpSpans(xml, 0, xml.size, wanted).forEach { xml.fill(' '.code.toByte(), it.first, it.last + 1) }
                    val keyword = XMP_KEYWORD.length
                    val head = png.copyOfRange(data, data + keyword + 1) + byteArrayOf(0, 0) + png.copyOfRange(data + keyword + 3, text)
                    out.write(chunk(head + xml))
                }
            } else {
                out.write(png, at, 12 + length.toInt())
            }
            at = end + 4
            if (type == "IEND") break
        }
        if (at < png.size) out.write(png, at, png.size - at)
        return if (changed) out.toByteArray() else null
    }

    /** True when [png] still holds a compressed XMP chunk. */
    fun holdsCompressed(png: ByteArray): Boolean {
        if (png.size < 8 || !SIGNATURE.indices.all { png[it] == SIGNATURE[it] }) return false
        var at = 8
        while (at + 12 <= png.size) {
            val length = ImagePlaceParts.u32(png, at, false)
            if (length > png.size - at - 12) return false
            val data = at + 8
            val end = data + length.toInt()
            if (String(png, at + 4, 4, Charsets.US_ASCII) == "iTXt" && compressedXmpText(png, data, end) >= 0) return true
            at = end + 4
        }
        return false
    }

    /** [rewrite] on [file], written back only when something changed. */
    fun rewriteFile(file: File, wanted: (String, String) -> Boolean) {
        if (file.length() > MAX_FILE_BYTES) return
        rewrite(file.readBytes(), wanted)?.let { file.writeBytes(it) }
    }

    /** Where the deflated text of an XMP iTXt chunk in [data, end) starts, or -1 when it is not one or not compressed. */
    private fun compressedXmpText(b: ByteArray, data: Int, end: Int): Int {
        val keyword = XMP_KEYWORD.length
        if (data + keyword + 3 > end || String(b, data, keyword, Charsets.ISO_8859_1) != XMP_KEYWORD || b[data + keyword] != 0.toByte()) return -1
        if (b[data + keyword + 1] != 1.toByte()) return -1
        val zero = byteArrayOf(0)
        val language = ImagePlaceParts.indexOf(b, zero, data + keyword + 3, end)
        val translated = if (language < 0) -1 else ImagePlaceParts.indexOf(b, zero, language + 1, end)
        return if (translated < 0) -1 else translated + 1
    }

    private fun inflate(b: ByteArray, offset: Int, length: Int): ByteArray? = runCatching {
        val inflater = Inflater().apply { setInput(b, offset, length) }
        try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            while (!inflater.finished()) {
                val n = inflater.inflate(buf)
                if (n == 0 && (inflater.needsInput() || inflater.needsDictionary())) return@runCatching null
                out.write(buf, 0, n)
                if (out.size() > MAX_INFLATED) return@runCatching null
            }
            out.toByteArray()
        } finally {
            inflater.end()
        }
    }.getOrNull()

    private fun chunk(data: ByteArray): ByteArray {
        val body = "iTXt".toByteArray(Charsets.US_ASCII) + data
        val out = ByteArray(4) + body + ByteArray(4)
        ImagePlaceParts.putU32(out, 0, data.size.toLong(), false)
        ImagePlaceParts.putU32(out, out.size - 4, CRC32().apply { update(body) }.value, false)
        return out
    }
}
