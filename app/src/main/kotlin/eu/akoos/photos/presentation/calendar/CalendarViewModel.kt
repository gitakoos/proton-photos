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

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class, kotlinx.coroutines.FlowPreview::class)

package eu.akoos.photos.presentation.calendar

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import me.proton.core.accountmanager.domain.AccountManager
import eu.akoos.photos.data.db.dao.DayMetaDao
import eu.akoos.photos.data.db.entity.DayMetaEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.repository.drive.ThumbnailUrlStore
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.presentation.util.isoDateFormat
import eu.akoos.photos.presentation.util.monthYearFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import javax.inject.Inject

/**
 * Buckets [GalleryItem]s by ISO date and overlays user-authored [DayMetaEntity] so the
 * Calendar grid knows for each day:
 *  - the auto-picked or user-picked representative thumbnail,
 *  - the day's total photo + video count.
 *
 * The view model owns no editing surface — that lives in [DayDetailViewModel]. The two
 * share the underlying [DayMetaDao] so an edit in Day Detail is immediately visible
 * when the user returns to the Calendar.
 *
 * It also drives two transient UI affordances that don't persist past app restart:
 *  - [searchQuery] + [searchResults] for free-text day-meta search (description +
 *    date string), surfaced from the search panel alongside the month-jump grid,
 *  - last-known [primaryUserId] so the search query can hit the DAO directly off the UI
 *    thread without re-resolving the account on every keystroke.
 */
@HiltViewModel
class CalendarViewModel @Inject constructor(
    private val getGalleryItems: GetGalleryItemsUseCase,
    private val accountManager: AccountManager,
    private val dayMetaDao: DayMetaDao,
    private val thumbnailUrlStore: ThumbnailUrlStore,
    @ApplicationContext private val context: Context,
) : ViewModel() {

    /** Hidden vault filter — Calendar grid was leaking days that contained only hidden
     *  photos. Same DataStore key the gallery uses. */
    private val hiddenUrisFlow = context.settingsDataStore.data.map {
        it[SettingsKeys.HIDDEN_PHOTO_URIS] ?: emptySet()
    }.distinctUntilChanged()

    private val _uiState = MutableStateFlow(CalendarUiState())
    val uiState: StateFlow<CalendarUiState> = _uiState.asStateFlow()

    /** The chosen layout, null until the stored choice has been read so the screen never opens on the wrong one. */
    val layout: StateFlow<CalendarLayout?> = context.settingsDataStore.data
        .map { CalendarLayout.fromStored(it[SettingsKeys.CALENDAR_LAYOUT]) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The month looked at, kept across a layout switch, a rotation and a visit to a day; null opens each layout on its default. */
    var focusedMonth: CalendarMonth? = null

    fun setLayout(layout: CalendarLayout) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.CALENDAR_LAYOUT] = layout.stored }
        }
    }

    // Tracks the resolved primary userId so search queries don't have to re-await it.
    @Volatile private var primaryUserId: String? = null

    init {
        observe()
        observeSearch()
    }

    private fun observe() {
        viewModelScope.launch {
            try {
                accountManager.getPrimaryUserId()
                    .flatMapLatest { userId ->
                        primaryUserId = userId?.id ?: PhotoLocationEntity.LOCAL_USER
                        // Build the month grid from the data sources only, so a thumbnail-decrypt
                        // (store change) does not re-run the heavier buildMonths walk. Signed out the
                        // grid is built from the device's own media and the day-meta overlay reads the
                        // local partition, so a guest's day annotations show on the calendar too.
                        val libraryFlow = if (userId == null) getGalleryItems.invokeLocalOnly()
                            else getGalleryItems.invoke(userId)
                        val metasFlow = dayMetaDao.observeAll(userId?.id ?: PhotoLocationEntity.LOCAL_USER)
                        combine(
                            libraryFlow,
                            metasFlow,
                            hiddenUrisFlow,
                        ) { items, metas, hiddenUris ->
                            val visible = items.filter { item ->
                                val uri = when (item) {
                                    is GalleryItem.LocalOnly -> item.local.uri
                                    is GalleryItem.Synced -> item.local.uri
                                    is GalleryItem.CloudOnly -> null
                                }
                                uri == null || uri !in hiddenUris
                            }
                            buildMonths(visible, metas)
                        }
                    }
                    // The day tile draws its cover imperatively (a bitmap built outside any Compose
                    // cell), so the LocalThumbnailUrls CompositionLocal can't reach it. Overlay the
                    // store's freshly-decrypted URL onto every cloud-only day cover, live, so a
                    // decrypt that lands after the grid built fills the tile. This is a cheap copy
                    // per day, not a rebuild of the grid.
                    .combine(thumbnailUrlStore.urls) { months, urls -> overlayCovers(months, urls) }
                    // The month walk formats a date per photo, and the cover overlay runs on every
                    // thumbnail that lands: both off the main thread, so a large library cannot stall it.
                    .flowOn(Dispatchers.Default)
                    .collect { months ->
                        _uiState.update { it.copy(
                            isLoading = false,
                            months = months,
                        ) }
                    }
            } catch (e: Throwable) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // A transient throw in the merge must end the spinner rather than leave the grid
                // shimmering forever; drop to the empty grid the screen renders for no months.
                _uiState.update { it.copy(isLoading = false) }
            }
        }
    }

    /** Stamp the store's freshly-decrypted URL onto every cloud-only day cover across the grid, so
     *  the search overlay + calendar tiles render cloud-only covers (the lite feed no longer carries
     *  the URL). A day whose cover is Local/Synced paints from its local uri and is left untouched;
     *  months with no cloud covers are returned as is. */
    private fun overlayCovers(months: List<MonthBucket>, urls: Map<String, String>): List<MonthBucket> {
        if (urls.isEmpty()) return months
        return months.map { month ->
            var changed = false
            val days = month.days.mapValues { (_, day) ->
                val resolved = resolveThumbnail(day.coverItem, urls)
                if (resolved !== day.coverItem) { changed = true; day.copy(coverItem = resolved) } else day
            }
            if (changed) month.copy(days = days) else month
        }
    }

    /** Overlay the store URL onto a cloud-only cover; a Local/Synced cover is returned untouched. */
    private fun resolveThumbnail(item: GalleryItem, urls: Map<String, String>): GalleryItem =
        if (item is GalleryItem.CloudOnly) {
            val url = urls[item.cloud.linkId] ?: item.cloud.thumbnailUrl
            if (url == item.cloud.thumbnailUrl) item
            else GalleryItem.CloudOnly(item.cloud.copy(thumbnailUrl = url))
        } else {
            item
        }

    /**
     * Re-runs the search whenever the query changes (debounced) OR when the underlying
     * data changes. We snapshot the matching DAY tiles by flattening all of [months]
     * into a single flat list and then keeping those whose day-meta text matches OR
     * whose ISO/locale-formatted date string matches.
     */
    private fun observeSearch() {
        viewModelScope.launch {
            // distinctUntilChanged on each input dodges a feedback loop: writing back to
            // _uiState (to set searchResults / isSearchLoading) would otherwise re-trigger
            // combine even though months and query haven't actually changed.
            combine(
                _uiState.map { it.months }.distinctUntilChanged(),
                _uiState.map { it.searchQuery }.distinctUntilChanged().debounce(180L),
            ) { months, query -> months to query }
                .collect { (months, query) ->
                    val trimmed = query.trim()
                    if (trimmed.isEmpty()) {
                        _uiState.update { it.copy(searchResults = emptyList(), isSearchLoading = false) }
                        return@collect
                    }
                    _uiState.update { it.copy(isSearchLoading = true) }
                    val results = computeSearchResults(months, trimmed)
                    _uiState.update { it.copy(searchResults = results, isSearchLoading = false) }
                }
        }
    }

    fun setSearchActive(active: Boolean) {
        _uiState.update {
            if (active) it.copy(isSearchActive = true)
            // Closing the panel clears the query so the user lands back on the full month grid.
            else it.copy(isSearchActive = false, searchQuery = "", searchResults = emptyList())
        }
    }

    fun setSearchQuery(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    /**
     * Computes the flat list of [DayBucket]s matching [query] across:
     *  - day-meta description text (case- and accent-insensitive contains),
     *  - the day's ISO date (e.g. "2024-05" or "2024-05-03"),
     *  - the day's localized month + year string (e.g. "may 2024", "march 5").
     *
     * Multi-word queries are AND-matched against the same haystack so the user can type
     * "budapest 2024" and only see hits that match BOTH terms.
     */
    private suspend fun computeSearchResults(
        months: List<MonthBucket>,
        query: String,
    ): List<DayBucket> {
        val terms = calendarSearchTerms(query)
        if (terms.isEmpty()) return emptyList()

        // Pull EVERY DayMeta row so each annotated day's description is in the haystack below.
        // Biasing the fetch on one term would drop matches whose term lives only in the
        // description of a row the bias filtered out; the table is small (one row per annotated
        // day), so loading all of it is cheap and correct.
        val uid = primaryUserId
        val metaByDate: Map<String, DayMetaEntity> = if (uid != null) {
            runCatching { dayMetaDao.getAll(uid) }.getOrDefault(emptyList()).associateBy { it.date }
        } else {
            emptyMap()
        }

        val monthLabelFmt = monthYearFormat()
        val dayLabelFmt = SimpleDateFormat("MMMM d", Locale.getDefault())
        val cal = Calendar.getInstance()
        val results = mutableListOf<DayBucket>()

        for (month in months) {
            // Cheap per-month label that all of its day buckets can reuse.
            cal.set(month.year, month.month - 1, 1, 0, 0, 0)
            val monthLabel = monthLabelFmt.format(cal.time)

            for ((dayNum, dayBucket) in month.days) {
                cal.set(month.year, month.month - 1, dayNum, 0, 0, 0)
                val dayLabel = dayLabelFmt.format(cal.time)
                val meta = metaByDate[dayBucket.date]
                val haystack = calendarSearchHaystack(
                    date = dayBucket.date,
                    monthLabel = monthLabel,
                    dayLabel = dayLabel,
                    year = month.year,
                    description = meta?.description,
                )
                if (terms.all { haystack.contains(it) }) {
                    results += dayBucket
                }
            }
        }
        // Newest-first so a "2024" query bubbles late-2024 dates above early-2024.
        return results.sortedByDescending { it.date }
    }

    private fun buildMonths(
        items: List<GalleryItem>,
        metas: List<DayMetaEntity>,
    ): List<MonthBucket> {
        if (items.isEmpty()) {
            // With no photos at all we still want SOMETHING to show — render the current
            // month so the user sees the empty grid rather than a blank page.
            val cal = Calendar.getInstance()
            val year = cal.get(Calendar.YEAR)
            val month = cal.get(Calendar.MONTH) + 1
            return listOf(MonthBucket(year, month, emptyMap()))
        }

        val metaByDate = metas.associateBy { it.date }
        val itemsByDate = groupItemsByDay(
            items,
            captureTimeMs = { it.captureTimeMs },
            isoDate = { ISO_DATE.get()!!.format(Date(it)) },
        )
        val now = Calendar.getInstance()
        val thisMonth = CalendarMonth(now.get(Calendar.YEAR), now.get(Calendar.MONTH) + 1)
        // Every month from this one back to January of the oldest year with photos, so months
        // without photos in between still show as empty grids.
        val oldestYear = itemsByDate.keys.minOrNull()?.take(4)?.toIntOrNull()
        val datesByMonth = itemsByDate.keys.groupBy { it.take(7) }
        return calendarMonths(thisMonth, oldestYear).map { m ->
            val days = mutableMapOf<Int, DayBucket>()
            for (date in datesByMonth[formatDate(m.year, m.month, 1).take(7)].orEmpty()) {
                val sorted = itemsByDate.getValue(date).sortedBy { it.captureTimeMs }
                val meta = metaByDate[date]
                days[date.substring(8, 10).toInt()] = DayBucket(
                    date = date,
                    items = sorted,
                    coverItem = resolveCover(sorted, meta?.coverPhotoUri),
                    locationText = meta?.locationText,
                )
            }
            MonthBucket(year = m.year, month = m.month, days = days)
        }
    }

    private fun resolveCover(
        dayItems: List<GalleryItem>,
        coverPhotoUri: String?,
    ): GalleryItem {
        if (coverPhotoUri.isNullOrBlank()) return dayItems.first()
        val match = dayItems.firstOrNull { item ->
            when (item) {
                is GalleryItem.LocalOnly -> item.local.uri == coverPhotoUri
                is GalleryItem.Synced    -> item.local.uri == coverPhotoUri || item.cloud.linkId == coverPhotoUri
                is GalleryItem.CloudOnly -> item.cloud.linkId == coverPhotoUri
            }
        }
        return match ?: dayItems.first()
    }

    companion object {
        // SimpleDateFormat isn't thread-safe but the calls here are confined to one
        // coroutine — stash it in a ThreadLocal to dodge the per-call allocation while
        // still being conservative about reuse if buildMonths ever gets parallelised.
        private val ISO_DATE = object : ThreadLocal<SimpleDateFormat>() {
            override fun initialValue(): SimpleDateFormat = isoDateFormat()
        }

        /** The key the day buckets are built with, which is why the locale is pinned rather than
         *  left to the device. `%d` renders through the format locale's own digits, so on a phone set
         *  to Persian, Arabic, Bengali or Burmese this returned a key spelled in those digits while
         *  every bucket was keyed in Latin ones, and every day in the calendar looked empty. */
        fun formatDate(year: Int, month: Int, day: Int): String =
            String.format(Locale.US, "%04d-%02d-%02d", year, month, day)
    }
}

/**
 * Buckets [items] into ISO day keys (yyyy-MM-dd) with the supplied [isoDate] formatter, skipping any
 * item whose [captureTimeMs] is non-positive. Insertion order is kept: day keys follow first
 * appearance and each day's list follows the order its items arrived in. Pure, so the Calendar's day
 * grouping is verifiable without the view model's flows.
 */
internal fun <T> groupItemsByDay(
    items: List<T>,
    captureTimeMs: (T) -> Long,
    isoDate: (Long) -> String,
): Map<String, List<T>> {
    val itemsByDate = mutableMapOf<String, MutableList<T>>()
    for (item in items) {
        val ms = captureTimeMs(item)
        if (ms <= 0L) continue
        itemsByDate.getOrPut(isoDate(ms)) { mutableListOf() }.add(item)
    }
    return itemsByDate
}

data class CalendarUiState(
    val isLoading: Boolean = true,
    val months: List<MonthBucket> = emptyList(),
    /** Whether the search panel (text field + month-jump grid + results) is open. */
    val isSearchActive: Boolean = false,
    /** Live raw query — debounced before being matched against [months]. */
    val searchQuery: String = "",
    /** Most recent search hits — flat list of day tiles, newest-first. */
    val searchResults: List<DayBucket> = emptyList(),
    /** True while we're recomputing [searchResults] for a freshly changed query. */
    val isSearchLoading: Boolean = false,
)

data class MonthBucket(
    val year: Int,
    /** 1-12. */
    val month: Int,
    /** day-of-month → contents; days with no photos are absent from the map. */
    val days: Map<Int, DayBucket>,
)

data class DayBucket(
    /** ISO yyyy-MM-dd. */
    val date: String,
    val items: List<GalleryItem>,
    val coverItem: GalleryItem,
    val locationText: String?,
)
