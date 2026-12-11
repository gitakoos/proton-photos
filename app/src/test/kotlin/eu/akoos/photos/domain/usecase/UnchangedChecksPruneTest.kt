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

package eu.akoos.photos.domain.usecase

import org.junit.Assert.assertEquals
import org.junit.Test

/** The same-size checks reconcile keeps between passes stay within the files the device holds and a fixed count. */
class UnchangedChecksPruneTest {

    @Test
    fun `checks of files the device no longer holds are dropped`() {
        val checks = mutableMapOf("a" to "10:1", "gone" to "20:2")

        pruneUnchangedChecks(checks, presentUris = setOf("a", "b"))

        assertEquals(mapOf("a" to "10:1"), checks)
    }

    @Test
    fun `a scan that missed part of the device keeps every check`() {
        val checks = mutableMapOf("a" to "10:1", "unseen" to "20:2")

        pruneUnchangedChecks(checks, presentUris = null)

        assertEquals(mapOf("a" to "10:1", "unseen" to "20:2"), checks)
    }

    @Test
    fun `checks past the limit are all dropped`() {
        val checks = mutableMapOf("a" to "1:1", "b" to "2:2", "c" to "3:3")

        pruneUnchangedChecks(checks, presentUris = null, max = 2)

        assertEquals(emptyMap<String, String>(), checks)
    }

    @Test
    fun `checks at the limit are kept`() {
        val checks = mutableMapOf("a" to "1:1", "b" to "2:2")

        pruneUnchangedChecks(checks, presentUris = setOf("a", "b"), max = 2)

        assertEquals(mapOf("a" to "1:1", "b" to "2:2"), checks)
    }
}
