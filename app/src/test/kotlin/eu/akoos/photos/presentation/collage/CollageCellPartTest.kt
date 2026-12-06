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

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CollageCellPartTest {

    private val wide = IntSize(8000, 2000)
    private val budget = 8_000_000L

    @Test
    fun aWidePhotoAtCoverReadsOnlyTheMiddleItShows() {
        val part = collageCellPart(wide, 1000f, 500f, CollageCellTransform(), budget)
        assertEquals(CollageCellPart(IntRect(2000, 0, 6000, 2000), 4, Rect(0f, 0f, 1000f, 500f)), part)
    }

    @Test
    fun aZoomedInPhotoIsReadAtFullDetail() {
        val part = collageCellPart(wide, 1000f, 500f, CollageCellTransform(scale = 4f), budget)
        assertEquals(CollageCellPart(IntRect(3500, 750, 4500, 1250), 1, Rect(0f, 0f, 1000f, 500f)), part)
    }

    @Test
    fun aPhotoPannedToItsEdgeReadsThatEnd() {
        val part = collageCellPart(wide, 1000f, 500f, CollageCellTransform(offsetX = 0.5f), budget)
        assertEquals(IntRect(0, 0, 4000, 2000), part?.region)
    }

    @Test
    fun aZoomedOutPhotoIsReadWholeAndDrawnInTheMiddleOfTheCell() {
        val part = collageCellPart(IntSize(1000, 1000), 500f, 500f, CollageCellTransform(scale = 0.5f), budget)
        assertEquals(CollageCellPart(IntRect(0, 0, 1000, 1000), 4, Rect(125f, 125f, 375f, 375f)), part)
    }

    @Test
    fun aPartOverTheBudgetIsReadCoarser() {
        val part = collageCellPart(IntSize(4000, 4000), 4000f, 4000f, CollageCellTransform(), budget)
        assertEquals(2, part?.sample)
    }

    @Test
    fun anEmptyCellShowsNothing() {
        assertNull(collageCellPart(wide, 0f, 500f, CollageCellTransform(), budget))
    }
}
