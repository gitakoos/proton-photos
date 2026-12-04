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

package eu.akoos.photos.presentation.util

import android.text.format.DateFormat
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.ceil

/** The one byte formatter for every surface. Binary units (1024) to match how Proton
 *  reports storage, so a quota shown here equals the same quota on Proton's own pages. */
fun formatBytes(bytes: Long): String {
    if (bytes < 1024) return "$bytes B"
    val kb = bytes / 1024.0
    if (kb < 1024) return "%.1f KB".format(kb)
    val mb = kb / 1024.0
    if (mb < 1024) return "%.1f MB".format(mb)
    val gb = mb / 1024.0
    return "%.2f GB".format(gb)
}

/**
 * Video playhead / trim formatter. `withTenths = false` for `m:ss` (viewer pill,
 * filmstrip labels). `withTenths = true` for `m:ss.t` (trim handles, music start
 * and end pills — single-frame precision is visible on the slider gesture).
 */
fun formatVideoTime(ms: Long, withTenths: Boolean = false): String {
    val total = (ms / 1000).coerceAtLeast(0)
    val m = total / 60
    val s = total % 60
    return if (withTenths) {
        val tenths = (ms % 1000) / 100
        "%d:%02d.%d".format(m, s, tenths)
    } else {
        "%d:%02d".format(m, s)
    }
}

/** Month and year label for every month header, title and pill, in the reader's own order and month
 *  form ("2026. december", "prosinec 2026"); a caller passes [locale] only to pin it. Construction
 *  only; each call site keeps its own instance because SimpleDateFormat is not thread-safe. */
fun monthYearFormat(locale: Locale = Locale.getDefault()): SimpleDateFormat =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "yMMMM"), locale)

/** Day label for the day-grouped timeline and scrubber, in the reader's own order like
 *  [monthYearFormat] ("2026. december 15.", "15 December 2026"); construction only, never shared. */
fun dayMonthYearFormat(locale: Locale = Locale.getDefault()): SimpleDateFormat =
    SimpleDateFormat(DateFormat.getBestDateTimePattern(locale, "yMMMMd"), locale)

/** "yyyy-MM-dd" day-key parser and formatter. Locale is pinned to US so the digits stay Latin on
 *  any device, and the zone is the device default to match how the keys are built. Construction
 *  only; callers keep their own per-thread instance. */
fun isoDateFormat(): SimpleDateFormat =
    SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getDefault() }

/**
 * Whole days from [nowMs] until a trashed item is permanently purged at [purgeAtMs], rounded UP:
 * any fraction of a day still counts as a day, so a badge never claims fewer days than the reader
 * actually has. Zero once the purge time is reached or past, which a caller renders as an
 * imminent-deletion label rather than "0 days". Both arguments are epoch milliseconds — the device
 * side passes DATE_EXPIRES times 1000, the cloud side a link's trashed time plus the retention
 * window.
 */
fun daysUntilPurge(purgeAtMs: Long, nowMs: Long): Int {
    val remaining = purgeAtMs - nowMs
    if (remaining <= 0L) return 0
    return ceil(remaining / 86_400_000.0).toInt()
}
