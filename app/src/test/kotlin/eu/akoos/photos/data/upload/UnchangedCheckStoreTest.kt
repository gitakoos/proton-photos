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

package eu.akoos.photos.data.upload

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The same-size checks found unchanged outlive the process that made them, within a fixed count. */
class UnchangedCheckStoreTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun file() = File(folder.root, "checks")

    @Test
    fun `no file reads as no checks`() {
        assertEquals(emptyMap<String, String>(), UnchangedCheckStore(file()).read())
    }

    @Test
    fun `checks written are read back by a new store`() {
        UnchangedCheckStore(file()).write(mapOf("content://media/1" to "10:1", "content://media/2" to "20:2"))

        assertEquals(mapOf("content://media/1" to "10:1", "content://media/2" to "20:2"), UnchangedCheckStore(file()).read())
    }

    @Test
    fun `a write replaces what was stored`() {
        val store = UnchangedCheckStore(file())
        store.write(mapOf("a" to "1:1", "b" to "2:2"))

        store.write(mapOf("a" to "1:1"))

        assertEquals(mapOf("a" to "1:1"), store.read())
    }

    @Test
    fun `checks at the limit are kept`() {
        val store = UnchangedCheckStore(file(), max = 2)

        store.write(mapOf("a" to "1:1", "b" to "2:2"))

        assertEquals(mapOf("a" to "1:1", "b" to "2:2"), store.read())
    }

    @Test
    fun `checks past the limit are all dropped`() {
        val store = UnchangedCheckStore(file(), max = 2)

        store.write(mapOf("a" to "1:1", "b" to "2:2", "c" to "3:3"))

        assertEquals(emptyMap<String, String>(), store.read())
    }
}
