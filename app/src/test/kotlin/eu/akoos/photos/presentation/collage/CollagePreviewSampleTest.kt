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

class CollagePreviewSampleTest {

    @Test
    fun anOrdinaryPhotoIsHalvedToFitTheSquare() {
        assertEquals(2, previewSampleSize(4000, 3000, 2560))
    }

    @Test
    fun aWidePhotoKeepsMoreOfItsHeight() {
        assertEquals(2, previewSampleSize(12000, 2000, 2560))
    }

    @Test
    fun aPhotoWithinTheSquareIsReadWhole() {
        assertEquals(1, previewSampleSize(2000, 1500, 2560))
    }

    @Test
    fun aSmallPreviewShrinksALargePhotoFurther() {
        assertEquals(4, previewSampleSize(4000, 3000, 1024))
    }
}
