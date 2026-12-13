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
import eu.akoos.photos.data.localcrypto.CacheFiles
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.zip.ZipFile

/** Send as ZIP end to end on the phone side: what goes in, what stays out, and what is left on disk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareZipTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val shareDir = strippedShareDir(context)
    private val photo = ByteArray(3000) { (it * 5).toByte() }
    private val now = 1_765_000_000_000L
    private val fileUri: (File) -> Uri = { Uri.fromFile(it) }

    @After
    fun cleanUp() {
        shareDir.deleteRecursively()
        File(context.cacheDir, "zip_sources").deleteRecursively()
    }

    private fun deviceFile(name: String, bytes: ByteArray = photo): File =
        File(context.cacheDir, "zip_sources").apply { mkdirs() }.resolve(name).apply { writeBytes(bytes) }

    private fun deviceItem(name: String, linkId: String? = null, localUri: String = "content://media/external/images/media/${name.hashCode()}"): ZipShareItem {
        val file = deviceFile(name)
        return ZipShareItem(name, "image/jpeg", now, photo.size.toLong(), localUri, linkId) { Uri.fromFile(file) }
    }

    private fun write(items: List<ZipShareItem>, hidden: Set<String> = emptySet(), password: String? = null): ZipShareResult =
        runBlocking {
            writeShareZip(context, items, password, hidden, null, onProgress = {}, strip = { uri, _ -> uri }, nowMs = now, shareUri = fileUri)
        }

    private fun zipFiles(): List<String> = shareDir.listFiles().orEmpty().map { it.name }.filter { ".zip" in it }

    private fun zipEntries(): List<String> {
        val copy = File(context.cacheDir, "zip_read.zip")
        copy.writeBytes(CacheFiles.readBytesOrNull(File(shareDir, zipFiles().single()), context)!!)
        return ZipFile(copy).use { zip -> zip.entries().toList().map { it.name } }.also { copy.delete() }
    }

    @Test
    fun `device photos go into one ZIP with no account`() {
        val result = write(listOf(deviceItem("a.jpg"), deviceItem("b.jpg")))

        assertEquals(2, result.added)
        assertEquals(0, result.failed)
        assertEquals(listOf("a.jpg", "b.jpg"), zipEntries())
    }

    @Test
    fun `the ZIP is kept under the dated share name`() {
        write(listOf(deviceItem("a.jpg")))

        assertEquals(listOf("Photos_2025-12-06.zip"), zipFiles())
    }

    @Test
    fun `the share provider reports a ZIP as application zip`() {
        val uri = Uri.parse("content://${context.packageName}.share.fileprovider/stripped/Photos_2025-12-06.zip")

        assertEquals("application/zip", ShareFileProvider().getType(uri))
    }

    @Test
    fun `two photos with one name in different case both go in`() {
        write(listOf(deviceItem("IMG.jpg"), deviceItem("img.JPG")))

        assertEquals(listOf("IMG.jpg", "img (2).JPG"), zipEntries())
    }

    @Test
    fun `a hidden Drive photo and a vault file never go in and are counted`() {
        val vaultUri = Uri.fromFile(File(context.filesDir, "hidden/secret.jpg")).toString()
        val items = listOf(
            deviceItem("a.jpg"),
            deviceItem("hidden.jpg", linkId = "link-hidden"),
            deviceItem("secret.jpg", localUri = vaultUri),
        )

        val result = write(items, hidden = setOf("link-hidden"))

        assertEquals(1, result.added)
        assertEquals(2, result.hidden)
        assertEquals(listOf("a.jpg"), zipEntries())
    }

    @Test
    fun `a selection of only hidden items makes no ZIP`() {
        val result = write(listOf(deviceItem("hidden.jpg", linkId = "link-hidden")), hidden = setOf("link-hidden"))

        assertNull(result.uri)
        assertEquals(1, result.hidden)
        assertEquals(emptyList<String>(), zipFiles())
    }

    @Test
    fun `an item whose strip is blocked is left out and counted`() {
        val items = listOf(deviceItem("a.jpg"), deviceItem("blocked.jpg"))

        val result = runBlocking {
            writeShareZip(context, items, null, emptySet(), null, onProgress = {}, strip = { uri, item ->
                if (item.name == "blocked.jpg") throw ShareStripBlockedException("location left") else uri
            }, nowMs = now, shareUri = fileUri)
        }

        assertEquals(1, result.added)
        assertEquals(1, result.failed)
        assertEquals(listOf("a.jpg"), zipEntries())
    }

    @Test
    fun `the strip copy is deleted once it is in the ZIP`() {
        val copy = File(shareDir.apply { mkdirs() }, "a_123.jpg").apply { writeBytes(photo) }
        val copyUri = Uri.parse("content://${context.packageName}.share.fileprovider/stripped/a_123.jpg")

        runBlocking {
            writeShareZip(context, listOf(deviceItem("a.jpg")), null, emptySet(), null, onProgress = {}, strip = { _, _ -> copyUri }, nowMs = now, shareUri = fileUri)
        }

        assertTrue(!copy.exists())
    }

    private fun strippedCopy(file: String, reportedName: String): Uri {
        val copy = File(shareDir.apply { mkdirs() }, file).apply { writeBytes(photo) }
        return Uri.fromFile(copy).also {
            ShareFileProvider.putDisplayName(it, reportedName)
        }
    }

    @Test
    fun `an entry takes the name of the converted share copy`() {
        val items = listOf(deviceItem("IMG_1.HEIC"), deviceItem("clip.MOV"))
        val copies = mapOf("IMG_1.HEIC" to strippedCopy("IMG_1_1.jpg", "IMG_1.jpg"), "clip.MOV" to strippedCopy("clip_1.mp4", "clip.mp4"))

        runBlocking {
            writeShareZip(context, items, null, emptySet(), null, onProgress = {}, strip = { _, item -> copies.getValue(item.name) }, nowMs = now, shareUri = fileUri)
        }

        assertEquals(listOf("IMG_1.jpg", "clip.mp4"), zipEntries())
    }

    @Test
    fun `a converted name that meets an existing entry is numbered`() {
        val items = listOf(deviceItem("IMG_1.jpg"), deviceItem("IMG_1.HEIC"))
        val copy = strippedCopy("IMG_1_2.jpg", "IMG_1.jpg")

        runBlocking {
            writeShareZip(context, items, null, emptySet(), null, onProgress = {}, strip = { uri, item ->
                if (item.name == "IMG_1.HEIC") copy else uri
            }, nowMs = now, shareUri = fileUri)
        }

        assertEquals(listOf("IMG_1.jpg", "IMG_1 (2).jpg"), zipEntries())
    }

    @Test
    fun `a converted name with a folder in it stays one top entry`() {
        val copy = strippedCopy("x_1.jpg", "trip/x.jpg")

        runBlocking {
            writeShareZip(context, listOf(deviceItem("x.heic")), null, emptySet(), null, onProgress = {}, strip = { _, _ -> copy }, nowMs = now, shareUri = fileUri)
        }

        assertEquals(listOf("trip_x.jpg"), zipEntries())
    }

    @Test
    fun `the previous share ZIP is deleted by the next one`() {
        File(shareDir.apply { mkdirs() }, "Photos_2025-01-01.zip").writeBytes(byteArrayOf(1))

        write(listOf(deviceItem("a.jpg")))

        assertEquals(listOf("Photos_2025-12-06.zip"), zipFiles())
    }

    @Test
    fun `a cancel deletes the unfinished ZIP`() = runBlocking {
        val waiting = CompletableDeferred<Unit>()
        val stalls = ZipShareItem("b.jpg", "image/jpeg", now, 10L, "content://media/external/images/media/2", null) {
            waiting.complete(Unit)
            awaitCancellation()
        }
        val job = launch(Dispatchers.IO) {
            writeShareZip(context, listOf(deviceItem("a.jpg"), stalls), "pw", emptySet(), null, onProgress = {}, strip = { uri, _ -> uri }, nowMs = now, shareUri = fileUri)
        }

        waiting.await()
        job.cancelAndJoin()

        assertEquals(emptyList<String>(), zipFiles())
    }

    @Test
    fun `an encrypted share ZIP keeps the bytes behind the password`() {
        write(listOf(deviceItem("a.jpg")), password = "pw")
        val copy = File(context.cacheDir, "zip_read.zip")
        copy.writeBytes(CacheFiles.readBytesOrNull(File(shareDir, zipFiles().single()), context)!!)

        val zip = net.lingala.zip4j.ZipFile(copy, "pw".toCharArray())
        assertArrayEquals(photo, zip.getInputStream(zip.getFileHeader("a.jpg")).use { it.readBytes() })
        copy.delete()
    }
}
