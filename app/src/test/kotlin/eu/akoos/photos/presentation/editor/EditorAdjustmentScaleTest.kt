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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins how an edit made on the editor's copy moves to a source of another size ([scaleEditorAdjustments]): the
 * crop, the redaction strokes and the face covers are pixels and scale with it, so a full-size save cuts and
 * covers the same places the editor showed; every edit kept as a fraction of the picture stays as it is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditorAdjustmentScaleTest {

    @Test
    fun theCropScalesUpWithTheSource() {
        val adj = EditorAdjustments(cropRect = Rect(10, 20, 110, 220))

        val scaled = scaleEditorAdjustments(adj, 2f)

        assertEquals(Rect(20, 40, 220, 440), scaled.cropRect)
    }

    @Test
    fun aRedactionStrokeScalesItsPointsAndBrush() {
        val adj = EditorAdjustments(
            redactStrokes = listOf(RedactionStroke(listOf(PointF(5f, 7f), PointF(50f, 70f)), 12f, RedactMode.Black)),
        )

        val scaled = scaleEditorAdjustments(adj, 2f)

        assertEquals(
            listOf(RedactionStroke(listOf(PointF(10f, 14f), PointF(100f, 140f)), 24f, RedactMode.Black)),
            scaled.redactStrokes,
        )
    }

    @Test
    fun aFaceCoverScalesItsCentreAndRadiiAndKeepsItsTurn() {
        val adj = EditorAdjustments(faceCovers = listOf(OvalSpec(100f, 200f, 30f, 40f, 15f)))

        val scaled = scaleEditorAdjustments(adj, 2f)

        assertEquals(listOf(OvalSpec(200f, 400f, 60f, 80f, 15f)), scaled.faceCovers)
    }

    @Test
    fun editsKeptAsFractionsStayAsTheyAre() {
        val pen = DrawStroke(listOf(PointF(0.1f, 0.2f)), color = 0, widthFraction = 0.01f)
        val adj = EditorAdjustments(brightness = 30, rotationDegrees = 90, drawStrokes = listOf(pen))

        val scaled = scaleEditorAdjustments(adj, 2f)

        assertEquals(adj, scaled)
    }

    @Test
    fun theSameSizeLeavesTheEditUntouched() {
        val adj = EditorAdjustments(cropRect = Rect(10, 20, 110, 220))

        assertSame(adj, scaleEditorAdjustments(adj, 1f))
    }
}
