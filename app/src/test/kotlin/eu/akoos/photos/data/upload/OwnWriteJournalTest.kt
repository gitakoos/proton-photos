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
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A rewrite this app began stays noted on disk until its record lands, so a restart does not lose it. */
class OwnWriteJournalTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun journal() = OwnWriteJournal(File(folder.root, "own_device_writes"))

    @Test
    fun `a rewrite begun is still noted after a restart`() {
        journal().started("content://media/1", nowMs = 1_000L)

        assertEquals(1_000L, journal().startedAt("content://media/1"))
    }

    @Test
    fun `a recorded rewrite is no longer noted`() {
        val at = journal().started("content://media/1", nowMs = 1_000L)

        journal().done("content://media/1", at)

        assertNull(journal().startedAt("content://media/1"))
    }

    @Test
    fun `the record of an earlier rewrite leaves a later one noted`() {
        val first = journal().started("content://media/1", nowMs = 1_000L)
        journal().started("content://media/1", nowMs = 2_000L)

        journal().done("content://media/1", first)

        assertEquals(2_000L, journal().startedAt("content://media/1"))
    }

    @Test
    fun `a note older than a day is dropped by the next one`() {
        journal().started("content://media/1", nowMs = 1_000L)

        journal().started("content://media/2", nowMs = 1_000L + 25 * 60 * 60_000L)

        assertNull(journal().startedAt("content://media/1"))
    }
}
