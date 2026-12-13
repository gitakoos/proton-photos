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

import net.lingala.zip4j.exception.ZipException
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.AesVersion
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Calendar
import java.util.zip.ZipFile
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

class ZipStreamWriterTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val photo = ByteArray(5000) { (it * 7 + 3).toByte() }
    private val video = ByteArray(70_000) { (it * 13 + 1).toByte() }

    private fun localMs(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int): Long =
        Calendar.getInstance().apply { clear(); set(year, month - 1, day, hour, minute, second) }.timeInMillis

    private fun source(bytes: ByteArray): () -> InputStream = { ByteArrayInputStream(bytes) }

    private fun write(password: String?, zip64Limit: Long = 0xFFFFFFFFL, fill: (ZipStreamWriter) -> Unit): File {
        val file = temp.newFile()
        file.outputStream().use { out ->
            val zip = ZipStreamWriter(out, password, zip64Limit)
            fill(zip)
            zip.finish()
        }
        return file
    }

    private fun ZipFile.bytesOf(name: String): ByteArray = getInputStream(getEntry(name)).use { it.readBytes() }

    @Test
    fun `a plain ZIP opens with the platform reader and holds the same bytes`() {
        val file = write(null) { zip ->
            zip.add("árvíztűrő.jpg", localMs(2024, 6, 1, 10, 20, 30), source(photo))
            zip.add("clip.mp4", localMs(2023, 1, 2, 3, 4, 6), source(video))
        }

        ZipFile(file).use { zip ->
            assertEquals(listOf("árvíztűrő.jpg", "clip.mp4"), zip.entries().toList().map { it.name })
            assertArrayEquals(photo, zip.bytesOf("árvíztűrő.jpg"))
            assertArrayEquals(video, zip.bytesOf("clip.mp4"))
            assertEquals(java.util.zip.ZipEntry.STORED, zip.getEntry("clip.mp4").method)
        }
    }

    @Test
    fun `an entry carries the capture time`() {
        val file = write(null) { it.add("a.jpg", localMs(2024, 6, 1, 10, 20, 30), source(photo)) }

        ZipFile(file).use { zip -> assertEquals(localMs(2024, 6, 1, 10, 20, 30), zip.getEntry("a.jpg").time) }
    }

    @Test
    fun `a capture time before 1980 is clamped to the first DOS day`() {
        assertEquals(0 to ((1 shl 5) or 1), dosDateTime(localMs(1975, 3, 3, 12, 0, 0)))
    }

    @Test
    fun `a password ZIP opens in zip4j as AES-256 AE-2 with the right password`() {
        val file = write("Pass word!~") { zip ->
            zip.add("a.jpg", localMs(2024, 6, 1, 10, 20, 30), source(photo))
            zip.add("b.mp4", localMs(2024, 6, 1, 10, 20, 30), source(video))
        }

        val zip = net.lingala.zip4j.ZipFile(file, "Pass word!~".toCharArray())
        val header = zip.getFileHeader("b.mp4")
        assertTrue(header.isEncrypted)
        assertEquals(AesKeyStrength.KEY_STRENGTH_256, header.aesExtraDataRecord.aesKeyStrength)
        assertEquals(AesVersion.TWO, header.aesExtraDataRecord.aesVersion)
        assertArrayEquals(video, zip.getInputStream(header).use { it.readBytes() })
        assertArrayEquals(photo, zip.getInputStream(zip.getFileHeader("a.jpg")).use { it.readBytes() })
    }

    @Test
    fun `a password ZIP refuses a wrong password`() {
        val file = write("right") { it.add("a.jpg", 0L, source(photo)) }

        val zip = net.lingala.zip4j.ZipFile(file, "wrong".toCharArray())
        assertThrows(ZipException::class.java) {
            zip.getInputStream(zip.getFileHeader("a.jpg")).use { it.readBytes() }
        }
    }

    @Test
    fun `a password entry decrypts by the WinZip AES spec`() {
        val file = write("secret") { it.add("a.jpg", 0L, source(photo)) }
        val raw = file.readBytes()
        val head = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
        val nameLength = head.getShort(26).toInt()
        val extraLength = head.getShort(28).toInt()
        val dataStart = 30 + nameLength + extraLength
        val salt = raw.copyOfRange(dataStart, dataStart + 16)
        val verifier = raw.copyOfRange(dataStart + 16, dataStart + 18)
        val cipherText = raw.copyOfRange(dataStart + 18, dataStart + 18 + photo.size)
        val mac = raw.copyOfRange(dataStart + 18 + photo.size, dataStart + 28 + photo.size)
        val keys = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec("secret".toCharArray(), salt, 1000, 66 * 8)).encoded

        assertArrayEquals(keys.copyOfRange(64, 66), verifier)
        val hmac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(keys, 32, 32, "HmacSHA1")) }
        assertArrayEquals(hmac.doFinal(cipherText).copyOf(10), mac)
        val ecb = Cipher.getInstance("AES/ECB/NoPadding").apply { init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys, 0, 32, "AES")) }
        val plain = ByteArray(cipherText.size)
        for (block in 0 until (cipherText.size + 15) / 16) {
            val counter = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).putLong(0, block + 1L).array()
            val stream = ecb.doFinal(counter)
            for (i in 0 until 16) {
                val at = block * 16 + i
                if (at < plain.size) plain[at] = (cipherText[at].toInt() xor stream[i].toInt()).toByte()
            }
        }
        assertArrayEquals(photo, plain)
    }

    @Test
    fun `the PBKDF2 derivation matches the platform one`() {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val platform = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA1")
            .generateSecret(PBEKeySpec("abc 123".toCharArray(), salt, 1000, 66 * 8)).encoded

        assertArrayEquals(platform, pbkdf2HmacSha1("abc 123".toByteArray(), salt, 1000, 66))
    }

    @Test
    fun `sizes and offsets past the ZIP64 limit are written as ZIP64 and read back`() {
        val file = write(null, zip64Limit = 4096) { zip ->
            zip.add("a.jpg", 0L, source(photo))
            zip.add("b.mp4", 0L, source(video))
            zip.add("c.txt", 0L, source(byteArrayOf(1, 2, 3)))
        }

        ZipFile(file).use { zip ->
            assertEquals(3, zip.size())
            assertArrayEquals(photo, zip.bytesOf("a.jpg"))
            assertArrayEquals(video, zip.bytesOf("b.mp4"))
            assertArrayEquals(byteArrayOf(1, 2, 3), zip.bytesOf("c.txt"))
        }
        val raw = file.readBytes()
        val eocd64 = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN).getInt(raw.size - 22 - 20 - 56)
        assertEquals(0x06064b50, eocd64)
    }

    @Test
    fun `a ZIP64 password ZIP opens in zip4j`() {
        val file = write("pw", zip64Limit = 4096) { zip ->
            zip.add("a.jpg", 0L, source(photo))
            zip.add("b.mp4", 0L, source(video))
        }

        val zip = net.lingala.zip4j.ZipFile(file, "pw".toCharArray())
        assertArrayEquals(video, zip.getInputStream(zip.getFileHeader("b.mp4")).use { it.readBytes() })
    }

    @Test
    fun `an entry whose source breaks while it is written is cut out and the ZIP stays valid`() {
        var opens = 0
        val breaksOnSecondRead: () -> InputStream = {
            opens++
            if (opens == 1) ByteArrayInputStream(video) else object : InputStream() {
                var left = 1000
                override fun read(): Int = if (left-- > 0) 7 else throw IOException("card removed")
            }
        }
        val file = write(null) { zip ->
            zip.add("a.jpg", 0L, source(photo))
            assertThrows(IOException::class.java) { zip.add("broken.mp4", 0L, breaksOnSecondRead) }
            zip.add("c.jpg", 0L, source(photo))
        }

        ZipFile(file).use { zip ->
            assertEquals(listOf("a.jpg", "c.jpg"), zip.entries().toList().map { it.name })
            assertArrayEquals(photo, zip.bytesOf("c.jpg"))
        }
    }

    @Test
    fun `an encrypted entry whose source breaks is cut out and the rest still decrypt`() {
        var opens = 0
        val breaksOnSecondRead: () -> InputStream = {
            opens++
            if (opens == 1) ByteArrayInputStream(video) else ByteArrayInputStream(video.copyOf(100))
        }
        val file = write("pw") { zip ->
            assertThrows(IOException::class.java) { zip.add("broken.mp4", 0L, breaksOnSecondRead) }
            zip.add("a.jpg", 0L, source(photo))
        }

        val zip = net.lingala.zip4j.ZipFile(file, "pw".toCharArray())
        assertEquals(listOf("a.jpg"), zip.fileHeaders.map { it.fileName })
        assertArrayEquals(photo, zip.getInputStream(zip.getFileHeader("a.jpg")).use { it.readBytes() })
    }

    @Test
    fun `an entry that changes between the two reads is cut out`() {
        var opens = 0
        val changes: () -> InputStream = {
            opens++
            ByteArrayInputStream(if (opens == 1) photo else photo.reversedArray())
        }
        val file = write(null) { zip ->
            assertThrows(IOException::class.java) { zip.add("changed.jpg", 0L, changes) }
        }

        ZipFile(file).use { zip -> assertEquals(0, zip.size()) }
    }

    @Test
    fun `a source that fails before anything is written leaves no trace`() {
        val file = write(null) { zip ->
            assertThrows(IOException::class.java) { zip.add("missing.jpg", 0L, open = { throw IOException("gone") }) }
            zip.add("a.jpg", 0L, source(photo))
        }

        ZipFile(file).use { zip ->
            assertEquals(listOf("a.jpg"), zip.entries().toList().map { it.name })
            assertNull(zip.getEntry("missing.jpg"))
        }
    }

    @Test
    fun `a repeated name gets a number before its extension in any letter case`() {
        assertEquals("IMG.JPG", uniqueEntryName(emptySet(), "IMG.JPG"))
        assertEquals("IMG (2).JPG", uniqueEntryName(setOf("img.jpg"), "IMG.JPG"))
        assertEquals("img (3).jpg", uniqueEntryName(setOf("img.jpg", "img (2).jpg"), "img.jpg"))
        assertEquals("notes (2)", uniqueEntryName(setOf("notes"), "notes"))
    }

    @Test
    fun `an entry name never names a folder`() {
        assertEquals("a_b.jpg", zipEntryName("a/b.jpg"))
        assertEquals("__", zipEntryName(".."))
        assertEquals("photo", zipEntryName("  "))
    }

    @Test
    fun `a password must be printable ASCII typed twice the same`() {
        assertEquals(eu.akoos.photos.R.string.zip_empty, zipPasswordProblem("", ""))
        assertEquals(eu.akoos.photos.R.string.zip_ascii, zipPasswordProblem("jelszó", "jelszó"))
        assertEquals(eu.akoos.photos.R.string.zip_mismatch, zipPasswordProblem("abc", "abd"))
        assertNull(zipPasswordProblem("Pass word!~", "Pass word!~"))
    }

    @Test
    fun `the share name follows the desktop pattern`() {
        assertEquals("Photos 2026-12-01.zip", zipFileName(localMs(2026, 12, 1, 9, 0, 0)))
    }
}
