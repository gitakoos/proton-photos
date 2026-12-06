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

package eu.akoos.photos.presentation.viewer

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.exifinterface.media.ExifInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ViewerDeepZoomTest {

    private val screen = IntSize(1000, 2000)
    private val photo = IntSize(4000, 3000)

    @Test
    fun `the whole photo is on screen at the fit`() {
        assertEquals(IntRect(0, 0, 4000, 3000), visibleImageRegion(photo, screen, 1f, Offset.Zero))
    }

    @Test
    fun `zoomed in at the centre the middle of the photo is on screen`() {
        // Fit is 0.25 screen pixels per photo pixel; at 4x the 1000 x 2000 screen covers 1000 x 2000 photo pixels.
        assertEquals(IntRect(1500, 500, 2500, 2500), visibleImageRegion(photo, screen, 4f, Offset.Zero))
    }

    @Test
    fun `panning right shows the left part of the photo`() {
        assertEquals(IntRect(500, 500, 1500, 2500), visibleImageRegion(photo, screen, 4f, Offset(1000f, 0f)))
    }

    @Test
    fun `the margin widens the part read on each side`() {
        assertEquals(IntRect(1400, 300, 2600, 2700), visibleImageRegion(photo, screen, 4f, Offset.Zero, margin = 0.1f))
    }

    @Test
    fun `a pan past the photo leaves nothing on screen`() {
        assertNull(visibleImageRegion(photo, screen, 4f, Offset(20_000f, 0f)))
    }

    @Test
    fun `a photo shown at its own detail is read whole`() {
        assertEquals(1, deepZoomSampleSize(1f))
    }

    @Test
    fun `a part shown at a third of its detail is read at half`() {
        assertEquals(2, deepZoomSampleSize(0.34f))
    }

    @Test
    fun `a part shown at a fifth of its detail is read at a quarter`() {
        assertEquals(4, deepZoomSampleSize(0.2f))
    }

    @Test
    fun `a part read at half keeps at least 0_8 of a pixel per screen pixel`() {
        assertEquals(2, deepZoomSampleSize(0.6f))
    }

    @Test
    fun `a part that would get less than 0_8 at half is read whole`() {
        assertEquals(1, deepZoomSampleSize(0.65f))
    }

    @Test
    fun `a tile covers its square of the grid at its sample`() {
        assertEquals(IntRect(1024, 2048, 2048, 3072), tileRegion(TileKey(2, 1, 2), IntSize(4000, 3500)))
    }

    @Test
    fun `a tile on the photo's edge stops at the edge`() {
        assertEquals(IntRect(3584, 2560, 4000, 3000), tileRegion(TileKey(1, 7, 5), IntSize(4000, 3000)))
    }

    @Test
    fun `a tile is read one read pixel into each neighbour`() {
        assertEquals(IntRect(1022, 2046, 2050, 3074), tileReadRegion(TileKey(2, 1, 2), IntSize(4000, 3500)))
    }

    @Test
    fun `a tile in the photo's corner borrows only from the neighbours it has`() {
        assertEquals(IntRect(0, 0, 513, 513), tileReadRegion(TileKey(1, 0, 0), IntSize(4000, 3000)))
    }

    @Test
    fun `a tile draws its own pixels without the borrowed edge`() {
        val src = tileSource(IntRect(1024, 2048, 2048, 3072), IntRect(1022, 2046, 2050, 3074), 2, IntSize(514, 514))

        assertEquals(IntRect(1, 1, 513, 513), src)
    }

    @Test
    fun `a corner tile draws from its first pixel`() {
        assertEquals(IntRect(0, 0, 512, 512), tileSource(IntRect(0, 0, 512, 512), IntRect(0, 0, 513, 513), 1, IntSize(513, 513)))
    }

    @Test
    fun `a tile's bytes count its borrowed border`() {
        assertEquals(514L * 514 * 4, tileBytes(TileKey(2, 1, 2), IntSize(4000, 3500)))
    }

    @Test
    fun `the tiles on screen are read at full detail when they fit the budget`() {
        val tiles = tilesWithin(photo, screen, 4f, Offset.Zero, 0.25f, budgetBytes = 64L * 1024 * 1024)!!

        assertEquals(1, tiles.map { it.sample }.distinct().single())
    }

    @Test
    fun `the tiles on screen are read coarser when full detail would pass the budget`() {
        val tiles = tilesWithin(photo, screen, 4f, Offset.Zero, 0.25f, budgetBytes = 8L * 1024 * 1024)!!

        assertEquals(2, tiles.map { it.sample }.distinct().single())
    }

    @Test
    fun `the tiles on screen never hold more than the budget`() {
        val budget = 4L * 1024 * 1024

        val tiles = tilesWithin(photo, screen, 4f, Offset.Zero, 0.25f, budget)!!

        assertTrue(tiles.sumOf { tileBytes(it, photo) } <= budget)
    }

    @Test
    fun `a view off the photo wants no tiles`() {
        assertNull(tilesWithin(photo, screen, 4f, Offset(20_000f, 0f), 0.25f, 64L * 1024 * 1024))
    }

    @Test
    fun `the tiles a part touches are listed from its centre outwards`() {
        val tiles = tilesCovering(IntRect(400, 400, 1200, 700), 1, IntSize(4000, 3000))

        assertEquals(listOf(TileKey(1, 1, 1), TileKey(1, 1, 0), TileKey(1, 2, 1), TileKey(1, 2, 0), TileKey(1, 0, 1), TileKey(1, 0, 0)), tiles)
    }

    @Test
    fun `a part ending on a tile edge does not touch the next tile`() {
        assertEquals(listOf(TileKey(1, 0, 0)), tilesCovering(IntRect(0, 0, 512, 512), 1, IntSize(4000, 3000)))
    }

    @Test
    fun `an empty part touches no tile`() {
        assertEquals(emptyList<TileKey>(), tilesCovering(IntRect(100, 100, 100, 300), 1, IntSize(4000, 3000)))
    }

    @Test
    fun `the zoom limit is 400 percent of a large photo's pixels`() {
        // Fit 0.125: 400 % of the pixels is 32x the fit.
        assertEquals(32f, deepZoomMaxScale(IntSize(8000, 6000), screen), 0.001f)
    }

    @Test
    fun `the zoom limit is at least 8x the fit`() {
        assertEquals(8f, deepZoomMaxScale(IntSize(1200, 900), screen), 0.001f)
    }

    @Test
    fun `an upright photo reads the same part it shows`() {
        val region = IntRect(10, 20, 110, 220)
        assertEquals(region, storedRegion(region, ExifInterface.ORIENTATION_NORMAL, IntSize(4000, 3000)))
    }

    @Test
    fun `a photo stored turned a quarter reads the part from its stored rows`() {
        // Stored 4000 x 3000, shown 3000 x 4000 turned clockwise: shown x runs down the stored rows from the bottom.
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(0, 2900, 200, 3000), storedRegion(shown, ExifInterface.ORIENTATION_ROTATE_90, IntSize(4000, 3000)))
    }

    @Test
    fun `a photo stored turned three quarters reads the part from its stored rows`() {
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(3800, 0, 4000, 100), storedRegion(shown, ExifInterface.ORIENTATION_ROTATE_270, IntSize(4000, 3000)))
    }

    @Test
    fun `a photo stored upside down reads the opposite corner`() {
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(3900, 2800, 4000, 3000), storedRegion(shown, ExifInterface.ORIENTATION_ROTATE_180, IntSize(4000, 3000)))
    }

    @Test
    fun `a mirrored photo reads the other side`() {
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(3900, 0, 4000, 200), storedRegion(shown, ExifInterface.ORIENTATION_FLIP_HORIZONTAL, IntSize(4000, 3000)))
    }

    @Test
    fun `a transposed photo swaps rows and columns`() {
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(0, 0, 200, 100), storedRegion(shown, ExifInterface.ORIENTATION_TRANSPOSE, IntSize(4000, 3000)))
    }

    @Test
    fun `a transversed photo reads from the far corner with rows and columns swapped`() {
        val shown = IntRect(0, 0, 100, 200)
        assertEquals(IntRect(3800, 2900, 4000, 3000), storedRegion(shown, ExifInterface.ORIENTATION_TRANSVERSE, IntSize(4000, 3000)))
    }

    @Test
    fun `a photo stored turned a quarter is shown with its sides swapped`() {
        assertEquals(IntSize(3000, 4000), uprightSize(IntSize(4000, 3000), ExifInterface.ORIENTATION_ROTATE_90))
    }

    @Test
    fun `a JPEG is read by region`() {
        assertTrue(isRegionReadable(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE1.toByte())))
    }

    @Test
    fun `a WebP is read by region`() {
        assertTrue(isRegionReadable("RIFF\u0000\u0000\u0000\u0000WEBP".toByteArray(Charsets.US_ASCII)))
    }

    @Test
    fun `a still WebP with an extended header is read by region`() {
        val header = "RIFF\u0000\u0000\u0000\u0000WEBPVP8X".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 0, 0x10)
        assertTrue(isRegionReadable(header))
    }

    @Test
    fun `an animated WebP is not read by region`() {
        val header = "RIFF\u0000\u0000\u0000\u0000WEBPVP8X".toByteArray(Charsets.US_ASCII) + byteArrayOf(0, 0, 0, 0, 0x12)
        assertFalse(isRegionReadable(header))
    }

    @Test
    fun `a HEIF is read by region from Android 9`() {
        assertTrue(isRegionReadable("\u0000\u0000\u0000\u0018ftypheic".toByteArray(Charsets.US_ASCII), sdk = 28))
    }

    @Test
    fun `a HEIF is not read by region before Android 9`() {
        assertFalse(isRegionReadable("\u0000\u0000\u0000\u0018ftypheic".toByteArray(Charsets.US_ASCII), sdk = 27))
    }

    @Test
    fun `a HEIF image sequence is not read by region`() {
        assertFalse(isRegionReadable("\u0000\u0000\u0000\u0018ftypmsf1".toByteArray(Charsets.US_ASCII), sdk = 34))
    }

    @Test
    fun `an AVIF is read by region from Android 14`() {
        assertTrue(isRegionReadable("\u0000\u0000\u0000\u001Cftypavif".toByteArray(Charsets.US_ASCII), sdk = 34))
    }

    @Test
    fun `an AVIF is not read by region before Android 14`() {
        assertFalse(isRegionReadable("\u0000\u0000\u0000\u001Cftypavif".toByteArray(Charsets.US_ASCII), sdk = 33))
    }

    @Test
    fun `an animated AVIF is not read by region`() {
        assertFalse(isRegionReadable("\u0000\u0000\u0000\u001Cftypavis".toByteArray(Charsets.US_ASCII), sdk = 34))
    }

    @Test
    fun `an empty file is not read by region`() {
        assertFalse(isRegionReadable(ByteArray(0)))
    }

    @Test
    fun `the tiles are let go at the zoom threshold`() {
        assertNull(wantedTiles(photo, screen, 1.2f, Offset.Zero, 0.25f, 100_000_000L))
    }

    @Test
    fun `a zoomed view off the photo keeps its tiles and reads none`() {
        assertEquals(emptyList<TileKey>(), wantedTiles(photo, screen, 4f, Offset(20_000f, 0f), 0.25f, 100_000_000L))
    }

    @Test
    fun `the panorama strip is the photo at the screen's height`() {
        assertEquals(IntSize(8000, 2000), panoramaStripSize(IntSize(12000, 3000), screen))
    }

    @Test
    fun `the panorama scale fills the screen's height`() {
        assertEquals(8f, panoramaScale(IntSize(12000, 3000), screen), 0.0001f)
    }

    @Test
    fun `the unscrolled panorama shows the left end of the photo at full height`() {
        val pano = IntSize(8000, 2000)
        val region = visibleImageRegion(pano, screen, panoramaScale(pano, screen), panoramaOffset(pano, screen, 0))
        assertEquals(IntRect(0, 0, 1000, 2000), region)
    }

    @Test
    fun `the panorama scrolled to its end shows the right end of the photo`() {
        val pano = IntSize(8000, 2000)
        val region = visibleImageRegion(pano, screen, panoramaScale(pano, screen), panoramaOffset(pano, screen, 7000))
        assertEquals(IntRect(7000, 0, 8000, 2000), region)
    }

    @Test
    fun `a panorama narrower than the screen sits unscrolled in its middle`() {
        assertEquals(Offset.Zero, panoramaOffset(IntSize(1000, 4000), screen, 0))
    }

    @Test
    fun `the panorama base holds two screens of pixels`() {
        assertEquals(IntSize(4000, 1000), panoramaBaseSize(IntSize(12000, 3000), screen))
    }

    @Test
    fun `the panorama base is never larger than the photo`() {
        assertEquals(IntSize(3000, 500), panoramaBaseSize(IntSize(3000, 500), screen))
    }

    @Test
    fun `the panorama base is the whole strip when it fits in two screens`() {
        assertEquals(IntSize(4000, 1000), panoramaBaseSize(IntSize(8000, 2000), IntSize(2000, 1000)))
    }

    @Test
    fun `a panorama whose base is coarser than the screen needs tiles`() {
        assertTrue(panoramaNeedsTiles(IntSize(12000, 3000), screen))
    }

    @Test
    fun `a panorama whose base holds the whole photo needs no tiles`() {
        assertFalse(panoramaNeedsTiles(IntSize(3000, 500), screen))
    }

    @Test
    fun `a panorama whose base is the whole strip needs no tiles`() {
        assertFalse(panoramaNeedsTiles(IntSize(8000, 2000), IntSize(2000, 1000)))
    }

    @Test
    fun `a panorama the tiles cannot read keeps the screen height up to what a canvas draws`() {
        assertEquals(IntSize(13107, 2000), panoramaSingleDecodeSize(screen))
    }

    @Test
    fun `a panorama decode on a very tall screen stays within what a canvas draws`() {
        assertEquals(IntSize(3276, 8000), panoramaSingleDecodeSize(IntSize(4000, 8000)))
    }
}
