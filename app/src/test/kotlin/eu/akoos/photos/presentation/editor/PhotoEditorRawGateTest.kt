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

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoEditorRawGateTest {
    @Test
    fun `a DNG is refused by its type`() {
        assertTrue(isRawEditSource("image/x-adobe-dng", "IMG_0001.dng"))
    }

    @Test
    fun `a Canon RAW is refused by its extension when the type is generic`() {
        assertTrue(isRawEditSource("application/octet-stream", "IMG_0002.CR2"))
    }

    @Test
    fun `a JPEG is not refused`() {
        assertFalse(isRawEditSource("image/jpeg", "IMG_0003.jpg"))
    }

    @Test
    fun `a PNG with no name is not refused`() {
        assertFalse(isRawEditSource("image/png", ""))
    }
}
