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

package eu.akoos.photos.data.semantic

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SemanticScanNetworkResumeTest {

    @Test
    fun `resumes on the off-to-unmetered edge`() {
        assertTrue(shouldResumeSemanticScanOnUnmetered(wasUnmetered = false, nowUnmetered = true))
    }

    @Test
    fun `does not kick when already unmetered`() {
        // The StateFlow replays its current value first; this must not fire a redundant walk at startup.
        assertFalse(shouldResumeSemanticScanOnUnmetered(wasUnmetered = true, nowUnmetered = true))
    }

    @Test
    fun `does not kick while still metered`() {
        assertFalse(shouldResumeSemanticScanOnUnmetered(wasUnmetered = false, nowUnmetered = false))
    }

    @Test
    fun `text reading gets its share of the walk's wall time, not the sum over the workers`() {
        assertEquals(600L, textShareOfWallMs(wallMs = 1_000, textItemsMs = 1_800, allItemsMs = 3_000))
    }

    @Test
    fun `a walk with no text-only photos books no text reading time`() {
        assertEquals(0L, textShareOfWallMs(wallMs = 1_000, textItemsMs = 0, allItemsMs = 3_000))
        assertEquals(0L, textShareOfWallMs(wallMs = 1_000, textItemsMs = 0, allItemsMs = 0))
    }

    @Test
    fun `a text-only walk books all of its wall time as text reading`() {
        assertEquals(1_000L, textShareOfWallMs(wallMs = 1_000, textItemsMs = 3_000, allItemsMs = 3_000))
    }

    @Test
    fun `does not kick when the connection drops to metered`() {
        assertFalse(shouldResumeSemanticScanOnUnmetered(wasUnmetered = true, nowUnmetered = false))
    }
}
