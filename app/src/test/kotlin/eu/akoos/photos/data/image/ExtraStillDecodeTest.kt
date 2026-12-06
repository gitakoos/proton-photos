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

package eu.akoos.photos.data.image

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which files take the JPEG XL or RAW preview decode, and the sizes they are decoded at. */
class ExtraStillDecodeTest {

    @Test
    fun `a bare JPEG XL codestream is a JPEG XL file`() {
        assertTrue(JxlFormat.isJxl(bytes(0xFF, 0x0A, 0xFA, 0x7F)))
    }

    @Test
    fun `a JPEG XL container is a JPEG XL file`() {
        assertTrue(JxlFormat.isJxl(bytes(0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20, 0x0D, 0x0A, 0x87, 0x0A, 0, 0, 0, 0x14)))
    }

    @Test
    fun `a JPEG, a cut container or nothing is not a JPEG XL file`() {
        assertFalse(JxlFormat.isJxl(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertFalse(JxlFormat.isJxl(bytes(0, 0, 0, 0x0C, 0x4A, 0x58, 0x4C, 0x20)))
        assertFalse(JxlFormat.isJxl(bytes(0xFF)))
        assertFalse(JxlFormat.isJxl(ByteArray(0)))
    }

    @Test
    fun `a file is sent to the decoder its first bytes name`() {
        assertEquals(ExtraStillKind.JXL, ExtraStillDecode.kindOf(bytes(0xFF, 0x0A, 0xFA, 0x7F)))
        assertEquals(ExtraStillKind.RAW_PREVIEW, ExtraStillDecode.kindOf(bytes(0x49, 0x49, 0x2A, 0x00, 0x08, 0, 0, 0)))
    }

    @Test
    fun `a format Android decodes itself goes to neither decoder`() {
        assertNull(ExtraStillDecode.kindOf(bytes(0xFF, 0xD8, 0xFF, 0xE1, 0, 0x10, 0x45, 0x78)))
        assertNull(ExtraStillDecode.kindOf(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
    }

    @Test
    fun `a large still is scaled to fit the box`() {
        assertEquals(0.25, ExtraStillDecode.fitScale(4000, 3000, 1000, 1000), 0.0)
        assertEquals(0.5, ExtraStillDecode.fitScale(4000, 3000, 4000, 1500), 0.0)
    }

    @Test
    fun `a small still is never enlarged`() {
        assertEquals(1.0, ExtraStillDecode.fitScale(800, 600, 1000, 1000), 0.0)
    }

    @Test
    fun `an unbounded request is still held to 8192 pixels on the longest side`() {
        assertEquals(0.5, ExtraStillDecode.fitScale(16384, 8192, Int.MAX_VALUE, Int.MAX_VALUE), 0.0)
    }

    @Test
    fun `a still with no size is left at its own scale`() {
        assertEquals(1.0, ExtraStillDecode.fitScale(0, 600, 1000, 1000), 0.0)
    }

    @Test
    fun `the preview is sampled down while its longest side stays at or above the edge`() {
        assertEquals(4, ExtraStillDecode.sampleKeepingEdge(4000, 3000, 1000))
        assertEquals(4, ExtraStillDecode.sampleKeepingEdge(3000, 6000, 1500))
    }

    @Test
    fun `a preview no larger than twice the edge is not sampled`() {
        assertEquals(1, ExtraStillDecode.sampleKeepingEdge(1999, 1000, 1000))
        assertEquals(1, ExtraStillDecode.sampleKeepingEdge(640, 480, 1000))
    }

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
}
