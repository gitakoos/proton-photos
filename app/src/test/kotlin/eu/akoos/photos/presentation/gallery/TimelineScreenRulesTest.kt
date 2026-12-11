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

package eu.akoos.photos.presentation.gallery

import eu.akoos.photos.data.repository.TimelineScreen
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the kept screen may paint, and when the timeline's top is kept again at once. */
class TimelineScreenRulesTest {

    private fun item(uri: String, date: Long) = GalleryItem.LocalOnly(LocalMediaItem(uri, date, "$uri.jpg", "image/jpeg", 1L, null))

    @Test
    fun `the kept screen paints on an empty plain timeline`() {
        assertTrue(showsKeptScreen(GalleryUiState()))
    }

    @Test
    fun `the kept screen never paints over a list already shown`() {
        assertFalse(showsKeptScreen(GalleryUiState(items = listOf(item("a", 1L)))))
    }

    @Test
    fun `the kept screen never paints over a filtered timeline`() {
        assertFalse(showsKeptScreen(GalleryUiState(selectedFilter = GalleryFilter.Videos)))
        assertFalse(showsKeptScreen(GalleryUiState(selectedPersonId = 4L)))
    }

    @Test
    fun `only the kept screen's cloud-only photos are read from the thumbnail store`() {
        val cloud = GalleryItem.CloudOnly(CloudPhoto("C1", "share", "vol", 3L, "c1.jpg", "image/jpeg", 1L, null, "rev"))
        val onThisDay = GalleryItem.CloudOnly(CloudPhoto("C2", "share", "vol", 1L, "c2.jpg", "image/jpeg", 1L, null, "rev"))
        val synced = GalleryItem.Synced(CloudPhoto("S1", "share", "vol", 2L, "s1.jpg", "image/jpeg", 1L, null, "rev"), item("s", 2L).local)
        val screen = TimelineScreen(listOf(cloud, synced, item("a", 1L)), listOf(onThisDay, cloud), emptySet(), emptySet())

        assertEquals(setOf("C1", "C2"), keptScreenCloudOnlyIds(screen))
    }

    @Test
    fun `the first top is kept at once`() {
        assertTrue(screenLostAny(null, listOf(item("a", 5L))))
    }

    @Test
    fun `a photo gone from the top is kept at once`() {
        assertTrue(screenLostAny(listOf(item("a", 5L), item("b", 4L)), listOf(item("a", 5L), item("c", 3L))))
    }

    @Test
    fun `a new photo pushing the oldest out waits`() {
        assertFalse(screenLostAny(listOf(item("a", 5L), item("b", 4L)), listOf(item("n", 6L), item("a", 5L))))
    }
}
