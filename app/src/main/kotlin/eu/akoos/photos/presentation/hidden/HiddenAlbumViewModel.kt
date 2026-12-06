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

package eu.akoos.photos.presentation.hidden

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import eu.akoos.photos.data.hidden.HiddenCloudPhotos
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.presentation.common.FavoriteActionState
import eu.akoos.photos.presentation.common.FavoriteWriter
import eu.akoos.photos.presentation.common.favoriteTurnsOn
import eu.akoos.photos.presentation.common.message
import eu.akoos.photos.presentation.common.withFavoriteSettled
import eu.akoos.photos.domain.entity.SyncStatus
import kotlinx.coroutines.launch
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.R
import eu.akoos.photos.data.db.dao.SyncStateLite
import eu.akoos.photos.data.hidden.HiddenFolderProgress
import eu.akoos.photos.data.hidden.HiddenFolderRecords
import eu.akoos.photos.data.hidden.HiddenVaultJournal
import eu.akoos.photos.data.hidden.HiddenVaultRestorer
import eu.akoos.photos.data.hidden.VaultPasswordStore
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.repository.SyncStateSnapshot
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.domain.usecase.LinkSides
import eu.akoos.photos.domain.usecase.syncedRowsShownAsOne
import eu.akoos.photos.presentation.albums.DeviceFolder
import eu.akoos.photos.presentation.albums.DeviceFolderCards
import eu.akoos.photos.util.friendlyNetworkError
import eu.akoos.photos.util.sanitizeErrorMessage
import javax.inject.Inject

/** Grid key prefix for a hidden cloud-photo tile in the vault, so the one shared drag-select can tell
 *  a cloud selection key from a device uri. The LazyGrid item key and the selection key use this. */
internal const val HIDDEN_CLOUD_SELECTION_PREFIX = "hidden_cloud_"

/**
 * The linkIds among [hiddenIds] that a SYNCED row pairs to a device file: individually hidden cloud
 * photos whose device copy is still in the phone's gallery. A vaulted photo's row reads HIDDEN, so it
 * never counts. A row resting on a name counts only while [syncedRowsShownAsOne] shows its file and
 * photo as one on the merge's own [sides], the check the gallery's pairing makes.
 */
internal fun looseDeviceCopies(hiddenIds: Set<String>, rows: List<SyncStateLite>, sides: LinkSides): Set<String> =
    if (hiddenIds.isEmpty()) {
        emptySet()
    } else {
        val shown = syncedRowsShownAsOne(rows, sides)
        rows.asSequence()
            .filter { it.status == SyncStatus.SYNCED && it.cloudFileId in hiddenIds && shown(it) }
            .mapNotNull { it.cloudFileId }
            .toSet()
    }

sealed interface HiddenRenameState {
    data object Idle : HiddenRenameState
    data object Working : HiddenRenameState
    data object Done : HiddenRenameState
    data class Failed(val message: String) : HiddenRenameState
}

data class HiddenAlbumUiState(
    val isAuthenticated: Boolean = false,
    val items: List<LocalMediaItem> = emptyList(),
    /** Cloud albums the user hid client-side, resolved from HIDDEN_ALBUM_IDS to full cards
     *  so the vault can reveal and reopen them. Empty until the album source resolves. */
    val hiddenAlbums: List<Album> = emptyList(),
    /** Device folders the user hid, resolved from HIDDEN_FOLDER_NAMES to the same cards the Albums
     *  grid draws, so the vault can reveal and reopen them. Their photos are in the vault, so the
     *  count and the cover come from what the vault recorded rather than from a device scan. */
    val hiddenFolders: List<DeviceFolder> = emptyList(),
    /** done/total of a folder being restored out of the vault, or null when none is. */
    val folderRestore: HiddenFolderProgress? = null,
    /** Individually-hidden cloud photos, resolved from HIDDEN_CLOUD_PHOTO_IDS to displayable cards
     *  so the vault can show them, open them in the viewer, and unhide them. The id set is small, so
     *  CloudPhoto (already the lean display projection, no crypto material) is safe to hold here. */
    val hiddenCloudPhotos: List<CloudPhoto> = emptyList(),
    /** The vaulted photos that still have a Drive copy, read live off the vault's own cloud-id
     *  records so the cell can draw the green cloud over them. It is the one thing separating a photo
     *  the user can get back from Drive from one whose only bytes are the vault file, which is what
     *  makes deleting it here reversible or final. */
    val backedUpUris: Set<String> = emptySet(),
    /**
     * linkIds among [hiddenCloudPhotos] whose device copy is still sitting in the phone's gallery.
     *
     * Hiding a backed-up photo once meant filtering its cloud copy and leaving the device file where
     * it was; it now moves that file into the vault. Both kinds survive an update and both stay
     * hidden here, but only the newer kind is out of reach of the phone's other gallery apps. This
     * set is what lets the screen say so instead of showing two different protections as one.
     *
     * The test is a `SYNCED` sync row against a hidden linkId: a vaulted photo's row reads `HIDDEN`,
     * and a photo with no device copy at all has no local uri to pair, so `SYNCED` names exactly the
     * one that still has its file on the device.
     */
    val looseDeviceCopyLinkIds: Set<String> = emptySet(),
    /** URIs the user has selected. Selection mode is active whenever this is non-empty. */
    val selectedUris: Set<String> = emptySet(),
    /** linkIds of individually-hidden cloud photos the user has selected. Shares the one selection
     *  mode with [selectedUris] so a mixed device + cloud selection reveals together from the dock. */
    val selectedCloudLinkIds: Set<String> = emptySet(),
    val isLoading: Boolean = false,
    val error: String? = null,
) {
    val isSelectionMode: Boolean get() = selectedUris.isNotEmpty() || selectedCloudLinkIds.isNotEmpty()
    val selectedCount: Int get() = selectedUris.size + selectedCloudLinkIds.size

    /** Every photo the grid can select: the device tiles plus the hidden cloud ones. The album and
     *  folder cards are not photos, so they stay out of it. */
    val selectableCount: Int get() = items.size + hiddenCloudPhotos.size

    /** True once the selection holds every selectable photo, so the header's control can offer to
     *  clear it instead. */
    val allSelected: Boolean get() = selectableCount > 0 && selectedCount == selectableCount
}

/**
 * A sign-out Proton forces moves the photos hidden only on this phone back into the gallery when no Hidden
 * password is set; with one they go into a password-protected zip instead. A guest is never signed out that
 * way and has a warning of its own, so the tip is for a signed-in account alone.
 */
internal fun hiddenPasswordTipDue(signedIn: Boolean, passwordSet: Boolean): Boolean = signedIn && !passwordSet

/**
 * The hidden album cards, read from the live album cache rather than a list loaded once: a delete
 * from any screen drops the album's cache row, and [refresh] (the network listing) prunes the rows
 * of albums deleted on another device, so a deleted album leaves the Hidden page at once. A failed
 * refresh keeps the cached cards.
 */
internal fun hiddenAlbumCards(
    cachedAlbums: Flow<List<Album>>,
    hiddenIds: Flow<Set<String>>,
    refresh: suspend () -> Unit,
): Flow<List<Album>> = channelFlow {
    launch {
        try {
            refresh()
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
        }
    }
    combine(cachedAlbums, hiddenIds) { albums, ids -> albums.filter { it.linkId in ids } }
        .collect { send(it) }
}

@HiltViewModel
class HiddenAlbumViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountManager: AccountManager,
    private val localMediaRepo: LocalMediaRepository,
    private val hiddenVaultJournal: HiddenVaultJournal,
    private val hiddenVaultRestorer: HiddenVaultRestorer,
    private val driveRepo: DrivePhotoRepository,
    private val syncStateSnapshot: SyncStateSnapshot,
    private val getGalleryItems: GetGalleryItemsUseCase,
    private val networkObserver: eu.akoos.photos.util.NetworkObserver,
    vaultPasswordStore: VaultPasswordStore,
    private val vaultDriveCopies: eu.akoos.photos.data.hidden.HiddenVaultDriveCopies,
    private val favoriteWriter: FavoriteWriter,
    private val hiddenVaultEditor: eu.akoos.photos.data.hidden.HiddenVaultEditor,
    private val hiddenCloudCarry: eu.akoos.photos.data.hidden.HiddenCloudCarry,
    private val cloudTrashService: eu.akoos.photos.data.repository.drive.CloudTrashService,
    private val galleryDownloads: eu.akoos.photos.presentation.common.GalleryDownloads,
    private val offlineStore: eu.akoos.photos.data.offline.OfflineStorageManager,
    private val deletePhoto: eu.akoos.photos.domain.usecase.DeletePhotoUseCase,
    private val invalidateStrippedLocations: eu.akoos.photos.domain.usecase.InvalidateStrippedLocationsUseCase,
) : ViewModel() {

    private val _uiState = MutableStateFlow(HiddenAlbumUiState())
    val uiState: StateFlow<HiddenAlbumUiState> = _uiState.asStateFlow()

    /** The device-side favourite set, which a vaulted photo's heart lives in; a Drive photo's is its tag. */
    val favoriteIds: StateFlow<Set<String>> =
        favoriteWriter.favoriteIds.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _favoriteState = MutableStateFlow<FavoriteActionState>(FavoriteActionState.Idle)
    val favoriteState: StateFlow<FavoriteActionState> = _favoriteState.asStateFlow()

    /** The Drive photos kept on this phone for offline viewing; the Offline row turns on the selection's state in it. */
    val offlinePinIds: StateFlow<Set<String>> = context.settingsDataStore.data
        .map { it[SettingsKeys.OFFLINE_PIN_IDS].orEmpty() }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    private val _renameState = MutableStateFlow<HiddenRenameState>(HiddenRenameState.Idle)
    val renameState: StateFlow<HiddenRenameState> = _renameState.asStateFlow()

    /** A line for the snackbar once a selection action settles. */
    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages.asSharedFlow()

    /** Whether the screen suggests setting a Hidden password, per [hiddenPasswordTipDue]. False until both
     *  answers are in, so the line never flashes up before a set password has been read. */
    val passwordTipDue: StateFlow<Boolean> = combine(
        accountManager.getPrimaryUserId().map { it != null },
        vaultPasswordStore.observeIsSet(),
    ) { signedIn, passwordSet -> hiddenPasswordTipDue(signedIn, passwordSet) }
        .distinctUntilChanged()
        .catch { emit(false) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Tracks the active DataStore observer so a re-authentication (rare but possible
     *  if the user fails biometrics then retries) cancels the previous collector before
     *  a second one starts — avoids two parallel resolvers racing into [_uiState]. */
    private var observeJob: Job? = null

    /** Twin of [observeJob] for the hidden cloud-album resolver, cancelled together on [lock]. */
    private var albumsJob: Job? = null

    /** Twin of [albumsJob] for the individually-hidden cloud-photo resolver, cancelled on [lock]. */
    private var cloudPhotosJob: Job? = null
    private var looseCopiesJob: Job? = null

    /** Twin of [albumsJob] for the hidden device-folder resolver, cancelled on [lock]. */
    private var foldersJob: Job? = null

    /** The running folder restore, so a second tap on the same card cannot start a parallel one. */
    private var folderRestoreJob: Job? = null

    /** Raised by [cancelFolderRestore] and polled between photos. A flag rather than a job cancel,
     *  so the restore stops at a photo boundary and still clears the folder when it emptied. */
    private val stopFolderRestore = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Cached primary userId for the on-demand thumbnail-decrypt requests, kept fresh from the account flow. */
    @Volatile private var primaryUserId: UserId? = null

    init {
        accountManager.getPrimaryUserId().onEach { primaryUserId = it }.launchIn(viewModelScope)
    }

    fun onAuthenticationSuccess() {
        _uiState.value = _uiState.value.copy(isAuthenticated = true)
        observeHiddenPhotos()
        observeHiddenAlbums()
        observeHiddenCloudPhotos()
        observeLooseDeviceCopies()
        observeHiddenFolders()
    }

    fun onAuthenticationFailed() {
        _uiState.value = _uiState.value.copy(isAuthenticated = false)
    }

    /**
     * Drop the authenticated state and stop observing the hidden set. The authenticated
     * flag lives here (not in composable state), so it would otherwise survive the screen
     * going to the background and back — leaving the vault open without a fresh unlock.
     * Callers invoke this when the screen leaves the foreground so returning to it requires
     * re-authentication. Items are cleared too so no decoded hidden content lingers in state.
     */
    fun lock() {
        observeJob?.cancel()
        observeJob = null
        albumsJob?.cancel()
        albumsJob = null
        cloudPhotosJob?.cancel()
        cloudPhotosJob = null
        looseCopiesJob?.cancel()
        looseCopiesJob = null
        foldersJob?.cancel()
        foldersJob = null
        _uiState.value = _uiState.value.copy(
            isAuthenticated = false,
            items = emptyList(),
            hiddenAlbums = emptyList(),
            hiddenFolders = emptyList(),
            hiddenCloudPhotos = emptyList(),
            looseDeviceCopyLinkIds = emptySet(),
            selectedUris = emptySet(),
            selectedCloudLinkIds = emptySet(),
        )
    }

    /**
     * Reactive observation of the hidden set. Every edit to [SettingsKeys.HIDDEN_PHOTO_URIS]
     * or [SettingsKeys.HIDDEN_URI_CLOUD_ID_MAP] — whether from this VM's [unhidePhoto],
     * or from another VM (e.g. PhotoViewerViewModel's renameLocal which
     * swaps the URI in the set when a hidden file is renamed) — re-runs the resolution
     * pipeline and pushes a fresh list into [_uiState]. Kills the "stale until close +
     * re-open" symptom on rename / add / remove.
     *
     * [collectLatest] cancels an in-flight queryByUri batch if a new emission lands
     * mid-resolution, so the StateFlow can't be overwritten by a slower previous run.
     */
    private fun observeHiddenPhotos() {
        observeJob?.cancel()
        _uiState.value = _uiState.value.copy(isLoading = true)
        observeJob = viewModelScope.launch {
            // Repair whatever an interrupted hide left behind before the first read resolves, so a
            // photo whose delete landed but whose record did not shows up here instead of sitting
            // invisible until sign-out takes it. Runs once per process and writes through the same
            // preferences the observer below collects, so any change it makes re-emits on its own.
            hiddenVaultJournal.reconcile()
            // The photos hidden on their own. One vaulted along with its whole folder is reached
            // inside that folder's card below, so listing it here too would put the same photo on the
            // screen twice; [HiddenFolderRecords.looseVaultedUris] is the one rule that splits them.
            val urisFlow = context.settingsDataStore.data
                .map { prefs ->
                    HiddenFolderRecords.looseVaultedUris(
                        vaultedUris = prefs[SettingsKeys.HIDDEN_PHOTO_URIS] ?: emptySet(),
                        sourceFolderEntries = prefs[SettingsKeys.HIDDEN_URI_SOURCE_FOLDER_MAP] ?: emptySet(),
                        hiddenFolderNames = prefs[SettingsKeys.HIDDEN_FOLDER_NAMES] ?: emptySet(),
                    )
                }
                .distinctUntilChanged()
            val backedUpFlow = vaultDriveCopies.observeConfirmedUris()
            combine(urisFlow, backedUpFlow) { uris, backedUp -> uris to backedUp }
                .catch { e ->
                    val friendly = friendlyNetworkError(e, networkObserver.isOnline.value, context)
                    _uiState.value = _uiState.value.copy(
                        error = friendly ?: sanitizeErrorMessage(e.message),
                        isLoading = false,
                    )
                }
                .collectLatest { (hiddenUris, backedUpUris) ->
                    // The vault file lives under a private UUID name, so queryByUri reports that
                    // code as the display name. Surface the original filename recorded at hide
                    // time instead, when one is present.
                    val nameMap = context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_URI_ORIGINAL_NAME_MAP] ?: emptySet()
                    // Newest first, matching the hidden cloud photos this same grid shows beside these
                    // (PhotoStreamService.observePhotosByLinkIds orders on captureTime descending), so
                    // one screen does not run on two orders. The stored set has no order of its own.
                    // The sort is stable, so a vault entry old enough to record no capture time keeps a
                    // fixed place instead of moving between reads.
                    val items = hiddenUris.mapNotNull { uri ->
                        localMediaRepo.queryByUri(uri)?.let { item ->
                            val original = nameMap.firstOrNull { it.startsWith("$uri|") }?.substringAfter('|')
                            if (!original.isNullOrBlank()) item.copy(displayName = original) else item
                        }
                    }.sortedByDescending { it.dateTaken }
                    _uiState.value = _uiState.value.copy(
                        items = items,
                        backedUpUris = backedUpUris,
                        isLoading = false,
                    )
                }
        }
    }

    /** The network album listing, which rewrites the album cache the Hidden cards are read from. */
    private suspend fun refreshAlbumCache() {
        if (!networkObserver.isOnline.value) return
        val userId = accountManager.getPrimaryUserId().first() ?: return
        driveRepo.loadAlbums(userId)
    }

    /**
     * Resolve the hidden cloud-album ids into full [Album] cards and keep the list live, per
     * [hiddenAlbumCards]: unhiding an album or deleting it anywhere drops its card without a reload.
     */
    private fun observeHiddenAlbums() {
        albumsJob?.cancel()
        albumsJob = viewModelScope.launch {
            val hiddenIdsFlow = context.settingsDataStore.data
                .map { it[SettingsKeys.HIDDEN_ALBUM_IDS] ?: emptySet() }
                .distinctUntilChanged()
            hiddenAlbumCards(driveRepo.observeAlbumsCached(), hiddenIdsFlow, ::refreshAlbumCache)
                .catch { emit(emptyList()) }
                .collect { hidden ->
                    _uiState.value = _uiState.value.copy(hiddenAlbums = hidden)
                }
        }
    }

    /**
     * Resolve the individually-hidden cloud-photo ids into displayable [CloudPhoto] cards and keep
     * the list live. The id set (HIDDEN_CLOUD_PHOTO_IDS) is small, so the full-entity
     * observePhotosByLinkIds read is acceptable here; its toDomain drops the encrypted material, so
     * only the lean display projection lands in state. An empty set short-circuits without a query,
     * and [collectLatest] cancels the inner observation when the set changes so a slower previous run
     * can't overwrite the list. Unhiding a photo (its id leaves the set) drops its cell on the next
     * emission.
     */
    /**
     * Track which hidden cloud photos still have their device file on the phone.
     *
     * Runs off the same hidden-id set the cards are drawn from, joined against the sync rows, so the
     * answer changes the moment either does: revealing a photo drops it, and vaulting its file flips
     * its row off `SYNCED` and drops it too. Reads the lean sync rows the app already observes rather
     * than touching MediaStore, so it costs nothing on a large library.
     */
    private fun observeLooseDeviceCopies() {
        looseCopiesJob?.cancel()
        looseCopiesJob = viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first() ?: return@launch
            val hiddenIds = context.settingsDataStore.data
                .map { it[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS] ?: emptySet() }
                .distinctUntilChanged()
            combine(hiddenIds, syncStateSnapshot.observe(userId), getGalleryItems.linkSides(userId)) { ids, sync, sides ->
                looseDeviceCopies(ids, sync.rows, sides)
            }
                .flowOn(Dispatchers.Default)
                .distinctUntilChanged()
                .catch { emit(emptySet()) }
                .collect { loose -> _uiState.update { it.copy(looseDeviceCopyLinkIds = loose) } }
        }
    }

    private fun observeHiddenCloudPhotos() {
        cloudPhotosJob?.cancel()
        cloudPhotosJob = viewModelScope.launch {
            context.settingsDataStore.data
                .map { it[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS] ?: emptySet() }
                .distinctUntilChanged()
                .collectLatest { ids ->
                    if (ids.isEmpty()) {
                        _uiState.value = _uiState.value.copy(hiddenCloudPhotos = emptyList())
                    } else {
                        driveRepo.observePhotosByLinkIds(ids.toList())
                            .catch { emit(emptyList()) }
                            .collect { photos ->
                                _uiState.value = _uiState.value.copy(hiddenCloudPhotos = photos)
                            }
                    }
                }
        }
    }

    /**
     * Resolve the hidden device-folder names into cards and keep the list live.
     *
     * Both the list and every count on it come from the vault's own records: the stored names say
     * which folders are hidden, and the `"vaultUri|sourceFolder"` records say what the vault holds for
     * each. A device scan cannot answer either question — a folder the vault holds entirely leaves no
     * MediaStore row carrying its bucket name, and a row that IS still there after a hide belongs to a
     * photo that was never hidden.
     *
     * An empty name set short-circuits: nothing is hidden in the common case, and there is no work to
     * do for it.
     */
    private fun observeHiddenFolders() {
        foldersJob?.cancel()
        foldersJob = viewModelScope.launch {
            context.settingsDataStore.data
                .map { prefs ->
                    val names = prefs[SettingsKeys.HIDDEN_FOLDER_NAMES] ?: emptySet()
                    if (names.isEmpty()) emptyList() else DeviceFolderCards.hidden(
                        hiddenNames = names,
                        vaultedByFolder = HiddenFolderRecords.vaultedByBucket(
                            sourceFolderEntries = prefs[SettingsKeys.HIDDEN_URI_SOURCE_FOLDER_MAP] ?: emptySet(),
                            vaultedUris = prefs[SettingsKeys.HIDDEN_PHOTO_URIS] ?: emptySet(),
                        ),
                    )
                }
                .distinctUntilChanged()
                .catch { emit(emptyList()) }
                .collect { folders ->
                    _uiState.value = _uiState.value.copy(hiddenFolders = folders)
                }
        }
    }

    /**
     * Reveal a hidden device folder: every photo the vault holds for it returns to the device, then
     * its name leaves [SettingsKeys.HIDDEN_FOLDER_NAMES] and its card returns to the Albums grid.
     *
     * A folder can hold thousands, so the work reports progress and [cancelFolderRestore] stops it.
     * A stopped restore leaves the photos it already returned on the device and the rest in the
     * vault, with the folder still listed here so they can be reached again.
     */
    fun unhideFolder(folderName: String) {
        if (folderRestoreJob?.isActive == true) return
        stopFolderRestore.set(false)
        folderRestoreJob = viewModelScope.launch {
            try {
                val failed = hiddenVaultRestorer.restoreFolder(
                    bucketName = folderName,
                    onProgress = { done, total ->
                        _uiState.value = _uiState.value.copy(
                            folderRestore = HiddenFolderProgress(done, total, restoring = true),
                        )
                    },
                    shouldStop = { stopFolderRestore.get() },
                )
                if (failed > 0) {
                    _uiState.value = _uiState.value.copy(
                        error = context.resources.getQuantityString(
                            R.plurals.hidden_restore_failed_some, failed, failed,
                        ),
                    )
                }
            } finally {
                _uiState.value = _uiState.value.copy(folderRestore = null)
            }
        }
    }

    /** Stop a folder restore between photos. Cooperative: the file in transit finishes returning to
     *  the device rather than being interrupted half-written. */
    fun cancelFolderRestore() {
        stopFolderRestore.set(true)
    }

    /**
     * Reveal a hidden cloud album by dropping its linkId from [SettingsKeys.HIDDEN_ALBUM_IDS]. The
     * combine in [observeHiddenAlbums] re-emits on the edit, so the card leaves this section and the
     * album's photos return to the rest of the app. Mirrors [unhidePhoto]'s DataStore edit.
     */
    fun unhideAlbum(linkId: String) {
        viewModelScope.launch {
            HiddenCloudPhotos.revealAlbums(context, listOf(linkId))
        }
    }

    /**
     * Return one vaulted photo to the device. [HiddenVaultRestorer] owns the whole round trip — the
     * recorded name, folder and cloud pairing — so a photo revealed from here, from the folder screen
     * or by an undo comes back the same way.
     *
     * The in-memory display name is passed as a fallback for a vault entry old enough to have
     * recorded none; without it the private code the file is stored under would land on the device.
     *
     * No explicit reload: the restorer's DataStore edit re-emits into [observeHiddenPhotos], which
     * re-resolves the grid from the persisted set. A photo that could not be written back stays in
     * the vault with everything it owns, so the only thing left to do is say so.
     */
    fun unhidePhoto(uri: String) {
        viewModelScope.launch {
            val restored = hiddenVaultRestorer.restorePhoto(
                uri,
                fallbackDisplayName = _uiState.value.items.firstOrNull { it.uri == uri }?.displayName,
            )
            if (!restored) {
                _uiState.value = _uiState.value.copy(error = context.getString(R.string.hidden_restore_failed))
            }
        }
    }

    /** Reveal a client-side-hidden cloud photo by dropping its linkId from HIDDEN_CLOUD_PHOTO_IDS, so
     *  it returns to every listing. Nothing on Drive changes. The reveal screen calls this. */
    fun unhideCloudPhoto(linkId: String) {
        viewModelScope.launch {
            HiddenCloudPhotos.reveal(context, listOf(linkId))
        }
    }

    /** Enqueue an on-demand thumbnail decrypt for a hidden cloud cell; deduped by linkId, no-op until
     *  primaryUserId lands. Mirrors the gallery/offline lazy-thumbnail path, so nothing decrypts up front. */
    fun requestCloudThumbnailDecrypt(linkId: String) {
        val userId = primaryUserId ?: return
        driveRepo.requestThumbnailDecrypt(userId, linkId)
    }

    /** Cancel any in-flight decrypt for [linkId] when its hidden cloud cell scrolls off-screen. */
    fun cancelCloudThumbnailDecrypt(linkId: String) {
        driveRepo.cancelThumbnailDecrypt(linkId)
    }

    fun clearError() {
        _uiState.value = _uiState.value.copy(error = null)
    }

    fun toggleSelection(uri: String) {
        val current = _uiState.value.selectedUris
        _uiState.value = _uiState.value.copy(
            selectedUris = if (uri in current) current - uri else current + uri,
        )
    }

    /** Toggle a hidden cloud photo in the shared selection (tap in selection mode). */
    fun toggleCloudSelection(linkId: String) {
        val current = _uiState.value.selectedCloudLinkIds
        _uiState.value = _uiState.value.copy(
            selectedCloudLinkIds = if (linkId in current) current - linkId else current + linkId,
        )
    }

    /** Replace the whole selection from the drag-select sweep, which sets the swept range each frame.
     *  The grid mixes device tiles (keyed by uri) and hidden cloud tiles (keyed by
     *  [HIDDEN_CLOUD_SELECTION_PREFIX] + linkId), so split the swept keys back into the two sets. */
    fun setSelectionFromKeys(keys: Set<String>) {
        val cloud = mutableSetOf<String>()
        val device = mutableSetOf<String>()
        for (key in keys) {
            if (key.startsWith(HIDDEN_CLOUD_SELECTION_PREFIX)) cloud += key.removePrefix(HIDDEN_CLOUD_SELECTION_PREFIX)
            else device += key
        }
        _uiState.value = _uiState.value.copy(selectedUris = device, selectedCloudLinkIds = cloud)
    }

    fun clearSelection() {
        _uiState.value = _uiState.value.copy(selectedUris = emptySet(), selectedCloudLinkIds = emptySet())
    }

    /**
     * Puts the selected photos into the state [favoriteTurnsOn] picks, as every other selection does. The
     * selection stays, so the button flipping is the confirmation. The hidden Drive photos are a one-shot
     * resolve, so the tags the write settled are restated here for the next press to read.
     */
    fun toggleFavorite(items: List<GalleryItem>) {
        if (items.isEmpty() || _favoriteState.value !is FavoriteActionState.Idle) return
        val turnOn = favoriteTurnsOn(items, favoriteIds.value)
        viewModelScope.launch {
            _favoriteState.value = FavoriteActionState.Working(0, items.size)
            val settledIds = HashSet<String>(items.size)
            val outcome = try {
                favoriteWriter.write(
                    items = items,
                    favorite = turnOn,
                    onProgress = { done -> _favoriteState.value = FavoriteActionState.Working(done, items.size) },
                    onSettled = { settledIds += it.stableId },
                )
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                null
            } finally {
                if (settledIds.isNotEmpty()) {
                    _uiState.update { state ->
                        state.copy(
                            hiddenCloudPhotos = state.hiddenCloudPhotos.map { photo ->
                                (withFavoriteSettled(GalleryItem.CloudOnly(photo), settledIds, turnOn) as GalleryItem.CloudOnly).cloud
                            },
                        )
                    }
                }
                _favoriteState.value = FavoriteActionState.Idle
            } ?: return@launch
            outcome.message()?.let { message -> _uiState.update { it.copy(error = message.resolve(context)) } }
        }
    }

    /** Select every photo the grid lists, across both groups, or clear the selection when it already
     *  holds them all. The same one control the other grids put in their selection header. */
    fun toggleSelectAll() {
        val state = _uiState.value
        _uiState.value = if (state.allSelected) {
            state.copy(selectedUris = emptySet(), selectedCloudLinkIds = emptySet())
        } else {
            state.copy(
                selectedUris = state.items.map { it.uri }.toSet(),
                selectedCloudLinkIds = state.hiddenCloudPhotos.map { it.linkId }.toSet(),
            )
        }
    }

    /**
     * Unhide every selected photo (device vault copies + individually-hidden cloud photos), then drop
     * the selection. Each per-photo path ([unhidePhoto] / [unhideCloudPhoto]) is idempotent on its
     * hidden set, so a photo already removed mid-loop is a no-op. The observer re-resolves the grid
     * from the persisted sets as each removal lands.
     */
    fun unhideSelected() {
        val state = _uiState.value
        val uris = state.selectedUris
        val cloudLinkIds = state.selectedCloudLinkIds
        if (uris.isEmpty() && cloudLinkIds.isEmpty()) return
        uris.forEach { unhidePhoto(it) }
        cloudLinkIds.forEach { unhideCloudPhoto(it) }
        clearSelection()
    }

    /**
     * Destroy every selected vault photo, bytes and records together.
     *
     * The hide removed the device original, so the vault copy is the whole photo and this cannot be
     * undone — which is why the screen confirms first. [HiddenVaultRestorer.deletePhoto] is the one
     * deleter, shared with the viewer, so a photo destroyed from here leaves exactly as little
     * behind as one destroyed a page at a time.
     *
     * Only the device half of the selection is touched: a hidden cloud photo is a filter over a file
     * that is still on Drive, so nothing here would be deleting it. The selection is dropped up
     * front so the grid stops offering actions on photos already on their way out, and a photo that
     * would not go says so with a count.
     */
    /**
     * Renames one hidden photo, keeping it hidden either way: "Rename original" renames it where it is,
     * "Save as copy" makes a second hidden photo, in the vault for a vaulted one and on Drive for a Drive
     * one, hidden by link or in the same hidden album as the original is.
     */
    fun rename(item: GalleryItem, newName: String, replaceOriginal: Boolean) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            _renameState.value = HiddenRenameState.Failed(context.getString(R.string.viewer_name_empty))
            return
        }
        viewModelScope.launch {
            _renameState.value = HiddenRenameState.Working
            val result = runCatching {
                when (item) {
                    is GalleryItem.LocalOnly -> {
                        val renamed =
                            if (replaceOriginal) hiddenVaultEditor.rename(item.local.uri, trimmed)
                            else hiddenVaultEditor.copy(item.local.uri, trimmed)
                        renamed ?: error(
                            context.getString(
                                if (replaceOriginal) R.string.viewer_rename_name_taken else R.string.viewer_rename_failed,
                            ),
                        )
                    }
                    is GalleryItem.CloudOnly -> {
                        val userId = accountManager.getPrimaryUserId().first()
                            ?: error(context.getString(R.string.viewer_not_signed_in))
                        if (replaceOriginal) {
                            cloudTrashService.renameCloudPhoto(userId, item.cloud, trimmed)
                        } else {
                            copyHidden(userId, item.cloud, trimmed)
                        }
                    }
                    is GalleryItem.Synced -> {
                        if (replaceOriginal) error(context.getString(R.string.viewer_rename_failed))
                        val userId = accountManager.getPrimaryUserId().first()
                            ?: error(context.getString(R.string.viewer_not_signed_in))
                        copyHidden(userId, item.cloud, trimmed)
                    }
                }
            }
            _renameState.value = result.fold(
                onSuccess = { clearSelection(); HiddenRenameState.Done },
                onFailure = { e ->
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    if (e is eu.akoos.photos.data.hidden.CopyNotHiddenException) HiddenRenameState.Failed(e.message.orEmpty())
                    else HiddenRenameState.Failed(e.message?.let(::sanitizeErrorMessage) ?: context.getString(R.string.viewer_rename_failed))
                },
            )
        }
    }

    private suspend fun copyHidden(userId: UserId, photo: CloudPhoto, name: String) {
        val copy = driveRepo.copyCloudPhotoAs(userId, photo, name)
        hiddenCloudCarry.carryToCopy(photo.linkId, copy, { driveRepo.deleteFiles(userId, listOf(it)) }) { albumId ->
            copy in driveRepo.addPhotosToAlbum(userId, albumId, listOf(copy)).succeededLinkIds
        }
    }

    fun resetRenameState() {
        _renameState.value = HiddenRenameState.Idle
    }

    /**
     * Keeps the selected Drive photos on this phone for offline viewing, or lets them go once every one
     * of them is kept already. The offline copy is the app's own, and the Offline page lists only what
     * the timeline shows, so a hidden photo stays out of it.
     */
    fun toggleOffline(photos: List<CloudPhoto>) {
        if (photos.isEmpty()) return
        val pinned = offlinePinIds.value
        viewModelScope.launch {
            if (photos.all { it.linkId in pinned }) {
                val linkIds = photos.map { it.linkId }.toSet()
                context.settingsDataStore.edit { prefs ->
                    prefs[SettingsKeys.OFFLINE_PIN_IDS] = prefs[SettingsKeys.OFFLINE_PIN_IDS].orEmpty() - linkIds
                }
                linkIds.forEach { offlineStore.delete(it) }
                _messages.tryEmit(context.getString(R.string.offline_removed))
            } else {
                galleryDownloads.pinOffline(photos.filter { it.linkId !in pinned })
                _messages.tryEmit(context.getString(R.string.download_started_background))
            }
            clearSelection()
        }
    }

    /** Saves the selected Drive photos to the device, as the viewer's Save to device does. */
    fun saveToDevice(photos: List<CloudPhoto>) {
        if (photos.isEmpty()) return
        val batch = galleryDownloads.saveToDevice(photos.map { GalleryItem.CloudOnly(it) })
        clearSelection()
        viewModelScope.launch {
            val reason = when (val outcome = batch.await()) {
                is eu.akoos.photos.presentation.common.GalleryDownloads.Outcome.Finished ->
                    if (outcome.progress.failed > 0) context.getString(R.string.viewer_unknown_error) else null
                is eu.akoos.photos.presentation.common.GalleryDownloads.Outcome.Failed ->
                    outcome.reason?.takeIf { it.isNotBlank() }?.let(::sanitizeErrorMessage)
                        ?: context.getString(R.string.viewer_unknown_error)
                eu.akoos.photos.presentation.common.GalleryDownloads.Outcome.NotSignedIn, null -> null
            }
            reason?.let { _messages.tryEmit(context.getString(R.string.viewer_save_to_device_failed, it)) }
        }
    }

    /** Strips the chosen metadata from the selected vaulted photos; the vault seals each file back. */
    fun stripVaulted(uris: List<String>, config: eu.akoos.photos.util.MetadataStripConfig) {
        if (uris.isEmpty() || config.isNoOp) return
        clearSelection()
        viewModelScope.launch {
            val stripped = mutableListOf<String>()
            val failed = withContext(Dispatchers.IO) {
                uris.count { uri ->
                    when (eu.akoos.photos.util.ExifHelper.stripFieldsInPlace(context, uri, config)) {
                        is eu.akoos.photos.util.StripResult.Stripped -> { stripped += uri; false }
                        else -> true
                    }
                }
            }
            invalidateStrippedLocations(config, stripped)
            _messages.tryEmit(
                if (failed > 0) context.getString(R.string.gallery_stripped_with_skipped, stripped.size, failed)
                else context.getString(R.string.gallery_stripped_metadata, stripped.size),
            )
        }
    }

    /**
     * Moves the selected Drive photos to the Drive trash, as a delete does anywhere else. Their links stay in
     * the hidden set, so a photo restored from the trash comes back hidden.
     */
    fun trashCloud(photos: List<CloudPhoto>) {
        if (photos.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first()
            val result = deletePhoto(
                userId, photos.map { GalleryItem.CloudOnly(it) }, freeUpSpace = false, deleteFromCloud = true,
            )
            if (result is eu.akoos.photos.domain.usecase.DeletePhotoUseCase.Result.CloudDeleteFailed) {
                _messages.tryEmit(context.getString(R.string.viewer_delete_drive_failed))
            }
        }
    }

    fun deleteSelectedVaulted() {
        val uris = _uiState.value.selectedUris
        if (uris.isEmpty()) return
        clearSelection()
        viewModelScope.launch {
            var failed = 0
            uris.forEach { uri ->
                val gone = try {
                    hiddenVaultRestorer.deletePhoto(uri)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    false
                }
                if (!gone) failed++
            }
            if (failed > 0) {
                _uiState.value = _uiState.value.copy(
                    error = context.resources.getQuantityString(
                        R.plurals.hidden_delete_failed_some, failed, failed,
                    ),
                )
            }
        }
    }
}
