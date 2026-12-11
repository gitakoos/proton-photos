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
import androidx.exifinterface.media.ExifInterface
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The share strip of every image format, on files built in the test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ShareImageStripTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val fixtures = PlaceFixtures(context)
    private val work = File(context.cacheDir, "share_strip_test").apply { mkdirs() }
    private val gpsOnly = MetadataStripConfig(stripGps = true)
    private val everything = MetadataStripConfig(
        stripGps = true, stripCameraInfo = true, stripTimestamp = true, stripSoftwareInfo = true, stripAuthorship = true,
    )
    private val noTranscode: (File) -> File? = { null }

    @After
    fun tearDown() {
        work.deleteRecursively()
    }

    private fun source(bytes: ByteArray, name: String = "in.bin"): String =
        Uri.fromFile(File(work, name).apply { writeBytes(bytes) }).toString()

    private fun cleanJpeg(): (File) -> File? = { File.createTempFile("transcoded_", ".jpg", work).apply { writeBytes(fixtures.jpeg()) } }

    private fun place(): String = fixtures.xmp("""xmlns:exif="http://ns.adobe.com/exif/1.0/" exif:GPSLatitude="47,29.87N">""")

    // ─── HEIC / HEIF / AVIF ───────────────────────────────────────────────────

    @Test
    fun `a HEIC photo is shared with its GPS removed and the picture bytes kept`() {
        val built = HeifTestFiles.heic()

        val copy = ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", gpsOnly, work, noTranscode)!!

        assertEquals("IMG.HEIC", copy.name)
        assertEquals(0, HeifExifStrip.gpsEntryCount(copy.file))
        assertArrayEquals(
            built.bytes.copyOfRange(built.imageStart, built.imageEnd),
            copy.file.readBytes().copyOfRange(built.imageStart, built.imageEnd),
        )
    }

    @Test
    fun `a HEIC photo loses the camera and date tags the setting strips`() {
        val built = HeifTestFiles.heic(exif = HeifTestFiles.exifFull(true))

        val copy = ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", everything, work, noTranscode)!!

        assertEquals(emptySet<Int>(), HeifExifStrip.presentTags(copy.file, HeifExifStrip.tagsFor(everything)))
    }

    @Test
    fun `a HEIC motion photo has the place in its clip blanked`() {
        val clip = fixtures.movieWithPlace()
        val built = HeifTestFiles.heic(xmp = MotionPhotoFixtures.motionXmp(clip.size), clip = clip)

        val copy = ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", gpsOnly, work, noTranscode)!!

        val bytes = copy.file.readBytes()
        assertEquals(built.bytes.size, bytes.size)
        assertFalse(MovieLocation.holdsPlace(bytes, built.clipStart, bytes.size))
    }

    @Test
    fun `a HEIC photo whose XMP holds the place is re-encoded as a JPEG`() {
        val built = HeifTestFiles.heic(xmp = place())

        val copy = ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", gpsOnly, work, cleanJpeg())!!

        assertEquals("IMG.jpg", copy.name)
        assertEquals(ImageContainer.JPEG, ImageContainer.of(copy.file))
    }

    @Test(expected = ShareStripBlockedException::class)
    fun `a HEIC photo that can neither be patched nor re-encoded stays out of the share`() {
        val built = HeifTestFiles.heic(xmp = place())

        ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", gpsOnly, work, noTranscode)
    }

    @Test(expected = ShareStripBlockedException::class)
    fun `a re-encode that still holds the place is not handed out`() {
        val built = HeifTestFiles.heic(xmp = place())
        val dirty: (File) -> File? = { File.createTempFile("transcoded_", ".jpg", work).apply { writeBytes(fixtures.jpeg(withPlace = true)) } }

        ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", gpsOnly, work, dirty)
    }

    // ─── JPEG / PNG / WebP ────────────────────────────────────────────────────

    @Test
    fun `a JPEG photo is shared without its GPS`() {
        val copy = ShareImageStrip.strip(context, source(fixtures.jpeg(withPlace = true)), "a.jpg", gpsOnly, work, noTranscode)!!

        assertNull(ExifInterface(copy.file).latLong)
        assertEquals("a.jpg", copy.name)
    }

    @Test
    fun `a JPEG motion photo has the place in its movie blanked`() {
        val copy = ShareImageStrip.strip(context, source(fixtures.motionPhoto()), "m.jpg", gpsOnly, work, noTranscode)!!

        assertFalse(PlaceLeftovers.holdsPlace(copy.file.readBytes()))
    }

    @Test
    fun `a PNG photo is shared with its XMP place blanked`() {
        val copy = ShareImageStrip.strip(context, source(fixtures.pngWithXmp(place(), compressed = false)), "p.png", gpsOnly, work, noTranscode)!!

        assertEquals(ImageContainer.PNG, ImageContainer.of(copy.file))
        assertFalse(PlaceLeftovers.holdsPlace(copy.file.readBytes()))
    }

    @Test
    fun `a PNG photo whose compressed XMP holds the place keeps its format with the place blanked`() {
        val copy = ShareImageStrip.strip(context, source(fixtures.pngWithXmp(place(), compressed = true)), "p.png", gpsOnly, work, noTranscode)!!

        val bytes = copy.file.readBytes()
        assertEquals("p.png", copy.name)
        assertFalse(PngCompressedXmp.holdsCompressed(bytes))
        assertFalse(PlaceLeftovers.holdsPlace(bytes))
        assertTrue(fixtures.pngChunkCrcHolds(bytes, 33))
    }

    @Test
    fun `a PNG whose compressed XMP names the camera serial has it blanked`() {
        val png = fixtures.pngWithXmp(serialXmp(), compressed = true)

        val rewritten = PngCompressedXmp.rewrite(png, ImagePlaceParts::isCameraIdName)!!

        assertFalse(ImagePlaceParts.holdsCameraIdXmp(rewritten))
        assertTrue(String(rewritten, Charsets.ISO_8859_1).contains("xmlns:aux"))
        assertTrue(fixtures.pngChunkCrcHolds(rewritten, 33))
    }

    @Test
    fun `a compressed XMP chunk that does not inflate is dropped`() {
        val png = fixtures.pngWithXmp(place(), compressed = true)
        val text = String(png, Charsets.ISO_8859_1).indexOf("XML:com.adobe.xmp") + "XML:com.adobe.xmp".length + 5
        png.fill(0x7F, text, text + 8)

        val rewritten = PngCompressedXmp.rewrite(png, { _, local -> ImagePlaceParts.isPlaceName(local) })!!

        assertFalse(String(rewritten, Charsets.ISO_8859_1).contains("XML:com.adobe.xmp"))
    }

    @Test
    fun `a PNG without compressed XMP is left as it is`() {
        assertNull(PngCompressedXmp.rewrite(fixtures.pngWithXmp(place(), compressed = false), ImagePlaceParts::isCameraIdName))
    }

    @Test
    fun `a WebP photo never goes out with its XMP place`() {
        val copy = ShareImageStrip.strip(context, source(fixtures.webpWithXmp(place())), "w.webp", gpsOnly, work, cleanJpeg())!!

        assertFalse(PlaceLeftovers.holdsPlace(copy.file.readBytes()))
    }

    // ─── Camera serials and owner ─────────────────────────────────────────────

    private val cameraOnly = MetadataStripConfig(stripCameraInfo = true)

    private fun serialXmp(): String = fixtures.xmp(
        """xmlns:aux="http://ns.adobe.com/exif/1.0/aux/" aux:SerialNumber="SN12345" aux:LensSerialNumber="LS999">""",
    )

    private fun jpegWithSerials(): ByteArray {
        val file = File(work, "serials.jpg").apply { writeBytes(fixtures.jpeg()) }
        ExifInterface(file).apply {
            setAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER, "SN12345")
            setAttribute(ExifInterface.TAG_LENS_SERIAL_NUMBER, "LS999")
            setAttribute(ExifInterface.TAG_CAMERA_OWNER_NAME, "Owner")
            setAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID, "0123456789abcdef")
            saveAttributes()
        }
        return fixtures.withXmp(file.readBytes().also { file.delete() }, serialXmp())
    }

    @Test
    fun `removing camera info takes the serial numbers and owner out of the EXIF and the XMP`() {
        val uri = source(jpegWithSerials(), "s.jpg")
        assertEquals("SN12345", ExifInterface(File(work, "s.jpg")).getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER))

        val copy = ShareImageStrip.strip(context, uri, "s.jpg", cameraOnly, work, noTranscode)!!

        val exif = ExifInterface(copy.file)
        assertNull(exif.getAttribute(ExifInterface.TAG_BODY_SERIAL_NUMBER))
        assertNull(exif.getAttribute(ExifInterface.TAG_LENS_SERIAL_NUMBER))
        assertNull(exif.getAttribute(ExifInterface.TAG_CAMERA_OWNER_NAME))
        assertNull(exif.getAttribute(ExifInterface.TAG_IMAGE_UNIQUE_ID))
        assertFalse(ImagePlaceParts.holdsCameraIdXmp(copy.file.readBytes()))
    }

    @Test
    fun `a JPEG still naming its serial number is not counted as clean`() {
        val file = File(work, "s.jpg").apply { writeBytes(jpegWithSerials()) }

        assertFalse(ShareImageStrip.holdsNone(file, cameraOnly))
    }

    @Test
    fun `a PNG has its XMP serial number blanked with its checksum kept`() {
        val png = fixtures.pngWithXmp(serialXmp(), compressed = false)

        val changed = PlaceScrubber.blankXmpProperties(png, ImagePlaceParts::isCameraIdName)

        assertTrue(changed)
        assertFalse(ImagePlaceParts.holdsCameraIdXmp(png))
        assertTrue(fixtures.pngChunkCrcHolds(png, 33))
    }

    @Test
    fun `a WebP has its XMP serial number blanked`() {
        val webp = fixtures.webpWithXmp(serialXmp())

        assertTrue(PlaceScrubber.blankXmpProperties(webp, ImagePlaceParts::isCameraIdName))
        assertFalse(ImagePlaceParts.holdsCameraIdXmp(webp))
    }

    @Test
    fun `a HEIC photo whose XMP names the camera serial is re-encoded`() {
        val built = HeifTestFiles.heic(xmp = serialXmp())

        val copy = ShareImageStrip.strip(context, source(built.bytes), "IMG.HEIC", cameraOnly, work, cleanJpeg())!!

        assertEquals("IMG.jpg", copy.name)
    }

    @Test
    fun `the HEIC strip removes the serial number, owner, unique id and maker note tags`() {
        assertTrue(HeifExifStrip.tagsFor(cameraOnly).containsAll(setOf(0xA431, 0xA435, 0xA430, 0xA420, 0x927C, 0xA432)))
    }

    // ─── GIF ──────────────────────────────────────────────────────────────────

    private fun subBlocks(data: ByteArray): ByteArray =
        data.toList().chunked(255).fold(ByteArray(0)) { acc, part -> acc + byteArrayOf(part.size.toByte()) + part.toByteArray() } + byteArrayOf(0)

    private fun application(id: String, data: ByteArray): ByteArray =
        byteArrayOf(0x21, 0xFF.toByte(), 11) + id.toByteArray(Charsets.ISO_8859_1) + subBlocks(data)

    private val gifHead = "GIF89a".toByteArray() + byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0) + ByteArray(6)
    private val loop = application("NETSCAPE2.0", byteArrayOf(1, 0, 0))
    private val frame = byteArrayOf(0x21, 0xF9.toByte(), 4, 0, 0, 0, 0, 0) +
        byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0) + byteArrayOf(2, 2, 0x44, 0x01, 0)

    private fun gif(vararg middle: ByteArray): ByteArray =
        middle.fold(gifHead + loop) { acc, b -> acc + b } + frame + byteArrayOf(0x3B)

    @Test
    fun `a GIF loses its XMP and comment blocks and keeps its frames and looping`() {
        val xmp = application("XMP DataXMP", place().toByteArray())
        val comment = byteArrayOf(0x21, 0xFE.toByte()) + subBlocks("taken at home".toByteArray())

        val stripped = GifMetadataStrip.strip(gif(xmp, comment))

        assertArrayEquals(gif(), stripped)
    }

    @Test
    fun `a GIF cut short is not walked`() {
        assertNull(GifMetadataStrip.strip(gif().copyOf(gif().size - 3)))
    }

    @Test
    fun `a GIF is shared without its XMP place`() {
        val copy = ShareImageStrip.strip(
            context, source(gif(application("XMP DataXMP", place().toByteArray()))), "g.gif", gpsOnly, work, noTranscode,
        )!!

        assertArrayEquals(gif(), copy.file.readBytes())
    }

    // ─── RAW and other formats ────────────────────────────────────────────────

    private val tiff = byteArrayOf('I'.code.toByte(), 'I'.code.toByte(), 42, 0, 8, 0, 0, 0, 0, 0, 0, 0, 0, 0)

    @Test
    fun `a DNG or other format is re-encoded as a JPEG`() {
        val copy = ShareImageStrip.strip(context, source(tiff), "r.dng", gpsOnly, work, cleanJpeg())!!

        assertEquals("r.jpg", copy.name)
    }

    @Test(expected = ShareStripBlockedException::class)
    fun `a format that cannot be read or re-encoded stays out of the share`() {
        ShareImageStrip.strip(context, source(tiff), "r.dng", gpsOnly, work, noTranscode)
    }

    @Test
    fun `the source is never changed and no work file is left`() {
        val bytes = HeifTestFiles.heic().bytes
        val uri = source(bytes, "kept.heic")

        val copy = ShareImageStrip.strip(context, uri, "IMG.HEIC", gpsOnly, work, noTranscode)!!

        assertArrayEquals(bytes, File(work, "kept.heic").readBytes())
        assertEquals(setOf("kept.heic", copy.file.name), work.list()!!.toSet())
    }

    @Test
    fun `a share of a file whose metadata cannot be removed fails instead of sending the original`() {
        val uri = source(byteArrayOf(0, 1, 2, 3), "broken.heic")

        val result = kotlinx.coroutines.runBlocking {
            runCatching { stripForShareOrOriginal(context, Uri.parse(uri), "image/heic", "IMG.HEIC", gpsOnly) }
        }

        assertTrue(result.exceptionOrNull() is ShareStripBlockedException)
        assertTrue(result.exceptionOrNull()?.cause is ShareStripBlockedException)
        strippedShareDir(context).deleteRecursively()
    }

    @Test
    fun `a name without an extension gets one for a re-encode`() {
        assertEquals("photo.jpg", ShareImageStrip.jpegName("photo"))
    }

    @Test
    fun `a clean copy is recognised and a file with a place is not`() {
        val clean = File(work, "c.jpg").apply { writeBytes(fixtures.jpeg()) }
        val dirty = File(work, "d.jpg").apply { writeBytes(fixtures.jpeg(withPlace = true)) }

        assertTrue(ShareImageStrip.holdsNone(clean, gpsOnly))
        assertFalse(ShareImageStrip.holdsNone(dirty, gpsOnly))
        assertNotNull(ExifInterface(dirty).latLong)
    }
}
