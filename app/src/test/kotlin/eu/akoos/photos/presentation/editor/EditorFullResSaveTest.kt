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

package eu.akoos.photos.presentation.editor

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Pins the size a save decodes the original at ([fullResSaveSampleSize], [saveDecodeBudgetPixels]): a photo
 * larger than the editor's capped copy is decoded again at its own size while memory allows, coarser only as
 * far as free memory or the export size needs, and not at all where that gains nothing on the editor's copy.
 */
class EditorFullResSaveTest {

    private val plenty = SAVE_MAX_PIXELS

    @Test
    fun aPhotoWithinTheEditorCapIsNotDecodedAgain() {
        assertNull(fullResSaveSampleSize(4000, 3000, editorSample = 1, budgetPixels = plenty, maxDim = null))
    }

    @Test
    fun aFiftyMegapixelPhotoIsDecodedAtItsOwnSize() {
        assertEquals(1, fullResSaveSampleSize(8160, 6120, editorSample = 2, budgetPixels = plenty, maxDim = null))
    }

    @Test
    fun aPhotoPastThePixelCapIsDecodedAtHalfSize() {
        assertEquals(2, fullResSaveSampleSize(16320, 12240, editorSample = 4, budgetPixels = plenty, maxDim = null))
    }

    @Test
    fun lowMemoryThatOnlyFitsTheEditorCopyDecodesNothing() {
        assertNull(fullResSaveSampleSize(8160, 6120, editorSample = 2, budgetPixels = 20_000_000L, maxDim = null))
    }

    @Test
    fun anExportSizeTheEditorCopyCoversDecodesNothing() {
        assertNull(fullResSaveSampleSize(8160, 6120, editorSample = 2, budgetPixels = plenty, maxDim = 2048))
    }

    @Test
    fun anExportSizeCoarsensTheDecodeOnlyWhileItStillCoversThatSize() {
        assertEquals(2, fullResSaveSampleSize(16320, 12240, editorSample = 4, budgetPixels = 300_000_000L, maxDim = 6000))
    }

    @Test
    fun unknownBoundsDecodeNothing() {
        assertNull(fullResSaveSampleSize(0, 0, editorSample = 1, budgetPixels = plenty, maxDim = null))
    }

    @Test
    fun noFreeMemoryDecodesNothing() {
        assertNull(fullResSaveSampleSize(8160, 6120, editorSample = 2, budgetPixels = 0L, maxDim = null))
    }

    @Test
    fun theBudgetIsSixteenBytesOfFreeMemoryPerPixel() {
        assertEquals(50_000_000L, saveDecodeBudgetPixels(800_000_000L))
    }

    @Test
    fun theBudgetNeverPassesThePixelCap() {
        assertEquals(128_000_000L, saveDecodeBudgetPixels(8_000_000_000L))
    }

    @Test
    fun anUnreadableMemoryFigureGivesNoBudget() {
        assertEquals(0L, saveDecodeBudgetPixels(-1L))
    }
}
