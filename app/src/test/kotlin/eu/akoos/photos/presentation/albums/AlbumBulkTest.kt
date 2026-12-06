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

package eu.akoos.photos.presentation.albums

import eu.akoos.photos.domain.entity.Album
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.fail
import org.junit.Test

class AlbumBulkTest {

    private fun album(id: String, photos: Int = 3, sharedBy: String? = null) = Album(
        linkId = id,
        name = id,
        photoCount = photos,
        coverLinkId = null,
        lastActivityTimeMs = null,
        sharedByEmail = sharedBy,
    )

    @Test
    fun `an empty selection is offered nothing`() {
        assertEquals(AlbumBulkOffer(delete = false, hide = false, download = false), AlbumBulk.offer(emptyList()))
    }

    @Test
    fun `own albums are offered delete, hide and download`() {
        assertEquals(
            AlbumBulkOffer(delete = true, hide = true, download = true),
            AlbumBulk.offer(listOf(album("a"), album("b"))),
        )
    }

    @Test
    fun `a shared-with-me album in the mix takes delete away`() {
        assertEquals(
            AlbumBulkOffer(delete = false, hide = true, download = true),
            AlbumBulk.offer(listOf(album("a"), album("b", sharedBy = "x@example.com"))),
        )
    }

    @Test
    fun `only empty albums are not offered download`() {
        assertEquals(
            AlbumBulkOffer(delete = true, hide = true, download = false),
            AlbumBulk.offer(listOf(album("a", photos = 0), album("b", photos = 0))),
        )
    }

    @Test
    fun `one album with photos among empty ones keeps download`() {
        assertEquals(
            AlbumBulkOffer(delete = true, hide = true, download = true),
            AlbumBulk.offer(listOf(album("a", photos = 0), album("b", photos = 1))),
        )
    }

    @Test
    fun `a selection fully on screen is left alone`() {
        assertNull(AlbumBulk.keepShown(setOf("a", "b"), listOf("a", "b", "c")))
    }

    @Test
    fun `albums that left the screen leave the selection`() {
        assertEquals(setOf("a"), AlbumBulk.keepShown(setOf("a", "b"), listOf("a", "c")))
    }

    @Test
    fun `nothing on screen empties the selection`() {
        assertEquals(emptySet<String>(), AlbumBulk.keepShown(setOf("a"), emptyList()))
    }

    @Test
    fun `a run goes through the albums in order`() = runTest {
        val seen = mutableListOf<String>()
        val run = AlbumBulk.runInTurn(listOf("a", "b", "c"), { id -> seen += id; id.uppercase() })
        assertEquals(listOf("a", "b", "c"), seen)
        assertEquals(listOf("a" to "A", "b" to "B", "c" to "C"), run.ok)
        assertEquals(emptyList<String>(), run.failed)
    }

    @Test
    fun `a failing album leaves the rest to run`() = runTest {
        val run = AlbumBulk.runInTurn(listOf("a", "b", "c"), { id -> if (id == "b") error("refused") else id })
        assertEquals(listOf("a" to "a", "c" to "c"), run.ok)
        assertEquals(listOf("b"), run.failed)
    }

    @Test
    fun `progress is reported after each album, failures counted`() = runTest {
        val reports = mutableListOf<Pair<Int, Int>>()
        AlbumBulk.runInTurn(
            listOf("a", "b"),
            { id -> if (id == "a") error("refused") else id },
            onProgress = { done, total -> reports += done to total },
        )
        assertEquals(listOf(1 to 2, 2 to 2), reports)
    }

    @Test
    fun `an empty run does nothing`() = runTest {
        val run = AlbumBulk.runInTurn(emptyList(), { id: String -> id })
        assertEquals(emptyList<Pair<String, String>>(), run.ok)
        assertEquals(emptyList<String>(), run.failed)
    }

    @Test
    fun `a cancelled step stops the run instead of counting as a failure`() = runTest {
        val seen = mutableListOf<String>()
        try {
            AlbumBulk.runInTurn(listOf("a", "b"), { id ->
                seen += id
                throw CancellationException("left the screen")
            })
            fail("the cancellation was swallowed")
        } catch (e: CancellationException) {
            assertEquals(listOf("a"), seen)
        }
    }

    @Test
    fun `deletes sort into deleted, held back and failed`() {
        val run = InTurnResult(ok = listOf("a" to true, "b" to false, "c" to true), failed = listOf("d"))
        assertEquals(
            SortedDeletes(deleted = listOf("a", "c"), stranded = listOf("b"), failed = listOf("d")),
            AlbumBulk.sortDeletes(run),
        )
    }

    @Test
    fun `hidden photos and repeats are left out of a download`() {
        assertEquals(listOf("p1", "p3"), AlbumBulk.photosToDownload(listOf("p1", "p2", "p1", "p3"), setOf("p2")))
    }

    @Test
    fun `an album with every photo hidden has nothing to download`() {
        assertEquals(emptyList<String>(), AlbumBulk.photosToDownload(listOf("p1"), setOf("p1")))
    }
}
