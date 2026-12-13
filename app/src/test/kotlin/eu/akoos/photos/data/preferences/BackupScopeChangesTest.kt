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

package eu.akoos.photos.data.preferences

import org.junit.Assert.assertEquals
import org.junit.Test

class BackupScopeChangesTest {

    @Test
    fun `no change made means no wait`() {
        assertEquals(0L, settleWaitMs(changedAtMs = 0L, nowMs = 50_000L))
    }

    @Test
    fun `a change made just now waits the whole settle time`() {
        assertEquals(4_000L, settleWaitMs(changedAtMs = 50_000L, nowMs = 50_000L))
    }

    @Test
    fun `a change made a second ago waits the rest`() {
        assertEquals(3_000L, settleWaitMs(changedAtMs = 50_000L, nowMs = 51_000L))
    }

    @Test
    fun `a change exactly the settle time ago waits no more`() {
        assertEquals(0L, settleWaitMs(changedAtMs = 50_000L, nowMs = 54_000L))
    }

    @Test
    fun `a change stamped after now never waits longer than the settle time`() {
        assertEquals(4_000L, settleWaitMs(changedAtMs = 90_000L, nowMs = 50_000L))
    }
}
