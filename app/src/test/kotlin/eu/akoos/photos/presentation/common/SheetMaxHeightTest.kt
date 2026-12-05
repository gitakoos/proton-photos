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

package eu.akoos.photos.presentation.common

import org.junit.Assert.assertEquals
import org.junit.Test

class SheetMaxHeightTest {

    @Test
    fun `a sheet stops below the status bar and its gap`() {
        assertEquals(2196, sheetMaxHeightPx(windowPx = 2340, statusBarPx = 81, topGapPx = 63))
    }

    @Test
    fun `a window with no status bar leaves only the gap`() {
        assertEquals(2277, sheetMaxHeightPx(windowPx = 2340, statusBarPx = 0, topGapPx = 63))
    }

    @Test
    fun `a window smaller than the bar and gap gives no height`() {
        assertEquals(0, sheetMaxHeightPx(windowPx = 100, statusBarPx = 81, topGapPx = 63))
    }
}
