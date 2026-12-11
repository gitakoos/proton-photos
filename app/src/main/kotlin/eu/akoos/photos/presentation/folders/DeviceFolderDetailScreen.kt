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

package eu.akoos.photos.presentation.folders

import eu.akoos.photos.presentation.common.snackbarObstacle
import eu.akoos.photos.presentation.common.snackbarAboveBars
import android.app.Activity
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.ui.unit.Dp
import eu.akoos.photos.presentation.common.GlassBackdrop
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.PhotoAlbum
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.akoos.photos.presentation.common.ScrollScrubber
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import kotlinx.coroutines.launch
import eu.akoos.photos.R
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.presentation.albums.AlbumPhotoGrouping
import eu.akoos.photos.presentation.albums.AlbumRenameInput
import eu.akoos.photos.presentation.common.rememberAddLabelsAction
import eu.akoos.photos.presentation.common.AddToAlbumMessage
import eu.akoos.photos.presentation.common.ConfirmSheet
import eu.akoos.photos.presentation.common.EditFieldSheet
import eu.akoos.photos.presentation.common.addToAlbumMessage
import eu.akoos.photos.presentation.common.alreadyInAlbumText
import eu.akoos.photos.presentation.common.HideConfirmSheet
import eu.akoos.photos.presentation.albums.components.StickyAlbumHeader
import eu.akoos.photos.presentation.albums.components.rememberHeroScrolledAway
import eu.akoos.photos.presentation.common.IconBubble
import eu.akoos.photos.presentation.common.PrimarySlot
import eu.akoos.photos.presentation.albums.AlbumPhotoSortMode
import eu.akoos.photos.presentation.common.ReturnToViewerPhoto
import eu.akoos.photos.presentation.common.SecureScreenEffect
import eu.akoos.photos.presentation.common.SelectionAction
import eu.akoos.photos.presentation.common.SelectionDrawer
import eu.akoos.photos.presentation.common.favoriteSelectionAction
import eu.akoos.photos.presentation.common.favoriteTurnsOn
import eu.akoos.photos.presentation.common.anyMetadataEditable
import eu.akoos.photos.presentation.common.photoDateSections
import eu.akoos.photos.presentation.common.photoVideoCountText
import eu.akoos.photos.presentation.common.rememberGroupingPinchModifier
import eu.akoos.photos.presentation.gallery.rememberStoreThumbnailUrl
import eu.akoos.photos.presentation.gallery.MetadataStripPickerDialog
import eu.akoos.photos.presentation.gallery.MoveToFolderHost
import eu.akoos.photos.presentation.gallery.PhotoCell
import eu.akoos.photos.presentation.gallery.ScrollDateLabel
import eu.akoos.photos.presentation.gallery.TimelineGrouping
import eu.akoos.photos.presentation.gallery.TimelineScrubber
import eu.akoos.photos.presentation.gallery.selectAllCountFor
import eu.akoos.photos.presentation.gallery.selectionGridBottomPadding
import eu.akoos.photos.presentation.lock.LocalAppLock
import eu.akoos.photos.presentation.lock.runWhenOpen
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import kotlinx.coroutines.flow.map
import eu.akoos.photos.presentation.viewer.ManagePublicLinkSheet
import eu.akoos.photos.presentation.viewer.PhotoShareSheet
import eu.akoos.photos.presentation.gallery.photoCellInputsFor
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PrivacyTip
import eu.akoos.photos.presentation.common.MultiStripState
import eu.akoos.photos.presentation.theme.Bg0
import eu.akoos.photos.presentation.theme.ErrorColor
import eu.akoos.photos.presentation.theme.FgMute
import eu.akoos.photos.presentation.theme.FgPrimary
import eu.akoos.photos.presentation.theme.PillBg
import eu.akoos.photos.presentation.theme.PillBgOpaque
import eu.akoos.photos.presentation.theme.PillBorder
import eu.akoos.photos.util.copySensitiveText

/**
 * Browse one device folder's photos and upload selected ones to Drive. Long-press to enter
 * selection mode (uri-keyed); the floating bar's cloud button forces every selected local photo
 * to back up. The per-cell sync badge is rendered by [PhotoCell] and reflects live sync state, so
 * a photo flips to the green-cloud badge once its upload lands.
 */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
fun DeviceFolderDetailScreen(
    bucketName: String,
    onPhotoClick: (items: List<GalleryItem>, index: Int) -> Unit,
    /** Opens the date + place editor for the current selection, matching the timeline's entry. */
    onEditMetadata: (items: List<GalleryItem>) -> Unit = {},
    /** Opens the same viewer on the folder's first photo with its slideshow already running. */
    onSlideshowClick: (List<GalleryItem>) -> Unit = {},
    /** An action the Albums grid asked for on this folder, carried out once its photos are in hand.
     *  Null on a plain open. */
    openAction: DeviceFolderOpenAction? = null,
    /** Hands [openAction] back the moment it runs, so it lands exactly once. */
    onOpenActionConsumed: () -> Unit = {},
    /** True where the vault's card for the folder opened this screen rather than the Albums grid's.
     *  The two cards hold disjoint photos, so this is what says which of them is being looked at. */
    fromVault: Boolean = false,
    onBack: () -> Unit,
    viewModel: DeviceFolderDetailViewModel = hiltViewModel(),
) {
    LaunchedEffect(bucketName, fromVault) { viewModel.load(bucketName, fromVault) }

    // Reached from the vault, this screen's thumbnails are hidden photos, so it keeps itself out of
    // screenshots and the recent-apps preview exactly as the vault grid does. The Albums grid's copy
    // of the same folder holds photos that are on the device in plain sight, and stays capturable.
    if (fromVault) SecureScreenEffect()

    val items by viewModel.items.collectAsStateWithLifecycle()
    // The name shown follows a rename made on this screen; the one opened with until the folder loads.
    val folderName = viewModel.folderName.collectAsStateWithLifecycle().value.ifEmpty { bucketName }
    val selectedUris by viewModel.selectedUris.collectAsStateWithLifecycle()
    // The folder's vaulted photos. They sit in the grid with the rest, but nothing that needs a device
    // file is offered on them: they are revealed instead.
    val vaultedUris by viewModel.vaultedUris.collectAsStateWithLifecycle()
    val pairedVaultUris by viewModel.pairedVaultUris.collectAsStateWithLifecycle()
    val offlinePinIds by viewModel.offlinePinIds.collectAsStateWithLifecycle()
    val favoriteIds by viewModel.favoriteIds.collectAsStateWithLifecycle()
    val backupProgress by viewModel.backupProgress.collectAsStateWithLifecycle()
    val folderVault by viewModel.folderVault.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val gridState = rememberLazyGridState()
    val showScrollTop by remember { derivedStateOf { gridState.firstVisibleItemIndex > 4 } }
    val folderCtx = androidx.compose.ui.platform.LocalContext.current
    // Opt-in floating day pill while the grid scrolls; default off. Shares the scrubber's date mapping.
    val showScrollDate by remember {
        folderCtx.settingsDataStore.data.map { it[SettingsKeys.SHOW_SCROLL_DATE] ?: false }
    }.collectAsState(initial = false)
    // Yields the pill while the scrubber bubble is being dragged so the two don't overlap.
    var scrubberDragging by remember { mutableStateOf(false) }
    val scrubberTopInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + 56.dp

    val isSelectionMode = selectedUris.isNotEmpty()
    // Leaving mid-hide would clear this ViewModel and cancel the copy loop outright, skipping the
    // journal and the delete of the originals it had already copied: the very step the stop is a
    // polled flag rather than a job cancel to protect. Back therefore raises that same flag, which
    // ends the loop within a photo and lets the next press through.
    BackHandler(enabled = folderVault != null) { viewModel.cancelFolderVault() }
    // In selection mode the back button cancels the selection instead of leaving the screen , 
    // mirrors the gallery and album-detail behaviour. Registered after the stop above, so a press
    // while both apply clears the selection first (back dispatch runs handlers in reverse order).
    BackHandler(enabled = isSelectionMode) { viewModel.clearSelection() }

    var showFolderOverflow by remember { mutableStateOf(false) }
    val folderActionsSheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val isMirroredAsAlbum by viewModel.isMirroredAsAlbum.collectAsStateWithLifecycle()
    val isExcludedFromBackup by viewModel.isExcludedFromBackup.collectAsStateWithLifecycle()
    val isHiddenFromTimeline by viewModel.isHiddenFromTimeline.collectAsStateWithLifecycle()
    val isHiddenCard by viewModel.isHiddenCard.collectAsStateWithLifecycle()
    val isSignedIn by viewModel.isSignedIn.collectAsStateWithLifecycle()
    // Which direction the drawer's sort entries tick. The ViewModel reads the same preference for
    // the order itself, so this only has to say which one is active.
    val sortMode by viewModel.sortMode.collectAsStateWithLifecycle()
    val hasArrangement by viewModel.hasArrangement.collectAsStateWithLifecycle()
    val arrangeSession by viewModel.arrange.collectAsStateWithLifecycle()
    // The span of dates each header gathers. The drawer's grouping entries tick and save the
    // ViewModel's copy; a pinch on the grid overrides it until the folder is left. Both outlive the
    // trip to the viewer, so a grid coming back lays out under the headers it scrolled with.
    val savedGrouping by viewModel.grouping.collectAsStateWithLifecycle()
    var visitGrouping by rememberSaveable { mutableStateOf<AlbumPhotoGrouping?>(null) }
    val photoGrouping = visitGrouping ?: savedGrouping

    // Move the selection into another device folder, and rename this folder in place. Both are
    // logged-out, device-data actions; the picker's targets and the move consent ride the shared host.
    var showMoveSheet by remember { mutableStateOf(false) }
    var showRenameSheet by remember { mutableStateOf(false) }

    // Back up every photo here, speaking up only when there was nothing to send: a started back-up
    // already shows in the progress pill. Shared by the drawer's rows and by a back-up the Albums
    // grid asked for, so both report the same way.
    val alreadyBackedUpMsg = stringResource(R.string.device_folder_already_backed_up)
    fun backUpFolder(asMirror: Boolean) {
        viewModel.backUpAll(asMirror) { outcome ->
            if (outcome.queued == 0) scope.launch { snackbarHostState.showSnackbar(alreadyBackedUpMsg) }
        }
    }

    // An action asked for from the Albums grid arrives as an intent rather than as a raised drawer:
    // the grid opens this screen's own drawer, so raising it here would dismiss a sheet and put the
    // identical one back up. Each action runs on the folder's photos, which land after the screen
    // mounts, so the intent waits for them. The host's clear survives this screen being disposed and
    // rebuilt on the way back from the viewer; the latch covers the frames before that clear is read.
    var openActionRun by remember { mutableStateOf(false) }
    LaunchedEffect(openAction, items.size) {
        if (!DeviceFolderOpenIntent.shouldRun(openAction, items.size, openActionRun)) return@LaunchedEffect
        openActionRun = true
        onOpenActionConsumed()
        when (openAction) {
            DeviceFolderOpenAction.BackUpToTimeline -> backUpFolder(asMirror = false)
            DeviceFolderOpenAction.BackUpAndMirror -> backUpFolder(asMirror = true)
            DeviceFolderOpenAction.Slideshow -> onSlideshowClick(items)
            null -> Unit
        }
    }

    var showUploadConfirm by remember { mutableStateOf(false) }
    var showSetCoverConfirm by remember { mutableStateOf(false) }
    // The hide split while its confirmation is up, null when none is. Holding the split rather than
    // a flag is what lets the sheet describe the photos the tap was made on. The selection's hide and
    // the whole folder's are separate taps, so each keeps its own.
    var hideConfirmSplit by remember {
        mutableStateOf<eu.akoos.photos.data.hidden.HiddenFolderRecords.HideSplit?>(null)
    }
    var folderHideConfirmSplit by remember {
        mutableStateOf<eu.akoos.photos.data.hidden.HiddenFolderRecords.HideSplit?>(null)
    }
    FolderSideEffects(viewModel, snackbarHostState)
    // Add selected to a cloud album: reuses the gallery's picker sheet so the styling and
    // behaviour (cloud-backed photos join now, local-only photos upload then join) stay identical.
    var showAddToAlbumSheet by remember { mutableStateOf(false) }
    // Unified share drawer for the selection (Send to app / Public link).
    var showPhotoShareSheet by remember { mutableStateOf(false) }
    // Bulk delete: reuses the gallery's delete sheet + the system trash-dialog launcher, so a
    // device-folder selection deletes the same way (and with the same options) as the timeline.
    var showDeleteSheet by remember { mutableStateOf(false) }
    val isDeleting by viewModel.isDeleting.collectAsStateWithLifecycle()

    // A multi-select delete blocks the screen behind a progress drawer so a second tap can't fire
    // into a half-finished delete.
    val opDeletingLabel = stringResource(R.string.op_deleting)
    eu.akoos.photos.presentation.common.BlockingOperationSheet(
        if (isDeleting) eu.akoos.photos.presentation.common.OperationProgress(0, 0, opDeletingLabel, indeterminate = true) else null,
    )

    // Cover = the photo pinned for this folder, else the first item of the current sort order, the
    // way the cloud album's hero falls back. A pinned photo the folder no longer holds: deleted,
    // hidden, or moved out: falls back the same way rather than leaving the hero blank. Device
    // folders only ever hold
    // local items, so the cover comes from the local URI; the cloud branch resolves the shared store
    // URL for parity with the other detail heroes.
    val pinnedCoverUri by viewModel.pinnedCoverUri.collectAsStateWithLifecycle()
    val coverItem: GalleryItem? = remember(items, pinnedCoverUri) {
        val pinned = pinnedCoverUri?.let { uri ->
            items.firstOrNull { item ->
                when (item) {
                    is GalleryItem.LocalOnly -> item.local.uri == uri
                    is GalleryItem.Synced -> item.local.uri == uri
                    is GalleryItem.CloudOnly -> false
                }
            }
        }
        pinned ?: items.firstOrNull()
    }
    // Only the cover's own store entry is read, so a thumbnail landing for another photo does not
    // redraw this whole screen.
    val coverStoreUrl by rememberStoreThumbnailUrl((coverItem as? GalleryItem.CloudOnly)?.cloud?.linkId)
    val coverModel: Any? = remember(coverItem, coverStoreUrl) {
        coverItem?.let { item ->
            when (item) {
                is GalleryItem.LocalOnly -> Uri.parse(item.local.uri)
                is GalleryItem.Synced -> Uri.parse(item.local.uri)
                is GalleryItem.CloudOnly ->
                    (coverStoreUrl ?: item.cloud.thumbnailUrl)?.let { Uri.parse(it) }
            }
        }
    }
    val videoCount = remember(items) {
        items.count { item ->
            val mime = when (item) {
                is GalleryItem.LocalOnly -> item.local.mimeType
                is GalleryItem.Synced -> item.local.mimeType
                is GalleryItem.CloudOnly -> item.cloud.mimeType
            }
            mime.startsWith("video/")
        }
    }
    val countLabel = photoVideoCountText(items.size - videoCount, videoCount)

    // The grid as the selection drawer frosts it, when the frosted pills are on.
    val glass = rememberGlassBackdrop(Bg0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Bg0),
    ) {
        DeviceFolderPhotoGrid(
            items = items,
            gridState = gridState,
            glass = glass,
            photoGrouping = photoGrouping,
            onGroupingChange = { visitGrouping = it },
            selectedUris = selectedUris,
            isSelectionMode = isSelectionMode,
            favoriteIds = favoriteIds,
            offlinePinIds = offlinePinIds,
            pairedVaultUris = pairedVaultUris,
            viewModel = viewModel,
            coverModel = coverModel,
            folderName = folderName,
            countLabel = countLabel,
            onOverflowClick = { showFolderOverflow = true },
            onPhotoClick = onPhotoClick,
            customOrder = sortMode == AlbumPhotoSortMode.Custom,
        )

        DeviceFolderChrome(
            items = items,
            gridState = gridState,
            glass = glass,
            folderName = folderName,
            isSelectionMode = isSelectionMode,
            folderVaultRunning = folderVault != null,
            showScrollDate = showScrollDate,
            scrubberTopInset = scrubberTopInset,
            scrubberDragging = scrubberDragging,
            onScrubberDraggingChange = { scrubberDragging = it },
            viewModel = viewModel,
            onBack = onBack,
            onOverflowClick = { showFolderOverflow = true },
            customOrder = sortMode == AlbumPhotoSortMode.Custom,
        )

        DeviceFolderSelectionDrawer(
            items = items,
            selectedUris = selectedUris,
            vaultedUris = vaultedUris,
            isSelectionMode = isSelectionMode,
            favoriteIds = favoriteIds,
            isSignedIn = isSignedIn,
            isDeleting = isDeleting,
            glass = glass,
            gridState = gridState,
            viewModel = viewModel,
            snackbarHostState = snackbarHostState,
            onEditMetadata = onEditMetadata,
            onShare = { showPhotoShareSheet = true },
            onAddToAlbum = { showAddToAlbumSheet = true },
            onMove = { showMoveSheet = true },
            onUpload = { showUploadConfirm = true },
            onSetCover = { showSetCoverConfirm = true },
            onHide = { hideConfirmSplit = it },
            onDelete = { showDeleteSheet = true },
        )

        DeviceFolderSelectionSheets(
            items = items,
            selectedUris = selectedUris,
            vaultedUris = vaultedUris,
            isSignedIn = isSignedIn,
            viewModel = viewModel,
            snackbarHostState = snackbarHostState,
            showDelete = showDeleteSheet,
            onDismissDelete = { showDeleteSheet = false },
            showPhotoShare = showPhotoShareSheet,
            onDismissPhotoShare = { showPhotoShareSheet = false },
            showAddToAlbum = showAddToAlbumSheet,
            onDismissAddToAlbum = { showAddToAlbumSheet = false },
            showMove = showMoveSheet,
            onDismissMove = { showMoveSheet = false },
        )

        DeviceFolderConfirms(
            selectedUris = selectedUris,
            vaultedUris = vaultedUris,
            viewModel = viewModel,
            snackbarHostState = snackbarHostState,
            hideConfirmSplit = hideConfirmSplit,
            onDismissHide = { hideConfirmSplit = null },
            folderHideConfirmSplit = folderHideConfirmSplit,
            onDismissFolderHide = { folderHideConfirmSplit = null },
            showSetCover = showSetCoverConfirm,
            onDismissSetCover = { showSetCoverConfirm = false },
            showUpload = showUploadConfirm,
            onDismissUpload = { showUploadConfirm = false },
        )

        DeviceFolderProgressPill(viewModel)

        DeviceFolderScrollTopPill(
            visible = showScrollTop && !isSelectionMode,
            glass = glass,
            onClick = { scope.launch { gridState.animateScrollToItem(0) } },
        )

        arrangeSession?.let { DeviceFolderArrangeMode(items = items, session = it, viewModel = viewModel) }

        eu.akoos.photos.presentation.common.ThemedSnackbarHost(
            snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter).snackbarAboveBars(),
        )
    }
    val orderSavedMsg = stringResource(R.string.arrange_saved)
    LaunchedEffect(viewModel) {
        viewModel.arrangeSaved.collect { snackbarHostState.showSnackbar(orderSavedMsg) }
    }
    // Folder drawer: back up (stream only, or also as an album) plus the per-folder preferences.
    // An empty folder keeps the drawer and loses only the two rows with nothing to run on: its
    // preferences are exactly what an emptied-by-a-filter folder needs, so gating the whole drawer
    // on photos would put them out of reach from the one screen that is about this folder.
    if (showFolderOverflow) {
        val bp = backupProgress
        val hasPhotos = items.isNotEmpty()
        DeviceFolderActionsSheet(
            sheetState = folderActionsSheetState,
            backupBusy = bp != null,
            backupFraction = bp?.takeIf { it.total > 0 }?.let { it.done.toFloat() / it.total },
            isMirroredAsAlbum = isMirroredAsAlbum,
            isExcludedFromBackup = isExcludedFromBackup,
            isHiddenFromTimeline = isHiddenFromTimeline,
            isHiddenCard = isHiddenCard,
            isSignedIn = isSignedIn,
            sortMode = sortMode,
            grouping = savedGrouping,
            onDismiss = { showFolderOverflow = false },
            onBackUp = if (hasPhotos) ({ asMirror -> backUpFolder(asMirror) }) else null,
            onToggleMirrorAsAlbum = viewModel::toggleMirrorAsAlbum,
            onToggleExcludedFromBackup = viewModel::toggleExcludedFromBackup,
            onToggleHiddenFromTimeline = viewModel::toggleHiddenFromTimeline,
            onToggleHiddenCard = {
                // Only the hiding direction is confirmed: the same row reveals the folder when this
                // screen was opened from the vault, and that puts photos back rather than away. A
                // folder with nothing left to move is only marked hidden, so it needs no sheet.
                val split = if (fromVault) null else viewModel.folderHideSplitPreview().takeIf { !it.isEmpty }
                if (split == null) viewModel.toggleHiddenCard() else folderHideConfirmSplit = split
            },
            // Hands the folder to the viewer already playing, opening on the first photo of the
            // current sort order.
            onSlideshow = if (hasPhotos) ({ onSlideshowClick(items) }) else null,
            onSortSelected = { mode ->
                // Custom with nothing arranged yet starts the arranging.
                if (mode == AlbumPhotoSortMode.Custom && !hasArrangement) viewModel.startArrange()
                else viewModel.setSortMode(mode)
            },
            onArrangePhotos = if (hasPhotos) viewModel::startArrange else null,
            // Saved and shown at once, so a tap on the marked chip also undoes a pinch.
            onGroupingSelected = { grouping ->
                viewModel.setGrouping(grouping)
                visitGrouping = grouping
            },
            // Logged-out only; the row renders behind the same gate in the sheet.
            onRename = { showRenameSheet = true },
            // The device side only: the vault's side of a folder has no device file to delete.
            onDeleteFolder = if (!fromVault && hasPhotos) viewModel::requestDeleteFolder else null,
        )
    }

    // Deleting the whole folder asks first, on the photos a device read finds in it, then runs through
    // the selection delete's own path: the same blocking sheet, system trash dialog and failure report.
    val folderDeleteRequest by viewModel.folderDeleteRequest.collectAsStateWithLifecycle()
    folderDeleteRequest?.let { request ->
        DeviceFolderDeleteSheet(
            request = request,
            isSignedIn = isSignedIn,
            onDelete = viewModel::confirmDeleteFolder,
            onDismiss = viewModel::dismissDeleteFolderRequest,
        )
    }
    // Once the folder is deleted there is nothing left here to show, so the screen leaves, as an
    // album's own screen does once the album is hidden.
    val folderDeleted by viewModel.folderDeleted.collectAsStateWithLifecycle()
    LaunchedEffect(folderDeleted) {
        if (folderDeleted) onBack()
    }

    // Rename this folder in place: the same field the Albums grid's device-folder rename uses,
    // prefilled with the current name. The rename relocates the folder's photos into a new DCIM
    // directory and the screen follows them, so it never pops back to the grid.
    if (showRenameSheet) {
        EditFieldSheet(
            title = stringResource(R.string.folder_rename),
            hint = stringResource(R.string.albums_create_album_hint),
            initialValue = folderName,
            singleLine = true,
            confirmLabel = stringResource(R.string.album_rename_confirm),
            canConfirm = { AlbumRenameInput.isAcceptable(it, folderName) },
            onDismiss = { showRenameSheet = false },
            onSave = { entered ->
                showRenameSheet = false
                viewModel.renameFolder(entered)
            },
        )
    }
}
/**
 * The folder screen's side effects: the share chooser, the two write-permission launchers a delete and
 * a metadata strip can need, and the snackbars for what the work reports back.
 */
@Composable
private fun FolderSideEffects(
    viewModel: DeviceFolderDetailViewModel,
    snackbarHostState: SnackbarHostState,
) {
    val folderCtx = androidx.compose.ui.platform.LocalContext.current
    val shareCtx = folderCtx
    val folderResources = androidx.compose.ui.platform.LocalResources.current
    val shareChooserTitle = stringResource(R.string.share_chooser_title)
    val appLock = LocalAppLock.current
    // The VM builds the system-share intent off the UI thread; the screen launches the chooser. The
    // intent can land under the app lock, and the chooser would open above the lock, so it waits for
    // the unlock.
    LaunchedEffect(Unit) {
        viewModel.shareIntent.collect { intent ->
            appLock.runWhenOpen {
                runCatching {
                    shareCtx.startActivity(eu.akoos.photos.util.ShareIntentBuilder.chooser(shareCtx, intent, shareChooserTitle))
                }
            }
        }
    }

    val pendingDeleteIntent by viewModel.pendingDeleteIntent.collectAsStateWithLifecycle()
    val pendingStripIntent by viewModel.pendingStripIntent.collectAsStateWithLifecycle()
    val multiStripState by viewModel.multiStripState.collectAsStateWithLifecycle()
    val deletePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.onDeletePermissionGranted()
        else viewModel.clearPendingDeleteIntent()
    }
    LaunchedEffect(pendingDeleteIntent) {
        val pi = pendingDeleteIntent ?: return@LaunchedEffect
        // Guard the launch so a stale or already-consumed sender can't force-close the screen.
        // The system trash dialog would open above the app lock, so the launch waits for the unlock.
        appLock.runWhenOpen {
            runCatching {
                deletePermissionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
            }.onFailure { viewModel.clearPendingDeleteIntent() }
        }
    }
    // Metadata-strip write-permission launcher (foreign files on Android 11+) + result snackbar.
    val stripPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.onStripPermissionGranted()
        else viewModel.clearPendingStripIntent()
    }
    LaunchedEffect(pendingStripIntent) {
        val pi = pendingStripIntent ?: return@LaunchedEffect
        runCatching {
            stripPermissionLauncher.launch(IntentSenderRequest.Builder(pi.intentSender).build())
        }.onFailure { viewModel.clearPendingStripIntent() }
    }
    LaunchedEffect(multiStripState) {
        when (val s = multiStripState) {
            is MultiStripState.Done -> {
                val msg = if (s.skipped > 0)
                    folderResources.getString(R.string.gallery_stripped_with_skipped, s.stripped, s.skipped)
                else folderResources.getString(R.string.gallery_stripped_metadata, s.stripped)
                snackbarHostState.showSnackbar(msg)
                viewModel.resetMultiStripState()
            }
            is MultiStripState.Failed -> {
                snackbarHostState.showSnackbar(s.message)
                viewModel.resetMultiStripState()
            }
            else -> Unit
        }
    }
    // A hide that refused to start says why; the message already reads for the user.
    LaunchedEffect(Unit) {
        viewModel.hideFailure.collect { snackbarHostState.showSnackbar(it) }
    }
    // A batch favourite that landed says nothing: the hearts and the drawer row already show it.
    // Only a write Drive refused reaches here.
    LaunchedEffect(Unit) {
        viewModel.favoriteFailure.collect { snackbarHostState.showSnackbar(it) }
    }
    // A completed folder rename confirms the new name; the screen stays on the same photos.
    val folderRenamedTpl = stringResource(R.string.folder_renamed)
    LaunchedEffect(Unit) {
        viewModel.folderRenameConfirmation.collect { newName ->
            snackbarHostState.showSnackbar(folderRenamedTpl.format(newName))
        }
    }
}

/** The folder's photo grid: the hero header, then the photos under their date headers. */
@Composable
private fun DeviceFolderPhotoGrid(
    items: List<GalleryItem>,
    gridState: LazyGridState,
    glass: GlassBackdrop?,
    photoGrouping: AlbumPhotoGrouping,
    onGroupingChange: (AlbumPhotoGrouping) -> Unit,
    selectedUris: Set<String>,
    isSelectionMode: Boolean,
    favoriteIds: Set<String>,
    offlinePinIds: Set<String>,
    pairedVaultUris: Set<String>,
    viewModel: DeviceFolderDetailViewModel,
    coverModel: Any?,
    folderName: String,
    countLabel: String,
    onOverflowClick: () -> Unit,
    onPhotoClick: (items: List<GalleryItem>, index: Int) -> Unit,
    customOrder: Boolean = false,
) {
    val cols = eu.akoos.photos.presentation.gallery.rememberDefaultGridColumns()
    val seamless = eu.akoos.photos.presentation.gallery.rememberSeamlessGrid()
    // Drag-to-select: long-press a photo then drag to sweep a range (shares the timeline gesture).
    // Cells are keyed by local uri (cloud-only by linkId); the swept keys map to selected uris.
    val selectableKeys = remember(items) {
        items.map { item ->
            when (item) {
                is GalleryItem.LocalOnly -> item.local.uri
                is GalleryItem.Synced -> item.local.uri
                is GalleryItem.CloudOnly -> item.cloud.linkId
            }
        }
    }
    eu.akoos.photos.presentation.gallery.RequestVisibleThumbnails(gridState, items, selectableKeys)
    val keyToIndex = remember(selectableKeys) { selectableKeys.mapIndexed { i, k -> k to i }.toMap() }
    // Armed at the long-press anchor so the cell's release-tap skips toggling the just-selected
    // cell back off (otherwise a stationary long-press would select then immediately deselect).
    val tapGuard = remember { mutableStateOf(false) }
    // Group under the date headers the folder's grouping picks, like the cloud album. Each item
    // keeps its original position so onPhotoClick still opens the right one and the drag-select
    // keys stay aligned.
    val photoGroups = remember(items, photoGrouping, customOrder) {
        // A hand-made order has no date runs to head, so it is one section without a header.
        if (customOrder) mapOf("" to items.withIndex().toList())
        else photoDateSections(items, photoGrouping) { it.captureTimeMs }
    }
    val dragSelectModifier = eu.akoos.photos.presentation.gallery.rememberDragMultiSelectModifier(
        gridState = gridState,
        items = selectableKeys,
        indexByKey = keyToIndex,
        selected = selectedUris,
        onSelectionChange = viewModel::setSelectedUris,
        tapGuard = tapGuard,
    )
    // Land back on the photo the viewer closed on. The hero header is the one slot ahead of the
    // photos, and each date section carries its own header. The cells key a Synced photo by its
    // local uri, but the viewer is handed the items themselves, so match on the gallery identity.
    val returnGroups = remember(photoGroups) { photoGroups.values.toList() }
    ReturnToViewerPhoto(
        gridState = gridState,
        groups = returnGroups,
        headerPerGroup = !customOrder,
        leadingSlots = 1,
        keyOf = { it.value.stableId },
    )
    // Pinching steps the date headers for this visit. It finds a photo under the key its cell is
    // emitted with, the one drag-select sweeps, rather than the gallery identity above.
    val pinchModifier = rememberGroupingPinchModifier(
        gridState = gridState,
        grouping = photoGrouping,
        onGroupingChange = onGroupingChange,
        groups = returnGroups,
        leadingSlots = 1,
        keyOf = { selectableKeys[it.index] },
    )
    LazyVerticalGrid(
        columns = GridCells.Fixed(cols),
        state = gridState,
        // Match the main timeline grid (GalleryGrid): same default columns, 20.dp side inset and
        // 6.dp gap, so device-folder photos render at the same size as the Photos page. Edge-to-edge
        // drops the side inset and rounding and tightens the gap.
        contentPadding = PaddingValues(
            start = if (seamless) 0.dp else 20.dp,
            end = if (seamless) 0.dp else 20.dp,
            bottom = selectionGridBottomPadding(24.dp, isSelectionMode),
        ),
        horizontalArrangement = Arrangement.spacedBy(if (seamless) 2.dp else 6.dp),
        verticalArrangement = Arrangement.spacedBy(if (seamless) 2.dp else 6.dp),
        modifier = Modifier.glassSource(glass).fillMaxSize().then(dragSelectModifier)
            .then(if (customOrder) Modifier else pinchModifier),
    ) {
        // Hero header: cover, folder name and count, like the cloud-album detail page.
        item(span = { GridItemSpan(maxLineSpan) }) {
            // Photo tiles bleed to the edge in seamless mode; this header keeps the 20.dp inset.
            Box(modifier = Modifier.padding(horizontal = if (seamless) 20.dp else 0.dp)) {
            eu.akoos.photos.presentation.albums.components.AlbumHeroHeader(
                coverModel = coverModel,
                title = folderName,
                photoCountText = countLabel,
                titleActions = {
                    // One control at rest, like the cloud album's. Backing up, mirroring as an
                    // album, excluding from back-up and hiding from the timeline all live in the
                    // drawer it opens; a running back-up's cancel rides the progress pill rather
                    // than a header pill of its own. It stands on an empty folder too, where the
                    // preferences are the only route to putting photos back in view; the drawer
                    // drops the rows that need photos instead.
                    Box(
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .background(PillBg, CircleShape)
                            .border(0.5.dp, PillBorder, CircleShape)
                            .clickable(onClick = onOverflowClick),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.albums_more_actions),
                            tint = FgPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                },
            )
            }
        }
        if (items.isEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Box(
                    Modifier.padding(horizontal = if (seamless) 20.dp else 0.dp).fillMaxWidth().height(200.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(stringResource(R.string.albums_no_photos), color = FgMute, fontSize = 14.sp)
                }
            }
        } else {
            photoGroups.forEach { (label, entries) ->
                // Date section header, same styling as the cloud-album detail grid.
                if (label.isNotEmpty()) item(span = { GridItemSpan(maxLineSpan) }, key = "hdr_$label") {
                    Row(
                        // Keep the label clear of the screen edge in seamless mode, where the
                        // tiles below bleed to 0.
                        modifier = Modifier.fillMaxWidth().padding(
                            start = if (seamless) 20.dp else 4.dp,
                            end = if (seamless) 20.dp else 4.dp,
                            top = 24.dp,
                            bottom = 10.dp,
                        ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            label,
                            color = FgPrimary,
                            fontSize = 22.sp,
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = (-0.44).sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                items(
                    entries,
                    key = { entry ->
                        when (val item = entry.value) {
                            is GalleryItem.LocalOnly -> item.local.uri
                            is GalleryItem.Synced -> item.local.uri
                            is GalleryItem.CloudOnly -> item.cloud.linkId
                        }
                    },
                ) { entry ->
                    val index = entry.index
                    val item = entry.value
                    val itemUri = when (item) {
                        is GalleryItem.LocalOnly -> item.local.uri
                        is GalleryItem.Synced -> item.local.uri
                        is GalleryItem.CloudOnly -> null
                    }
                    val isSelected = itemUri != null && itemUri in selectedUris
                    // Long-press enters selection directly, matching the timeline and album grids.
                    // The old per-cell Select / Share / Back-up menu is gone; in selection mode the
                    // toolbar carries Share + Back up, so a long-press + the toolbar covers the same
                    // actions without the extra "Select" tap.
                    val inputs = remember(item, favoriteIds, offlinePinIds, pairedVaultUris) {
                        photoCellInputsFor(
                            item,
                            favoriteIds = favoriteIds,
                            offlinePinIds = offlinePinIds,
                            pairedVaultUris = pairedVaultUris,
                        )
                    }
                    PhotoCell(
                        imageData = inputs.imageData,
                        stableKey = inputs.stableKey,
                        isVideo = inputs.isVideo,
                        isLocalVideo = inputs.isLocalVideo,
                        durationMs = inputs.durationMs,
                        isPlaceholder = inputs.isPlaceholder,
                        selected = isSelected,
                        isSelectionMode = isSelectionMode,
                        showCloudBadge = inputs.showCloudBadge,
                        showSyncedBadge = inputs.showSyncedBadge,
                        isFavorite = inputs.isFavorite,
                        isOffline = inputs.isOffline,
                        typeBadgeRes = inputs.typeBadgeRes,
                        typeBadgeCdRes = inputs.typeBadgeCdRes,
                        isLocalGif = inputs.isLocalGif,
                        columns = cols,
                        cornerRadius = if (seamless) 0.dp else 10.dp,
                        onClick = {
                            // Skip the release-tap that follows a long-press select; it would
                            // otherwise toggle the just-anchored cell back off.
                            if (tapGuard.value) {
                                tapGuard.value = false
                            } else if (isSelectionMode) {
                                if (itemUri != null) viewModel.toggleSelection(itemUri)
                            } else onPhotoClick(items, index)
                        },
                        // Long-press + drag is handled by the grid-level drag-select; a plain
                        // long-press there selects this single cell and enters selection mode.
                        onLongClick = null,
                    )
                }
            }
        }
    }
}

/**
 * What floats over the folder's grid: the fast-scroll scrubber, the optional day pill, and the back
 * button and sticky header that trade places as the hero scrolls away.
 */
@Composable
private fun BoxScope.DeviceFolderChrome(
    items: List<GalleryItem>,
    gridState: LazyGridState,
    glass: GlassBackdrop?,
    folderName: String,
    isSelectionMode: Boolean,
    folderVaultRunning: Boolean,
    showScrollDate: Boolean,
    scrubberTopInset: Dp,
    scrubberDragging: Boolean,
    onScrubberDraggingChange: (Boolean) -> Unit,
    viewModel: DeviceFolderDetailViewModel,
    onBack: () -> Unit,
    onOverflowClick: () -> Unit,
    customOrder: Boolean = false,
) {
    // Fast-scroll scrubber over the photo grid: the same handle as the timeline. The scrubber
    // groups by day, so the drag tooltip reads "d MMMM yyyy" whatever span the section headers gather.
    // A hand-made order does not run by date, so it gets the plain position thumb and no date pill.
    if (customOrder) {
        ScrollScrubber(
            gridState = gridState,
            topPadding = scrubberTopInset,
            bottomPadding = 24.dp,
            minItemsToShow = 60,
        )
    } else if (items.isNotEmpty()) {
        TimelineScrubber(
            gridState = gridState,
            items = items,
            grouping = TimelineGrouping.Day,
            topPadding = scrubberTopInset,
            bottomPadding = 24.dp,
            keyOf = {
                when (it) {
                    is GalleryItem.LocalOnly -> it.local.uri
                    is GalleryItem.Synced -> it.local.uri
                    is GalleryItem.CloudOnly -> it.cloud.linkId
                }
            },
            onDraggingChange = onScrubberDraggingChange,
        )
    }

    // Opt-in floating day pill, top-centre while the grid scrolls, yielding while the scrubber drags.
    if (showScrollDate && !customOrder) {
        ScrollDateLabel(
            gridState = gridState,
            items = items,
            grouping = TimelineGrouping.Day,
            topPadding = scrubberTopInset,
            suppressed = scrubberDragging,
            modifier = Modifier.align(Alignment.TopCenter),
        )
    }

    // Fixed back button, floating over the grid. Cancels selection while selecting, and stops a
    // running vault move the same cooperative way the system back does, so neither route out
    // kills the copy loop half-way.
    // Once the hero has scrolled away the page's floating header takes over with the folder's name.
    val heroGone by rememberHeroScrolledAway(gridState)
    val stickyShown = heroGone && !isSelectionMode
    AnimatedVisibility(
        visible = !stickyShown,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.TopStart)
            .statusBarsPadding()
            .padding(start = 12.dp, top = 8.dp),
    ) {
        IconBubble(
            backdrop = glass,
            icon = Icons.AutoMirrored.Filled.ArrowBack,
            contentDescription = if (isSelectionMode)
                stringResource(R.string.gallery_cancel_selection) else stringResource(R.string.close),
            onClick = {
                when {
                    isSelectionMode -> viewModel.clearSelection()
                    folderVaultRunning -> viewModel.cancelFolderVault()
                    else -> onBack()
                }
            },
            diameter = 40.dp,
            iconSize = 18.dp,
            background = PillBg,
            borderColor = PillBorder,
            tint = FgPrimary,
        )
    }
    StickyAlbumHeader(
        backdrop = glass,
        visible = stickyShown,
        title = folderName,
        onBack = { if (folderVaultRunning) viewModel.cancelFolderVault() else onBack() },
        modifier = Modifier.align(Alignment.TopCenter),
        trailing = {
            IconBubble(
                icon = Icons.Default.MoreVert,
                contentDescription = stringResource(R.string.albums_more_actions),
                onClick = onOverflowClick,
                background = PillBg,
                borderColor = PillBorder,
                tint = FgPrimary,
            )
        },
    )
}

/**
 * The folder's selection drawer: the shared surface every multi-select uses, so the bulk actions sit
 * in one list in the order every other surface lists them. The sheets and confirmations the actions
 * open are raised by the caller through the callbacks.
 */
@Composable
private fun BoxScope.DeviceFolderSelectionDrawer(
    items: List<GalleryItem>,
    selectedUris: Set<String>,
    vaultedUris: Set<String>,
    isSelectionMode: Boolean,
    favoriteIds: Set<String>,
    isSignedIn: Boolean,
    isDeleting: Boolean,
    glass: GlassBackdrop?,
    gridState: LazyGridState,
    viewModel: DeviceFolderDetailViewModel,
    snackbarHostState: SnackbarHostState,
    onEditMetadata: (items: List<GalleryItem>) -> Unit,
    onShare: () -> Unit,
    onAddToAlbum: () -> Unit,
    onMove: () -> Unit,
    onUpload: () -> Unit,
    onSetCover: () -> Unit,
    onHide: (eu.akoos.photos.data.hidden.HiddenFolderRecords.HideSplit?) -> Unit,
    onDelete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val favoriteState by viewModel.favoriteState.collectAsStateWithLifecycle()
    // Selection drawer: the shared surface every multi-select uses, so a folder's bulk actions
    // all sit in one list, in the order every other surface lists them.
    // Both list-wide scans below answer nothing outside selection mode, so they are skipped
    // there rather than walking a folder of thousands on every recomposition.
    val selectedItems = if (!isSelectionMode) emptyList() else items.filter { item ->
        val u = when (item) {
            is GalleryItem.LocalOnly -> item.local.uri
            is GalleryItem.Synced    -> item.local.uri
            is GalleryItem.CloudOnly -> null
        }
        u != null && u in selectedUris
    }
    // The half of the selection that still has a device file. Every action but the reveal
    // works on a file, so each is offered on these alone and disappears for an all-vaulted
    // selection rather than opening a sheet that would act on nothing.
    val selectedDeviceItems = selectedItems.filter { item ->
        when (item) {
            is GalleryItem.LocalOnly -> item.local.uri !in vaultedUris
            is GalleryItem.Synced -> item.local.uri !in vaultedUris
            is GalleryItem.CloudOnly -> true
        }
    }
    val anyVaultedSelected = selectedUris.any { it in vaultedUris }
    // The photo a cover may be pinned to, or null when the selection names none. Shared with
    // the confirmation and the write, so all three answer the same question.
    val coverCandidate = FolderCoverSelection.pinnable(selectedUris, vaultedUris)
    // Every selectable photo in the folder, for the drawer header's Select all (cloud-only
    // entries have no uri and stay excluded).
    val selectableUris = if (!isSelectionMode) emptyList() else items.mapNotNull { item ->
        when (item) {
            is GalleryItem.LocalOnly -> item.local.uri
            is GalleryItem.Synced -> item.local.uri
            is GalleryItem.CloudOnly -> null
        }
    }
    val selectAllCount = selectAllCountFor(total = selectableUris.size, selected = selectedUris.size)
    val anyDeviceOnlySelected = selectedDeviceItems.any { it is GalleryItem.LocalOnly }
    var showStripPicker by remember { mutableStateOf(false) }
    // A vaulted photo keeps no labels, so a selection holding one offers none.
    val addLabelsAction = rememberAddLabelsAction(
        items = if (anyVaultedSelected) emptyList() else selectedDeviceItems,
        onDone = { msg ->
            scope.launch { snackbarHostState.showSnackbar(msg) }
            viewModel.clearSelection()
        },
    )
    val folderSelectionActions = buildList {
        // Share selected to other apps - device files share their URI directly, no download.
        if (selectedDeviceItems.isNotEmpty()) {
            add(
                SelectionAction(
                    icon = Icons.Default.Share,
                    label = stringResource(R.string.sel_label_share),
                    onClick = onShare,
                    slot = PrimarySlot.Share,
                )
            )
        }
        // Add selected to a cloud album - opens the gallery's picker sheet. An album add
        // uploads the photo, so it is offered on the photos that still have a device file
        // and disappears for an all-vaulted selection. The upload needs a Proton account.
        if (selectedDeviceItems.isNotEmpty() && isSignedIn) {
            add(
                SelectionAction(
                    icon = Icons.Default.PhotoAlbum,
                    label = stringResource(R.string.gallery_add_to_album),
                    onClick = onAddToAlbum,
                    slot = PrimarySlot.Organize,
                )
            )
        }
        // Move selected into another device folder, relocating the files under DCIM/; the Drive albums of
        // mirrored folders follow a backed-up photo. Held to the scoped-storage move's Android 10+ floor
        // and offered only on photos that still have a device file.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && selectedDeviceItems.isNotEmpty()) {
            add(
                SelectionAction(
                    icon = Icons.AutoMirrored.Filled.DriveFileMove,
                    label = stringResource(R.string.move_to_folder),
                    onClick = onMove,
                    slot = PrimarySlot.Organize,
                )
            )
        }
        // Favourite the selection. Offered on every selected photo, vaulted ones included:
        // the heart is recorded per photo wherever the photo lives, and the viewer already
        // offers it on a vaulted photo the same way.
        add(
            favoriteSelectionAction(
                turnsOn = remember(selectedItems, favoriteIds) {
                    favoriteTurnsOn(selectedItems, favoriteIds)
                },
                state = favoriteState,
                onClick = { viewModel.toggleSelectedFavorite() },
            )
        )
        addLabelsAction?.let(::add)
        // Back up selected to Drive. Shown only when the selection holds a device-only photo
        // that still needs backing up; an all-Synced selection is already on Drive, so the
        // action would upload nothing. A snackbar confirms either way since the progress
        // pill alone is easy to miss.
        if (anyDeviceOnlySelected && isSignedIn) {
            add(
                SelectionAction(
                    icon = Icons.Default.CloudUpload,
                    label = stringResource(R.string.sel_label_back_up),
                    onClick = onUpload,
                )
            )
        }
        // Pin one photo as the folder's cover, the way a cloud album's list offers it. One
        // photo is one cover, and a hidden photo is never the folder's public face, so it
        // appears only on a single selection of a photo that is still on the device.
        if (coverCandidate != null) {
            add(
                SelectionAction(
                    icon = Icons.Default.PhotoLibrary,
                    label = stringResource(R.string.album_set_as_cover),
                    onClick = onSetCover,
                )
            )
        }
        // A folder of scanned photos is where wrong dates get fixed in bulk, so the date +
        // The date + place editor opens for any editable item (a device photo, or a backed-up
        // image the corrected-copy replace can rewrite) and names the count it lands on.
        if (anyMetadataEditable(selectedDeviceItems)) {
            add(
                SelectionAction(
                    icon = Icons.Default.EditNote,
                    label = stringResource(R.string.metadata_editor_edit_metadata),
                    onClick = { onEditMetadata(selectedDeviceItems) },
                )
            )
            // The strip stays behind an all-device-only selection: a Synced photo keeps its
            // Drive copy's EXIF, so stripping just the local file is a misleading half-strip.
            if (selectedDeviceItems.all { it is GalleryItem.LocalOnly }) {
                add(
                    SelectionAction(
                        icon = Icons.Default.PrivacyTip,
                        label = stringResource(R.string.gallery_strip_metadata),
                        onClick = { showStripPicker = true },
                    )
                )
            }
        }
        // Reveal selected: every vaulted photo in the selection returns to the device, and the
        // folder stops being hidden once the vault holds nothing more of it.
        if (anyVaultedSelected) {
            add(
                SelectionAction(
                    icon = Icons.Default.Visibility,
                    label = stringResource(R.string.sel_label_unhide),
                    onClick = { viewModel.unhideSelected() },
                )
            )
        }
        // Hide selected: a photo that lives only on this device moves into the vault, one
        // with a cloud copy is filtered by linkId. Mirrors the timeline's hide action.
        if (selectedDeviceItems.isNotEmpty()) {
            add(
                SelectionAction(
                    icon = Icons.Default.VisibilityOff,
                    label = stringResource(R.string.sel_label_hide),
                    enabled = !isDeleting,
                    // A hide ends in a permanent removal of the device originals it vaults, so it
                    // is confirmed exactly as the delete beside it is. The split is read at the
                    // tap, so the sheet names what THIS selection will have done to it.
                    onClick = {
                        onHide(viewModel.hideSplitForSelection().takeIf { !it.isEmpty })
                    },
                )
            )
        }
        // Delete selected - same sheet + system trash dialog as the gallery, with the option
        // to also remove the Drive copy of any backed-up photos. Held off while a delete or a
        // hide runs, as the Hide row is. It does not spin: a hide raises isDeleting too.
        if (selectedDeviceItems.isNotEmpty()) {
            add(
                SelectionAction(
                    icon = Icons.Default.DeleteOutline,
                    label = stringResource(R.string.sel_label_delete),
                    tint = ErrorColor,
                    enabled = !isDeleting,
                    onClick = onDelete,
                    slot = PrimarySlot.Delete,
                )
            )
        }
    }
    SelectionDrawer(
        backdrop = glass,
        visible = isSelectionMode,
        items = selectedItems,
        actions = folderSelectionActions,
        onDismiss = { viewModel.clearSelection() },
        // Scrolling the folder grid collapses the drawer, so reaching past it to carry on
        // through the photos needs no deliberate pull or tap first.
        contentScrollingProvider = { gridState.isScrollInProgress },
        modifier = Modifier.align(Alignment.BottomCenter),
        selectAllCount = selectAllCount,
        onSelectAll = if (selectAllCount != null) {
            { viewModel.setSelectedUris(selectableUris.toSet()) }
        } else {
            null
        },
    )
    if (showStripPicker) {
        MetadataStripPickerDialog(
            onConfirm = {
                showStripPicker = false
                viewModel.stripMetadataSelected(it)
            },
            onDismiss = { showStripPicker = false },
        )
    }
}

/**
 * The sheets the folder's selection actions raise: delete, the photo share drawer with its public-link
 * management, the add-to-album picker with its inline create, and the move-to-folder host.
 */
@Composable
private fun DeviceFolderSelectionSheets(
    items: List<GalleryItem>,
    selectedUris: Set<String>,
    vaultedUris: Set<String>,
    isSignedIn: Boolean,
    viewModel: DeviceFolderDetailViewModel,
    snackbarHostState: SnackbarHostState,
    showDelete: Boolean,
    onDismissDelete: () -> Unit,
    showPhotoShare: Boolean,
    onDismissPhotoShare: () -> Unit,
    showAddToAlbum: Boolean,
    onDismissAddToAlbum: () -> Unit,
    showMove: Boolean,
    onDismissMove: () -> Unit,
) {
    val folderCtx = androidx.compose.ui.platform.LocalContext.current
    val shareCtx = folderCtx
    val scope = rememberCoroutineScope()
    // The picker's own "New album" row, which names an album and then adds the selection to it.
    var showCreateAlbumInline by remember { mutableStateOf(false) }
    // What an album add landed on, said the same way whichever row started it. A photo that still has
    // to upload is only queued, so it is never reported as added, and a run that reaches neither an
    // album nor the upload queue says so rather than claiming an add that never happened.
    val addedToAlbumMsg = stringResource(R.string.device_folder_added_to_album)
    val queuedForAlbumMsg = stringResource(R.string.gallery_add_to_album_queued)
    val nothingToAddMsg = stringResource(R.string.album_picker_empty)
    fun showAddToAlbumOutcome(joined: Int, queued: Int, already: Int, error: String?) {
        val msg = error ?: when (val outcome = addToAlbumMessage(joined, queued, already)) {
            AddToAlbumMessage.Added -> addedToAlbumMsg
            is AddToAlbumMessage.AddedAndUploading -> folderCtx.resources.getQuantityString(
                R.plurals.gallery_add_to_album_some_queued, outcome.uploading, outcome.uploading,
            )
            is AddToAlbumMessage.Uploading -> queuedForAlbumMsg
            is AddToAlbumMessage.AlreadyInAlbum -> alreadyInAlbumText(folderCtx.resources, outcome.count)
            AddToAlbumMessage.NothingAdded -> nothingToAddMsg
        }
        scope.launch { snackbarHostState.showSnackbar(msg) }
    }
    val photoShareSheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showManageLinkSheet by remember { mutableStateOf(false) }
    val manageLinkSheetState = androidx.compose.material3.rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val publicLinkState by viewModel.publicLinkState.collectAsStateWithLifecycle()
    val linkCopiedMsg = stringResource(R.string.album_link_copied)
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val moveTargetFolders by viewModel.moveTargetFolders.collectAsStateWithLifecycle()
    val pendingMoveIntent by viewModel.pendingMoveIntent.collectAsStateWithLifecycle()
    // Bulk-delete sheet: reuses the gallery's dialog so the options (free up space / also
    // delete from Drive) and copy stay identical across the app.
    if (showDelete && selectedUris.isNotEmpty()) {
        val deleteItems = items.filter {
            val u = when (it) {
                is GalleryItem.LocalOnly -> it.local.uri
                is GalleryItem.Synced -> it.local.uri
                is GalleryItem.CloudOnly -> null
            }
            u in selectedUris && u !in vaultedUris
        }.toSet()
        eu.akoos.photos.presentation.gallery.GalleryMultiDeleteDialog(
            selectedItems = deleteItems,
            onDismiss = { onDismissDelete() },
            onDelete = { freeUpSpace, deleteFromCloud ->
                onDismissDelete()
                viewModel.deleteSelected(freeUpSpace, deleteFromCloud)
            },
        )
    }

    // Add-to-album sheet: reuses the gallery's picker. Cloud-backed selections join the album
    // now; local-only selections back up first and join afterwards. Inline create is off here.
    if (showPhotoShare && selectedUris.isNotEmpty()) {
        PhotoShareSheet(
            sheetState = photoShareSheetState,
            canCreateLink = false,
            // The public link is a Drive share, so it needs a signed-in account.
            showPublicLink = selectedUris.size == 1 && isSignedIn,
            showShareWithPeople = false,
            localUploadEnabled = true,
            itemCount = selectedUris.size,
            onDismiss = { onDismissPhotoShare() },
            onSendToApp = { onDismissPhotoShare(); viewModel.shareSelected() },
            onSendAsZip = if (selectedUris.size >= 2) {
                { onDismissPhotoShare(); viewModel.shareSelectedAsZip() }
            } else null,
            onShareWithPeople = { onDismissPhotoShare() },
            onManagePublicLink = {
                onDismissPhotoShare()
                viewModel.resetPublicLinkState()
                showManageLinkSheet = true
            },
        )
    }
    eu.akoos.photos.presentation.common.ZipShareSheets(viewModel.zipShare)

    if (showManageLinkSheet) {
        ManagePublicLinkSheet(
            sheetState = manageLinkSheetState,
            publicLinkState = publicLinkState,
            needsUpload = selectedUris.size == 1,
            onUploadAndCreate = { viewModel.uploadAndCreateSelectedLink() },
            onDismiss = { showManageLinkSheet = false },
            onCreateLink = { viewModel.uploadAndCreateSelectedLink() },
            onCopyLink = {
                viewModel.currentPublicLinkUrl()?.let { url ->
                    copySensitiveText(shareCtx, "Photo link", url)
                    scope.launch { snackbarHostState.showSnackbar(linkCopiedMsg) }
                }
            },
            onRemoveLink = { viewModel.revokePublicLink() },
            onSetExpiry = { viewModel.setLinkExpiry(it) },
            onSetPassword = { password -> viewModel.setLinkPassword(password) },
        )
    }

    if (showAddToAlbum && selectedUris.isNotEmpty()) {
        val addItems = items.filter {
            val u = when (it) {
                is GalleryItem.LocalOnly -> it.local.uri
                is GalleryItem.Synced -> it.local.uri
                is GalleryItem.CloudOnly -> null
            }
            u in selectedUris && u !in vaultedUris
        }.toSet()
        eu.akoos.photos.presentation.gallery.GalleryAddToAlbumDialog(
            selectedItems = addItems,
            cloudAlbums = albums,
            onCreateNew = {
                onDismissAddToAlbum()
                showCreateAlbumInline = true
            },
            onCloudAlbumSelected = { album ->
                onDismissAddToAlbum()
                viewModel.addSelectedToAlbum(album.linkId) { joined, queued, already ->
                    showAddToAlbumOutcome(joined, queued, already, error = null)
                }
            },
            onDismiss = { onDismissAddToAlbum() },
        )
    }

    // Name a brand-new album for the selection, then create it and add the photos to it: the
    // same two steps the timeline's picker runs, so the row means the same thing on both.
    if (showCreateAlbumInline) {
        eu.akoos.photos.presentation.gallery.GalleryNewAlbumDialog(
            onDismiss = { showCreateAlbumInline = false },
            onCreate = { name ->
                showCreateAlbumInline = false
                viewModel.createAlbumThenAddSelected(name) { joined, queued, already, error ->
                    showAddToAlbumOutcome(joined, queued, already, error)
                }
            },
        )
    }

    // Move-to-folder host: the picker, the new-folder name dialog, the write-consent launcher a
    // foreign-file move needs and the completion snackbar, device files only. The
    // selection is snapshotted in the ViewModel, so the host carries only the picked name.
    MoveToFolderHost(
        targetFolders = moveTargetFolders,
        show = showMove,
        pendingMoveIntent = pendingMoveIntent,
        moveConfirmation = viewModel.moveConfirmation,
        onPick = { viewModel.moveSelectedToFolder(it) },
        onCreate = { viewModel.createFolderWithPhotos(it) },
        onGranted = { viewModel.onMovePermissionGranted() },
        onClear = { viewModel.clearPendingMove() },
        onDismiss = onDismissMove,
        snackbarHostState = snackbarHostState,
    )
}

/** The folder's confirmations: the two hide splits, pinning a cover, and uploading the selection. */
@Composable
private fun DeviceFolderConfirms(
    selectedUris: Set<String>,
    vaultedUris: Set<String>,
    viewModel: DeviceFolderDetailViewModel,
    snackbarHostState: SnackbarHostState,
    hideConfirmSplit: eu.akoos.photos.data.hidden.HiddenFolderRecords.HideSplit?,
    onDismissHide: () -> Unit,
    folderHideConfirmSplit: eu.akoos.photos.data.hidden.HiddenFolderRecords.HideSplit?,
    onDismissFolderHide: () -> Unit,
    showSetCover: Boolean,
    onDismissSetCover: () -> Unit,
    showUpload: Boolean,
    onDismissUpload: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    // Hide confirmations: the shared sheet every hide surface raises, worded from the split the
    // hide will really run on. The selection's and the whole folder's are separate taps.
    hideConfirmSplit?.let { split ->
        HideConfirmSheet(
            split = split,
            title = stringResource(R.string.hide_confirm_title),
            onConfirm = {
                onDismissHide()
                viewModel.hideSelected()
            },
            onDismiss = { onDismissHide() },
        )
    }
    folderHideConfirmSplit?.let { split ->
        HideConfirmSheet(
            split = split,
            title = stringResource(R.string.device_folder_hide_card),
            onConfirm = {
                onDismissFolderHide()
                viewModel.toggleHiddenCard()
            },
            onDismiss = { onDismissFolderHide() },
        )
    }

    // Confirm before pinning the selected photo as this folder's cover, matching the album's.
    if (showSetCover && FolderCoverSelection.pinnable(selectedUris, vaultedUris) != null) {
        val coverUpdatedMsg = stringResource(R.string.album_cover_updated)
        ConfirmSheet(
            title = stringResource(R.string.device_folder_set_cover_confirm_title),
            message = stringResource(R.string.device_folder_set_cover_confirm_body),
            confirmLabel = stringResource(R.string.album_set_as_cover),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = {
                onDismissSetCover()
                viewModel.setSelectedAsFolderCover {
                    scope.launch { snackbarHostState.showSnackbar(coverUpdatedMsg) }
                }
            },
            onDismiss = { onDismissSetCover() },
        )
    }

    // Confirm before uploading the current selection (single or multiple) to Drive.
    if (showUpload && selectedUris.isNotEmpty()) {
        val resources = androidx.compose.ui.platform.LocalResources.current
        ConfirmSheet(
            title = stringResource(R.string.upload_confirm_title),
            message = stringResource(R.string.upload_confirm_message, selectedUris.size),
            confirmLabel = stringResource(R.string.upload_action_short),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = {
                onDismissUpload()
                viewModel.uploadSelected { outcome ->
                    scope.launch {
                        val msg = if (outcome.queued > 0) R.string.backup_started
                            else R.string.device_folder_already_backed_up
                        snackbarHostState.showSnackbar(resources.getString(msg))
                    }
                }
            },
            onDismiss = { onDismissUpload() },
        )
    }
}

/**
 * One pill for the folder's two long operations, the same surface every other screen uses for bulk work.
 */
@Composable
private fun BoxScope.DeviceFolderProgressPill(viewModel: DeviceFolderDetailViewModel) {
    val backupProgress by viewModel.backupProgress.collectAsStateWithLifecycle()
    val folderVault by viewModel.folderVault.collectAsStateWithLifecycle()
    // One pill for the folder's two long operations, the same surface every other screen uses
    // for bulk work. A folder can hold thousands and both the back-up and the vault copy file by
    // file, so the user watches the count and stops it from here rather than waiting on a
    // blocked screen. [DeviceFolderProgress] picks which one is on show when both run, and the
    // cancel branches mirror the progress branches, so the X always stops what is reported.
    val backingUpTpl = stringResource(R.string.op_backing_up_fmt)
    val hidingTpl = stringResource(R.string.device_folder_hiding_fmt)
    val restoringTpl = stringResource(R.string.device_folder_restoring_fmt)
    // The back-up pill's X hides it for the rest of the run and never stops the back-up, which also shows
    // by the avatar and can be cancelled from the notification and on Activity.
    var backupPillHidden by remember { mutableStateOf(false) }
    LaunchedEffect(backupProgress == null) { if (backupProgress == null) backupPillHidden = false }
    val folderOp = DeviceFolderProgress.operation(
        vaultRunning = folderVault != null,
        vaultRestoring = folderVault?.restoring == true,
        backupRunning = backupProgress != null,
    )
    val folderOpProgress = when (folderOp) {
        DeviceFolderOperation.Hiding, DeviceFolderOperation.Restoring -> folderVault?.let { fv ->
            val tpl = if (fv.restoring) restoringTpl else hidingTpl
            eu.akoos.photos.presentation.common.OperationProgress(
                fv.done, fv.total, tpl.format(fv.done, fv.total),
            )
        }
        DeviceFolderOperation.BackingUp -> backupProgress?.takeIf { !backupPillHidden }?.let { bp ->
            eu.akoos.photos.presentation.common.OperationProgress(
                bp.done, bp.total, backingUpTpl.format(bp.done, bp.total),
            )
        }
        null -> null
    }
    val folderOpCancel: (() -> Unit)? = when (folderOp) {
        DeviceFolderOperation.Hiding, DeviceFolderOperation.Restoring -> viewModel::cancelFolderVault
        DeviceFolderOperation.BackingUp -> { { backupPillHidden = true } }
        null -> null
    }
    eu.akoos.photos.presentation.common.OperationProgressPill(
        progress = folderOpProgress,
        onCancel = folderOpCancel,
        hidesOnly = folderOp == DeviceFolderOperation.BackingUp,
        modifier = Modifier
            .align(Alignment.TopCenter)
            .statusBarsPadding()
            .padding(top = 8.dp),
    )
}

/**
 * Jump-to-top pill: appears once scrolled down, hidden during selection so it never collides with the
 * selection drawer. Mirrors the cloud-album detail page.
 */
@Composable
private fun BoxScope.DeviceFolderScrollTopPill(
    visible: Boolean,
    glass: GlassBackdrop?,
    onClick: () -> Unit,
) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(),
        exit = fadeOut(),
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = 24.dp),
    ) {
        IconBubble(
            backdrop = glass,
            icon = Icons.Default.KeyboardArrowUp,
            contentDescription = stringResource(R.string.cd_scroll_to_top),
            onClick = onClick,
            modifier = Modifier.snackbarObstacle(),
            diameter = 40.dp,
            iconSize = 24.dp,
            background = PillBg,
            borderColor = PillBorder,
            tint = FgPrimary,
        )
    }
}
