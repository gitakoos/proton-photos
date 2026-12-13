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

package eu.akoos.photos.presentation.calendar

/** How the Calendar is laid out: a month at a time, or every month in one scroll. */
enum class CalendarLayout(val stored: String) {
    Month("month"),
    Scroll("scroll");

    companion object {
        /** The stored choice, the month at a time for anything unset or unknown, as the desktop reads it. */
        fun fromStored(value: String?): CalendarLayout = if (value == Scroll.stored) Scroll else Month
    }
}

/** A calendar month: [month] is 1-12. */
data class CalendarMonth(val year: Int, val month: Int)

/**
 * The Calendar's months, newest first: [now] at the top, nothing after it, down to January of
 * [oldestYear] (or of [now]'s year when there is none or it lies ahead), with no cap on how far back.
 */
fun calendarMonths(now: CalendarMonth, oldestYear: Int?): List<CalendarMonth> {
    val floor = minOf(oldestYear ?: now.year, now.year) * 12
    val top = now.year * 12 + (now.month - 1)
    return (top downTo floor).map { n -> CalendarMonth(n / 12, n % 12 + 1) }
}

/** Where [month] sits in the newest-first [months], clamped to the first and last month. */
fun indexOfCalendarMonth(months: List<CalendarMonth>, month: CalendarMonth): Int {
    if (months.isEmpty()) return 0
    val top = months[0].year * 12 + months[0].month
    return (top - (month.year * 12 + month.month)).coerceIn(0, months.lastIndex)
}

/** The month page after a step of [by] months, newer for a negative [by], held inside the list. */
fun stepCalendarPage(index: Int, by: Int, size: Int): Int =
    if (size <= 0) 0 else (index + by).coerceIn(0, size - 1)

/** Whether an older month than [index] is in the list. */
fun canPageOlder(index: Int, size: Int): Boolean = index < size - 1

/** Whether a newer month than [index] is in the list. */
fun canPageNewer(index: Int): Boolean = index > 0

/** The month the paged layout opens on: the newest one holding photos, else the newest of all. */
fun defaultPagedIndex(hasPhotos: List<Boolean>): Int = hasPhotos.indexOfFirst { it }.coerceAtLeast(0)

/** How long the month pill stays after the scroll stops. */
const val MONTH_PILL_LINGER_MS = 900L

/** Whether the month pill shows: from the last scroll until it has rested for [MONTH_PILL_LINGER_MS]. */
fun monthPillShown(lastScrollAtMs: Long?, nowMs: Long): Boolean =
    lastScrollAtMs != null && nowMs - lastScrollAtMs < MONTH_PILL_LINGER_MS

/** A laid out month of the scroll: its index in the list, top edge and height in pixels. */
data class VisibleMonth(val index: Int, val offset: Int, val size: Int)

/** The month crossing [line] pixels below the top of the view, else the first one in view. */
fun monthIndexAtLine(visible: List<VisibleMonth>, line: Int): Int? =
    (visible.firstOrNull { line >= it.offset && line < it.offset + it.size } ?: visible.firstOrNull())?.index

/** Whether the way back to the top shows: half a view or more down the first month, or past it. */
fun scrollToTopShown(firstIndex: Int, firstOffsetPx: Int, viewHeightPx: Int): Boolean =
    viewHeightPx > 0 && (firstIndex > 0 || firstOffsetPx * 2 >= viewHeightPx)
