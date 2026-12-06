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

package eu.akoos.photos.presentation.editor

import android.graphics.PointF
import android.graphics.Rect
import kotlin.math.roundToInt

/** Most pixels a save decodes the original at. A 108 MP photo fits; a 200 MP one is decoded at half size. */
internal const val SAVE_MAX_PIXELS = 128_000_000L

/** Free memory a save asks for per decoded pixel: the decode, its orientation bake and the render stages
 *  that live next to each other, at four bytes a pixel each, with room to spare. */
internal const val SAVE_FREE_BYTES_PER_PIXEL = 16L

/** How many pixels a save may decode the original at with [availMemBytes] of free memory. */
internal fun saveDecodeBudgetPixels(availMemBytes: Long): Long =
    minOf(SAVE_MAX_PIXELS, availMemBytes.coerceAtLeast(0L) / SAVE_FREE_BYTES_PER_PIXEL)

/**
 * The inSampleSize a save decodes a [width] x [height] original at: the finest power of two whose pixels fit
 * [budgetPixels], made coarser while it still leaves the longest edge at least [maxDim] (the export size the
 * render is shrunk to anyway). Null when that is no finer than [editorSample], the sample the editor already
 * holds the photo at, so the save renders from that copy instead of decoding again.
 */
internal fun fullResSaveSampleSize(
    width: Int,
    height: Int,
    editorSample: Int,
    budgetPixels: Long,
    maxDim: Int?,
): Int? {
    if (width <= 0 || height <= 0 || budgetPixels < 1L) return null
    var sample = 1
    while ((width.toLong() / sample) * (height.toLong() / sample) > budgetPixels) sample *= 2
    if (maxDim != null) {
        while (maxOf(width, height) / (sample * 2) >= maxDim) sample *= 2
    }
    return sample.takeIf { it < editorSample }
}

/**
 * [adj] for a source [scale] times the size of the one it was made on. The crop rect, the redact strokes and
 * the face covers are pixels of that source; every other edit is a fraction of the picture and stays.
 */
internal fun scaleEditorAdjustments(adj: EditorAdjustments, scale: Float): EditorAdjustments {
    if (scale == 1f) return adj
    return adj.copy(
        cropRect = adj.cropRect?.let { crop ->
            Rect(
                (crop.left * scale).roundToInt(),
                (crop.top * scale).roundToInt(),
                (crop.right * scale).roundToInt(),
                (crop.bottom * scale).roundToInt(),
            )
        },
        redactStrokes = adj.redactStrokes.map { stroke ->
            stroke.copy(
                points = stroke.points.map { PointF(it.x * scale, it.y * scale) },
                brushSize = stroke.brushSize * scale,
            )
        },
        faceCovers = adj.faceCovers.map { oval ->
            oval.copy(
                centerX = oval.centerX * scale,
                centerY = oval.centerY * scale,
                radiusX = oval.radiusX * scale,
                radiusY = oval.radiusY * scale,
            )
        },
    )
}
