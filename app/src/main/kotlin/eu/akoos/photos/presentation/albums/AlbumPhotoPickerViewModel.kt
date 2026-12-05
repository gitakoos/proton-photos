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

package eu.akoos.photos.presentation.albums

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import me.proton.core.accountmanager.domain.AccountManager
import eu.akoos.photos.R
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.repository.SyncStateSnapshot
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.usecase.ForceUploadLocalUrisUseCase
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.util.retryOnDbTear
import eu.akoos.photos.util.sanitizeErrorMessage
import javax.inject.Inject

/** One-shot result of an "add to album" run, consumed once by the screen. */
sealed class PickerAddState {
    data object Idle : PickerAddState()
    data object Working : PickerAddState()
    /**
     * [added] joined the album now; [queued] are local-only photos uploading first then joining;
     * [already] were in the album before.
     */
    data class Done(val added: Int, val queued: Int, val already: Int = 0) : PickerAddState()
    data class Failed(val message: String) : PickerAddState()
}

/**
 * Backs [AlbumPhotoPickerScreen]. Reuses the shared [GetGalleryItemsUseCase] (the same merged
 * library the timeline shows) as the photo source and keeps its OWN selection set so it never
 * touches the main gallery's selection. Adding routes through [DrivePhotoRepository.addPhotosToAlbum]
 * for cloud-backed items and [ForceUploadLocalUrisUseCase] for local-only ones, identical to the
 * gallery's add-to-album path.
 */
@HiltViewModel
class AlbumPhotoPickerViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountManager: AccountManager,
    private val getGalleryItems: GetGalleryItemsUseCase,
    private val syncStateSnapshot: SyncStateSnapshot,
    private val driveRepo: DrivePhotoRepository,
    private val forceUploadLocalUris: ForceUploadLocalUrisUseCase,
    private val albumPhotoMembershipDao: AlbumPhotoMembershipDao,
    private val albumListEvents: eu.akoos.photos.util.AlbumListEventBus,
    private val albumBrowseSource: AlbumBrowseSource,
) : ViewModel() {

    @Volatile private var primaryUserId: me.proton.core.domain.entity.UserId? = null

    /** The full merged library, shared with the timeline so the picker adds no extra DB work. Null until
     *  the library's first emission, so a load in progress never reads as an empty library. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val items: StateFlow<List<GalleryItem>?> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** Cloud linkIds of photos hidden on this device — dropped from the picker so a hidden photo
     *  can't leak back into an album (which would un-hide it). */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val hiddenCloudLinkIds: StateFlow<Set<String>> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            if (userId == null) flowOf(emptySet())
            else syncStateSnapshot.observe(userId).map { it.hiddenCloudIds }
        }
        .flowOn(Dispatchers.Default)
        .retryOnDbTear("PickerHiddenIds")
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** Cloud linkIds held by ANY album — backs the picker's unfiled-only filter. The membership
     *  cross-table is written in bursts when the Albums tab prefetches; a read landing mid-burst
     *  degrades to "nothing is filed" rather than tearing the picker down. */
    private val inAnyAlbumLinkIds: StateFlow<Set<String>> = albumPhotoMembershipDao
        .observeAllAssociatedPhotoLinkIds()
        .map { it.toSet() }
        .catch {
            Log.w("AlbumPickerVM", "album membership source failed: ${it.message}")
            emit(emptySet())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    /** The albums and device folders of the Albums tab, in its order, for the picker's Albums view. */
    internal val browseSource: StateFlow<eu.akoos.photos.presentation.search.SearchAlbums.Source> =
        albumBrowseSource.source.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            eu.akoos.photos.presentation.search.SearchAlbums.Source(),
        )

    private val query = MutableStateFlow<PickerQuery?>(null)

    /** The prepared grid: null while the library or the first query is still loading, then the
     *  filtered, sectioned photos (possibly empty). Rebuilt on [Dispatchers.Default] whenever the
     *  library, the hidden set, the album memberships or the query change. */
    val content: StateFlow<PickerContent?> = combine(
        items.filterNotNull(),
        hiddenCloudLinkIds,
        inAnyAlbumLinkIds,
        query.filterNotNull(),
    ) { all, hidden, filed, q -> AlbumPickerContent.build(all, q, hidden, filed) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _selected = MutableStateFlow<Set<String>>(emptySet())
    /** Stable per-item keys of the picked photos (cloud linkId, else local uri). */
    val selected: StateFlow<Set<String>> = _selected.asStateFlow()

    private val _addState = MutableStateFlow<PickerAddState>(PickerAddState.Idle)
    val addState: StateFlow<PickerAddState> = _addState.asStateFlow()

    init {
        viewModelScope.launch { accountManager.getPrimaryUserId().collect { primaryUserId = it } }
    }

    /** The cloud ids of the photos album [albumLinkId] holds, read from the local membership table. */
    fun albumMembers(albumLinkId: String): kotlinx.coroutines.flow.Flow<Set<String>> =
        albumPhotoMembershipDao.observeAssociatedPhotoLinkIdsForAlbums(setOf(albumLinkId))
            .map { it.toSet() }
            .catch { emit(emptySet()) }

    /** What the grid is narrowed and sectioned by. The content waits for the first one, so a screen
     *  opened in a narrowed mode never shows the unfiltered library first. */
    fun setQuery(value: PickerQuery) {
        query.value = value
    }

    /** Stable key for an item — matches [stableKeyOf] so taps toggle the right cell. */
    fun toggle(key: String) {
        _selected.update { if (key in it) it - key else it + key }
    }

    /** Replace the whole selection — drives the drag-sweep range select. */
    fun setSelection(keys: Set<String>) {
        _selected.value = keys
    }

    fun resetAddState() = _addState.update { PickerAddState.Idle }

    /** The picked photos in library order, drawn from the whole library rather than the filtered grid. */
    fun selectedItems(): List<GalleryItem> {
        val keys = _selected.value
        if (keys.isEmpty()) return emptyList()
        return items.value.orEmpty().filter { stableKeyOf(it) in keys }
    }

    fun requestThumbnailDecrypt(linkId: String) {
        val userId = primaryUserId ?: return
        driveRepo.requestThumbnailDecrypt(userId, linkId)
    }

    fun cancelThumbnailDecrypt(linkId: String) = driveRepo.cancelThumbnailDecrypt(linkId)

    /**
     * Add the currently selected photos to [albumLinkId]. Cloud-backed items join immediately;
     * local-only ones are queued to back up then join. The album grid is poked so the cover/count
     * refresh on pop-back.
     */
    fun addSelectedToAlbum(albumLinkId: String) {
        val keys = _selected.value
        if (keys.isEmpty() || albumLinkId.isBlank()) return
        val picked = selectedItems()
        if (picked.isEmpty()) return
        // Detached from the screen: leaving it must not cancel an album add half-way.
        viewModelScope.launch(kotlinx.coroutines.NonCancellable) {
            _addState.update { PickerAddState.Working }
            val userId = accountManager.getPrimaryUserId().first() ?: run {
                _addState.update { PickerAddState.Failed(context.getString(R.string.viewer_not_signed_in)) }
                return@launch
            }
            val cloudLinkIds = picked.mapNotNull {
                when (it) {
                    is GalleryItem.Synced    -> it.cloud.linkId
                    is GalleryItem.CloudOnly -> it.cloud.linkId
                    is GalleryItem.LocalOnly -> null
                }
            }
            val localUris = picked.mapNotNull { (it as? GalleryItem.LocalOnly)?.local?.uri }

            var added = 0
            var already = 0
            if (cloudLinkIds.isNotEmpty()) {
                try {
                    val r = driveRepo.addPhotosToAlbum(userId, albumLinkId, cloudLinkIds)
                    added = r.newlyAdded
                    already = r.alreadyLinkIds.size
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.e("AlbumPickerVM", "addPhotosToAlbum failed", e)
                    _addState.update {
                        PickerAddState.Failed(e.message?.let(::sanitizeErrorMessage) ?: context.getString(R.string.gallery_add_to_album_failed))
                    }
                    return@launch
                }
            }
            val hadLocal = localUris.isNotEmpty()
            if (hadLocal) {
                try {
                    forceUploadLocalUris.queueForAlbum(userId, albumLinkId, localUris)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.e("AlbumPickerVM", "queueForAlbum failed", e)
                    _addState.update {
                        PickerAddState.Failed(e.message?.let(::sanitizeErrorMessage) ?: context.getString(R.string.gallery_add_to_album_failed))
                    }
                    return@launch
                }
            }

            // A local pick is queued to upload and joins the album once it finishes; queueForAlbum
            // reporting 0 newly-scheduled items (already pending) is not a failure. Only a genuinely
            // empty result — nothing added to the cloud and nothing local to queue — is a real failure.
            if (added == 0 && already == 0 && !hadLocal) {
                _addState.update { PickerAddState.Failed(context.getString(R.string.gallery_add_to_album_failed)) }
                return@launch
            }
            albumListEvents.notifyChanged()
            _selected.update { emptySet() }
            // Report the local count as "queued" so the picker can tell the user those photos will
            // appear after upload, even when queueForAlbum reported nothing newly scheduled.
            _addState.update { PickerAddState.Done(added, if (hadLocal) localUris.size else 0, already) }
        }
    }

    companion object {
        /** Item identity used by both the selection set and the cell's memory-cache key. */
        fun stableKeyOf(item: GalleryItem): String = when (item) {
            is GalleryItem.CloudOnly -> item.cloud.linkId
            is GalleryItem.Synced    -> item.cloud.linkId
            is GalleryItem.LocalOnly -> item.local.uri
        }
    }
}
