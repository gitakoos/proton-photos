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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pins the Calendar's month list, its paging bounds and when its scroll pills show. Pure JVM, no clock. */
class CalendarLayoutTest {

    private val now = CalendarMonth(2026, 12)

    @Test
    fun `month list starts at this month and ends at January of the oldest year`() {
        val months = calendarMonths(now, oldestYear = 2025)

        assertEquals(24, months.size)
        assertEquals(CalendarMonth(2026, 12), months.first())
        assertEquals(CalendarMonth(2025, 1), months.last())
    }

    @Test
    fun `month list reaches a 1970 photo with no cap`() {
        val months = calendarMonths(now, oldestYear = 1970)

        assertEquals(684, months.size)
        assertEquals(CalendarMonth(1970, 1), months.last())
    }

    @Test
    fun `month list steps over a year boundary newest first`() {
        val months = calendarMonths(CalendarMonth(2026, 2), oldestYear = 2025)

        assertEquals(
            listOf(CalendarMonth(2026, 2), CalendarMonth(2026, 1), CalendarMonth(2025, 12)),
            months.take(3),
        )
    }

    @Test
    fun `month list with no photos holds this year up to this month`() {
        val months = calendarMonths(CalendarMonth(2026, 3), oldestYear = null)

        assertEquals(listOf(CalendarMonth(2026, 3), CalendarMonth(2026, 2), CalendarMonth(2026, 1)), months)
    }

    @Test
    fun `month list ignores an oldest year that lies ahead`() {
        val months = calendarMonths(CalendarMonth(2026, 2), oldestYear = 2030)

        assertEquals(listOf(CalendarMonth(2026, 2), CalendarMonth(2026, 1)), months)
    }

    @Test
    fun `a month is found at its place in the list`() {
        val months = calendarMonths(now, oldestYear = 2024)

        assertEquals(13, indexOfCalendarMonth(months, CalendarMonth(2025, 11)))
    }

    @Test
    fun `a month outside the list is clamped to its ends`() {
        val months = calendarMonths(now, oldestYear = 2024)

        assertEquals(0, indexOfCalendarMonth(months, CalendarMonth(2027, 5)))
        assertEquals(35, indexOfCalendarMonth(months, CalendarMonth(2019, 5)))
    }

    @Test
    fun `paging steps one month older and newer`() {
        assertEquals(4, stepCalendarPage(index = 3, by = 1, size = 10))
        assertEquals(2, stepCalendarPage(index = 3, by = -1, size = 10))
    }

    @Test
    fun `paging stops at the newest and the oldest month`() {
        assertEquals(0, stepCalendarPage(index = 0, by = -1, size = 10))
        assertEquals(9, stepCalendarPage(index = 9, by = 1, size = 10))
    }

    @Test
    fun `paging an empty list stays on the first page`() {
        assertEquals(0, stepCalendarPage(index = 0, by = 1, size = 0))
    }

    @Test
    fun `older and newer arrows switch off at the ends`() {
        assertTrue(canPageOlder(index = 0, size = 3))
        assertFalse(canPageOlder(index = 2, size = 3))
        assertFalse(canPageNewer(index = 0))
        assertTrue(canPageNewer(index = 1))
    }

    @Test
    fun `a single month can be paged neither way`() {
        assertFalse(canPageOlder(index = 0, size = 1))
        assertFalse(canPageNewer(index = 0))
    }

    @Test
    fun `paged layout opens on the newest month with photos`() {
        assertEquals(2, defaultPagedIndex(listOf(false, false, true, true)))
    }

    @Test
    fun `paged layout opens on this month when no month has photos`() {
        assertEquals(0, defaultPagedIndex(listOf(false, false)))
    }

    @Test
    fun `stored layout reads back and defaults to a month at a time`() {
        assertEquals(CalendarLayout.Scroll, CalendarLayout.fromStored("scroll"))
        assertEquals(CalendarLayout.Month, CalendarLayout.fromStored("month"))
        assertEquals(CalendarLayout.Month, CalendarLayout.fromStored(null))
        assertEquals(CalendarLayout.Month, CalendarLayout.fromStored("grid"))
    }

    @Test
    fun `month pill stays just under the linger after the scroll stops`() {
        assertTrue(monthPillShown(lastScrollAtMs = 1_000L, nowMs = 1_899L))
    }

    @Test
    fun `month pill hides once the linger has passed`() {
        assertFalse(monthPillShown(lastScrollAtMs = 1_000L, nowMs = 1_900L))
    }

    @Test
    fun `month pill is hidden before any scroll`() {
        assertFalse(monthPillShown(lastScrollAtMs = null, nowMs = 5_000L))
    }

    @Test
    fun `month pill names the month crossing the read line`() {
        val visible = listOf(VisibleMonth(4, -500, 600), VisibleMonth(5, 100, 600))

        assertEquals(4, monthIndexAtLine(visible, line = 60))
        assertEquals(5, monthIndexAtLine(visible, line = 100))
    }

    @Test
    fun `month pill falls back to the first month in view`() {
        assertEquals(7, monthIndexAtLine(listOf(VisibleMonth(7, 200, 600)), line = 60))
    }

    @Test
    fun `month pill has no month with nothing in view`() {
        assertNull(monthIndexAtLine(emptyList(), line = 60))
    }

    @Test
    fun `scroll to top is hidden near the top`() {
        assertFalse(scrollToTopShown(firstIndex = 0, firstOffsetPx = 499, viewHeightPx = 1000))
    }

    @Test
    fun `scroll to top shows from half a view down`() {
        assertTrue(scrollToTopShown(firstIndex = 0, firstOffsetPx = 500, viewHeightPx = 1000))
    }

    @Test
    fun `scroll to top shows past the first month`() {
        assertTrue(scrollToTopShown(firstIndex = 1, firstOffsetPx = 0, viewHeightPx = 1000))
    }

    @Test
    fun `scroll to top is hidden before the list has a size`() {
        assertFalse(scrollToTopShown(firstIndex = 3, firstOffsetPx = 0, viewHeightPx = 0))
    }
}
