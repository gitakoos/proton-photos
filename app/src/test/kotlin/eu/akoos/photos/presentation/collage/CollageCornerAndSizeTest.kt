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

class CollageCornerAndSizeTest {

    @Test
    fun levelZeroLeavesSquareCorners() {
        assertEquals(0f, collageCornerRadiusPx(0, 3000f, 3000f, 1500f, 1500f), 1e-4f)
    }

    @Test
    fun theTopLevelRoundsByAnEighthOfTheCanvasShortSide() {
        assertEquals(250f, collageCornerRadiusPx(50, 3000f, 2000f, 1000f, 1000f), 1e-4f)
    }

    @Test
    fun theSameLevelScalesWithTheCanvas() {
        assertEquals(15f, collageCornerRadiusPx(20, 300f, 300f, 150f, 150f), 1e-4f)
        assertEquals(150f, collageCornerRadiusPx(20, 3000f, 3000f, 1500f, 1500f), 1e-4f)
    }

    @Test
    fun aCornerNeverExceedsHalfTheCellShortSide() {
        assertEquals(50f, collageCornerRadiusPx(50, 3000f, 3000f, 200f, 100f), 1e-4f)
    }

    @Test
    fun aLevelAboveTheTopIsHeldAtTheTop() {
        assertEquals(50f, collageCornerRadiusPx(80, 400f, 400f, 400f, 400f), 1e-4f)
    }

    @Test
    fun aNegativeLevelLeavesSquareCorners() {
        assertEquals(0f, collageCornerRadiusPx(-5, 400f, 400f, 400f, 400f), 1e-4f)
    }

    @Test
    fun saveSizesAreOfferedLargestFirstWithTheLargestAsDefault() {
        assertEquals(listOf(3000, 2048, 1024), COLLAGE_EXPORT_EDGES)
        assertEquals(3000, COLLAGE_EXPORT_EDGE)
    }

    @Test
    fun aSquareCollageIsSavedAtTheChosenSizeOnBothSides() {
        assertEquals(3000 to 3000, collageOutputSize(1f, 3000))
    }

    @Test
    fun aLandscapeCollageTakesTheChosenSizeAsItsWidth() {
        assertEquals(1024 to 576, collageOutputSize(16f / 9f, 1024))
    }

    @Test
    fun aPortraitCollageTakesTheChosenSizeAsItsHeight() {
        assertEquals(1638 to 2048, collageOutputSize(0.8f, 2048))
        assertEquals(2250 to 3000, collageOutputSize(CollageAspect.PORTRAIT_3_4.ratio, 3000))
    }

    @Test
    fun aHalfPixelSideRoundsUp() {
        assertEquals(1688 to 3000, collageOutputSize(9f / 16f, 3000))
    }

    @Test
    fun aCellOnTheCanvasEdgeKeepsTheWholeGapAsItsOuterMargin() {
        assertEquals(CollageCell(20f, 20f, 490f, 980f), collageCellPixels(CollageCell(0f, 0f, 0.5f, 1f), 1000f, 1000f, 20f))
    }

    @Test
    fun twoNeighbouringCellsAreOneWholeGapApart() {
        val right = collageCellPixels(CollageCell(0.5f, 0f, 1f, 1f), 1000f, 1000f, 20f)
        assertEquals(CollageCell(510f, 20f, 980f, 980f), right)
    }

    @Test
    fun withoutAGapCellsMeetTheEdgesAndEachOther() {
        assertEquals(CollageCell(0f, 0f, 500f, 1000f), collageCellPixels(CollageCell(0f, 0f, 0.5f, 1f), 1000f, 1000f, 0f))
    }
}
