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

package eu.akoos.photos.util

import android.view.MotionEvent
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ScrollQuietGateTest {

    @Test
    fun `lets work go at once when nothing was scrolled`() {
        val gate = ScrollQuietGate(quietMs = 1_500L, now = { 10_000L })

        assertEquals(0L, gate.remainingMs())
    }

    @Test
    fun `holds work for the quiet time after the last move`() {
        var clock = 10_000L
        val gate = ScrollQuietGate(quietMs = 1_500L, now = { clock })

        gate.markMove()
        clock = 10_400L

        assertEquals(1_100L, gate.remainingMs())
    }

    @Test
    fun `lets work go once the quiet time has passed`() {
        var clock = 10_000L
        val gate = ScrollQuietGate(quietMs = 1_500L, now = { clock })

        gate.markMove()
        clock = 11_500L

        assertEquals(0L, gate.remainingMs())
    }

    @Test
    fun `a waiting walk starts only after the list has been still for the quiet time`() = runTest {
        val gate = ScrollQuietGate(quietMs = 1_500L, now = { testScheduler.currentTime })
        gate.markMove()
        var started = false

        launch { gate.awaitQuiet(); started = true }
        advanceTimeBy(1_000L)
        gate.markMove()
        advanceTimeBy(1_400L)
        runCurrent()
        val startedBeforeQuiet = started
        advanceTimeBy(200L)
        runCurrent()

        assertFalse(startedBeforeQuiet)
        assertTrue(started)
    }

    @Test
    fun `a tap is not a move`() {
        val detector = TouchMoveDetector(slop = 20f)

        detector.moved(MotionEvent.ACTION_DOWN, 100f, 100f, 1)
        val small = detector.moved(MotionEvent.ACTION_MOVE, 105f, 108f, 1)
        val up = detector.moved(MotionEvent.ACTION_UP, 105f, 108f, 1)

        assertFalse(small)
        assertFalse(up)
    }

    @Test
    fun `a drag past the slop is a move and stays one until the next touch`() {
        val detector = TouchMoveDetector(slop = 20f)

        detector.moved(MotionEvent.ACTION_DOWN, 100f, 100f, 1)
        val far = detector.moved(MotionEvent.ACTION_MOVE, 100f, 140f, 1)
        val backNear = detector.moved(MotionEvent.ACTION_MOVE, 100f, 102f, 1)
        detector.moved(MotionEvent.ACTION_DOWN, 300f, 300f, 1)
        val nextTap = detector.moved(MotionEvent.ACTION_MOVE, 302f, 301f, 1)

        assertTrue(far)
        assertTrue(backNear)
        assertFalse(nextTap)
    }

    @Test
    fun `a pinch is a move`() {
        val detector = TouchMoveDetector(slop = 20f)

        detector.moved(MotionEvent.ACTION_DOWN, 100f, 100f, 1)

        assertTrue(detector.moved(MotionEvent.ACTION_MOVE, 101f, 101f, 2))
    }
}
