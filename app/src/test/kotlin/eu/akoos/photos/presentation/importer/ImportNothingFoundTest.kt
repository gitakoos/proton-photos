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

package eu.akoos.photos.presentation.importer

import androidx.work.workDataOf
import eu.akoos.photos.worker.StageImportWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ImportNothingFoundTest {

    private fun result(staged: Int, unreadable: Int = 0, endedEarly: Boolean = false) = workDataOf(
        StageImportWorker.KEY_RESULT_STAGED to staged,
        StageImportWorker.KEY_RESULT_UNREADABLE to unreadable,
        StageImportWorker.KEY_RESULT_ENDED_EARLY to endedEarly,
    )

    @Test
    fun `a source read whole with no photo or video found nothing`() {
        assertTrue(stagedNothing(result(staged = 0)))
    }

    @Test
    fun `a source that staged photos found something`() {
        assertFalse(stagedNothing(result(staged = 3)))
    }

    @Test
    fun `a source whose photos could not be read is not reported as empty`() {
        assertFalse(stagedNothing(result(staged = 0, unreadable = 2)))
    }

    @Test
    fun `a source read only in part is not reported as empty`() {
        assertFalse(stagedNothing(result(staged = 0, endedEarly = true)))
    }

    @Test
    fun `a pass that wrote no result is not reported as empty`() {
        assertFalse(stagedNothing(workDataOf()))
        assertFalse(stagedNothing(null))
    }
}
