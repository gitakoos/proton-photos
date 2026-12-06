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

package eu.akoos.photos.presentation.viewer

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which details rows show a value, hold a skeleton or wait for the one settle while the page loads. */
class DetailsLoadingTest {

    private val file = DetailsInput.FILE
    private val drive = DetailsInput.DRIVE

    @Test
    fun `a value known when the page opened shows at once while others load`() {
        assertEquals(DetailsCell.Shown("Canon"), detailsCell("Canon", file, pending = setOf(drive), seen = setOf(drive), expected = false))
    }

    @Test
    fun `an expected row still loading holds a skeleton`() {
        assertEquals(DetailsCell.Loading, detailsCell(null, drive, pending = setOf(drive), seen = setOf(drive), expected = true))
    }

    @Test
    fun `an expected value that arrives replaces its skeleton while others still load`() {
        assertEquals(DetailsCell.Shown("4000 × 3000"), detailsCell("4000 × 3000", file, pending = setOf(drive), seen = setOf(file, drive), expected = true))
    }

    @Test
    fun `an expected row with no value keeps its skeleton until everything settles`() {
        assertEquals(DetailsCell.Loading, detailsCell(null, file, pending = setOf(drive), seen = setOf(file, drive), expected = true))
    }

    @Test
    fun `an expected row with no value goes once nothing loads`() {
        assertNull(detailsCell(null, file, pending = emptySet(), seen = setOf(file, drive), expected = true))
    }

    @Test
    fun `an unexpected value that arrives waits for the settle`() {
        assertNull(detailsCell("Auto", file, pending = setOf(drive), seen = setOf(file, drive), expected = false))
    }

    @Test
    fun `an unexpected value shows with the settle`() {
        assertEquals(DetailsCell.Shown("Auto"), detailsCell("Auto", file, pending = emptySet(), seen = setOf(file, drive), expected = false))
    }

    @Test
    fun `a row with no source shows its value whatever loads`() {
        assertEquals(DetailsCell.Shown("JPEG"), detailsCell("JPEG", null, pending = setOf(file), seen = setOf(file), expected = false))
    }

    @Test
    fun `a row shown before keeps its value while its input loads again`() {
        assertEquals(
            DetailsCell.Shown("Budapest"),
            detailsCell("Budapest", DetailsInput.PLACE, pending = setOf(DetailsInput.PLACE), seen = setOf(DetailsInput.PLACE), expected = false, shownBefore = true),
        )
    }

    @Test
    fun `the page rows remember a shown row`() {
        val shown = HashSet<String>()
        DetailsRows(pending = emptySet(), seen = setOf(file), shown = shown).cell("Lens", "50mm", file)
        val later = DetailsRows(pending = setOf(file), seen = setOf(file), shown = shown)

        assertEquals(DetailsCell.Shown("50mm"), later.cell("Lens", "50mm", file))
    }

    @Test
    fun `a row never shown waits while its input loads again`() {
        val rows = DetailsRows(pending = setOf(file), seen = setOf(file), shown = HashSet())

        assertNull(rows.cell("Lens", "50mm", file))
    }

    @Test
    fun `the album walk does not hold the other rows`() {
        assertEquals(DetailsCell.Shown("Auto"), detailsCell("Auto", file, pending = setOf(DetailsInput.ALBUMS), seen = setOf(file, DetailsInput.ALBUMS), expected = false))
    }

    @Test
    fun `the album row keeps its skeleton while the walk runs`() {
        assertEquals(DetailsCell.Loading, detailsCell(null, DetailsInput.ALBUMS, pending = setOf(DetailsInput.ALBUMS), seen = setOf(DetailsInput.ALBUMS), expected = true))
    }

    @Test
    fun `the album row goes once the walk ends though other inputs still load`() {
        assertNull(detailsCell(null, DetailsInput.ALBUMS, pending = setOf(file), seen = setOf(file, DetailsInput.ALBUMS), expected = true))
    }

    @Test
    fun `coordinates come from the place lookup while it runs`() {
        assertEquals(DetailsInput.PLACE, coordinateSource(placeFound = false, pending = setOf(DetailsInput.PLACE, file)))
    }

    @Test
    fun `coordinates come from the place lookup that found a fix`() {
        assertEquals(DetailsInput.PLACE, coordinateSource(placeFound = true, pending = setOf(file)))
    }

    @Test
    fun `coordinates come from the file once the lookup ended without a fix`() {
        assertEquals(DetailsInput.FILE, coordinateSource(placeFound = false, pending = setOf(file)))
    }

    @Test
    fun `file coordinates still being read hold a skeleton`() {
        val source = coordinateSource(placeFound = false, pending = setOf(file))

        assertEquals(DetailsCell.Loading, detailsCell(null, source, pending = setOf(file), seen = setOf(file, DetailsInput.PLACE), expected = true))
    }

    @Test
    fun `a Drive state names the photo it is about`() {
        assertEquals("vol~link", DriveDetailsState.Loading(driveDetailsKey("vol", "link")).key)
        assertNull(DriveDetailsState.None.key)
    }

    @Test
    fun `the loading inputs of a photo are read off the counts by its key`() {
        val counts = mapOf("FILE:a" to 1, "ALBUMS:a" to 2, "DRIVE:b" to 1)

        assertEquals(setOf(DetailsInput.FILE, DetailsInput.ALBUMS), detailsLoadingFor(counts, "a"))
    }

    @Test
    fun `overlapping loads of one input stay pending until the last ends`() {
        val started = startedLoad(startedLoad(emptyMap(), "FILE:a"), "FILE:a")
        val oneEnded = endedLoad(started, "FILE:a")

        assertEquals(mapOf("FILE:a" to 1), oneEnded)
        assertEquals(emptyMap<String, Int>(), endedLoad(oneEnded, "FILE:a"))
    }

    @Test
    fun `an end without a start leaves no count behind`() {
        assertEquals(emptyMap<String, Int>(), endedLoad(emptyMap(), "FILE:a"))
    }
}
