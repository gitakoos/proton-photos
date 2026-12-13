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

package eu.akoos.photos.data.sharedbackup

import eu.akoos.photos.data.face.FaceEditCounter
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A watched table's write is the user's only when a user edit moved the count since the last write seen. */
class UserEditWatchTest {

    private val faceEdits = FaceEditCounter()
    private val watch = UserEditWatch(faceEdits::mark)

    @Test
    fun `a regroup write with no user edit is a scan change`() {
        assertFalse(watch.changedByUser())
    }

    @Test
    fun `a write after a user rename is the user's`() {
        faceEdits.edit { }

        assertTrue(watch.changedByUser())
    }

    @Test
    fun `the write after the user's is a scan change again`() {
        faceEdits.edit { }
        watch.changedByUser()

        assertFalse(watch.changedByUser())
    }

    @Test
    fun `an import that moves no count is a scan change`() {
        var labelEdits = 0L
        val labels = UserEditWatch { labelEdits }

        assertFalse(labels.changedByUser())
        labelEdits++
        assertTrue(labels.changedByUser())
    }
}
