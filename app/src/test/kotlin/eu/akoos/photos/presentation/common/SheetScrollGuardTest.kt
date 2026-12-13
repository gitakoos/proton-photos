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

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class SheetScrollGuardTest {

    @Test
    fun `a scroll past the content end stays off the sheet`() {
        val kept = SheetScrollGuard().onPostScroll(Offset.Zero, Offset(0f, -40f), NestedScrollSource.UserInput)

        assertEquals(Offset(0f, -40f), kept)
    }

    @Test
    fun `a pull down that starts at the content top moves the sheet`() {
        val kept = SheetScrollGuard().onPostScroll(Offset.Zero, Offset(0f, 40f), NestedScrollSource.UserInput)

        assertEquals(Offset.Zero, kept)
    }

    @Test
    fun `a pull down that scrolled the content first stops at the top`() {
        val guard = SheetScrollGuard()
        guard.onPostScroll(Offset(0f, 30f), Offset.Zero, NestedScrollSource.UserInput)

        val kept = guard.onPostScroll(Offset(0f, 10f), Offset(0f, 20f), NestedScrollSource.UserInput)

        assertEquals(Offset(0f, 20f), kept)
    }

    @Test
    fun `a fling leftover is left unconsumed so the fling ends at the content edge`() {
        val kept = SheetScrollGuard().onPostScroll(Offset.Zero, Offset(0f, 50f), NestedScrollSource.SideEffect)

        assertEquals(Offset.Zero, kept)
    }

    @Test
    fun `a fling down from the content top goes on to the sheet`() = runTest {
        val kept = SheetScrollGuard().onPostFling(Velocity.Zero, Velocity(0f, 2_000f))

        assertEquals(Velocity.Zero, kept)
    }

    @Test
    fun `a fling down that scrolled the content stops at the top`() = runTest {
        val kept = SheetScrollGuard().onPostFling(Velocity(0f, 1_000f), Velocity(0f, 2_000f))

        assertEquals(Velocity(0f, 2_000f), kept)
    }

    @Test
    fun `a fling past the content end stays off the sheet`() = runTest {
        val kept = SheetScrollGuard().onPostFling(Velocity.Zero, Velocity(0f, -2_000f))

        assertEquals(Velocity(0f, -2_000f), kept)
    }

    @Test
    fun `the next gesture starts fresh after a fling`() = runTest {
        val guard = SheetScrollGuard()
        guard.onPostScroll(Offset(0f, 30f), Offset.Zero, NestedScrollSource.UserInput)
        guard.onPostFling(Velocity.Zero, Velocity.Zero)

        val kept = guard.onPostScroll(Offset.Zero, Offset(0f, 40f), NestedScrollSource.UserInput)

        assertEquals(Offset.Zero, kept)
    }
}
