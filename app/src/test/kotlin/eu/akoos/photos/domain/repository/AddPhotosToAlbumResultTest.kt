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

package eu.akoos.photos.domain.repository

import org.junit.Assert.assertEquals
import org.junit.Test

class AddPhotosToAlbumResultTest {

    @Test
    fun `photos the album already held are not counted as newly added`() {
        val result = DrivePhotoRepository.AddPhotosToAlbumResult(
            succeededLinkIds = listOf("p1", "p2", "p3"),
            failedLinkIds = listOf("p4"),
            alreadyLinkIds = listOf("p2"),
        )
        assertEquals(2, result.newlyAdded)
    }

    @Test
    fun `an add where the album held every photo added none`() {
        val result = DrivePhotoRepository.AddPhotosToAlbumResult(listOf("p1"), emptyList(), alreadyLinkIds = listOf("p1"))
        assertEquals(0, result.newlyAdded)
    }
}
