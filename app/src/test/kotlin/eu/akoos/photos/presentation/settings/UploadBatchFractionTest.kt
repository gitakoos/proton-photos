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

package eu.akoos.photos.presentation.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Sync card's percentage while files are still going up. */
class UploadBatchFractionTest {

    @Test
    fun `the batch's own share is shown while it runs`() {
        assertEquals(0.37f, uploadBatchFraction(done = 1, total = 4, batchFraction = 0.37f), 0.0001f)
    }

    @Test
    fun `without a batch share the finished files count`() {
        assertEquals(0.25f, uploadBatchFraction(done = 1, total = 4, batchFraction = null), 0.0001f)
    }

    @Test
    fun `a finished batch is full whatever its share says`() {
        assertEquals(1f, uploadBatchFraction(done = 4, total = 4, batchFraction = 0.9f), 0.0001f)
    }

    @Test
    fun `no batch reads zero`() {
        assertEquals(0f, uploadBatchFraction(done = 0, total = 0, batchFraction = 0.5f), 0.0001f)
    }

    @Test
    fun `a share above one is capped`() {
        assertEquals(1f, uploadBatchFraction(done = 0, total = 2, batchFraction = 1.5f), 0.0001f)
    }
}
