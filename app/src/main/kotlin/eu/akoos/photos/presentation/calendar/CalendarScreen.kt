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

@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package eu.akoos.photos.presentation.calendar

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarViewMonth
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ViewAgenda
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.akoos.photos.R
import eu.akoos.photos.presentation.calendar.components.MonthGrid
import eu.akoos.photos.presentation.common.FloatingHeader
import eu.akoos.photos.presentation.common.GlassBackdrop
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.pillSurface
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import eu.akoos.photos.presentation.gallery.ScrollLabelPill
import eu.akoos.photos.presentation.theme.AppColors
import eu.akoos.photos.presentation.util.monthYearFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import java.util.Calendar

/**
 * Top-level Calendar view, laid out a month at a time (paged with the arrows or a swipe) or as every
 * month in one scroll, this month at the top; the choice is kept in the settings and the month looked at
 * carries over a switch. The floating header's search opens an overlay that jumps to a typed month or
 * year. Tapping a populated day routes to the Day Detail screen via [onDayClick].
 */
@Composable
fun CalendarScreen(
    onBack: () -> Unit,
    onDayClick: (date: String) -> Unit,
    onOpenSearch: () -> Unit = {},
    viewModel: CalendarViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val layout by viewModel.layout.collectAsStateWithLifecycle()
    val colors = AppColors.current

    // A month picked in the search overlay, for the open layout to move to.
    var jumpTarget by remember { mutableStateOf<Int?>(null) }

    BackHandler(enabled = state.isSearchActive) {
        viewModel.setSearchActive(false)
    }

    // The page as its floating header frosts it, when the frosted pills are on.
    val glass = rememberGlassBackdrop(colors.bg0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.bg0),
    ) {
        // The floating header is the status-bar inset plus its 52dp row (40dp control + 6dp above and below).
        val contentTopPad = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 52.dp
        val shownLayout = layout
        val ready = !state.isLoading && shownLayout != null
        val months = state.months
        val keys = remember(months) { months.map { CalendarMonth(it.year, it.month) } }
        val onMonthShown: (Int) -> Unit = { idx -> keys.getOrNull(idx)?.let { viewModel.focusedMonth = it } }
        // Made only while the scroll is shown, so each switch to it opens on the month looked at.
        val scrollState = if (ready && shownLayout == CalendarLayout.Scroll) {
            val start = remember { viewModel.focusedMonth?.let { indexOfCalendarMonth(keys, it) } ?: 0 }
            rememberLazyListState(initialFirstVisibleItemIndex = start) to start
        } else {
            null
        }
        Box(Modifier.fillMaxSize().glassSource(glass)) {
            if (!ready || shownLayout == null) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = colors.accent)
                }
            } else {
                val focused = viewModel.focusedMonth
                val blurred = state.isSearchActive && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S
                when (shownLayout) {
                    CalendarLayout.Month -> CalendarMonthPager(
                        months = months,
                        initialIndex = focused?.let { indexOfCalendarMonth(keys, it) }
                            ?: defaultPagedIndex(months.map { it.days.isNotEmpty() }),
                        jumpTarget = jumpTarget,
                        onJumped = { jumpTarget = null },
                        onMonthShown = onMonthShown,
                        onTitleClick = { viewModel.setSearchActive(true) },
                        onDayClick = { day -> onDayClick(day.date) },
                        topPadding = contentTopPad,
                        blurred = blurred,
                    )
                    CalendarLayout.Scroll -> if (scrollState != null) CalendarMonthScroll(
                        months = months,
                        listState = scrollState.first,
                        jumpTarget = jumpTarget,
                        onJumped = { jumpTarget = null },
                        onDayClick = { day -> onDayClick(day.date) },
                        topPadding = contentTopPad,
                        blurred = blurred,
                    )
                }
            }

            // Search overlay: dims the calendar; typing a month or year lists the matching months
            // to jump to. Sits below the floating header so the header's close button stays on top.
            if (state.isSearchActive) {
                CalendarSearchOverlay(
                    query = state.searchQuery,
                    onQueryChange = viewModel::setSearchQuery,
                    months = state.months,
                    onMonthPick = { year, month ->
                        val idx = state.months.indexOfFirst { it.year == year && it.month == month }
                        if (idx >= 0) {
                            viewModel.focusedMonth = CalendarMonth(year, month)
                            jumpTarget = idx
                        }
                        viewModel.setSearchActive(false)
                    },
                    searchResults = state.searchResults,
                    onDayClick = { day ->
                        viewModel.setSearchActive(false)
                        onDayClick(day.date)
                    },
                    onClose = { viewModel.setSearchActive(false) },
                )
            }
        }

        // Outside the glass source, as the pills frost the calendar under them.
        if (scrollState != null) {
            CalendarScrollPills(
                months = months,
                listState = scrollState.first,
                initialIndex = scrollState.second,
                onMonthShown = onMonthShown,
                topPadding = contentTopPad,
                pillsAllowed = !state.isSearchActive,
                glass = glass,
            )
        }

        FloatingHeader(
            backdrop = glass,
            title = stringResource(R.string.calendar_title),
            onBack = onBack,
            trailing = {
                if (shownLayout != null) {
                    CalendarLayoutSwitch(layout = shownLayout, onLayout = viewModel::setLayout)
                    Spacer(Modifier.width(8.dp))
                }
                IconBtn(
                    icon = if (state.isSearchActive) Icons.Filled.Close else Icons.Filled.Search,
                    contentDescription = stringResource(R.string.calendar_search_cd),
                    onClick = { viewModel.setSearchActive(!state.isSearchActive) },
                    tint = colors.fgPrimary,
                )
            },
        )
    }
}

/** A month at a time: older months to the left, stepped with the arrows or a swipe; the title opens the month search. */
@Composable
private fun CalendarMonthPager(
    months: List<MonthBucket>,
    initialIndex: Int,
    jumpTarget: Int?,
    onJumped: () -> Unit,
    onMonthShown: (Int) -> Unit,
    onTitleClick: () -> Unit,
    onDayClick: (DayBucket) -> Unit,
    topPadding: Dp,
    blurred: Boolean,
) {
    val colors = AppColors.current
    val pagerState = rememberPagerState(initialPage = initialIndex) { months.size }
    val scope = rememberCoroutineScope()
    val latestOnMonthShown by rememberUpdatedState(onMonthShown)
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }.collect { latestOnMonthShown(it) }
    }
    LaunchedEffect(jumpTarget) {
        val target = jumpTarget ?: return@LaunchedEffect
        if (target in months.indices) pagerState.scrollToPage(target)
        onJumped()
    }
    val page = pagerState.currentPage.coerceIn(0, (months.size - 1).coerceAtLeast(0))
    val shown = months.getOrNull(page)
    val title = remember(shown?.year, shown?.month) {
        if (shown == null) "" else {
            val cal = Calendar.getInstance().apply { clear(); set(shown.year, shown.month - 1, 1) }
            monthYearFormat().format(cal.time)
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(top = topPadding)
            .then(if (blurred) Modifier.blur(16.dp) else Modifier),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, top = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBtn(
                icon = Icons.Filled.ChevronLeft,
                contentDescription = stringResource(R.string.calendar_prev_month),
                onClick = { scope.launch { pagerState.animateScrollToPage(stepCalendarPage(page, 1, months.size)) } },
                tint = colors.fgPrimary,
                enabled = canPageOlder(page, months.size),
            )
            Text(
                text = title,
                color = colors.fgPrimary,
                fontSize = 20.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(12.dp))
                    .clickable(onClick = onTitleClick)
                    .padding(vertical = 8.dp),
            )
            IconBtn(
                icon = Icons.Filled.ChevronRight,
                contentDescription = stringResource(R.string.calendar_next_month),
                onClick = { scope.launch { pagerState.animateScrollToPage(stepCalendarPage(page, -1, months.size)) } },
                tint = colors.fgPrimary,
                enabled = canPageNewer(page),
            )
        }
        HorizontalPager(
            state = pagerState,
            // The list is newest first, so laid out reversed the older months sit to the left.
            reverseLayout = true,
            key = { idx -> months.getOrNull(idx)?.let { "${it.year}-${it.month}" } ?: idx },
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
        ) { idx ->
            MonthGrid(
                bucket = months[idx],
                onDayClick = onDayClick,
                expanded = true,
                showTitle = false,
            )
        }
        Spacer(Modifier.height(WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()))
    }
}

/**
 * Every month in one scroll, this month at the top and nothing after it, down to January of the
 * oldest year; [CalendarScrollPills] float over it.
 */
@Composable
private fun CalendarMonthScroll(
    months: List<MonthBucket>,
    listState: LazyListState,
    jumpTarget: Int?,
    onJumped: () -> Unit,
    onDayClick: (DayBucket) -> Unit,
    topPadding: Dp,
    blurred: Boolean,
) {
    val bottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .then(if (blurred) Modifier.blur(16.dp) else Modifier),
        contentPadding = PaddingValues(top = topPadding, bottom = bottomInset + 88.dp),
    ) {
        items(
            items = months,
            key = { bucket -> "${bucket.year}-${bucket.month}" },
        ) { bucket ->
            MonthGrid(
                bucket = bucket,
                onDayClick = onDayClick,
                expanded = false,
            )
        }
    }

    LaunchedEffect(jumpTarget) {
        val target = jumpTarget ?: return@LaunchedEffect
        // Straight to the month: an animated scroll across years draws every month between.
        if (target in months.indices) listState.scrollToItem(target)
        onJumped()
    }
}

/** The month pill at the top while the scroll moves, and the way back to the top near its foot. */
@Composable
private fun BoxScope.CalendarScrollPills(
    months: List<MonthBucket>,
    listState: LazyListState,
    initialIndex: Int,
    onMonthShown: (Int) -> Unit,
    topPadding: Dp,
    pillsAllowed: Boolean,
    glass: GlassBackdrop?,
) {
    val colors = AppColors.current
    val scope = rememberCoroutineScope()
    val readLinePx = with(LocalDensity.current) { 60.dp.roundToPx() }
    var pillIndex by remember { mutableIntStateOf(initialIndex) }
    val latestOnMonthShown by rememberUpdatedState(onMonthShown)
    LaunchedEffect(listState, readLinePx) {
        snapshotFlow {
            monthIndexAtLine(
                listState.layoutInfo.visibleItemsInfo.map { VisibleMonth(it.index, it.offset, it.size) },
                readLinePx,
            )
        }
            .distinctUntilChanged()
            .collect { idx ->
                if (idx != null) {
                    pillIndex = idx
                    latestOnMonthShown(idx)
                }
            }
    }

    var pillOn by remember { mutableStateOf(false) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.isScrollInProgress }
            .distinctUntilChanged()
            .collectLatest { inProgress ->
                if (inProgress) {
                    pillOn = true
                } else {
                    val stoppedAt = SystemClock.uptimeMillis()
                    delay(MONTH_PILL_LINGER_MS)
                    pillOn = monthPillShown(stoppedAt, SystemClock.uptimeMillis())
                }
            }
    }
    val pillMonth = months.getOrNull(pillIndex)
    val pillLabel = remember(pillMonth?.year, pillMonth?.month) {
        if (pillMonth == null) "" else {
            val cal = Calendar.getInstance().apply { clear(); set(pillMonth.year, pillMonth.month - 1, 1) }
            monthYearFormat().format(cal.time)
        }
    }
    AnimatedVisibility(
        visible = pillOn && pillsAllowed && pillLabel.isNotEmpty(),
        enter = fadeIn(tween(120)),
        exit = fadeOut(tween(220)),
        modifier = Modifier
            .align(Alignment.TopCenter)
            .padding(top = topPadding + 8.dp),
    ) {
        ScrollLabelPill(pillLabel)
    }

    val toTop by remember(listState) {
        derivedStateOf {
            val info = listState.layoutInfo
            val viewHeight = info.viewportSize.height + info.viewportStartOffset - info.afterContentPadding
            scrollToTopShown(listState.firstVisibleItemIndex, listState.firstVisibleItemScrollOffset, viewHeight)
        }
    }
    val scrollToTopLabel = stringResource(R.string.cd_scroll_to_top)
    AnimatedVisibility(
        visible = toTop && pillsAllowed,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
    ) {
        val shape = RoundedCornerShape(999.dp)
        Row(
            modifier = Modifier
                .clip(shape)
                .pillSurface(colors.pillBg, shape, border = colors.pillBorder, backdrop = glass)
                .clickable(role = Role.Button) {
                    scope.launch {
                        // Close to the top first, so the eased part never draws years of months.
                        if (listState.firstVisibleItemIndex > 2) listState.scrollToItem(2)
                        listState.animateScrollToItem(0)
                    }
                }
                .semantics { contentDescription = scrollToTopLabel }
                .padding(start = 12.dp, end = 16.dp, top = 9.dp, bottom = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Icon(
                Icons.Filled.KeyboardArrowUp,
                contentDescription = null,
                tint = colors.fgPrimary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = scrollToTopLabel,
                color = colors.fgPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
    }
}

/** The switch in the header between a month at a time and every month in one scroll. */
@Composable
private fun CalendarLayoutSwitch(layout: CalendarLayout, onLayout: (CalendarLayout) -> Unit) {
    val colors = AppColors.current
    val shape = RoundedCornerShape(999.dp)
    Row(
        modifier = Modifier
            .height(40.dp)
            .clip(shape)
            .pillSurface(colors.pillBg, shape, border = colors.pillBorder)
            .padding(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LayoutSegment(
            icon = Icons.Filled.CalendarViewMonth,
            label = stringResource(R.string.calendar_layout_month),
            selected = layout == CalendarLayout.Month,
            onClick = { onLayout(CalendarLayout.Month) },
        )
        LayoutSegment(
            icon = Icons.Filled.ViewAgenda,
            label = stringResource(R.string.calendar_layout_scroll),
            selected = layout == CalendarLayout.Scroll,
            onClick = { onLayout(CalendarLayout.Scroll) },
        )
    }
}

@Composable
private fun LayoutSegment(icon: ImageVector, label: String, selected: Boolean, onClick: () -> Unit) {
    val colors = AppColors.current
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(CircleShape)
            .background(if (selected) colors.chipSelectedBg else Color.Transparent, CircleShape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = if (selected) colors.accent else colors.fgDim,
            modifier = Modifier.size(18.dp),
        )
    }
}

/**
 * Tiny circular icon button reused across the top bar: matches the back-pill size + tap
 * target so the row feels evenly weighted.
 */
@Composable
private fun IconBtn(
    icon: ImageVector,
    contentDescription: String?,
    onClick: () -> Unit,
    tint: Color,
    enabled: Boolean = true,
) {
    val colors = AppColors.current
    Box(
        modifier = Modifier
            .size(40.dp)
            .clip(CircleShape)
            .background(colors.pillBg, CircleShape)
            .border(0.5.dp, colors.pillBorder, CircleShape)
            .clickable(enabled = enabled, onClick = onClick)
            .alpha(if (enabled) 1f else 0.35f),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = tint,
        )
    }
}
