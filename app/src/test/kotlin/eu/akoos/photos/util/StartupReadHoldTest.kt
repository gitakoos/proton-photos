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

/** The whole-library reads wait only while the timeline's first list is read, and never past the limit. */
@OptIn(ExperimentalCoroutinesApi::class)
class StartupReadHoldTest {

    private fun kotlinx.coroutines.test.TestScope.waitAt(hold: StartupReadHold): () -> Long {
        var at = -1L
        backgroundScope.launch {
            hold.await()
            at = testScheduler.currentTime
        }
        return { at }
    }

    @Test
    fun `a read goes at once when nothing holds it`() = runTest {
        val hold = StartupReadHold(backgroundScope, 10_000L)

        val at = waitAt(hold)
        testScheduler.runCurrent()

        assertEquals(0L, at())
    }

    @Test
    fun `a read waits for the release`() = runTest {
        val hold = StartupReadHold(backgroundScope, 10_000L)
        hold.arm()

        val at = waitAt(hold)
        testScheduler.advanceTimeBy(1_200L)
        hold.release()
        testScheduler.runCurrent()

        assertEquals(1_200L, at())
    }

    @Test
    fun `a read never waits past the limit`() = runTest {
        val hold = StartupReadHold(backgroundScope, 10_000L)
        hold.arm()

        val at = waitAt(hold)
        testScheduler.advanceTimeBy(20_000L)
        testScheduler.runCurrent()

        assertEquals(10_000L, at())
    }

    @Test
    fun `only the first arming of the process holds`() = runTest {
        val hold = StartupReadHold(backgroundScope, 10_000L)
        hold.arm()
        hold.release()
        hold.arm()

        val at = waitAt(hold)
        testScheduler.runCurrent()

        assertEquals(0L, at())
    }

    @Test
    fun `a hold made for code without one never waits`() = runTest {
        val hold = StartupReadHold.none(backgroundScope)
        hold.arm()

        val at = waitAt(hold)
        testScheduler.runCurrent()

        assertEquals(0L, at())
    }
}
