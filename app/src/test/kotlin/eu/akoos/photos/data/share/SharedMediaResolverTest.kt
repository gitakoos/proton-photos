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

package eu.akoos.photos.data.share

import android.content.ClipData
import android.content.Intent
import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedMediaResolverTest {

    private fun canonical(uri: String): String? = Uri.parse(uri).let { canonicalMediaStoreUri(it.scheme, it.authority, it.pathSegments) }

    @Test
    fun `a MediaStore photo or video of any volume maps to the uri the local listing writes`() {
        assertEquals("content://media/external/images/media/42", canonical("content://media/external/images/media/42"))
        assertEquals("content://media/external/images/media/42", canonical("content://media/external_primary/images/media/42"))
        assertEquals("content://media/external/video/media/7", canonical("content://media/external/video/media/7"))
    }

    @Test
    fun `other uris have no direct match`() {
        assertNull(canonical("content://media/external/file/42"))
        assertNull(canonical("content://media/picker/0/com.android.providers.media.photopicker/media/42"))
        assertNull(canonical("content://media/external/images/media"))
        assertNull(canonical("content://media/external/images/media/abc"))
        assertNull(canonical("content://com.sec.android.gallery3d.provider/picasa/item/42"))
        assertNull(canonical("file:///sdcard/DCIM/a.jpg"))
    }

    @Test
    fun `a shared file keeps its own name and gets an extension when it has none`() {
        assertEquals("cat.gif", sharedFileName("cat.gif", "image/gif", 5L))
        assertEquals("cat.gif", sharedFileName("cat", "image/gif", 5L))
        assertEquals("a_b.png", sharedFileName("a/b.png", "image/png", 5L))
        assertEquals("shared_5.mp4", sharedFileName(null, "video/mp4", 5L))
        assertEquals("shared_5.jpg", sharedFileName("  ", "image/x-unknown", 5L))
    }

    @Test
    fun `a single share is read from its stream`() {
        val uri = Uri.parse("content://media/external/images/media/1")
        val intent = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        assertEquals(listOf(uri), sharedUrisOf(intent))
    }

    @Test
    fun `a multiple share is read from its stream list`() {
        val uris = arrayListOf(Uri.parse("content://a/1"), Uri.parse("content://a/2"))
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*").putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
        assertEquals(uris, sharedUrisOf(intent))
    }

    @Test
    fun `a share with only clip data is read from the clip`() {
        val first = Uri.parse("content://a/1")
        val second = Uri.parse("content://a/2")
        val clip = ClipData.newRawUri("shared", first).apply { addItem(ClipData.Item(second)) }
        val intent = Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*").apply { clipData = clip }
        assertEquals(listOf(first, second), sharedUrisOf(intent))
    }

    @Test
    fun `any other action carries nothing`() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("content://media/external/images/media/1"))
        assertEquals(emptyList<Uri>(), sharedUrisOf(intent))
    }
    @Test
    fun `only another app's content uri is read`() {
        val own = "eu.akoos.photos"
        assertTrue(readableShare("content", "media", own))
        assertTrue(readableShare("content", "com.whatsapp.provider.media", own))
        assertFalse(readableShare("file", null, own))
        assertFalse(readableShare("file", "", own))
        assertFalse(readableShare("content", own, own))
        assertFalse(readableShare("content", "$own.share.fileprovider", own))
        assertFalse(readableShare("content", "$own.debug.updater.fileprovider", own))
        assertFalse(readableShare("content", null, own))
        assertFalse(readableShare("http", "example.com", own))
    }

    @Test
    fun `a file uri to this app's own database is refused without being opened`() {
        val context = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        val resolved = SharedMediaResolver(context.contentResolver, context.packageName)
            .resolve(listOf(Uri.parse("file:///data/data/${context.packageName}/databases/app.db")), "image/jpeg")
        assertEquals(emptyList<String>(), resolved.uris)
        assertEquals(1, resolved.unreadable)
        assertEquals(0, resolved.saved)
    }

    @Test
    fun `a shared photo of a table type is taken`() {
        assertTrue(isSharedMedia("IMG_1.jpg", "image/jpeg") { null })
    }

    @Test
    fun `a shared PDF is not a photo or video`() {
        assertFalse(isSharedMedia("invoice.pdf", "application/pdf") { null })
    }

    @Test
    fun `a shared photo type no app shows is not taken`() {
        assertFalse(isSharedMedia("layers.psd", "image/x-photoshop") { null })
        assertFalse(isSharedMedia("logo.svg", "image/svg+xml") { null })
    }

    @Test
    fun `a shared item with no name is judged by its type`() {
        assertTrue(isSharedMedia(null, "video/mp4") { null })
        assertFalse(isSharedMedia(null, "application/zip") { null })
    }

    @Test
    fun `a shared item with neither name nor type is left to the read`() {
        assertTrue(isSharedMedia(null, null) { null })
    }

    @Test
    fun `a shared ts is taken only when its first bytes are a transport stream`() {
        val stream = ByteArray(392).also { it[0] = 0x47; it[188] = 0x47 }

        assertTrue(isSharedMedia("clip.ts", "video/mp2t") { stream })
        assertFalse(isSharedMedia("app.ts", "video/mp2t") { "export {}".toByteArray() })
        assertFalse(isSharedMedia("clip.ts", "video/mp2t") { null })
    }

    @Test
    fun `the first bytes are read only for a name that needs them`() {
        var read = false

        isSharedMedia("IMG_1.jpg", "image/jpeg") { read = true; null }

        assertFalse(read)
    }
}
