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

package eu.akoos.photos.presentation.hidden

import eu.akoos.photos.domain.entity.Album
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class HiddenAlbumCardsTest {

    private val hiddenAlbum = Album(linkId = "hidden-album", name = "Hidden album", photoCount = 1, coverLinkId = null, lastActivityTimeMs = null)
    private val shownAlbum = Album(linkId = "shown-album", name = "Shown album", photoCount = 1, coverLinkId = null, lastActivityTimeMs = null)

    @Test
    fun `a hidden album deleted from the cache leaves the cards`() = runTest {
        val cache = MutableStateFlow(listOf(hiddenAlbum, shownAlbum))
        var latest: List<Album>? = null
        hiddenAlbumCards(cache, flowOf(setOf("hidden-album")), refresh = {})
            .onEach { latest = it }
            .launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))
        assertEquals(listOf(hiddenAlbum), latest)

        cache.value = listOf(shownAlbum)

        assertEquals(emptyList<Album>(), latest)
    }

    @Test
    fun `a refresh that prunes an album deleted on another device drops its card`() = runTest {
        val cache = MutableStateFlow(listOf(hiddenAlbum, shownAlbum))
        var latest: List<Album>? = null

        hiddenAlbumCards(cache, flowOf(setOf("hidden-album")), refresh = { cache.value = listOf(shownAlbum) })
            .onEach { latest = it }
            .launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))

        assertEquals(emptyList<Album>(), latest)
    }

    @Test
    fun `a failed refresh keeps the cached cards`() = runTest {
        val cache = MutableStateFlow(listOf(hiddenAlbum, shownAlbum))
        var latest: List<Album>? = null

        hiddenAlbumCards(cache, flowOf(setOf("hidden-album")), refresh = { error("offline") })
            .onEach { latest = it }
            .launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))

        assertEquals(listOf(hiddenAlbum), latest)
    }

    @Test
    fun `unhiding an album drops its card`() = runTest {
        val hiddenIds = MutableStateFlow(setOf("hidden-album"))
        var latest: List<Album>? = null
        hiddenAlbumCards(MutableStateFlow(listOf(hiddenAlbum, shownAlbum)), hiddenIds, refresh = {})
            .onEach { latest = it }
            .launchIn(backgroundScope + UnconfinedTestDispatcher(testScheduler))

        hiddenIds.value = emptySet()

        assertEquals(emptyList<Album>(), latest)
    }
}
