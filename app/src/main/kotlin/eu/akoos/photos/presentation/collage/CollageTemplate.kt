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

import kotlin.math.roundToInt

/**
 * A cell's rectangle within the collage canvas, as fractions of the canvas in `[0f, 1f]`, with
 * `(0, 0)` at the top-left. Kept framework-free (not an `android.graphics.RectF`) so the whole
 * layout catalogue is plain-JVM unit-testable, and so the same fractions render into any output
 * aspect: the UI multiplies them by the actual pixel width/height at draw time.
 */
data class CollageCell(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val area: Float get() = width * height
}

/**
 * One collage layout: an ordered list of cells that tile the unit canvas edge-to-edge, one photo per
 * cell. The order is the order photos fill in, so cell 0 gets the first selected photo. Templates are
 * aspect-independent (fractional cells), so any template can render into any [CollageAspect].
 */
data class CollageTemplate(
    val id: String,
    val cells: List<CollageCell>,
    /** A freeform layout has no fixed cells: photos are placed, scaled and rotated by hand on a free
     *  canvas over the chosen background. Its [cells] list is empty and [cellCount] is not meaningful. */
    val freeform: Boolean = false,
) {
    val cellCount: Int get() = cells.size
}

/** The single freeform layout: an empty-cell template the UI renders as a free canvas. */
fun freeformCollageTemplate() = CollageTemplate("freeform", emptyList(), freeform = true)

/**
 * The output canvas aspect ratio (width : height). This only sets the canvas shape; the templates are
 * fractional, so every template works with every aspect. The UI may also offer an "original" aspect
 * derived from the first photo, which is computed there rather than being a fixed member here.
 */
enum class CollageAspect(val ratioW: Int, val ratioH: Int) {
    SQUARE(1, 1),
    PORTRAIT_4_5(4, 5),
    PORTRAIT_3_4(3, 4),
    PORTRAIT_9_16(9, 16),
    LANDSCAPE_3_2(3, 2),
    LANDSCAPE_16_9(16, 9);

    /** width / height as a float. */
    val ratio: Float get() = ratioW.toFloat() / ratioH.toFloat()
}

/** Fewest photos a collage can hold. */
const val COLLAGE_MIN_PHOTOS = 2

/** Most photos a GRID collage can hold. Above this the selection can still be trimmed. */
const val COLLAGE_MAX_PHOTOS = 9

/** Most photos a FREEFORM collage can hold: freeform places photos by hand, so it takes more than a
 *  grid's fixed cells. Above this the add button stops. */
const val COLLAGE_FREEFORM_MAX = 12

/** Highest level of the corner slider. */
const val COLLAGE_CORNER_MAX = 50

/** The long sides offered when saving, largest first; the first is the default. */
val COLLAGE_EXPORT_EDGES = listOf(3000, 2048, 1024)

/** The default long side of the saved collage. */
val COLLAGE_EXPORT_EDGE = COLLAGE_EXPORT_EDGES.first()

/**
 * The corner radius in pixels for a corner slider [level] on a [canvasW] x [canvasH] canvas: the level in
 * four-hundredths of the canvas's short side, at most half of the cell's short side, so the same level
 * looks the same at every canvas size.
 */
fun collageCornerRadiusPx(level: Int, canvasW: Float, canvasH: Float, cellW: Float, cellH: Float): Float {
    val l = level.coerceIn(0, COLLAGE_CORNER_MAX)
    return minOf(l / 400f * minOf(canvasW, canvasH), minOf(cellW, cellH) / 2f).coerceAtLeast(0f)
}

/**
 * [cell] in pixels on a [canvasW] x [canvasH] canvas with [gap] pixels between cells and the same
 * [gap] as the outer margin, so every gap around and between photos is equally wide.
 */
fun collageCellPixels(cell: CollageCell, canvasW: Float, canvasH: Float, gap: Float): CollageCell {
    val edge = 0.0005f
    return CollageCell(
        left = if (cell.left < edge) gap else cell.left * canvasW + gap / 2f,
        top = if (cell.top < edge) gap else cell.top * canvasH + gap / 2f,
        right = if (cell.right > 1f - edge) canvasW - gap else cell.right * canvasW - gap / 2f,
        bottom = if (cell.bottom > 1f - edge) canvasH - gap else cell.bottom * canvasH - gap / 2f,
    )
}

/** The saved canvas for [ratio] (width / height), its longer side [longSide] pixels, as (width, height). */
fun collageOutputSize(ratio: Float, longSide: Int): Pair<Int, Int> = if (ratio >= 1f) {
    longSide to (longSide / ratio).roundToInt().coerceAtLeast(1)
} else {
    (longSide * ratio).roundToInt().coerceAtLeast(1) to longSide
}

/**
 * The candidate layouts for [count] photos; `first()` is the default. Returns an empty list when [count] is
 * outside `[COLLAGE_MIN_PHOTOS, COLLAGE_MAX_PHOTOS]`. Every template returned holds exactly [count] cells
 * and tiles the canvas with no gaps or overlaps. The desktop app offers the same list in the same order.
 */
fun collageTemplatesFor(count: Int): List<CollageTemplate> = when (count) {
    2 -> listOf(
        cols("cols-1-1", 1, 1),
        rows("rows-1-1", 1, 1),
        cols("cols-2to1", 1, 1, weights = listOf(2.0, 1.0)),
        cols("cols-1to2", 1, 1, weights = listOf(1.0, 2.0)),
        rows("rows-2to1", 1, 1, weights = listOf(2.0, 1.0)),
        cols("cols2_62", 1, 1, weights = listOf(0.62, 0.38)),
        rows("rows2_62", 1, 1, weights = listOf(0.62, 0.38)),
    )
    3 -> listOf(
        rows("rows-1-1-1", 1, 1, 1),
        cols("cols-1-1-1", 1, 1, 1),
        hero(3, HeroSide.LEFT),
        hero(3, HeroSide.RIGHT),
        hero(3, HeroSide.TOP),
        rows("rows-1-2", 1, 2),
        rows("rows-2-1", 2, 1),
        cols("bigLeft2Right", 1, 2),
        cols("bigRight2Left", 2, 1),
    )
    4 -> listOf(
        rows("rows-2-2", 2, 2),
        rows("rows-1-1-1-1", 1, 1, 1, 1),
        cols("cols-1-1-1-1", 1, 1, 1, 1),
        hero(4, HeroSide.LEFT),
        hero(4, HeroSide.TOP),
        rows("rows-1-3", 1, 3),
        cols("cols-1-3", 1, 3),
        rows("3top1bottom", 3, 1),
    )
    5 -> listOf(
        rows("rows-2-3", 2, 3),
        rows("rows-3-2", 3, 2),
        cols("cols-2-3", 2, 3),
        hero(5, HeroSide.LEFT),
        hero(5, HeroSide.TOP),
        rows("rows-1-2-2", 1, 2, 2),
    )
    6 -> listOf(
        rows("rows-3-3", 3, 3),
        rows("rows-2-2-2", 2, 2, 2),
        rows("rows-2-4", 2, 4),
        hero(6, HeroSide.LEFT),
        hero(6, HeroSide.TOP),
        rows("rows-1-2-3", 1, 2, 3),
        rows("1bigTop5", 1, 5, weights = listOf(0.55, 0.45)),
    )
    7 -> listOf(
        rows("rows-3-4", 3, 4),
        rows("rows-2-3-2", 2, 3, 2),
        rows("rows-1-3-3", 1, 3, 3),
        cols("cols-3-4", 3, 4),
        hero(7, HeroSide.LEFT),
        hero(7, HeroSide.TOP),
    )
    8 -> listOf(
        rows("rows-4-4", 4, 4),
        rows("rows-2-2-2-2", 2, 2, 2, 2),
        rows("rows-3-2-3", 3, 2, 3),
        rows("rows-1-3-4", 1, 3, 4),
        hero(8, HeroSide.LEFT),
        hero(8, HeroSide.TOP),
    )
    9 -> listOf(
        rows("rows-3-3-3", 3, 3, 3),
        rows("rows-4-5", 4, 5),
        rows("rows-2-3-4", 2, 3, 4),
        rows("rows-2-2-2-3", 2, 2, 2, 3),
        hero(9, HeroSide.LEFT),
        hero(9, HeroSide.TOP),
    )
    else -> emptyList()
}

/** The default layout for [count] photos, or null when the count is unsupported. */
fun defaultCollageTemplate(count: Int): CollageTemplate? = collageTemplatesFor(count).firstOrNull()

// ── Layout builders ──────────────────────────────────────────────────────────
// Worked in doubles and in the desktop app's order of operations, so both apps get the same fractions.

private data class Area(val x0: Double, val y0: Double, val x1: Double, val y1: Double) {
    fun toCell() = CollageCell(x0.toFloat(), y0.toFloat(), x1.toFloat(), y1.toFloat())
}

private val FULL = Area(0.0, 0.0, 1.0, 1.0)
private const val HERO_SHARE = 0.6

/** [weights] cut `lo..hi` into consecutive spans in that proportion, the last one ending exactly at [hi]. */
private fun spans(lo: Double, hi: Double, weights: List<Double>): List<Pair<Double, Double>> {
    val total = weights.sum()
    var at = lo
    return weights.mapIndexed { i, w ->
        val start = at
        at = if (i == weights.lastIndex) hi else at + (hi - lo) * w / total
        start to at
    }
}

private fun ones(n: Int) = List(n) { 1.0 }

/** Rows stacked top to bottom, `counts[i]` equal cells in row i; [heights] weights the rows. */
private fun rowsIn(area: Area, counts: List<Int>, heights: List<Double> = ones(counts.size)): List<Area> =
    spans(area.y0, area.y1, heights).flatMapIndexed { r, (y0, y1) ->
        spans(area.x0, area.x1, ones(counts[r])).map { (x0, x1) -> Area(x0, y0, x1, y1) }
    }

/** Columns side by side, `counts[i]` equal cells in column i; [widths] weights the columns. */
private fun colsIn(area: Area, counts: List<Int>, widths: List<Double> = ones(counts.size)): List<Area> =
    spans(area.x0, area.x1, widths).flatMapIndexed { c, (x0, x1) ->
        spans(area.y0, area.y1, ones(counts[c])).map { (y0, y1) -> Area(x0, y0, x1, y1) }
    }

private fun rows(id: String, vararg counts: Int, weights: List<Double>? = null) =
    CollageTemplate(id, rowsIn(FULL, counts.toList(), weights ?: ones(counts.size)).map { it.toCell() })

private fun cols(id: String, vararg counts: Int, weights: List<Double>? = null) =
    CollageTemplate(id, colsIn(FULL, counts.toList(), weights ?: ones(counts.size)).map { it.toCell() })

private enum class HeroSide { LEFT, RIGHT, TOP }

/** [n] cells split over at most two rows, the first row the longer. */
private fun twoRows(n: Int): List<Int> = if (n <= 4) listOf(n) else listOf((n + 1) / 2, n / 2)

/** One large photo on a side, the other [n] - 1 beside or under it. */
private fun hero(n: Int, side: HeroSide): CollageTemplate {
    val k = n - 1
    val id = "hero-${side.name.lowercase()}-$n"
    if (side == HeroSide.TOP) {
        val big = Area(0.0, 0.0, 1.0, HERO_SHARE)
        return CollageTemplate(id, (listOf(big) + rowsIn(Area(0.0, HERO_SHARE, 1.0, 1.0), twoRows(k))).map { it.toCell() })
    }
    // A tall stack of more than four would be slivers, so it takes two columns.
    val counts = if (k <= 4) List(k) { 1 } else List((k + 1) / 2) { i -> if (i * 2 + 1 < k) 2 else 1 }
    val cells = if (side == HeroSide.LEFT) {
        listOf(Area(0.0, 0.0, HERO_SHARE, 1.0)) + rowsIn(Area(HERO_SHARE, 0.0, 1.0, 1.0), counts)
    } else {
        listOf(Area(1.0 - HERO_SHARE, 0.0, 1.0, 1.0)) + rowsIn(Area(0.0, 0.0, 1.0 - HERO_SHARE, 1.0), counts)
    }
    return CollageTemplate(id, cells.map { it.toCell() })
}
