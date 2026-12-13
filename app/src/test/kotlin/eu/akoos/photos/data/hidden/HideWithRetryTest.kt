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

package eu.akoos.photos.data.hidden

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class HideWithRetryTest {

    @Test
    fun `a hide that works on the third try keeps the copy hidden`() = runTest {
        var calls = 0

        hideWithRetry("not hidden") {
            calls++
            if (calls < 3) error("datastore busy")
        }

        assertEquals(3, calls)
    }

    @Test
    fun `a hide that fails three times gives up with the message`() = runTest {
        var calls = 0

        try {
            hideWithRetry("not hidden") {
                calls++
                error("datastore broken")
            }
            fail("expected CopyNotHiddenException")
        } catch (e: CopyNotHiddenException) {
            assertEquals("not hidden", e.message)
        }

        assertEquals(3, calls)
    }

    @Test
    fun `a cancelled hide is not tried again`() = runTest {
        var calls = 0

        try {
            hideWithRetry("not hidden") {
                calls++
                throw CancellationException("stopped")
            }
            fail("expected CancellationException")
        } catch (e: CancellationException) {
            assertEquals("stopped", e.message)
        }

        assertEquals(1, calls)
    }
}
