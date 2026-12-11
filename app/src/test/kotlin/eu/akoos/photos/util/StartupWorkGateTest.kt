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

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** The start-up work waits for the timeline's first frame and a moment after it, and never longer than the timeout. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupWorkGateTest {

    /** Runs the gate's own wait, which lives in the background scope that advanceUntilIdle leaves alone. */
    private fun kotlinx.coroutines.test.TestScope.settle() {
        testScheduler.advanceTimeBy(20_000L)
        testScheduler.runCurrent()
    }

    @Test
    fun `the work is released a moment after the first frame`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        var releasedAt = -1L
        backgroundScope.launch {
            gate.awaitRelease()
            releasedAt = testScheduler.currentTime
        }

        testScheduler.advanceTimeBy(1_500L)
        gate.firstFrameShown()
        settle()

        assertEquals(3_500L, releasedAt)
    }

    @Test
    fun `a hold is on until the release and off after it`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        val holds = mutableListOf<Boolean>()
        backgroundScope.launch { gate.holdUntilRelease { holds += it } }
        testScheduler.runCurrent()
        assertEquals(listOf(true), holds)

        settle()

        assertEquals(listOf(true, false), holds)
    }

    @Test
    fun `a hold is let go when its waiter is cancelled before the release`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        val holds = mutableListOf<Boolean>()
        val waiter = backgroundScope.launch { gate.holdUntilRelease { holds += it } }
        testScheduler.runCurrent()

        waiter.cancel()
        testScheduler.runCurrent()

        assertEquals(listOf(true, false), holds)
    }

    @Test
    fun `the work is released at the timeout when no frame comes`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        var releasedAt = -1L
        backgroundScope.launch {
            gate.awaitRelease()
            releasedAt = testScheduler.currentTime
        }

        settle()

        assertEquals(10_000L, releasedAt)
    }

    @Test
    fun `the wait for the first frame alone ends at the frame`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        var frameAt = -1L
        backgroundScope.launch {
            gate.awaitFirstFrame()
            frameAt = testScheduler.currentTime
        }

        testScheduler.advanceTimeBy(1_500L)
        gate.firstFrameShown()
        settle()

        assertEquals(1_500L, frameAt)
    }

    @Test
    fun `work asked for after the release runs at once`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        gate.firstFrameShown()
        settle()
        val askedAt = testScheduler.currentTime
        var releasedAt = -1L

        backgroundScope.launch {
            gate.awaitRelease()
            releasedAt = testScheduler.currentTime
        }
        testScheduler.runCurrent()

        assertEquals(askedAt, releasedAt)
    }

    @Test
    fun `a second frame does not move the release`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        var releasedAt = -1L
        backgroundScope.launch {
            gate.awaitRelease()
            releasedAt = testScheduler.currentTime
        }

        gate.firstFrameShown()
        testScheduler.advanceTimeBy(1_000L)
        gate.firstFrameShown()
        settle()

        assertEquals(2_000L, releasedAt)
    }

    @Test
    fun `a first frame after the timeout, as after an unlock or a sign-in, changes nothing`() = runTest {
        val gate = StartupWorkGate(backgroundScope, timeoutMs = 10_000L, settleMs = 2_000L)
        var releasedAt = -1L
        backgroundScope.launch {
            gate.awaitRelease()
            releasedAt = testScheduler.currentTime
        }

        testScheduler.advanceTimeBy(30_000L)
        gate.firstFrameShown()
        settle()

        assertEquals(10_000L, releasedAt)
    }
}
