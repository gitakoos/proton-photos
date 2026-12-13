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

package eu.akoos.photos.presentation.common

import eu.akoos.photos.R
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SeasonalLogoTest {

    @Test
    fun `shows no holiday logo on November 30`() {
        assertNull(SeasonalLogo.seasonOn(LocalDate.of(2026, 11, 30), enabled = true))
    }

    @Test
    fun `shows the Christmas logo from December 1`() {
        assertEquals(R.drawable.ic_app_logo_christmas, SeasonalLogo.seasonOn(LocalDate.of(2026, 12, 1), enabled = true)?.drawable)
    }

    @Test
    fun `keeps the Christmas logo over New Year`() {
        assertEquals(R.drawable.ic_app_logo_christmas, SeasonalLogo.seasonOn(LocalDate.of(2027, 1, 1), enabled = true)?.drawable)
    }

    @Test
    fun `shows the Christmas logo on January 6`() {
        assertEquals(R.drawable.ic_app_logo_christmas, SeasonalLogo.seasonOn(LocalDate.of(2027, 1, 6), enabled = true)?.drawable)
    }

    @Test
    fun `shows no holiday logo from January 7`() {
        assertNull(SeasonalLogo.seasonOn(LocalDate.of(2027, 1, 7), enabled = true))
    }

    @Test
    fun `shows no holiday logo with the switch off`() {
        assertNull(SeasonalLogo.seasonOn(LocalDate.of(2026, 12, 24), enabled = false))
    }
}
