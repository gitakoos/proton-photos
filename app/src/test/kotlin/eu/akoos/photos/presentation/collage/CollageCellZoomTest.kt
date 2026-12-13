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

package eu.akoos.photos.presentation.collage

import org.junit.Assert.assertEquals
import org.junit.Test

class CollageCellZoomTest {

    private val eps = 1e-5f

    @Test
    fun zoomStopsAtFiveTimesTheCover() {
        val t = nudgedCellTransform(CollageCellTransform(scale = 4f), 2f, 0f, 0f, 1f, 1f)
        assertEquals(5f, t.scale, eps)
    }

    @Test
    fun zoomOutStopsAtThreeTenthsOfTheCover() {
        val t = nudgedCellTransform(CollageCellTransform(), 0.2f, 0f, 0f, 1f, 1f)
        assertEquals(0.3f, t.scale, eps)
    }

    @Test
    fun aPhotoZoomedOutBelowTheCellStaysCentred() {
        val t = nudgedCellTransform(CollageCellTransform(scale = 2f, offsetX = 0.4f), 0.25f, 0.3f, 0.3f, 1f, 1f)
        assertEquals(0.5f, t.scale, eps)
        assertEquals(0f, t.offsetX, eps)
        assertEquals(0f, t.offsetY, eps)
    }

    @Test
    fun aWidePhotoZoomedOutStillPansAlongItsLongSide() {
        val t = nudgedCellTransform(CollageCellTransform(), 0.8f, 3f, 3f, 2f, 1f)
        assertEquals(0.3f, t.offsetX, eps)
        assertEquals(0f, t.offsetY, eps)
    }

    @Test
    fun aSquarePhotoAtCoverInASquareCellCannotPan() {
        val t = nudgedCellTransform(CollageCellTransform(), 1f, 0.3f, -0.3f, 1f, 1f)
        assertEquals(0f, t.offsetX, eps)
        assertEquals(0f, t.offsetY, eps)
    }

    @Test
    fun aWidePhotoAtCoverPansOnlyAcrossTheCell() {
        val t = nudgedCellTransform(CollageCellTransform(), 1f, 3f, 3f, 2f, 1f)
        assertEquals(0.5f, t.offsetX, eps)
        assertEquals(0f, t.offsetY, eps)
    }

    @Test
    fun panIsHeldWithinWhatTheZoomedPhotoSpillsOver() {
        val t = nudgedCellTransform(CollageCellTransform(scale = 2f), 1f, -3f, 3f, 1f, 1f)
        assertEquals(-0.5f, t.offsetX, eps)
        assertEquals(0.5f, t.offsetY, eps)
    }

    @Test
    fun previewDecodesLargerForFewerPhotosAndNeverPastTheExport() {
        assertEquals(2560, collagePreviewMaxPx(2))
        assertEquals(2048, collagePreviewMaxPx(3))
        assertEquals(2048, collagePreviewMaxPx(4))
        assertEquals(1536, collagePreviewMaxPx(5))
        assertEquals(1536, collagePreviewMaxPx(6))
        assertEquals(1024, collagePreviewMaxPx(7))
        assertEquals(1024, collagePreviewMaxPx(12))
    }
}
