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

import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.Dp
import eu.akoos.photos.R
import java.time.LocalDate
import java.time.MonthDay

/** Whether the Seasonal logo setting is on. */
val LocalSeasonalLogo = staticCompositionLocalOf { true }

/** A holiday window and its logo; the size is in plates of the plain logo, so the plate never changes size. */
data class LogoSeason(
    val start: MonthDay,
    val end: MonthDay,
    val drawable: Int,
    val widthPerPlate: Float,
    val heightPerPlate: Float,
) {
    fun contains(date: LocalDate): Boolean {
        val day = MonthDay.from(date)
        return if (start <= end) day in start..end else day >= start || day <= end
    }
}

object SeasonalLogo {
    val seasons: List<LogoSeason> = listOf(
        LogoSeason(MonthDay.of(12, 1), MonthDay.of(1, 6), R.drawable.ic_app_logo_christmas, 1.25f, 1.375f),
    )

    fun seasonOn(date: LocalDate, enabled: Boolean): LogoSeason? =
        if (enabled) seasons.firstOrNull { it.contains(date) } else null
}

/** The app's logo, sized by its plate; in a holiday season with the setting on, that season's logo instead. */
@Composable
fun AppLogo(plateSize: Dp, modifier: Modifier = Modifier) {
    val enabled = LocalSeasonalLogo.current
    val season = remember(enabled) { SeasonalLogo.seasonOn(LocalDate.now(), enabled) }
    if (season == null) {
        Image(painterResource(R.drawable.ic_app_logo), contentDescription = null, modifier = modifier.size(plateSize))
    } else {
        Image(
            painterResource(season.drawable),
            contentDescription = null,
            modifier = modifier.size(plateSize * season.widthPerPlate, plateSize * season.heightPerPlate),
        )
    }
}
