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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one type table: which names it knows, the strings Drive gets, and the older strings it still reads. */
class MediaTypesTest {

    @Test
    fun `a name is typed by its extension in any case`() {
        assertEquals("image/x-canon-cr3", MediaTypes.forPath("IMG_0001.CR3"))
        assertEquals("image/heif", MediaTypes.forPath("DSC00012.HIF"))
        assertEquals("image/jxl", MediaTypes.forPath("scan.jxl"))
        assertEquals("image/x-samsung-srw", MediaTypes.forPath("SAM_0001.SRW"))
        assertEquals("video/mp2t", MediaTypes.forPath("00001.MTS"))
        assertEquals("video/x-m4v", MediaTypes.forPath("clip.m4v"))
        assertEquals("video/3gpp2", MediaTypes.forPath("old.3g2"))
    }

    @Test
    fun `a uri string is typed by the extension of its last segment`() {
        assertEquals("image/x-adobe-dng", MediaTypes.forPath("file:///storage/emulated/0/DCIM/v1.2/PXL_1.dng"))
    }

    @Test
    fun `a name outside the table or without an extension has no type`() {
        assertNull(MediaTypes.forPath("notes.txt"))
        assertNull(MediaTypes.forPath("README"))
        assertNull(MediaTypes.forPath("photo."))
    }

    @Test
    fun `the RAW, still and video extensions are kept apart`() {
        assertTrue("cr3" in MediaTypes.RAW_EXTENSIONS)
        assertTrue("cr3" in MediaTypes.IMAGE_EXTENSIONS)
        assertTrue("hif" in MediaTypes.IMAGE_EXTENSIONS)
        assertFalse("hif" in MediaTypes.RAW_EXTENSIONS)
        assertTrue("m2ts" in MediaTypes.VIDEO_EXTENSIONS)
        assertTrue(MediaTypes.IMAGE_EXTENSIONS.intersect(MediaTypes.VIDEO_EXTENSIONS).isEmpty())
    }

    @Test
    fun `a device row keeps the type the media index gives it`() {
        assertEquals("image/jpeg", MediaTypes.forDeviceRow("IMG_1.jpg", "image/jpeg"))
        assertEquals("video/avi", MediaTypes.forDeviceRow("clip.avi", "video/avi"))
    }

    @Test
    fun `a device row listed as a generic binary file takes the table type of its name`() {
        assertEquals("image/x-canon-cr3", MediaTypes.forDeviceRow("IMG_0001.CR3", "application/octet-stream"))
        assertEquals("image/x-canon-cr3", MediaTypes.forDeviceRow("IMG_0001.CR3", "Application/Octet-Stream"))
    }

    @Test
    fun `a device row with no type takes the table type of its name`() {
        assertEquals("image/jxl", MediaTypes.forDeviceRow("scan.jxl", ""))
    }

    @Test
    fun `a generic binary row whose name the table does not know stays untyped`() {
        assertEquals("", MediaTypes.forDeviceRow("backup.bin", "application/octet-stream"))
    }

    @Test
    fun `an upload goes up under the table type of its name`() {
        assertEquals("video/x-msvideo", MediaTypes.forUpload("clip.avi", "video/avi"))
        assertEquals("video/mp2t", MediaTypes.forUpload("00001.MTS", "video/mp2ts"))
        assertEquals("image/x-adobe-dng", MediaTypes.forUpload("PXL_1.DNG", "image/dng"))
        assertEquals("image/heif", MediaTypes.forUpload("DSC00012.HIF", "application/octet-stream"))
    }

    @Test
    fun `an upload the table does not know keeps its own type`() {
        assertEquals("image/x-portable-anymap", MediaTypes.forUpload("scan.pnm", "image/x-portable-anymap"))
    }

    @Test
    fun `older spellings read as the table type`() {
        assertEquals("video/x-msvideo", MediaTypes.canonical("video/avi"))
        assertEquals("video/x-msvideo", MediaTypes.canonical("video/msvideo"))
        assertEquals("video/mp2t", MediaTypes.canonical("video/mp2ts"))
        assertEquals("image/bmp", MediaTypes.canonical("image/x-ms-bmp"))
        assertEquals("image/x-adobe-dng", MediaTypes.canonical("image/dng"))
        assertEquals("image/jpeg", MediaTypes.canonical("image/jpg"))
    }

    @Test
    fun `a type is read without its case or parameters`() {
        assertEquals("image/jpeg", MediaTypes.canonical(" IMAGE/JPEG; q=0.9"))
    }

    @Test
    fun `each type is written with the first extension the table lists for it`() {
        assertEquals("heif", MediaTypes.extensionFor("image/heif"))
        assertEquals("jpg", MediaTypes.extensionFor("image/jpeg"))
        assertEquals("mov", MediaTypes.extensionFor("video/quicktime"))
        assertEquals("ts", MediaTypes.extensionFor("video/mp2t"))
        assertEquals("avi", MediaTypes.extensionFor("video/avi"))
        assertNull(MediaTypes.extensionFor("application/pdf"))
    }

    @Test
    fun `a RAW is told by its type or by its name`() {
        assertTrue(MediaTypes.isRaw("image/x-canon-cr3"))
        assertTrue(MediaTypes.isRaw("image/dng"))
        assertTrue(MediaTypes.isRaw("image/x-dcraw"))
        assertTrue(MediaTypes.isRaw("application/octet-stream", "IMG_0001.CR3"))
        assertTrue(MediaTypes.isRaw("", "SAM_0001.srw"))
    }

    @Test
    fun `a still or video is not a RAW`() {
        assertFalse(MediaTypes.isRaw("image/jpeg", "IMG_1.jpg"))
        assertFalse(MediaTypes.isRaw("image/tiff", "scan.tif"))
        assertFalse(MediaTypes.isRaw("image/heif", "DSC00012.HIF"))
        assertFalse(MediaTypes.isRaw("video/mp4", "clip.mp4"))
    }

    @Test
    fun `a raw name alone is not a RAW, as other kinds of files share it`() {
        assertFalse(MediaTypes.isRaw("application/octet-stream", "dump.raw"))
    }

    @Test
    fun `a raw file typed as a Panasonic RAW is a RAW`() {
        assertTrue(MediaTypes.isRaw("image/x-panasonic-raw", "P1000001.RAW"))
    }

    @Test
    fun `only a raw, ts or mts name needs its first bytes read`() {
        assertTrue(MediaTypes.needsContentCheck("P1000001.RAW"))
        assertTrue(MediaTypes.needsContentCheck("clip.ts"))
        assertTrue(MediaTypes.needsContentCheck("00001.MTS"))
        assertFalse(MediaTypes.needsContentCheck("00001.m2ts"))
        assertFalse(MediaTypes.needsContentCheck("IMG_0001.CR3"))
        assertFalse(MediaTypes.needsContentCheck("IMG_1.jpg"))
    }

    private fun packets(size: Int, vararg syncAt: Int): ByteArray =
        ByteArray(size).also { head -> for (i in syncAt) head[i] = 0x47 }

    @Test
    fun `a ts with a sync byte on two packets 188 bytes apart is a video`() {
        assertTrue(MediaTypes.contentFits("clip.ts", packets(392, 0, 188)))
    }

    @Test
    fun `an mts with two timestamped packets 192 bytes apart is a video`() {
        assertTrue(MediaTypes.contentFits("00001.MTS", packets(392, 4, 196)))
    }

    @Test
    fun `TypeScript source behind a ts name is not a video`() {
        assertFalse(MediaTypes.contentFits("app.ts", "export const a = 1;\n".repeat(30).toByteArray()))
    }

    @Test
    fun `a ts with one sync byte is not a video`() {
        assertFalse(MediaTypes.contentFits("clip.ts", packets(392, 0)))
    }

    @Test
    fun `a ts too short for two packets is not a video`() {
        assertFalse(MediaTypes.contentFits("clip.ts", packets(200, 0, 188)))
    }

    @Test
    fun `a name that is only an extension has none`() {
        assertEquals("", MediaTypes.extensionOf(".jpg"))
        assertEquals("", MediaTypes.extensionOf("DCIM/.jpg"))
        assertNull(MediaTypes.forPath(".jpg"))
    }

    @Test
    fun `a name with a table extension is a table type whatever the index calls it`() {
        assertTrue(MediaTypes.isTableType("IMG_0001.CR3", "application/octet-stream"))
        assertTrue(MediaTypes.isTableType("IMG_1.JPG", "image/jpeg"))
    }

    @Test
    fun `a photo type outside the table is not a table type`() {
        assertFalse(MediaTypes.isTableType("layers.psd", "image/x-photoshop"))
        assertFalse(MediaTypes.isTableType("logo.svg", "image/svg+xml"))
        assertFalse(MediaTypes.isTableType("favicon.ico", "image/x-icon"))
        assertFalse(MediaTypes.isTableType("clip.f4v", "video/mp4"))
    }

    @Test
    fun `a name without an extension is judged by its type`() {
        assertTrue(MediaTypes.isTableType("IMG_0001", "image/jpeg"))
        assertTrue(MediaTypes.isTableType("IMG_0001", "image/jpg"))
        assertFalse(MediaTypes.isTableType("IMG_0001", "image/x-photoshop"))
        assertFalse(MediaTypes.isTableType("IMG_0001", ""))
    }

    @Test
    fun `a DCR the index types as a Director file takes the table type`() {
        assertEquals("image/x-kodak-dcr", MediaTypes.forDeviceRow("IMG_1.DCR", "application/x-director"))
    }

    @Test
    fun `a file outside the table keeps a non-media type the index gives`() {
        assertEquals("application/pdf", MediaTypes.forDeviceRow("doc.pdf", "application/pdf"))
    }

    @Test
    fun `a raw starting with the Panasonic header is a photo`() {
        assertTrue(MediaTypes.contentFits("P1000001.RAW", byteArrayOf(0x49, 0x49, 0x55, 0x00)))
    }

    @Test
    fun `a raw with any other start is not a photo`() {
        assertFalse(MediaTypes.contentFits("capture.raw", byteArrayOf(0x49, 0x49, 0x2A, 0x00)))
        assertFalse(MediaTypes.contentFits("capture.raw", byteArrayOf(0x49, 0x49, 0x55)))
        assertFalse(MediaTypes.contentFits("capture.raw", ByteArray(0)))
    }

    @Test
    fun `a name that needs no check fits whatever it holds`() {
        assertTrue(MediaTypes.contentFits("IMG_1.jpg", ByteArray(0)))
    }
}
