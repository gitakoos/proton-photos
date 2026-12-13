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

package eu.akoos.photos.presentation.collage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the collage layout catalogue: a template must always hold exactly as many cells as photos,
 * keep every cell inside the canvas, and tile it edge-to-edge with no gaps and no overlaps. A broken
 * layout would draw a photo off-canvas or leave a hole, so these invariants gate every builder.
 */
class CollageTemplateTest {

    private val eps = 1e-4f

    private fun allTemplates(): List<CollageTemplate> =
        (COLLAGE_MIN_PHOTOS..COLLAGE_MAX_PHOTOS).flatMap { collageTemplatesFor(it) }

    /** Interiors overlap (a shared edge is not an overlap), with a small epsilon for float slop. */
    private fun overlaps(a: CollageCell, b: CollageCell): Boolean =
        a.left < b.right - eps && b.left < a.right - eps &&
            a.top < b.bottom - eps && b.top < a.bottom - eps

    private fun close(a: CollageCell, b: CollageCell, tolerance: Float): Boolean =
        kotlin.math.abs(a.left - b.left) < tolerance && kotlin.math.abs(a.top - b.top) < tolerance &&
            kotlin.math.abs(a.right - b.right) < tolerance && kotlin.math.abs(a.bottom - b.bottom) < tolerance

    /** The same set of cell rects, in any order, within 0.001. */
    private fun sameCells(a: CollageTemplate, b: CollageTemplate): Boolean =
        a.cells.size == b.cells.size && a.cells.all { c -> b.cells.any { close(c, it, 1e-3f) } }

    private fun assertCells(template: CollageTemplate, vararg expected: CollageCell) {
        assertEquals("${template.id} cell count", expected.size, template.cells.size)
        expected.forEachIndexed { i, e ->
            assertTrue("${template.id} cell $i: expected $e, got ${template.cells[i]}", close(e, template.cells[i], 1e-6f))
        }
    }

    @Test
    fun everyTemplateHasOneCellPerPhoto() {
        for (count in COLLAGE_MIN_PHOTOS..COLLAGE_MAX_PHOTOS) {
            val templates = collageTemplatesFor(count)
            assertTrue("count $count should have at least one template", templates.isNotEmpty())
            for (t in templates) {
                assertEquals("template ${t.id} cell count", count, t.cellCount)
            }
        }
    }

    @Test
    fun everyCellStaysWithinTheCanvas() {
        for (t in allTemplates()) {
            for (c in t.cells) {
                assertTrue("${t.id}: left in range", c.left >= -eps && c.left <= 1f + eps)
                assertTrue("${t.id}: top in range", c.top >= -eps && c.top <= 1f + eps)
                assertTrue("${t.id}: right past left", c.right > c.left && c.right <= 1f + eps)
                assertTrue("${t.id}: bottom past top", c.bottom > c.top && c.bottom <= 1f + eps)
            }
        }
    }

    @Test
    fun everyTemplateTilesTheWholeCanvas() {
        for (t in allTemplates()) {
            val area = t.cells.sumOf { it.area.toDouble() }
            assertEquals("${t.id}: cells should cover the canvas", 1.0, area, 1e-3)
        }
    }

    @Test
    fun cellsNeverOverlap() {
        for (t in allTemplates()) {
            for (i in t.cells.indices) {
                for (j in i + 1 until t.cells.size) {
                    assertFalse("${t.id}: cells $i and $j overlap", overlaps(t.cells[i], t.cells[j]))
                }
            }
        }
    }

    @Test
    fun defaultTemplateIsTheFirstCandidate() {
        for (count in COLLAGE_MIN_PHOTOS..COLLAGE_MAX_PHOTOS) {
            assertEquals(collageTemplatesFor(count).first(), defaultCollageTemplate(count))
        }
    }

    @Test
    fun countsOutsideTheRangeHaveNoTemplates() {
        assertTrue(collageTemplatesFor(0).isEmpty())
        assertTrue(collageTemplatesFor(1).isEmpty())
        assertTrue(collageTemplatesFor(COLLAGE_MAX_PHOTOS + 1).isEmpty())
        assertNull(defaultCollageTemplate(1))
        assertNull(defaultCollageTemplate(COLLAGE_MAX_PHOTOS + 1))
    }

    @Test
    fun eachPhotoCountOffersAPinnedNumberOfLayouts() {
        assertEquals(
            listOf(7, 9, 8, 6, 7, 6, 6, 6),
            (2..9).map { collageTemplatesFor(it).size },
        )
    }

    @Test
    fun gridHoldsUpToNinePhotos() {
        assertEquals(9, COLLAGE_MAX_PHOTOS)
    }

    @Test
    fun threePhotosListTheSharedLayoutsFirstThenTheExtraOnes() {
        assertEquals(
            listOf(
                "rows-1-1-1", "cols-1-1-1", "hero-left-3", "hero-right-3", "hero-top-3",
                "rows-1-2", "rows-2-1", "bigLeft2Right", "bigRight2Left",
            ),
            collageTemplatesFor(3).map { it.id },
        )
    }

    @Test
    fun noTwoLayoutsShareTheSameCells() {
        val shared = allTemplates().flatMapIndexed { i, a ->
            allTemplates().drop(i + 1).filter { b -> a.cellCount == b.cellCount && sameCells(a, b) }.map { b -> "${a.id}/${b.id}" }
        }
        assertEquals(emptyList<String>(), shared)
    }

    @Test
    fun layoutIdsAreUniqueAcrossAllCounts() {
        val ids = allTemplates().map { it.id }
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun twoPhotosWithTheLeftTwiceAsWideSplitAtTwoThirds() {
        assertCells(
            collageTemplatesFor(2).first { it.id == "cols-2to1" },
            CollageCell(0f, 0f, 0.6666667f, 1f),
            CollageCell(0.6666667f, 0f, 1f, 1f),
        )
    }

    @Test
    fun sixPhotosWithALargeLeftPhotoStackTheRestInTwoColumns() {
        assertCells(
            collageTemplatesFor(6).first { it.id == "hero-left-6" },
            CollageCell(0f, 0f, 0.6f, 1f),
            CollageCell(0.6f, 0f, 0.8f, 0.33333334f),
            CollageCell(0.8f, 0f, 1f, 0.33333334f),
            CollageCell(0.6f, 0.33333334f, 0.8f, 0.6666667f),
            CollageCell(0.8f, 0.33333334f, 1f, 0.6666667f),
            CollageCell(0.6f, 0.6666667f, 1f, 1f),
        )
    }

    @Test
    fun eightPhotosWithALargeTopPhotoSplitTheRestOverTwoRows() {
        assertCells(
            collageTemplatesFor(8).first { it.id == "hero-top-8" },
            CollageCell(0f, 0f, 1f, 0.6f),
            CollageCell(0f, 0.6f, 0.25f, 0.8f),
            CollageCell(0.25f, 0.6f, 0.5f, 0.8f),
            CollageCell(0.5f, 0.6f, 0.75f, 0.8f),
            CollageCell(0.75f, 0.6f, 1f, 0.8f),
            CollageCell(0f, 0.8f, 0.33333334f, 1f),
            CollageCell(0.33333334f, 0.8f, 0.6666667f, 1f),
            CollageCell(0.6666667f, 0.8f, 1f, 1f),
        )
    }

    @Test
    fun ninePhotosDefaultToAThreeByThreeGrid() {
        val grid = defaultCollageTemplate(9)!!
        assertEquals("rows-3-3-3", grid.id)
        assertEquals(CollageCell(0.6666667f, 0.6666667f, 1f, 1f), grid.cells.last())
    }

    @Test
    fun aspectRatiosAreWidthOverHeight() {
        assertEquals(1f, CollageAspect.SQUARE.ratio, 1e-6f)
        assertEquals(0.8f, CollageAspect.PORTRAIT_4_5.ratio, 1e-6f)
        assertEquals(0.75f, CollageAspect.PORTRAIT_3_4.ratio, 1e-6f)
        assertEquals(1.5f, CollageAspect.LANDSCAPE_3_2.ratio, 1e-6f)
        assertTrue("portrait is taller than wide", CollageAspect.PORTRAIT_9_16.ratio < 1f)
        assertTrue("landscape is wider than tall", CollageAspect.LANDSCAPE_16_9.ratio > 1f)
    }

    @Test
    fun threeByFourSitsAfterFourByFiveInTheAspectRow() {
        assertEquals(
            listOf("1:1", "4:5", "3:4", "9:16", "3:2", "16:9"),
            CollageAspect.values().map { "${it.ratioW}:${it.ratioH}" },
        )
    }

    @Test
    fun freeformTemplateIsFlaggedAndHasNoCells() {
        val ff = freeformCollageTemplate()
        assertTrue("freeform flag", ff.freeform)
        assertTrue("freeform has no cells", ff.cells.isEmpty())
        assertEquals("freeform id", "freeform", ff.id)
    }

    @Test
    fun gridTemplatesAreNeverFreeform() {
        for (t in allTemplates()) {
            assertFalse("${t.id} should not be freeform", t.freeform)
        }
    }

    @Test
    fun freeformHoldsMorePhotosThanAGrid() {
        assertTrue("freeform cap exceeds the grid cap", COLLAGE_FREEFORM_MAX > COLLAGE_MAX_PHOTOS)
    }
}
