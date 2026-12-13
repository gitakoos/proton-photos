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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The hourly line of background run time per job. */
class BackgroundWorkLedgerTest {

    private var clock = 1_000_000L
    private val ledger = BackgroundWorkLedger { clock }

    @Test
    fun `an hour with nothing run has no line`() {
        assertNull(ledger.openHourLine())
        assertNull(ledger.closeHourIfOver())
    }

    @Test
    fun `runs of one job add up with their battery and background share`() {
        ledger.record(BackgroundJob.TEXT_READING, runMs = 60_000L, items = 10, onBattery = true, inBackground = true)
        ledger.record(BackgroundJob.TEXT_READING, runMs = 30_000L, items = 5, onBattery = false, inBackground = false)

        assertEquals("text=90s/2runs/15items(battery 60s, background 60s)", ledger.openHourLine())
    }

    @Test
    fun `jobs are listed in a fixed order`() {
        ledger.record(BackgroundJob.SHARED_BACKUP, runMs = 2_000L, items = 1, onBattery = false, inBackground = false)
        ledger.record(BackgroundJob.FACE_WALK, runMs = 1_000L, items = 3, onBattery = false, inBackground = false)

        assertEquals(
            "faces=1s/1runs/3items(battery 0s, background 0s) sharedBackup=2s/1runs/1items(battery 0s, background 0s)",
            ledger.openHourLine(),
        )
    }

    @Test
    fun `the hour stays open one millisecond before it ends`() {
        ledger.record(BackgroundJob.RECONCILE, runMs = 1_000L, items = 0, onBattery = true, inBackground = true)
        clock += BackgroundWorkLedger.HOUR_MS - 1L

        assertNull(ledger.closeHourIfOver())
    }

    @Test
    fun `a run an hour after the first hands back the finished hour and starts the next`() {
        ledger.record(BackgroundJob.RECONCILE, runMs = 1_000L, items = 4, onBattery = true, inBackground = true)
        clock += BackgroundWorkLedger.HOUR_MS

        val closed = ledger.record(BackgroundJob.FACE_WALK, runMs = 2_000L, items = 1, onBattery = true, inBackground = false)

        assertEquals("reconcile=1s/1runs/4items(battery 1s, background 1s)", closed)
        assertEquals("faces=2s/1runs/1items(battery 2s, background 0s)", ledger.openHourLine())
    }

    @Test
    fun `a clock that went back closes the hour`() {
        ledger.record(BackgroundJob.SEARCH_WALK, runMs = 5_000L, items = 2, onBattery = true, inBackground = true)
        clock -= 1L

        assertEquals("search=5s/1runs/2items(battery 5s, background 5s)", ledger.closeHourIfOver())
        assertNull(ledger.openHourLine())
    }

    @Test
    fun `a negative run time counts as none`() {
        ledger.record(BackgroundJob.FOREGROUND_SERVICE, runMs = -5_000L, items = 0, onBattery = true, inBackground = true)

        assertEquals("fgs=0s/1runs/0items(battery 0s, background 0s)", ledger.openHourLine())
    }
}
