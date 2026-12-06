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
import org.junit.Test
import java.util.Locale

class DetailsFormatTest {

    @Test
    fun `a media type reads as the format a person knows`() {
        assertEquals("JPEG", formatOf("image/jpeg"))
        assertEquals("PNG", formatOf("image/png"))
        assertEquals("HEIC", formatOf("image/heic"))
        assertEquals("MP4", formatOf("video/mp4"))
        assertEquals("MOV", formatOf("video/quicktime"))
        assertEquals("MKV", formatOf("video/x-matroska"))
        assertEquals("DNG", formatOf("image/x-adobe-dng"))
        assertEquals("SVG", formatOf("image/svg+xml"))
        assertEquals("", formatOf(""))
    }

    @Test
    fun `a type spelled with a prefix or a container name reads as its file extension`() {
        assertEquals("CR3", formatOf("image/x-canon-cr3"))
        assertEquals("SRW", formatOf("image/x-samsung-srw"))
        assertEquals("AVI", formatOf("video/x-msvideo"))
        assertEquals("AVI", formatOf("video/avi"))
        assertEquals("M4V", formatOf("video/x-m4v"))
        assertEquals("TS", formatOf("video/mp2t"))
        assertEquals("3G2", formatOf("video/3gpp2"))
        assertEquals("MPG", formatOf("video/mpeg"))
        assertEquals("OGV", formatOf("video/ogg"))
        assertEquals("JXL", formatOf("image/jxl"))
    }

    @Test
    fun `a resolution carries its megapixels, whole from ten up`() {
        assertEquals("1200 × 1600 · 1.9 MP", resolutionText(1200, 1600, Locale.US))
        assertEquals("1200 × 1600 · 1,9 MP", resolutionText(1200, 1600, Locale.forLanguageTag("hu")))
        assertEquals("4000 × 3000 · 12 MP", resolutionText(4000, 3000, Locale.US))
        assertEquals("8160 × 6120 · 50 MP", resolutionText(8160, 6120, Locale.US))
    }

    @Test
    fun `the summary tag carries the megapixels alone`() {
        assertEquals("1.9 MP", megapixelsText(1200, 1600, Locale.US))
        assertEquals("1,9 MP", megapixelsText(1200, 1600, Locale.forLanguageTag("hu")))
        assertEquals("12 MP", megapixelsText(4000, 3000, Locale.US))
    }
}
