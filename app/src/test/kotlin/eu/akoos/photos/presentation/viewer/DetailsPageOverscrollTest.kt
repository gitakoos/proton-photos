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
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class DetailsPageOverscrollTest {

    @Test
    fun `a scroll past the page end stays on the page`() {
        val kept = KeepEndOverscrollOnPage.onPostScroll(Offset.Zero, Offset(0f, -40f), NestedScrollSource.UserInput)

        assertEquals(Offset(0f, -40f), kept)
    }

    @Test
    fun `a pull down at the page top goes on to the sheet`() {
        val kept = KeepEndOverscrollOnPage.onPostScroll(Offset.Zero, Offset(0f, 40f), NestedScrollSource.UserInput)

        assertEquals(Offset.Zero, kept)
    }

    @Test
    fun `a fling past the page end stays on the page`() = runTest {
        val kept = KeepEndOverscrollOnPage.onPostFling(Velocity.Zero, Velocity(0f, -2_000f))

        assertEquals(Velocity(0f, -2_000f), kept)
    }

    @Test
    fun `a fling down at the page top goes on to the sheet`() = runTest {
        val kept = KeepEndOverscrollOnPage.onPostFling(Velocity.Zero, Velocity(0f, 2_000f))

        assertEquals(Velocity.Zero, kept)
    }
}
