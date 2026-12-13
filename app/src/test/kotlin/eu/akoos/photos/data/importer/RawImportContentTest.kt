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

package eu.akoos.photos.data.importer

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

/** A `.raw` is imported only when its first bytes make it a Panasonic RAW, from a zip and from a folder alike. */
class RawImportContentTest {

    private val panasonic = byteArrayOf(0x49, 0x49, 0x55, 0x00, 0x08, 0, 0, 0, 1, 2, 3)
    private val other = byteArrayOf(0x52, 0x49, 0x46, 0x46, 9, 9, 9, 9)
    private val photo = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2)

    private lateinit var tmp: File

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("raw-import").toFile()
    }

    @After
    fun tearDown() {
        tmp.deleteRecursively()
    }

    private val files = mapOf("P1000001.RAW" to panasonic, "capture.raw" to other, "IMG_1.jpg" to photo)

    private fun zip(): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            files.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return out.toByteArray()
    }

    private fun folder() = File(tmp, "Export").also { FolderTestTrees.write(it, files) }

    private fun mediaOf(reader: ImportSourceReader): Map<String, ByteArray> {
        val seen = LinkedHashMap<String, ByteArray>()
        reader.forEachMediaEntry { entry, input -> seen[ImportEntries.baseName(entry.name)] = input.readBytes() }
        return seen
    }

    @Test
    fun `a zip hands over the Panasonic RAW whole and leaves the other raw out`() {
        val media = mediaOf(TakeoutZipReader { ByteArrayInputStream(zip()) })

        assertEquals(setOf("P1000001.RAW", "IMG_1.jpg"), media.keys)
        assertArrayEquals(panasonic, media["P1000001.RAW"])
    }

    @Test
    fun `a zip counts only the files it will import`() {
        assertEquals(2, TakeoutZipReader { ByteArrayInputStream(zip()) }.scan().mediaCount)
    }

    @Test
    fun `a folder hands over the Panasonic RAW whole and leaves the other raw out`() {
        val media = mediaOf(FolderTestTrees.reader(folder()))

        assertEquals(setOf("P1000001.RAW", "IMG_1.jpg"), media.keys)
        assertArrayEquals(panasonic, media["P1000001.RAW"])
    }

    @Test
    fun `a folder counts only the files it will import`() {
        assertEquals(2, FolderTestTrees.reader(folder()).scan().mediaCount)
    }

    @Test
    fun `a raw shorter than its signature is not a photo`() {
        assertNull(ImportEntries.mediaStream("tiny.raw", ByteArrayInputStream(byteArrayOf(0x49, 0x49))))
    }

    @Test
    fun `a name the table does not know is not media`() {
        assertNull(ImportEntries.mediaStream("notes.txt", ByteArrayInputStream(photo)))
    }

    @Test
    fun `a photo whose name needs no check is passed through unread`() {
        val input = ByteArrayInputStream(photo)

        assertEquals(input, ImportEntries.mediaStream("IMG_1.jpg", input))
    }

    @Test
    fun `a ts holding an MPEG transport stream is handed over whole`() {
        val stream = ByteArray(400).also { it[0] = 0x47; it[188] = 0x47; it[376] = 0x47 }

        assertArrayEquals(stream, ImportEntries.mediaStream("clip.ts", ByteArrayInputStream(stream))?.readBytes())
    }

    @Test
    fun `a ts holding TypeScript source is not media`() {
        val source = "export const a = 1;".repeat(30).toByteArray()

        assertNull(ImportEntries.mediaStream("app.ts", ByteArrayInputStream(source)))
    }

    @Test
    fun `a name that is only an extension is not media`() {
        assertNull(ImportEntries.mediaStream(".jpg", ByteArrayInputStream(photo)))
    }
}
