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

@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package eu.akoos.photos.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.akoos.photos.data.db.dao.FaceScanDao
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.face.FaceIndexingScheduler
import eu.akoos.photos.data.semantic.SemanticIndexingScheduler
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.util.RetryCause
import eu.akoos.photos.util.SkippedMarker
import eu.akoos.photos.util.SourceSkipReason
import eu.akoos.photos.util.cloudRevisionOf
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.proton.core.accountmanager.domain.AccountManager
import javax.inject.Inject

/** What the list of files that could not be read says about one file. */
enum class UnreadableReason { NO_PICTURE, TOO_LARGE, UNDECODABLE, WAITS_FOR_CONNECTION, UNREADABLE }

/** One file the face scan could not read: [waiting] for another try, or skipped for good. */
data class UnreadableFileUi(
    val photoKey: String,
    val name: String,
    val reason: UnreadableReason,
    val waiting: Boolean,
    val item: GalleryItem,
)

data class UnreadableFilesState(val loading: Boolean = true, val files: List<UnreadableFileUi> = emptyList())

private fun SourceSkipReason.toUi(): UnreadableReason = when (this) {
    SourceSkipReason.NO_PICTURE -> UnreadableReason.NO_PICTURE
    SourceSkipReason.TOO_LARGE -> UnreadableReason.TOO_LARGE
    SourceSkipReason.UNDECODABLE -> UnreadableReason.UNDECODABLE
    SourceSkipReason.UNREADABLE -> UnreadableReason.UNREADABLE
}

/**
 * The reason a waiting file shows for what its last failure was on, as the desktop sorts it: only the
 * connection reads as waiting for the connection; a reason found in the file is its own; anything else
 * could not be read.
 */
internal fun unreadableReasonOf(cause: RetryCause): UnreadableReason = when (cause) {
    RetryCause.CONNECTION -> UnreadableReason.WAITS_FOR_CONNECTION
    RetryCause.NO_PICTURE -> UnreadableReason.NO_PICTURE
    RetryCause.TOO_LARGE -> UnreadableReason.TOO_LARGE
    RetryCause.UNDECODABLE -> UnreadableReason.UNDECODABLE
    RetryCause.OTHER -> UnreadableReason.UNREADABLE
}

/**
 * Both walks' waiting photos as one, each with the cause the list names when both wait for it: a reason
 * found in the file before the connection, the connection before nothing known.
 */
internal fun mergedWaitingCauses(vararg walks: Map<String, RetryCause>): Map<String, RetryCause> {
    val merged = HashMap<String, RetryCause>()
    for (walk in walks) {
        for ((key, cause) in walk) {
            val held = merged[key]
            if (held == null || causeRank(cause) > causeRank(held)) merged[key] = cause
        }
    }
    return merged
}

private fun causeRank(cause: RetryCause): Int = when (cause) {
    RetryCause.OTHER -> 0
    RetryCause.CONNECTION -> 1
    RetryCause.NO_PICTURE, RetryCause.TOO_LARGE, RetryCause.UNDECODABLE -> 2
}

private fun GalleryItem.fileName(): String = when (this) {
    is GalleryItem.CloudOnly -> cloud.displayName
    is GalleryItem.Synced -> cloud.displayName.ifBlank { local.displayName }
    is GalleryItem.LocalOnly -> local.displayName
}

/**
 * The library's files the face scan or the search index could not read, one row per file in library order.
 * [skipped] holds both walks' markers and [waiting] each walk's waiting photos with what they failed on. A
 * file waits when either walk waits for it; its reason is the one either walk's marker keeps, else what its
 * wait is on ([unreadableReasonOf]), else that it could not be read. A key the library no longer holds is
 * left out, since there is nothing to open.
 */
internal fun unreadableFiles(
    items: List<GalleryItem>,
    skipped: List<SkippedMarker>,
    waiting: Map<String, RetryCause>,
): List<UnreadableFileUi> {
    if (skipped.isEmpty() && waiting.isEmpty()) return emptyList()
    val markersByKey = skipped.groupBy { it.photoKey }
    return items.mapNotNull { item ->
        val key = item.stableId
        val markers = markersByKey[key].orEmpty()
        val waitsOn = waiting[key]
        if (markers.isEmpty() && waitsOn == null) return@mapNotNull null
        val stored = markers.firstNotNullOfOrNull { it.skipReason }
        val reason = when {
            stored != null -> SourceSkipReason.fromCode(stored).toUi()
            waitsOn != null -> unreadableReasonOf(waitsOn)
            else -> UnreadableReason.UNREADABLE
        }
        UnreadableFileUi(key, item.fileName(), reason, waiting = waitsOn != null, item = item)
    }
}

/**
 * Backs the list of files the face scan or the search index could not read, and the count on its rows: for
 * the signed-in account, or the guest's device photos while signed out, re-read on an account switch. Skip
 * settles a file in both walks and Try again opens it in both, as one list of misses.
 */
@HiltViewModel
class UnreadableFilesViewModel @Inject constructor(
    private val accountManager: AccountManager,
    private val galleryItems: GetGalleryItemsUseCase,
    private val faceScanDao: FaceScanDao,
    private val faces: FaceIndexingScheduler,
    private val search: SemanticIndexingScheduler,
) : ViewModel() {

    private val refresh = MutableStateFlow(0)

    val state: StateFlow<UnreadableFilesState> = accountManager.getPrimaryUserId()
        .distinctUntilChanged()
        .flatMapLatest { userId ->
            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            val feed = if (userId == null) galleryItems.invokeLocalOnly() else galleryItems.invoke(userId)
            val skipped = combine(faceScanDao.observeSkippedMarkers(account), search.observeSkippedMarkers(userId)) { a, b -> a + b }
            val waiting = combine(
                faces.progress.map { it.state to it.waitingRetry }.distinctUntilChanged(),
                search.progress.map { it.state to it.waitingRetry }.distinctUntilChanged(),
                refresh,
            ) { _, _, _ -> Unit }.mapLatest {
                mergedWaitingCauses(faces.waitingRetryCauses(userId), search.waitingRetryCauses(userId))
            }
            combine(skipped, waiting) { markers, waitingKeys -> markers to waitingKeys }
                .flatMapLatest { (markers, waitingKeys) ->
                    // The library feed is read only while there is something to list.
                    if (markers.isEmpty() && waitingKeys.isEmpty()) {
                        flowOf(UnreadableFilesState(loading = false))
                    } else {
                        feed.map { items -> UnreadableFilesState(loading = false, files = unreadableFiles(items, markers, waitingKeys)) }
                    }
                }
        }
        .catch { emit(UnreadableFilesState(loading = false)) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), UnreadableFilesState())

    /** Settles the file in both walks for good, until its Drive revision changes. */
    fun skip(file: UnreadableFileUi) = act { userId ->
        val revision = cloudRevisionOf(file.item)
        runCatching { faces.skipUnreadable(userId, file.photoKey, revision) }
        runCatching { search.skipUnreadable(userId, file.photoKey, revision) }
    }

    /** Opens the file in both walks, so their next passes read it, starting them now. */
    fun tryAgain(file: UnreadableFileUi) = act { userId ->
        runCatching { faces.retryUnreadable(userId, file.photoKey) }
        runCatching { search.retryUnreadable(userId, file.photoKey) }
    }

    private fun act(block: suspend (me.proton.core.domain.entity.UserId?) -> Unit) {
        viewModelScope.launch {
            val userId = runCatching { accountManager.getPrimaryUserId().first() }.getOrElse { return@launch }
            block(userId)
            refresh.value++
        }
    }
}
