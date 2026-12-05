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

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import eu.akoos.photos.util.MotionPhotoFixtures.JUNK
import eu.akoos.photos.util.MotionPhotoFixtures.MP4
import eu.akoos.photos.util.MotionPhotoFixtures.box
import eu.akoos.photos.util.MotionPhotoFixtures.concat
import eu.akoos.photos.util.MotionPhotoFixtures.heif
import eu.akoos.photos.util.MotionPhotoFixtures.jpeg
import eu.akoos.photos.util.MotionPhotoFixtures.mdat
import eu.akoos.photos.util.MotionPhotoFixtures.meta
import eu.akoos.photos.util.MotionPhotoFixtures.motionXmp
import eu.akoos.photos.util.MotionPhotoFixtures.samsungJpegTail
import eu.akoos.photos.util.MotionPhotoFixtures.sefd
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Pins [PhotoTagDetector.detectTags], the classification stamped on EVERY upload's commit and cached
 * for every file on the device.
 *
 * Four properties carry the weight. The id RANGE, because the Drive PhotoTag enum runs 0 to 9 and
 * the server rejects anything outside it: an id this function invents is not a mis-filed photo, it is
 * a refused commit and so a lost backup. The MOTION rule, because the desktop client tags the same
 * photo the same way: a JPEG, HEIC, HEIF or AVIF is a motion photo when its clip is really in the
 * file, at any size, and not when only its XMP says so. The SIZE GATE in front of the panorama read.
 * And the VERSION, whose bump wipes and re-detects every file on the device.
 *
 * No device, no MediaStore and no real file: each case hands the detector the bytes it needs, which
 * is all the detector ever reads.
 */
class PhotoTagDetectorTest {

    private companion object {
        /** The detector skips the panorama XMP read at or below this size, so cases either sit on it or clear it. */
        const val XMP_FLOOR = 1_500_000L
        const val ABOVE_FLOOR = XMP_FLOOR + 1
        /** Every id the Drive PhotoTag enum defines. Anything outside it is refused by the server. */
        val SERVER_ACCEPTED_IDS = 0..9
    }

    private val uri = mockk<Uri>()

    /** A JPEG whose APP1 holds [marker] inside an XMP packet, with [clip] appended after the picture. */
    private fun jpegWith(marker: String?, clip: ByteArray?): ByteArray =
        jpeg(marker?.let { "<x:xmpmeta $it />" }, clip ?: ByteArray(0))

    private fun detect(
        mimeType: String = "image/jpeg",
        displayName: String = "IMG_0001.jpg",
        sizeBytes: Long = 200_000L,
        xmp: String? = null,
        clip: ByteArray? = null,
    ): List<Int> = detectBytes(mimeType, displayName, sizeBytes, if (xmp == null && clip == null) null else jpegWith(xmp, clip))

    private fun detectBytes(mimeType: String, displayName: String, sizeBytes: Long, bytes: ByteArray?): List<Int> =
        PhotoTagDetector.detectTags(mimeType, displayName, sizeBytes) { bytes?.let { ArraySource(it) } }

    private fun contextOpening(open: () -> android.os.ParcelFileDescriptor?): Context {
        val resolver = mockk<ContentResolver>()
        every { resolver.openFileDescriptor(any(), any()) } answers { open() }
        val context = mockk<Context>()
        every { context.contentResolver } returns resolver
        return context
    }

    // ── the id range the server accepts ──────────────────────────────────────────────────────────

    @Test
    fun `every id the detector can produce is one the server accepts`() {
        // The reachable output space, walked: an id outside 0..9 is a refused commit, so this is the
        // test that must fail first if a new tag is ever wired up with the wrong number.
        val mimes = listOf(
            "image/jpeg", "image/heic", "image/png", "video/mp4", "video/quicktime",
            "image/x-adobe-dng", "image/x-canon-cr2", "image/x-nikon-nef", "image/x-raw",
            "application/octet-stream", "",
        )
        val names = listOf(
            "IMG_0001.jpg", "Screenshot_20260101.png", "screen_shot 1.png", "photo.dng",
            "clip.cr3", "PANO_0002.jpg", "MVIMG_0003.jpg", "no-extension", "",
        )
        val markers = listOf(
            null, "Camera:MotionPhoto=\"1\"", "GCamera:MicroVideo=\"1\"",
            "Item:Semantic=\"MotionPhoto\"", "GPano:UsePanoramaViewer=\"True\"",
            "GPano:UsePanoramaViewer Camera:MotionPhoto=\"1\"", "dc:description=\"nothing\"",
        )
        var produced = 0
        for (mime in mimes) for (name in names) for (marker in markers) for (clip in listOf(null, MP4)) {
            for (size in listOf(0L, XMP_FLOOR, ABOVE_FLOOR)) {
                detect(mime, name, size, marker, clip).forEach { id ->
                    produced++
                    assertTrue(
                        "$mime / $name / $marker / $size produced id $id, which the server refuses",
                        id in SERVER_ACCEPTED_IDS,
                    )
                }
            }
        }
        assertTrue("the walk has to actually classify something", produced > 0)
    }

    @Test
    fun `the favourite id never comes out of a detection`() {
        // Tag 0 travels on its own endpoint; a detector that emitted it would put the commit at risk.
        assertFalse(0 in detect("video/mp4", "clip.mp4"))
        assertFalse(0 in detect("image/jpeg", "Screenshot_1.png", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\"", MP4))
    }

    // ── the cheap tags, read off the mime and the name ───────────────────────────────────────────

    @Test
    fun `a video is tagged from its mime alone`() {
        assertEquals(listOf(2), detect("video/mp4", "clip.mp4"))
        assertEquals(listOf(2), detect("VIDEO/MP4", "clip.mp4"))
        assertEquals(listOf(2), detect("video/quicktime", "clip.mov"))
    }

    @Test
    fun `an ordinary photo carries no tag at all`() {
        assertTrue(detect("image/jpeg", "IMG_0001.jpg").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_0001.jpg", ABOVE_FLOOR, "dc:creator=\"someone\"").isEmpty())
    }

    @Test
    fun `a raw file is tagged from either its extension or its mime`() {
        assertEquals(listOf(9), detect("image/jpeg", "photo.dng"))
        assertEquals(listOf(9), detect("image/jpeg", "PHOTO.CR3"))
        assertEquals(listOf(9), detect("image/x-adobe-dng", "photo.bin"))
        assertEquals(listOf(9), detect("IMAGE/X-RAW", "photo.bin"))
    }

    @Test
    fun `a raw extension and a raw mime together still tag the file once`() {
        assertEquals(listOf(9), detect("image/x-adobe-dng", "photo.dng"))
    }

    @Test
    fun `an extension that merely looks raw is not raw`() {
        assertTrue(detect("image/jpeg", "photo.raw").isEmpty())
        assertTrue(detect("image/jpeg", "photo.dngx").isEmpty())
    }

    @Test
    fun `a screenshot is recognised from the two names the system writes`() {
        assertEquals(listOf(1), detect("image/png", "Screenshot_20260101-120000.png"))
        assertEquals(listOf(1), detect("image/png", "screen_shot 2026-01-01.png"))
        assertEquals(listOf(1), detect("image/png", "SCREENSHOT.PNG"))
    }

    @Test
    fun `a screenshot name only counts on an image`() {
        // A screen RECORDING carries the same name prefix, and it is a video, not a screenshot.
        assertEquals(listOf(2), detect("video/mp4", "Screenshot_20260101.mp4"))
    }

    @Test
    fun `the name has to start with the screenshot prefix, not merely contain it`() {
        assertTrue(detect("image/png", "my screenshot.png").isEmpty())
        assertTrue(detect("image/png", "edited-Screenshot_1.png").isEmpty())
    }

    @Test
    fun `the detector never reads the folder a photo sits in`() {
        // It is handed a name and a mime and nothing else, so a screenshot the folder identifies but
        // the filename does not is left untagged here.
        assertTrue(detect("image/png", "2026-01-01 12.00.00.png").isEmpty())
    }

    // ── motion photos: the clip decides ──────────────────────────────────────────────────────────

    @Test
    fun `a JPEG whose clip is really there is a motion photo, flag or no flag`() {
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\"", MP4))
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GCamera:MicroVideo=\"1\"", MP4))
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "Item:Semantic=\"MotionPhoto\"", MP4))
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, null, samsungJpegTail(MP4)))
    }

    @Test
    fun `a JPEG whose appended bytes nothing points at is not a motion photo`() {
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, null, MP4).isEmpty())
    }

    @Test
    fun `a motion photo flag whose clip was trimmed off is not a motion photo`() {
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\"").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GCamera:MicroVideo=\"1\"").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "MotionPhoto=1").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "Item:Semantic=\"MotionPhoto\" Item:Length=\"4013058\"").isEmpty())
    }

    @Test
    fun `a motion photo under 1,5 MB is still a motion photo`() {
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", 900_000L, "Camera:MotionPhoto=\"1\"", MP4))
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", 0L, null, samsungJpegTail(MP4)))
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", XMP_FLOOR, "GCamera:MicroVideo=\"1\"", MP4))
    }

    @Test
    fun `a clip found through the declared length is the one that counts`() {
        val offset = "GCamera:MicroVideo=\"1\" GCamera:MicroVideoVersion=\"1\" GCamera:MicroVideoOffset=\"${MP4.size}\""
        assertEquals(listOf(4), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, offset, MP4))
        assertEquals(
            listOf(4),
            detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GCamera:MotionPhoto=\"1\" GCamera:MotionPhotoVersion=\"1\"", MP4),
        )
    }

    @Test
    fun `an ordinary still beside a switched-off flag carries no motion tag`() {
        // The shape an ordinary Pixel still actually has: the flag at zero, the version at one, no clip.
        assertTrue(
            detect(
                "image/jpeg", "IMG_1.jpg", ABOVE_FLOOR,
                "GCamera:MicroVideo=\"0\" GCamera:MicroVideoVersion=\"1\" GCamera:MicroVideoOffset=\"0\"",
            ).isEmpty(),
        )
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GCamera:MotionPhotoVersion=\"1\"").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GCamera:HdrPlusMakernote=\"1\"").isEmpty())
    }

    @Test
    fun `a ftyp run that is no MP4 header is not a clip`() {
        val fake = byteArrayOf(0, 0, 0xFF.toByte(), 0xFF.toByte()) + "ftypisom".toByteArray(Charsets.ISO_8859_1) + ByteArray(32)
        assertTrue(detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\"", fake).isEmpty())
    }

    @Test
    fun `a HEIC, HEIF or AVIF with its clip in an mpvd box is a motion photo`() {
        val heic = heif("heic", listOf(meta(), mdat(), box("mpvd", MP4)))
        val avif = heif("avif", listOf(meta(), mdat(), box("mpvd", MP4)))
        assertEquals(listOf(4), detectBytes("image/heic", "IMG_1.heic", 900_000L, heic))
        assertEquals(listOf(4), detectBytes("image/heif", "IMG_1.heif", 900_000L, heic))
        assertEquals(listOf(4), detectBytes("image/avif", "IMG_1.avif", 900_000L, avif))
    }

    @Test
    fun `a Samsung HEIC with its sefd box after the clip is a motion photo`() {
        val head = heif("heic", listOf(meta(), mdat()))
        val file = concat(head, box("mpvd", MP4), sefd(head.size + 8, MP4.size))
        assertEquals(listOf(4), detectBytes("image/heic", "IMG_1.heic", ABOVE_FLOOR, file))
    }

    @Test
    fun `a HEIC whose XMP sits past its first 512 KiB is still read`() {
        val head = heif("heic", listOf(box("mdat", ByteArray(600 * 1024)), meta(motionXmp(MP4.size))))
        assertEquals(listOf(4), detectBytes("image/heic", "IMG_1.heic", ABOVE_FLOOR, concat(head, JUNK, MP4)))
    }

    @Test
    fun `a HEIC whose XMP says motion photo but whose clip was stripped is not one`() {
        val file = heif("heic", listOf(meta(motionXmp(MP4.size)), mdat()))
        assertTrue(detectBytes("image/heic", "IMG_1.heic", ABOVE_FLOOR, file).isEmpty())
    }

    @Test
    fun `only a JPEG, HEIC, HEIF or AVIF is looked at for a clip`() {
        // A PNG or a raw file carrying an MP4 after its data is not a motion photo on either app.
        assertTrue(detect("image/png", "IMG_1.png", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\"", MP4).isEmpty())
        assertEquals(listOf(9), detect("image/x-adobe-dng", "IMG_1.dng", ABOVE_FLOOR, null, MP4))
        assertEquals(listOf(2), detect("video/mp4", "clip.mp4", 80_000_000L, "Camera:MotionPhoto=\"1\"", MP4))
    }

    // ── the size gate in front of the panorama read ──────────────────────────────────────────────

    @Test
    fun `a small photo is never scanned for a panorama`() {
        assertTrue(detect("image/jpeg", "IMG_1.jpg", 900_000L, "GPano:UsePanoramaViewer=\"True\"").isEmpty())
        assertTrue(detect("image/jpeg", "IMG_1.jpg", 0L, "GPano:UsePanoramaViewer=\"True\"").isEmpty())
    }

    @Test
    fun `the panorama floor is exclusive, so a photo exactly on it is skipped`() {
        assertTrue(detect("image/jpeg", "IMG_1.jpg", XMP_FLOOR, "GPano:UsePanoramaViewer=\"True\"").isEmpty())
        assertEquals(listOf(8), detect("image/jpeg", "IMG_1.jpg", XMP_FLOOR + 1, "GPano:UsePanoramaViewer=\"True\""))
    }

    @Test
    fun `a large file with no image mime at all is not scanned`() {
        assertTrue(detect("application/octet-stream", "blob.bin", ABOVE_FLOOR, "GPano:").isEmpty())
    }

    @Test
    fun `a small file that cannot hold a clip is never opened`() {
        var opened = false
        val tags = PhotoTagDetector.detectTags("image/png", "IMG_1.png", 900_000L) { opened = true; null }
        assertTrue(tags.isEmpty())
        assertFalse(opened)
    }

    @Test
    fun `the file is closed after the read`() {
        val source = ArraySource(jpegWith(null, MP4))
        PhotoTagDetector.detectTags("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR) { source }
        assertTrue(source.closed)
    }

    // ── the panorama marker ──────────────────────────────────────────────────────────────────────

    @Test
    fun `a panorama is recognised only from its own namespace marker`() {
        assertEquals(listOf(8), detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GPano:UsePanoramaViewer=\"True\""))
        // Never from the name and never from a shape: a wide stitch is proven by the marker or not at all.
        assertTrue(detect("image/jpeg", "PANO_0001.jpg", ABOVE_FLOOR, "dc:description=\"wide\"").isEmpty())
    }

    @Test
    fun `a photo that is both a motion photo and a panorama gets both markers`() {
        assertEquals(
            listOf(4, 8),
            detect("image/jpeg", "IMG_1.jpg", ABOVE_FLOOR, "GPano:Foo=\"1\" Camera:MotionPhoto=\"1\"", MP4),
        )
    }

    // ── the order the tags come out in ───────────────────────────────────────────────────────────

    @Test
    fun `the tags come out cheapest first, in the order every upload has always sent`() {
        // The list goes to the commit as-is, so its order is part of what the server sees.
        assertEquals(
            listOf(9, 1, 4, 8),
            detect("image/jpeg", "Screenshot_1.dng", ABOVE_FLOOR, "Camera:MotionPhoto=\"1\" GPano:X=\"1\"", MP4),
        )
    }

    // ── a read that cannot happen ────────────────────────────────────────────────────────────────

    @Test
    fun `a file the app can no longer open costs only its metadata tags`() {
        val broken = contextOpening { throw FileNotFoundException("gone") }
        assertEquals(
            "the cheap tags survive a failed open",
            listOf(9),
            PhotoTagDetector.detectTags(broken, uri, "image/jpeg", "photo.dng", ABOVE_FLOOR),
        )
    }

    @Test
    fun `a resolver that hands back nothing is not an error`() {
        val empty = contextOpening { null }
        assertTrue(PhotoTagDetector.detectTags(empty, uri, "image/jpeg", "IMG_1.jpg", ABOVE_FLOOR).isEmpty())
    }

    @Test
    fun `a read that dies midway leaves the photo with only its cheap tags`() {
        val torn = object : ByteSource {
            override val size = 4_000_000L
            override fun read(position: Long, length: Int): ByteArray = throw IOException("torn")
            override fun close() = Unit
        }
        assertEquals(listOf(9), PhotoTagDetector.detectTags("image/jpeg", "photo.dng", ABOVE_FLOOR) { torn })
    }

    // ── the version that governs the cache ───────────────────────────────────────────────────────

    @Test
    fun `the detector version is the one the cached detections were built under`() {
        // A behaviour change above without a bump here leaves every device on the old classification.
        assertEquals(3, PhotoTagDetector.DETECTOR_VERSION)
    }
}
