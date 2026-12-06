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

import eu.akoos.photos.presentation.common.snackbarAboveBars
import androidx.compose.ui.graphics.Brush
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import eu.akoos.photos.presentation.common.AppModalSheet
import kotlinx.coroutines.flow.map
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.preferences.SettingsKeys
import androidx.annotation.StringRes
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.Face
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.horizontalScroll
import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.EaseInOut
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.VisibilityThreshold
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.GridOff
import androidx.compose.material.icons.filled.GridOn
import androidx.compose.material.icons.filled.HideImage
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.Collections
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import eu.akoos.photos.presentation.common.ActionSheetRow
import eu.akoos.photos.presentation.common.ActionSheetSectionHeading
import eu.akoos.photos.presentation.common.ConfirmDialog
import eu.akoos.photos.presentation.common.PrimarySlot
import eu.akoos.photos.presentation.common.SelectionAction
import eu.akoos.photos.presentation.common.SelectionDrawer
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import eu.akoos.photos.presentation.gallery.selectAllCountFor
import eu.akoos.photos.presentation.common.EditFieldSheet
import eu.akoos.photos.presentation.common.IconBubble
import eu.akoos.photos.presentation.common.ScrollScrubber
import eu.akoos.photos.presentation.common.photoVideoCountText
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.zIndex
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.usecase.AlbumSortMode
import eu.akoos.photos.domain.usecase.mergeArrangement
import eu.akoos.photos.domain.usecase.moveInArrangement
import eu.akoos.photos.presentation.folders.DeviceFolderActionsSheet
import eu.akoos.photos.presentation.folders.DeviceFolderOpenAction
import eu.akoos.photos.presentation.gallery.AlbumDisplayFilter
import eu.akoos.photos.presentation.gallery.AlbumsViewMode
import eu.akoos.photos.presentation.search.SearchFilter
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.akoos.photos.R
import eu.akoos.photos.presentation.theme.Accent
import eu.akoos.photos.presentation.theme.AppColors
import eu.akoos.photos.presentation.theme.Bg0
import eu.akoos.photos.presentation.theme.Bg2
import eu.akoos.photos.presentation.theme.ErrorColor
import eu.akoos.photos.presentation.theme.SheetBg
import eu.akoos.photos.presentation.theme.FgDim
import eu.akoos.photos.presentation.theme.FgMute
import eu.akoos.photos.presentation.theme.FgPrimary
import eu.akoos.photos.presentation.theme.Line2
import eu.akoos.photos.presentation.theme.PillBg
import eu.akoos.photos.presentation.theme.PillBgOpaque
import eu.akoos.photos.presentation.theme.PillBorder

/** Height of the reorder-mode bar, also the grid's or the list's extra top inset while that mode is on. */
private val ReorderBarHeight = 52.dp

/**
 * Whether the pinned Collection card leads the grid: switched on from the Albums settings page, no
 * search under way, since search results are albums only, and a normal view rather than the
 * Excluded one, which lists only what was taken off the grid.
 */
internal fun albumsCollectionCardShown(
    showCollection: Boolean,
    searching: Boolean,
    filter: AlbumDisplayFilter = AlbumDisplayFilter.All,
): Boolean = showCollection && !searching && filter != AlbumDisplayFilter.Excluded

/**
 * Grid index the cloud albums start at: 1 while the Collection card is the one item{} emitted ahead
 * of them, 0 while that card is off the grid.
 */
internal fun albumsCloudSegmentStart(
    showCollection: Boolean,
    searching: Boolean,
    filter: AlbumDisplayFilter = AlbumDisplayFilter.All,
): Int = if (albumsCollectionCardShown(showCollection, searching, filter)) 1 else 0

/**
 * Whether the album long-press sheet offers to arrange the albums. Arranging moves the cards the
 * normal views show, in the grid and the list alike, so only the Excluded view leaves it out.
 */
internal fun albumsArrangeOffered(filter: AlbumDisplayFilter): Boolean =
    filter != AlbumDisplayFilter.Excluded

/**
 * How far a held card moves for a finger movement of [drag]: all of it in the grid, the vertical part
 * alone in the list. A list row has nowhere to go sideways, and held to its column its centre never
 * leaves the rows a drop target is looked up among.
 */
internal fun arrangeDragStep(drag: Offset, viewMode: AlbumsViewMode): Offset =
    if (viewMode == AlbumsViewMode.List) Offset(0f, drag.y) else drag

/**
 * Whether a new sort order sends the Albums page back to the top: [current] is the order the list is
 * sorted by now, [seen] the one the page last acted on. A null [seen] is a first sighting rather than
 * a change, so a page composing again keeps the place it restored.
 */
internal fun albumsSortChangeScrollsToTop(seen: AlbumSortMode?, current: AlbumSortMode): Boolean =
    seen != null && seen != current

/**
 * Index into the cloud-album list of the grid cell at [gridIndex], or null for a cell that is not a
 * cloud card.
 *
 * One range check carries the whole rule. The cloud cards start at [segmentStart], with the
 * Collection card, when shown, laid out ahead of them and the device folders behind them, so
 * subtracting that start puts both outside `0 until` [cloudCount]: neither can be displaced, and
 * neither can be dropped onto.
 */
internal fun cloudSlotAt(gridIndex: Int, segmentStart: Int, cloudCount: Int): Int? =
    (gridIndex - segmentStart).takeIf { it in 0 until cloudCount }

/** The laid-out cell at [gridIndex], or null once it has scrolled out of the viewport. */
private fun LazyGridState.cellAt(gridIndex: Int): LazyGridItemInfo? =
    layoutInfo.visibleItemsInfo.firstOrNull { it.index == gridIndex }

/**
 * Index into the cloud-album list of the cell holding [point], or null for anything that is not a
 * cloud card, by [cloudSlotAt]. A point in the gap between two cards belongs to no cell at all and
 * reads as "no target", which is what leaves an arrangement untouched when a drag ends between slots.
 */
private fun LazyGridState.cloudIndexAt(point: Offset, segmentStart: Int, cloudCount: Int): Int? {
    val cell = layoutInfo.visibleItemsInfo.firstOrNull {
        point.x >= it.offset.x && point.x < it.offset.x + it.size.width &&
            point.y >= it.offset.y && point.y < it.offset.y + it.size.height
    } ?: return null
    return cloudSlotAt(cell.index, segmentStart, cloudCount)
}

/** How deep from each edge of the grid's content window a held card starts pulling the grid along,
 *  as a share of that window. A share rather than a fixed depth so the reach scales with the screen
 *  the grid was given. */
private const val EdgeScrollBandFraction = 0.15f

/** Speed of that pull at the very edge, per second. Only the edge itself runs this fast, so a card
 *  can still be parked on a row part-way into the band. */
private val EdgeScrollMaxSpeed = 500.dp

/** Longest frame the pull will bill for. A stalled frame would otherwise move the grid by however
 *  long the stall lasted, in one jump. */
private const val EdgeScrollMaxFrameSeconds = 1f / 30f

/** Peak tilt of the arrange-mode wobble, either side of upright. A hint that the card is loose, so
 *  it stays under the angle at which the eye starts reading it as an effect. */
private const val WobbleDegrees = 1.2f

/** One leg of the sway — a full there-and-back cycle is twice this. */
private const val WobbleLegMillis = 380

/** Upper bound of the per-card jitter added to that leg. */
private const val WobbleLegJitterMillis = 90

/** How a card or row the arrangement displaces moves into its new slot. The held one is placed by the
 *  finger instead: the grid animating it into its new slot as well would pull it out from under the
 *  finger after every swap. */
private val ArrangeSlotSpring = spring(
    stiffness = Spring.StiffnessMediumLow,
    visibilityThreshold = IntOffset.VisibilityThreshold,
)

/** Surface of a list row while it is held, so the rows it passes over do not show through it. */
private val LiftedRowShape = RoundedCornerShape(14.dp)

/**
 * Tilt for one card being arranged, or a flat 0 while [active] is false.
 *
 * Cards sharing a period and a starting point sway as one sheet rather than as loose items, so
 * [seed] spreads both. It is the album's id and not its grid index because a drag renumbers every
 * card it shifts, which would re-seed them and jump their tilt mid-swap.
 *
 * The animation lives in the active branch alone, so leaving the mode disposes it.
 */
@Composable
private fun rememberReorderWobble(active: Boolean, seed: Int): State<Float> {
    if (!active) return remember { mutableFloatStateOf(0f) }
    val hash = seed and Int.MAX_VALUE
    val leg = WobbleLegMillis + (hash shr 8) % WobbleLegJitterMillis
    val transition = rememberInfiniteTransition(label = "albumWobble")
    return transition.animateFloat(
        initialValue = -WobbleDegrees,
        targetValue = WobbleDegrees,
        animationSpec = infiniteRepeatable(
            animation = tween(leg, easing = EaseInOut),
            repeatMode = RepeatMode.Reverse,
            // Enters the sway part-way through it, spread over the whole there-and-back cycle.
            initialStartOffset = StartOffset(hash % (leg * 2)),
        ),
        label = "albumWobbleTilt",
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AlbumsScreen(
    topPadding: Dp = 0.dp,
    gridState: LazyGridState = rememberLazyGridState(),
    onAlbumClick: (Album) -> Unit = {},
    /** Opens an album the user owns with its share drawer already up, from the long-press sheet.
     *  Sharing is bound to the album screen's own state, so the quick action routes there rather
     *  than mounting a second copy of that flow on the grid. */
    onAlbumShareClick: (Album) -> Unit = {},
    /** Opens an album to carry out one action on arrival, from the long-press sheet. The three rows
     *  that need the album's members route there rather than resolving a whole album's worth of
     *  links on this grid, and the album screen already carries the confirmation, the progress and
     *  the cancel each of them reports through. */
    onAlbumActionClick: (Album, AlbumOpenAction) -> Unit = { _, _ -> },
    onDeviceFolderClick: (bucketName: String) -> Unit = {},
    /** Opens a device folder to carry out one action on arrival, from the long-press sheet. The two
     *  actions that need the folder's photos route there rather than pulling a whole library's worth
     *  of items into this grid. */
    onDeviceFolderActionClick: (bucketName: String, action: DeviceFolderOpenAction) -> Unit = { _, _ -> },
    /** Takes a device folder's card off this grid and moves its photos into the vault, where the user
     *  pressed. The host runs it and shows its progress, so hiding a folder goes nowhere. */
    onHideDeviceFolder: (bucketName: String) -> Unit = {},
    /** Deletes a device folder with everything it holds on the device, from where the user pressed.
     *  The host reads the folder, asks first and runs the delete, so the user stays on the grid. */
    onDeleteDeviceFolder: (bucketName: String) -> Unit = {},
    onMemoriesClick: () -> Unit = {},
    /** The other ways to browse the library, as small tiles beside the Collection: the map, the
     *  calendar, and People and Offline photos, which are null while they have nothing to open. */
    onMapClick: () -> Unit = {},
    onCalendarClick: () -> Unit = {},
    onPeopleClick: (() -> Unit)? = null,
    onOfflineClick: (() -> Unit)? = null,
    /** Opens the Shared page; null for a guest, who has none. [sharedBadge] puts a dot on its tile
     *  while an invitation waits for an answer. */
    onSharedClick: (() -> Unit)? = null,
    sharedBadge: Boolean = false,
    /** Opens the hidden photos, behind the device's lock. */
    onHiddenClick: (() -> Unit)? = null,
    /** Increments each time the Albums-tab header "New album" pill is tapped; opens the create
     *  dialog. The in-grid New album row opens it directly, so 0 (no external trigger) is fine. */
    createRequestSignal: Int = 0,
    displayFilter: eu.akoos.photos.presentation.gallery.AlbumDisplayFilter =
        eu.akoos.photos.presentation.gallery.AlbumDisplayFilter.All,
    /** Header search text. Blank shows the full grid; a non-blank query narrows both the cloud
     *  albums and the device folders to name matches, in place, and hides the pinned Memories card. */
    query: String = "",
    /** Reports arrange mode to the host so the header can hide the search entry while it is on. */
    onReorderModeChange: (Boolean) -> Unit = {},
    /** Reports album selection to the host, which gives the screen's bottom to the selection drawer. */
    onSelectionModeChange: (Boolean) -> Unit = {},
    /** How many album/folder covers sit per row (from the Albums settings page). Default 2. */
    columns: Int = 2,
    /** Whether the pinned Collection card leads the grid (the Albums settings page's switch). Default on. */
    showCollection: Boolean = true,
    /** Cover cards in a grid, or one row per album (the Albums filter sheet's view choice). */
    viewMode: AlbumsViewMode = AlbumsViewMode.Default,
    /** True when the grid is only picking an album or folder to browse: the pinned library tiles are left
     *  out and a press opens nothing but the album, so no action sheet or arranging is reachable. */
    pickMode: Boolean = false,
    /** An album left off the grid in [pickMode], the one a picker is adding photos to. */
    hideAlbumLinkId: String? = null,
    viewModel: AlbumsViewModel = hiltViewModel(),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val isSignedIn by viewModel.isSignedIn.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val pullRefreshState = rememberPullToRefreshState()
    val scope = rememberCoroutineScope()
    var showCreateDialog by remember { mutableStateOf(false) }
    // Open the create dialog only when the header pill's signal actually advances past the last one
    // handled. rememberSaveable persists that watermark through the pager disposing this page, so
    // returning to the Albums tab (which re-runs this effect with an unchanged signal) no longer
    // re-opens the dialog.
    var lastHandledCreateSignal by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(createRequestSignal) {
        if (createRequestSignal > lastHandledCreateSignal) {
            lastHandledCreateSignal = createRequestSignal
            showCreateDialog = true
        }
    }
    // Reorder mode is entered deliberately from the long-press sheet rather than armed by the
    // press itself: the cards are combinedClickable and the grid's right edge carries the
    // scrubber, so a gesture-armed drag would be fighting both. Plain remember, not
    // rememberSaveable — the mode is a stance the user is holding right now, so it belongs with
    // the screen and never reaches the settings store.
    var reorderMode by remember { mutableStateOf(false) }
    BackHandler(enabled = reorderMode) { reorderMode = false }
    // Cloud-album ids in the order the cards are laid out while arranging. Seeded when the mode
    // opens and read only while it is open, so a finished arrangement cannot shadow a sort the user
    // picks afterwards.
    var arrangedIds by remember { mutableStateOf<List<String>>(emptyList()) }
    // The card under the finger: which album, where its top-left has been dragged to in the grid's
    // own coordinates, and the lift that carries it there from whichever slot it currently holds.
    var draggedAlbumId by remember { mutableStateOf<String?>(null) }
    var dragPosition by remember { mutableStateOf(Offset.Zero) }
    var dragOffset by remember { mutableStateOf(Offset.Zero) }
    // Where inside the card the finger came down. The card's position and the finger move by the
    // same deltas from there on, so this stays the distance between the two and is what gives the
    // auto-scroll the finger's own place in the grid rather than the card's corner.
    var dragGrip by remember { mutableStateOf(Offset.Zero) }
    // Switching the All / Cloud / Device filter changes the list under the same scroll index, which
    // reads as the grid jumping, so snap back to the top whenever the filter changes. The filter also
    // decides whether cloud albums are on screen at all, so an arrangement in progress ends with it.
    // The filter last seen is saved with the page, so composing again with it unchanged (a return to
    // the tab, or the gallery rebuilt when an album pops) is no change and keeps the restored scroll.
    var lastSeenFilter by rememberSaveable { mutableStateOf(displayFilter) }
    LaunchedEffect(displayFilter) {
        if (displayFilter == lastSeenFilter) return@LaunchedEffect
        lastSeenFilter = displayFilter
        reorderMode = false
        gridState.scrollToItem(0)
    }
    // A new sort order re-deals the list around whichever album sits at the top, as much a jump as a
    // filter change, so it goes back to the top too, in the grid and the list alike, and ends an
    // arrangement, whose order the new one replaces. Keyed on the order the list is sorted by, which
    // arrives together with the sorted list, so the scroll lands on the new order's first row. Saved
    // with the page for the same reason as the filter. An arrangement's own save switches the order
    // to Custom and marks that as seen first, so arranging never jumps the grid.
    var lastSeenSort by rememberSaveable { mutableStateOf<AlbumSortMode?>(null) }
    LaunchedEffect(state.albumSortMode) {
        val current = state.albumSortMode ?: return@LaunchedEffect
        val changed = albumsSortChangeScrollsToTop(lastSeenSort, current)
        lastSeenSort = current
        if (changed) {
            reorderMode = false
            gridState.scrollToItem(0)
        }
    }
    // Scrolling the grid drops the search keyboard, so the results can be browsed with it out of the way.
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) keyboardController?.hide()
    }
    var albumToDelete by remember { mutableStateOf<Album?>(null) }

    // Cloud albums picked for a bulk action. A long press starts it and taps toggle from then on.
    var selectedIds by rememberSaveable(stateSaver = listSaver({ it.toList() }, { it.toSet() })) {
        mutableStateOf(emptySet<String>())
    }
    val selecting = selectedIds.isNotEmpty()
    var bulkAsk by remember { mutableStateOf<AlbumBulkAsk?>(null) }
    val bulkBusy = state.bulkRun != null
    fun toggleAlbum(id: String) {
        if (bulkBusy) return
        selectedIds = if (id in selectedIds) selectedIds - id else selectedIds + id
    }
    LaunchedEffect(selecting) { onSelectionModeChange(selecting) }
    DisposableEffect(Unit) { onDispose { onSelectionModeChange(false) } }
    BackHandler(enabled = selecting) { if (!bulkBusy) selectedIds = emptySet() }
    LaunchedEffect(reorderMode) { if (reorderMode) selectedIds = emptySet() }

    // The album's action sheet, opened from a row's options button or from More actions on a single
    // selected album. Holds the Album itself, so the current name and linkId need no second lookup.
    var cloudAlbumSheetFor by remember { mutableStateOf<Album?>(null) }
    val cloudAlbumSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var cloudAlbumRenameFor by remember { mutableStateOf<Album?>(null) }

    // A device-folder card answers the same long press, opening the drawer the folder's own screen
    // carries so its preferences and its order are reachable from the grid too.
    var deviceFolderSheetFor by remember { mutableStateOf<DeviceFolder?>(null) }
    val deviceFolderSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The folder whose rename sheet is open, offered only in a logged-out session as the local
    // counterpart of a cloud-album rename.
    var deviceFolderRenameFor by remember { mutableStateOf<DeviceFolder?>(null) }

    /** Collect an [AlbumActionResult] flow once and snackbar the outcome. */
    suspend fun handleAlbumActionFlow(
        actionFlow: Flow<AlbumActionResult>,
        doneMessage: String,
    ) {
        when (val outcome = actionFlow.first()) {
            is AlbumActionResult.Done -> snackbarHostState.showSnackbar(doneMessage)
            is AlbumActionResult.Failed -> snackbarHostState.showSnackbar(outcome.message)
        }
    }

    LaunchedEffect(state.error) {
        state.error?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearError()
        }
    }

    LaunchedEffect(state.createAlbumError) {
        state.createAlbumError?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearCreateAlbumError()
        }
    }

    // ── Device-folder rename write-permission launcher ────────────────────────
    // A folder rename moves its photos into a new directory, and a file the app does not own needs a
    // one-shot system write consent; RESULT_OK replays the move on the deferred URIs. The intent is an
    // IntentSender straight from the use case, so it is launched directly. Mirrors GalleryScreen's
    // move-to-folder launcher.
    val pendingMoveIntent by viewModel.pendingMoveIntent.collectAsStateWithLifecycle()
    val moveToFolderPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.onMovePermissionGranted()
        else viewModel.clearPendingMove()
    }
    LaunchedEffect(pendingMoveIntent) {
        val sender = pendingMoveIntent ?: return@LaunchedEffect
        runCatching { moveToFolderPermissionLauncher.launch(IntentSenderRequest.Builder(sender).build()) }
            .onFailure { viewModel.clearPendingMove() }
    }

    // A completed folder rename confirms where its photos landed. One-shot collect.
    val folderRenamedTpl = stringResource(R.string.folder_renamed)
    LaunchedEffect(Unit) {
        viewModel.folderRenameConfirmation.collect { newName ->
            snackbarHostState.showSnackbar(folderRenamedTpl.format(newName))
        }
    }

    val resources = androidx.compose.ui.platform.LocalResources.current
    LaunchedEffect(Unit) {
        viewModel.bulkOutcome.collect { outcome ->
            selectedIds = emptySet()
            val message = when (outcome) {
                is AlbumBulkOutcome.Deleted ->
                    resources.getQuantityString(R.plurals.albums_bulk_deleted, outcome.count, outcome.count)
                is AlbumBulkOutcome.DeletePartial ->
                    resources.getString(R.string.albums_bulk_delete_partial, outcome.ok, outcome.total)
                is AlbumBulkOutcome.Hidden ->
                    resources.getQuantityString(R.plurals.albums_bulk_hidden, outcome.count, outcome.count)
                is AlbumBulkOutcome.Partial ->
                    resources.getString(R.string.albums_bulk_partial, outcome.ok, outcome.total)
                AlbumBulkOutcome.DownloadStarted -> resources.getString(R.string.download_started_background)
                AlbumBulkOutcome.Settled -> null
            }
            if (message != null) snackbarHostState.showSnackbar(message)
        }
    }

    // The ViewModel's list leads, except while an arrangement is open: then the local order holds
    // the cards in the slots the finger has put them in, so the reflow is visible under the finger
    // instead of a store round-trip later. An album that arrives mid-arrangement is unknown to that
    // order and trails, staying put until the mode is re-entered.
    val orderedAlbums = if (reorderMode && arrangedIds.isNotEmpty()) {
        state.visibleCloudAlbums.sortedBy { album ->
            arrangedIds.indexOf(album.linkId).takeIf { it >= 0 } ?: Int.MAX_VALUE
        }
    } else {
        state.visibleCloudAlbums
    }
    // A non-blank header query narrows both lists to name matches. filter preserves order, so a
    // matching album keeps its sorted slot; the fold is accent-insensitive, the rule search uses.
    val foldedQuery = SearchFilter.fold(query.trim())
    val searching = foldedQuery.isNotEmpty()
    val peopleVisible by viewModel.peopleVisible.collectAsStateWithLifecycle()
    val collectionCardShown = !pickMode && albumsCollectionCardShown(showCollection, searching, displayFilter)
    // Where the cloud cards begin in the grid. Read through state, since the drag handlers outlive
    // the composition that built them: an arrangement opened from a search result is built on a grid
    // without the Collection card, and opening it clears that search, which brings the card back.
    val cloudSegmentStart by rememberUpdatedState(
        albumsCloudSegmentStart(showCollection, searching, displayFilter),
    )
    val albums = (if (searching) {
        orderedAlbums.filter { SearchFilter.fold(it.name).contains(foldedQuery) }
    } else {
        orderedAlbums
    }).let { list -> if (hideAlbumLinkId == null) list else list.filter { it.linkId != hideAlbumLinkId } }
    // Folders whose card the user hid are off the grid, exactly as a hidden cloud album is. The
    // folder itself is untouched and its photos stay in the timeline; only the card goes.
    val deviceFolders = if (searching) {
        state.visibleDeviceFolders.filter { SearchFilter.fold(it.name).contains(foldedQuery) }
    } else {
        state.visibleDeviceFolders
    }
    // What the active filter lays out, with the albums and folders taken off the grid left out of
    // every normal view and shown alone in the Excluded one.
    val gridContent = AlbumsGridExclusion.gridContent(displayFilter, albums, deviceFolders, state.excludedFromGrid)
    // An album that leaves the screen, by a filter, a search, a delete or a hide, leaves the selection too.
    val shownAlbumIds = if (displayFilter == AlbumDisplayFilter.Local) emptyList() else gridContent.cloudAlbums.map { it.linkId }
    LaunchedEffect(shownAlbumIds, pickMode) {
        if (pickMode) selectedIds = emptySet()
        else AlbumBulk.keepShown(selectedIds, shownAlbumIds)?.let { selectedIds = it }
    }
    val selectedAlbums = gridContent.cloudAlbums.filter { it.linkId in selectedIds }
    // Search and arrange cannot share the rail: a query exits arrange mode, and the effect reports
    // arrange mode up so the header can hide the search entry while it is on. Seed the arrangement
    // from the unfiltered list so a query active at entry can never drop cards from it, narrowed to
    // the cloud cards the view lays out, since the drag maps every cell to a slot in it.
    LaunchedEffect(searching) { if (searching) reorderMode = false }
    // The Collection switch moves every cloud card one cell along, so a flip ends an arrangement in
    // progress rather than resuming it on a grid that shifted while it was out of sight.
    LaunchedEffect(showCollection) { reorderMode = false }
    // The list is the same grid at one column, so an arrangement carries across a switch between the
    // two: neither its order nor the slots it maps cells to depends on the cells' shape.
    val listView = viewMode == AlbumsViewMode.List
    LaunchedEffect(reorderMode) {
        onReorderModeChange(reorderMode)
        arrangedIds = if (reorderMode) {
            AlbumsGridExclusion.cloudCards(displayFilter, state.visibleCloudAlbums, state.excludedFromGrid)
                .map { it.linkId }
        } else {
            emptyList()
        }
    }

    /**
     * Store the arrangement as the grid is showing it. Cloud albums the grid cannot see, the ones
     * hidden client-side and the ones taken off the grid, keep their slots by [mergeArrangement],
     * because the stored order replaces the previous one outright and a save that only knew the
     * visible cards would drop theirs every time.
     *
     * The save also switches the sort to Custom. That switch is marked as seen before it lands, so
     * the sort-change effect does not take it for a new order and jump the grid being arranged.
     */
    fun saveArrangement() {
        val shown = arrangedIds
        if (shown.isEmpty()) return
        lastSeenSort = AlbumSortMode.Custom
        viewModel.saveAlbumArrangement(mergeArrangement(state.albums.map { it.linkId }, shown))
    }

    /**
     * Put the held card where [dragPosition] now points: take the slot under its centre when that
     * is a different cloud card, then measure the lift from whichever slot it ends up owning.
     *
     * Both the pointer handler and the auto-scroll loop run this. Slots move under a finger that is
     * holding still exactly as much as under one that is moving, and the lift is measured against a
     * slot, so re-running it on every scrolled frame is what keeps the card on the finger instead of
     * letting it ride away with its old slot.
     */
    fun settleDrag(albumId: String) {
        val from = arrangedIds.indexOf(albumId)
        val cell = (if (from >= 0) gridState.cellAt(cloudSegmentStart + from) else null) ?: return
        // The card's own centre picks the target, so how far it has to travel to take a slot does
        // not depend on where inside it the finger landed.
        val centre = dragPosition + Offset(cell.size.width / 2f, cell.size.height / 2f)
        val to = gridState.cloudIndexAt(centre, cloudSegmentStart, arrangedIds.size)
        // A move lands the card on the slot its target holds right now, so the lift is measured from
        // that slot rather than the one being left.
        var slot = cell.offset
        if (to != null && to != from) {
            gridState.cellAt(cloudSegmentStart + to)?.let { slot = it.offset }
            arrangedIds = moveInArrangement(arrangedIds, from, to)
        }
        dragOffset = dragPosition - Offset(slot.x.toFloat(), slot.y.toFloat())
    }

    val density = LocalDensity.current
    // Pull the grid along while a held card sits near an edge, so an arrangement is not confined to
    // the screenful the card was picked up in. One loop covers the whole drag and idles outside the
    // bands: a hold is short, and in the grid the other cards are wobbling, so frames are being
    // produced regardless and an idle turn buys nothing back by unsubscribing from them.
    LaunchedEffect(draggedAlbumId) {
        val albumId = draggedAlbumId ?: return@LaunchedEffect
        val maxSpeed = with(density) { EdgeScrollMaxSpeed.toPx() }
        var previousFrame = 0L
        while (true) {
            val frame = withFrameNanos { it }
            // Billed per elapsed second rather than per frame, so the pull covers the same ground on
            // a 120Hz panel as on a 60Hz one.
            val elapsed = if (previousFrame == 0L) 0f else (frame - previousFrame) / 1_000_000_000f
            previousFrame = frame
            val info = gridState.layoutInfo
            // Measured off the content window: the strips the grid pads for the floating header and
            // for the bottom bar hold no cards, so treating them as inside the window would put the
            // whole top band behind the reorder bar.
            val top = (info.viewportStartOffset + info.beforeContentPadding).toFloat()
            val bottom = (info.viewportEndOffset - info.afterContentPadding).toFloat()
            val velocity = edgeScrollVelocity(
                pointerY = dragPosition.y + dragGrip.y,
                contentTop = top,
                contentBottom = bottom,
                band = (bottom - top) * EdgeScrollBandFraction,
                maxVelocity = maxSpeed,
            )
            if (velocity == 0f || elapsed <= 0f) continue
            // The pull only ever serves this card's move, so it stops at the ends of the
            // arrangement. Past them there is no slot left to take and the grid would scroll the
            // card's own slot out from under it, taking the card off screen with it.
            val at = arrangedIds.indexOf(albumId)
            if (at < 0 || (velocity > 0f && at == arrangedIds.lastIndex) || (velocity < 0f && at == 0)) continue
            gridState.scrollBy(velocity * elapsed.coerceAtMost(EdgeScrollMaxFrameSeconds))
            settleDrag(albumId)
        }
    }

    /**
     * The arrange gesture of one cloud card or row: press and hold to pick it up, then drag, the
     * finger moving it by [arrangeDragStep] for the layout on screen.
     *
     * Press and hold, so a plain swipe is left to the grid: a gesture that claims every
     * touch-and-move leaves a library taller than the screen with no way to scroll while arranging,
     * stranding every album below the fold. Nothing else is waiting on the hold, since the mode has
     * already taken the clicks off these cells, and the wait consumes nothing, so the grid still takes
     * over the moment the finger passes touch slop.
     *
     * These handlers outlive the composition that built them, so they read arrangedIds and
     * cloudSegmentStart rather than albums or the item's index: only state stays current in here.
     */
    fun arrangeGesture(albumId: String): Modifier =
        if (!reorderMode) Modifier else Modifier.pointerInput(albumId, viewMode) {
            detectDragGesturesAfterLongPress(
                onDragStart = { grip ->
                    val from = arrangedIds.indexOf(albumId)
                    val cell = if (from >= 0) gridState.cellAt(cloudSegmentStart + from) else null
                    if (cell != null) {
                        draggedAlbumId = albumId
                        dragPosition = Offset(cell.offset.x.toFloat(), cell.offset.y.toFloat())
                        dragGrip = grip
                        dragOffset = Offset.Zero
                    }
                },
                onDragEnd = {
                    if (draggedAlbumId == albumId) {
                        draggedAlbumId = null
                        dragOffset = Offset.Zero
                        saveArrangement()
                    }
                },
                onDragCancel = {
                    // The reorder lands as the pointer moves, so a cancelled gesture has already
                    // changed what the user sees. Saving matches the screen; skipping it left the
                    // card in its new slot until the next repaint quietly put it back.
                    //
                    // Guarded like onDragEnd: this also fires when the card simply leaves the grid,
                    // and scrolling while arranging is expected. Unguarded it saved for a card nobody
                    // dragged, which switches the album sort to Custom behind the user's back.
                    if (draggedAlbumId == albumId) {
                        draggedAlbumId = null
                        dragOffset = Offset.Zero
                        saveArrangement()
                    }
                },
            ) { change, drag ->
                change.consume()
                if (draggedAlbumId != albumId) return@detectDragGesturesAfterLongPress
                dragPosition += arrangeDragStep(drag, viewMode)
                settleDrag(albumId)
            }
        }

    // The list lays out one full-width row per cell, each padding its own content, so it takes no side
    // margins, and 8dp less on top, which is the row's own inset: the first cover starts where the
    // grid's first card does. The skeleton shares it, so the rows land where their placeholders stood.
    fun listPadding(extraTop: Dp = 0.dp, bottom: Dp = 120.dp) = PaddingValues(top = topPadding + 4.dp + extraTop, bottom = bottom)
    // The reorder bar floats over the content, so while it is up the first card or row is pushed clear
    // of it instead of starting underneath it.
    val reorderInset = if (reorderMode) ReorderBarHeight else 0.dp
    val glass = rememberGlassBackdrop(Bg0)
    // The last row scrolls clear of the selection drawer, as on the photo grids.
    val gridBottom = eu.akoos.photos.presentation.gallery.selectionGridBottomPadding(120.dp, selecting)

    Box(
        modifier = Modifier
            .fillMaxSize()
            // A tap on empty grid space drops the search keyboard, the same as a scroll does.
            .pointerInput(Unit) { detectTapGestures { keyboardController?.hide() } },
    ) {
        PullToRefreshBox(
            isRefreshing = state.isLoading,
            onRefresh = { viewModel.pullRefresh() },
            state = pullRefreshState,
            modifier = Modifier.fillMaxSize().glassSource(glass),
            indicator = {},
        ) {
            when {
                state.isLoading && albums.isEmpty() && !searching ->
                    // Skeleton placeholder grid — must use the SAME paddings, spacings, and
                    // header structure as the real grid below, otherwise the transition into
                    // real content reflows visibly (placeholders shift to new positions when
                    // the cards arrive).
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(if (listView) 1 else columns),
                        contentPadding = if (listView) listPadding() else PaddingValues(
                            top = topPadding + 12.dp,
                            start = 20.dp,
                            end = 20.dp,
                            bottom = 120.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(if (listView) 0.dp else 20.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        items(6) {
                            if (listView) {
                                ShimmerAlbumRow()
                            } else {
                                eu.akoos.photos.presentation.common.ShimmerAlbumCard()
                            }
                        }
                    }

                // Nothing to show for the active filter and query → centred empty state. While a
                // query is present this is a search miss, so it carries the search-specific line
                // instead of the "no albums yet" copy.
                gridContent.isEmpty ->
                    Column(
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(horizontal = 32.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (searching) {
                            Text(
                                stringResource(R.string.albums_search_no_results),
                                color = FgDim, fontSize = 14.sp,
                            )
                        } else {
                            // Device-only filter has no Drive albums, where the cloud-worded copy
                            // would be wrong, so a device-folder line shows instead. The Excluded
                            // view only says that nothing is off the grid.
                            Text(
                                stringResource(
                                    when (displayFilter) {
                                        AlbumDisplayFilter.All, AlbumDisplayFilter.Cloud -> R.string.albums_empty_title
                                        AlbumDisplayFilter.Local -> R.string.albums_empty_local
                                        AlbumDisplayFilter.Excluded -> R.string.albums_excluded_empty
                                    },
                                ),
                                color = FgPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold,
                            )
                            if (displayFilter == AlbumDisplayFilter.All || displayFilter == AlbumDisplayFilter.Cloud) {
                                Spacer(Modifier.height(6.dp))
                                Text(stringResource(R.string.albums_empty_subtitle), color = FgDim, fontSize = 14.sp)
                            }
                        }
                    }

                // Common stream: cloud albums + device folders in one flat grid, narrowed by the
                // Albums-tab toggle pill (All / Cloud / Local / Excluded) through [gridContent]. No
                // section headers: the pill is the only grouping control.
                else ->
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(if (listView) 1 else columns),
                        state = gridState,
                        contentPadding = if (listView) listPadding(reorderInset, gridBottom) else PaddingValues(
                            top = topPadding + 12.dp + reorderInset,
                            start = 20.dp,
                            end = 20.dp,
                            bottom = gridBottom,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(if (listView) 0.dp else 20.dp),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        // Search results are albums only, so the pinned Collection card steps aside
                        // while a query is present, and it stays off the grid while its switch on
                        // the Albums settings page is off or the Excluded view is up.
                        if (collectionCardShown) {
                            item(key = "library_views", span = { GridItemSpan(maxLineSpan) }) {
                                LibraryViewsRow(
                                    padded = listView,
                                    peopleVisible = peopleVisible,
                                    onMemoriesClick = onMemoriesClick,
                                    onMapClick = onMapClick,
                                    onCalendarClick = onCalendarClick,
                                    onPeopleClick = onPeopleClick,
                                    onOfflineClick = onOfflineClick,
                                    onSharedClick = onSharedClick,
                                    sharedBadge = sharedBadge,
                                    onHiddenClick = onHiddenClick,
                                )
                            }
                        }
                        // A row has room for its own options button, which opens the album's sheet.
                        // Arranging picks a row up and moves it as it does a card, held
                        // to the one column. The rows do not sway, since a full-width row tilting
                        // would cross its neighbours; a drag handle marks them instead. Same keys as
                        // the cards, so switching keeps the scroll place.
                        if (displayFilter != AlbumDisplayFilter.Local && listView) {
                            items(
                                gridContent.cloudAlbums,
                                key = { "cloud_${it.linkId}" },
                            ) { album ->
                                val dragged = album.linkId == draggedAlbumId
                                CloudAlbumRow(
                                    album = album,
                                    resolveCoverGif = viewModel::resolveCoverGif,
                                    arranging = reorderMode,
                                    selected = if (selecting) album.linkId in selectedIds else null,
                                    onClick = { if (selecting) toggleAlbum(album.linkId) else onAlbumClick(album) },
                                    onLongClick = if (pickMode) null else ({ toggleAlbum(album.linkId) }),
                                    onOptionsClick = if (pickMode) null else ({ cloudAlbumSheetFor = album }),
                                    modifier = Modifier
                                        .animateItem(placementSpec = if (dragged) null else ArrangeSlotSpring)
                                        .zIndex(if (dragged) 1f else 0f)
                                        .graphicsLayer { translationY = if (dragged) dragOffset.y else 0f }
                                        .then(if (dragged) Modifier.background(Bg2, LiftedRowShape) else Modifier)
                                        .then(arrangeGesture(album.linkId)),
                                )
                            }
                        }
                        if (displayFilter != eu.akoos.photos.presentation.gallery.AlbumDisplayFilter.Local && !listView) {
                            items(
                                gridContent.cloudAlbums,
                                key = { "cloud_${it.linkId}" },
                            ) { album ->
                                val dragged = album.linkId == draggedAlbumId
                                // The lifted card is already following the finger and needs no
                                // invitation to be picked up.
                                val wobble = rememberReorderWobble(
                                    active = reorderMode && !dragged,
                                    seed = album.linkId.hashCode(),
                                )
                                // Only the cloud cards go inert while arranging: opening an album
                                // or reopening the sheet mid-arrangement would both be a surprise,
                                // and the mode leaves their gestures free for the arrangement
                                // itself. The Memories card and the device folders below are not
                                // part of the arrangement, so they keep their own taps.
                                CloudAlbumCard(
                                    album       = album,
                                    resolveCoverGif = viewModel::resolveCoverGif,
                                    interactionsEnabled = !reorderMode,
                                    selected    = if (selecting) album.linkId in selectedIds else null,
                                    onClick     = { if (selecting) toggleAlbum(album.linkId) else onAlbumClick(album) },
                                    onLongClick = { if (!pickMode) toggleAlbum(album.linkId) },
                                    modifier = Modifier
                                        .animateItem(placementSpec = if (dragged) null else ArrangeSlotSpring)
                                        .zIndex(if (dragged) 1f else 0f)
                                        // Read inside the layer block, so a frame of sway costs a
                                        // redraw of this card rather than a recomposition.
                                        .graphicsLayer {
                                            translationX = if (dragged) dragOffset.x else 0f
                                            translationY = if (dragged) dragOffset.y else 0f
                                            rotationZ = wobble.value
                                        }
                                        .then(arrangeGesture(album.linkId)),
                                )
                            }
                        }
                        if (displayFilter != eu.akoos.photos.presentation.gallery.AlbumDisplayFilter.Cloud) {
                            items(
                                gridContent.deviceFolders,
                                key = { "devfolder_${it.name}" },
                            ) { folder ->
                                val metaText = photoVideoCountText(
                                    folder.itemCount - folder.videoCount, folder.videoCount,
                                )
                                if (listView) {
                                    UnifiedAlbumRow(
                                        coverModel = folder.coverUri?.let(Uri::parse),
                                        coverIsGif = folder.coverIsGif,
                                        title = folder.name,
                                        metaText = metaText,
                                        isDeviceFolder = true,
                                        onClick = { if (!selecting) onDeviceFolderClick(folder.name) },
                                        onLongClick = if (pickMode) null else ({ if (!selecting) deviceFolderSheetFor = folder }),
                                        onOptionsClick = if (pickMode || selecting) null else ({ deviceFolderSheetFor = folder }),
                                    )
                                } else {
                                    UnifiedAlbumCard(
                                        coverModel = folder.coverUri?.let(Uri::parse),
                                        coverIsGif = folder.coverIsGif,
                                        title = folder.name,
                                        metaText = metaText,
                                        isDeviceFolder = true,
                                        onClick = { if (!selecting) onDeviceFolderClick(folder.name) },
                                        onLongClick = { if (!pickMode && !selecting) deviceFolderSheetFor = folder },
                                    )
                                }
                            }
                        }
                    }
            }
        }

        // Reorder-mode bar: says the mode is on and offers the single way out. Mirrors the
        // selection-mode header used on the photo grids (close bubble + state pill), sitting under
        // the host's floating header because this screen is a pager page and does not own the top
        // of the window. Opaque fill so it stays readable with album covers scrolling beneath it.
        if (reorderMode) {
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = topPadding, start = 20.dp, end = 20.dp)
                    .height(ReorderBarHeight),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IconBubble(
                    icon = Icons.Default.Close,
                    contentDescription = stringResource(R.string.close),
                    onClick = { reorderMode = false },
                    diameter = 40.dp,
                    iconSize = 20.dp,
                    background = PillBg,
                    borderColor = PillBorder,
                    tint = FgPrimary,
                )
                Row(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(PillBgOpaque)
                        .border(0.5.dp, PillBorder, RoundedCornerShape(999.dp))
                        .padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Default.DragHandle, null, tint = Accent, modifier = Modifier.size(18.dp))
                    Text(
                        stringResource(R.string.albums_reorder),
                        color = FgPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        // Fast-scroll handle for long album / device-folder grids. Two-column grid, so it only
        // earns its keep past several rows — gate on a screenful's worth of cells. No date axis
        // here, so it's a plain scroll-position thumb (no label).
        ScrollScrubber(
            gridState = gridState,
            topPadding = topPadding + 12.dp,
            bottomPadding = 24.dp,
            minItemsToShow = 12,
        )

        AlbumSelectionDrawer(
            albums = selectedAlbums,
            selectableCount = shownAlbumIds.size,
            bulkRun = state.bulkRun,
            glass = glass,
            contentScrolling = { gridState.isScrollInProgress },
            onDismiss = { if (!bulkBusy) selectedIds = emptySet() },
            onSelectAll = { selectedIds = shownAlbumIds.toSet() },
            onDownload = { viewModel.downloadAlbums(selectedAlbums) },
            onHide = { bulkAsk = AlbumBulkAsk.Hide(selectedAlbums.map { it.linkId }) },
            onDelete = { bulkAsk = AlbumBulkAsk.Delete(selectedAlbums.map { it.linkId }) },
            onMore = { album ->
                selectedIds = emptySet()
                cloudAlbumSheetFor = album
            },
            modifier = Modifier.align(Alignment.BottomCenter),
        )

        eu.akoos.photos.presentation.common.ThemedSnackbarHost(
            snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .snackbarAboveBars(96.dp),
        )
    }

    // ── Delete Album confirmation dialog ──────────────────────────────────────
    // AlbumService.deleteAlbum passes deleteAlbumPhotos=0, so only the album container
    // is removed — the photos themselves stay in Proton Drive. Uses a dedicated string
    // (not the in-album multi-delete confirmation, which IS destructive) so the copy
    // accurately describes the container-only delete instead of promising to
    // "permanently delete the original".
    albumToDelete?.let { album ->
        ConfirmDialog(
            title = "\"${album.name}\"",
            message = stringResource(R.string.delete_album_container_warning),
            confirmLabel = stringResource(R.string.delete_button_permanently),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = { viewModel.deleteAlbum(album.linkId); albumToDelete = null },
            onDismiss = { albumToDelete = null },
            destructive = true,
        )
    }

    // ── Second confirmation, raised by the server, not by us ──────────────────
    // The delete above asks for no photo deletion, and Drive refuses it outright when the album
    // holds the only copy of some photos. That happens once someone the album was shared with has
    // contributed: their photo arrives as a copy parented to the album and never enters this
    // library, so removing the album really would destroy it. Nothing has been touched at this
    // point, the album is still there, and the user gets to decide with the fact in front of them.
    state.deleteWouldLosePhotosFor?.let { albumLinkId ->
        ConfirmDialog(
            title = stringResource(R.string.albums_delete_would_lose_title),
            message = stringResource(R.string.albums_delete_would_lose_body),
            confirmLabel = stringResource(R.string.albums_delete_would_lose_action),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = { viewModel.deleteAlbum(albumLinkId, deletePhotosToo = true) },
            onDismiss = { viewModel.dismissDeleteWouldLosePhotos() },
            destructive = true,
        )
    }

    when (val ask = bulkAsk) {
        is AlbumBulkAsk.Delete -> ConfirmDialog(
            title = pluralStringResource(R.plurals.albums_bulk_delete_title, ask.ids.size, ask.ids.size),
            message = stringResource(if (ask.ids.size == 1) R.string.albums_bulk_delete_message_one else R.string.albums_bulk_delete_message),
            confirmLabel = stringResource(R.string.delete_button_permanently),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = { viewModel.deleteAlbums(ask.ids); bulkAsk = null },
            onDismiss = { bulkAsk = null },
            destructive = true,
        )
        is AlbumBulkAsk.Hide -> ConfirmDialog(
            title = pluralStringResource(R.plurals.albums_bulk_hide_title, ask.ids.size, ask.ids.size),
            message = stringResource(if (ask.ids.size == 1) R.string.albums_bulk_hide_message_one else R.string.albums_bulk_hide_message),
            confirmLabel = stringResource(R.string.albums_bulk_hide_label),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = { viewModel.hideAlbums(ask.ids); bulkAsk = null },
            onDismiss = { bulkAsk = null },
        )
        null -> Unit
    }

    // The bulk counterpart of the dialog above: the server held these albums back, and the user
    // decides once for all of them.
    if (state.bulkStranded.isNotEmpty()) {
        ConfirmDialog(
            title = stringResource(R.string.albums_bulk_stranded_title),
            message = stringResource(R.string.albums_bulk_stranded_body),
            confirmLabel = stringResource(R.string.albums_delete_would_lose_action),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = { viewModel.deleteAlbums(state.bulkStranded, deletePhotosToo = true) },
            onDismiss = { viewModel.dismissBulkStranded() },
            destructive = true,
        )
    }

    // ── Create Album dialog ────────────────────────────────────────────────────
    if (showCreateDialog) {
        var albumName by remember { mutableStateOf("") }
        AppModalSheet(
            onDismissRequest = { showCreateDialog = false; albumName = "" },
            containerColor = SheetBg,
            scrimColor = Color.Black.copy(alpha = 0.5f),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 36.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Text(stringResource(R.string.albums_new_album), color = FgPrimary, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)

                OutlinedTextField(
                    value = albumName,
                    onValueChange = { albumName = it },
                    placeholder = { Text(stringResource(R.string.albums_create_album_hint), color = FgMute) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedBorderColor   = Accent,
                        unfocusedBorderColor = Line2,
                        focusedTextColor     = FgPrimary,
                        unfocusedTextColor   = FgPrimary,
                        cursorColor          = Accent,
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = {
                        if (albumName.trim().isNotEmpty()) {
                            viewModel.createAlbum(albumName)
                            showCreateDialog = false
                            albumName = ""
                        }
                    }),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = { showCreateDialog = false; albumName = "" }) {
                        Text(stringResource(R.string.cancel), color = FgDim)
                    }
                    TextButton(
                        onClick = {
                            viewModel.createAlbum(albumName)
                            showCreateDialog = false
                            albumName = ""
                        },
                        enabled = albumName.trim().isNotEmpty(),
                    ) { Text(stringResource(R.string.albums_create_album), color = Accent, fontWeight = FontWeight.SemiBold) }
                }
            }
        }
    }

    // ── Cloud-album long-press action sheet ──────────────────────────────────
    // Share hands the album to the host, which opens it with its share drawer up. Delete maps to the
    // existing albumToDelete confirm path, and rename opens the sheet below which calls
    // renameCloudAlbum via the action-flow helper. The three rows that run on the album's members
    // hand it over with an intent instead, for the album screen to carry out on arrival.
    cloudAlbumSheetFor?.let { album ->
        val excludedFromGrid = AlbumsGridExclusion.isAlbumExcluded(state.excludedFromGrid, album.linkId)
        CloudAlbumActionSheet(
            album = album,
            sheetState = cloudAlbumSheetState,
            sortMode = state.viewChoices.sortOfAlbum(album.linkId),
            grouping = state.viewChoices.groupingOfAlbum(album.linkId),
            isHiddenFromTimeline = AlbumTimelineHide.isExcluded(state.timelineExcludedAlbumIds, album.linkId, state.timelineHideAll),
            isExcludedFromGrid = excludedFromGrid,
            onDismiss = { cloudAlbumSheetFor = null },
            onShare = { onAlbumShareClick(album) },
            onRename = { cloudAlbumRenameFor = album },
            onToggleHiddenFromTimeline = { viewModel.toggleAlbumHiddenFromTimeline(album.linkId) },
            onHide = { viewModel.hideAlbum(album.linkId) },
            onToggleExcludedFromGrid = { viewModel.setAlbumExcludedFromGrid(album.linkId, exclude = !excludedFromGrid) },
            // Arranging works on the cards the normal views show, so the Excluded view leaves it out.
            onReorder = if (albumsArrangeOffered(displayFilter)) ({ reorderMode = true }) else null,
            onDelete = { albumToDelete = album },
            onSortSelected = { mode -> viewModel.setAlbumPhotoSortMode(album.linkId, mode) },
            onGroupingSelected = { grouping -> viewModel.setAlbumPhotoGrouping(album.linkId, grouping) },
            onOpenAction = { action -> onAlbumActionClick(album, action) },
        )
    }

    // ── Device-folder long-press action sheet ────────────────────────────────
    // The folder screen's own drawer, offering the same rows. The grid holds a cover and a count per
    // bucket, not a photo list, so the rows that need the whole folder in hand — the back-up and the
    // slideshow, which want the player too — hand the folder to its own screen with the action to
    // carry out on arrival. The hide stays here: it resolves the one bucket it acts on and reports
    // through the host's progress pill, so taking a card off this grid never leaves it. The delete
    // stays here for the same reason: the host reads the bucket, asks, and runs it through the
    // selection delete's own path. The rest are the per-folder preferences, the sort direction and
    // the grouping, each writing the same key the folder screen and Settings write.
    deviceFolderSheetFor?.let { folder ->
        val excludedFromGrid = AlbumsGridExclusion.isFolderExcluded(state.excludedFromGrid, folder.name)
        DeviceFolderActionsSheet(
            sheetState = deviceFolderSheetState,
            folderName = folder.name,
            isMirroredAsAlbum = folder.name in state.folderPrefs.mirroredAsAlbum,
            isExcludedFromBackup = folder.name in state.folderPrefs.excludedFromBackup,
            isHiddenFromTimeline = folder.name in state.folderPrefs.hiddenFromTimeline,
            // A card on this grid stands for photos that are on the device, so its hide row always
            // puts something away and is never already done — even where the vault holds more of the
            // same folder from an earlier hide.
            isHiddenCard = false,
            isSignedIn = isSignedIn,
            sortMode = state.viewChoices.sortOfFolder(folder.name),
            grouping = state.viewChoices.groupingOfFolder(folder.name),
            onDismiss = { deviceFolderSheetFor = null },
            onBackUp = { asMirror ->
                onDeviceFolderActionClick(
                    folder.name,
                    if (asMirror) DeviceFolderOpenAction.BackUpAndMirror
                    else DeviceFolderOpenAction.BackUpToTimeline,
                )
            },
            onSlideshow = { onDeviceFolderActionClick(folder.name, DeviceFolderOpenAction.Slideshow) },
            onToggleMirrorAsAlbum = { viewModel.toggleFolderMirrorAsAlbum(folder.name) },
            onToggleExcludedFromBackup = { viewModel.toggleFolderExcludedFromBackup(folder.name) },
            onToggleHiddenFromTimeline = { viewModel.toggleFolderHiddenFromTimeline(folder.name) },
            onToggleHiddenCard = { onHideDeviceFolder(folder.name) },
            onSortSelected = { mode -> viewModel.setDeviceFolderSortMode(folder.name, mode) },
            onGroupingSelected = { grouping -> viewModel.setDeviceFolderGrouping(folder.name, grouping) },
            // Offered on Android 10+ inside the sheet; the move behind it brings a mirrored folder's album along.
            onRename = { deviceFolderRenameFor = folder },
            isExcludedFromGrid = excludedFromGrid,
            onToggleExcludedFromGrid = { viewModel.setFolderExcludedFromGrid(folder.name, exclude = !excludedFromGrid) },
            onDeleteFolder = { onDeleteDeviceFolder(folder.name) },
        )
    }

    // ── Cloud-album rename sheet ─────────────────────────────────────────────
    cloudAlbumRenameFor?.let { album ->
        // Resolved here (composable scope) so the scope.launch lambda below — which runs off
        // the composition — can format it without calling stringResource in a non-composable.
        val renamedToTemplate = stringResource(R.string.albums_renamed_to)
        EditFieldSheet(
            title = stringResource(R.string.album_rename),
            hint = stringResource(R.string.albums_create_album_hint),
            initialValue = album.name,
            singleLine = true,
            confirmLabel = stringResource(R.string.album_rename_confirm),
            canConfirm = { AlbumRenameInput.isAcceptable(it, album.name) },
            onDismiss = { cloudAlbumRenameFor = null },
            onSave = { entered ->
                val target = entered.trim()
                scope.launch {
                    handleAlbumActionFlow(
                        actionFlow = viewModel.renameCloudAlbum(album.linkId, album.name, target),
                        doneMessage = renamedToTemplate.format(target),
                    )
                }
            },
        )
    }

    // ── Device-folder rename sheet ───────────────────────────────────────────
    // The device-folder counterpart of the cloud-album rename above: the same field prefilled with the
    // folder's name, but the rename relocates its photos into a new DCIM directory. The confirmation
    // snackbar rides folderRenameConfirmation once the move lands.
    deviceFolderRenameFor?.let { folder ->
        EditFieldSheet(
            title = stringResource(R.string.folder_rename),
            hint = stringResource(R.string.albums_create_album_hint),
            initialValue = folder.name,
            singleLine = true,
            confirmLabel = stringResource(R.string.album_rename_confirm),
            canConfirm = { AlbumRenameInput.isAcceptable(it, folder.name) },
            onDismiss = { deviceFolderRenameFor = null },
            onSave = { entered -> viewModel.renameDeviceFolder(folder.name, entered) },
        )
    }

}

/**
 * Bottom sheet that opens on long-press of a cloud album card. It offers what the album's own drawer
 * offers, so the shortest route to an album's actions is not the poorer one: add photos, share,
 * download all, slideshow, rename, hide, exclude, reorder, sort, delete.
 *
 * The album drawer's [AlbumViewOptions] chips lead, then the sections follow the app's action-sheet
 * taxonomy: what runs on the album's photos, then the album's settings, then what cannot be undone
 * below a rule. The sort direction and the grouping are each one global choice every album shares,
 * so [sortMode] and [grouping] are the ones in force rather than this album's own.
 *
 * Who is looking decides several of them: share, download, rename and delete belong to the owner,
 * matching what the album's own drawer offers a guest, so a shared album shows what is still the
 * guest's to make. Hide is one of those: it writes a client-side id set, so a guest hiding a shared
 * album takes the card out of their own grid and touches neither Drive nor the owner. Keeping the
 * album's photos out of the main feed is the weaker choice beside it, on its own id set: the card
 * stays on the grid and the photos stay in search, on the map, in the calendar and in every picker,
 * so it carries a tick and reverses on a second tap. Lighter still is excluding the album from the
 * grid: only the card goes, into the Excluded view, where the same row puts it back. Adding follows
 * the album's write grant rather than ownership, which is what lets an editor contribute. Reorder is
 * the odd one out: it acts on the grid rather than on this album, and is here because the press that
 * opens this sheet is the same press a rearrangement starts from.
 *
 * The three [AlbumOpenAction] rows leave through [onOpenAction] instead of acting here: each of them
 * runs on the album's members, which this grid never holds, and each reports through a confirmation,
 * a progress pill or a picker that belongs to the album screen. An empty album drops the two that
 * would have nothing to work on and keeps the one that fills it.
 *
 * Cloud rename is wired through `AlbumsViewModel.renameCloudAlbum` which round-trips through
 * `DrivePhotoRepository.renameAlbum`. Hide is client-side only via `AlbumsViewModel.hideAlbum`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CloudAlbumActionSheet(
    album: Album,
    sheetState: SheetState,
    sortMode: AlbumPhotoSortMode,
    grouping: AlbumPhotoGrouping = AlbumPhotoGrouping.Default,
    /** True while this album's photos are kept out of the main feed. About the photos, which
     *  [onHide] is not: that one takes the album itself out of every list. */
    isHiddenFromTimeline: Boolean,
    /** True while the album's card is off the grid, which turns [onToggleExcludedFromGrid]'s row into
     *  its way back. */
    isExcludedFromGrid: Boolean,
    onDismiss: () -> Unit,
    onShare: () -> Unit,
    onRename: () -> Unit,
    onToggleHiddenFromTimeline: () -> Unit,
    onHide: () -> Unit,
    onToggleExcludedFromGrid: () -> Unit,
    /** Null drops the reorder row. */
    onReorder: (() -> Unit)?,
    onDelete: () -> Unit,
    onSortSelected: (AlbumPhotoSortMode) -> Unit,
    /** Null drops the grouping row. */
    onGroupingSelected: ((AlbumPhotoGrouping) -> Unit)? = null,
    onOpenAction: (AlbumOpenAction) -> Unit,
) {
    val colors = AppColors.current
    val scope = rememberCoroutineScope()
    // Slide the drawer away before the action lands, so the rename sheet or the delete confirmation
    // never opens behind a sheet that is still on screen.
    fun close(action: () -> Unit) {
        scope.launch { sheetState.hide() }.invokeOnCompletion {
            onDismiss()
            action()
        }
    }

    AppModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.sheetBg,
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        // Height-capped + scroll so a short device never clips the last row.
        val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.8f).dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
        ) {
            // Gaps are the explicit spacers alone, the same 8dp between rows and 20dp above a
            // heading its two sibling drawers keep.
            Text(
                "\"${album.name}\"",
                color = colors.fgPrimary,
                fontSize = 18.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
            )

            AlbumViewOptions(
                sortMode = sortMode,
                onSortSelected = onSortSelected,
                grouping = grouping,
                onGroupingSelected = onGroupingSelected,
            )

            // A guest's drawer on an album they can neither add to nor play holds nothing that runs
            // on the photos, and drops this group rather than heading an empty one.
            val hasPhotoActions =
                album.canAddPhotos || !album.isSharedWithMe || album.photoCount > 0
            if (hasPhotoActions) {
                ActionSheetSectionHeading(stringResource(R.string.action_sheet_actions_heading))
                if (album.canAddPhotos) {
                    ActionSheetRow(
                        icon = Icons.Default.Add,
                        title = stringResource(R.string.album_add_photos),
                        onClick = { close { onOpenAction(AlbumOpenAction.AddPhotos) } },
                    )
                }
                if (!album.isSharedWithMe) {
                    if (album.canAddPhotos) Spacer(Modifier.height(8.dp))
                    // Ticked once the album is shared, the same mark the album's own drawer carries.
                    ActionSheetRow(
                        icon = Icons.Default.Share,
                        title = stringResource(R.string.albums_share_button),
                        onClick = { close(onShare) },
                        showCheck = album.isShared,
                    )
                    // A guest's copy of an album is saved from the Shared tab, which owns that flow
                    // and its wording, so this stays the owner's plain download.
                    if (album.photoCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        ActionSheetRow(
                            icon = Icons.Default.FileDownload,
                            title = stringResource(R.string.albums_download_all),
                            onClick = { close { onOpenAction(AlbumOpenAction.DownloadAll) } },
                        )
                    }
                    // Editing an album photo's date + place opens the same editor the timeline and
                    // folders use, over every member set for all. Own albums only, same as download.
                    if (album.photoCount > 0) {
                        Spacer(Modifier.height(8.dp))
                        ActionSheetRow(
                            icon = Icons.Default.EditNote,
                            title = stringResource(R.string.metadata_editor_edit_metadata),
                            onClick = { close { onOpenAction(AlbumOpenAction.EditMetadata) } },
                        )
                    }
                }
                if (album.photoCount > 0) {
                    if (album.canAddPhotos || !album.isSharedWithMe) Spacer(Modifier.height(8.dp))
                    ActionSheetRow(
                        icon = Icons.Default.PlayArrow,
                        title = stringResource(R.string.viewer_play_slideshow),
                        onClick = { close { onOpenAction(AlbumOpenAction.Slideshow) } },
                    )
                }
            }

            // Hide and exclude are on every card, so this group is never empty.
            ActionSheetSectionHeading(stringResource(R.string.action_sheet_settings_heading))
            if (!album.isSharedWithMe) {
                ActionSheetRow(
                    icon = Icons.Default.Edit,
                    title = stringResource(R.string.album_rename),
                    onClick = { close(onRename) },
                )
                Spacer(Modifier.height(8.dp))
            }
            // The weaker of the two hides, and the one that carries a tick: it writes the same
            // per-album key the Settings picker does, so the state is the current one wherever it
            // was set. The row below is the stronger action and stays a one-way choice.
            ActionSheetRow(
                icon = Icons.Default.HideImage,
                title = stringResource(R.string.device_folder_hide_from_timeline),
                onClick = { close(onToggleHiddenFromTimeline) },
                showCheck = isHiddenFromTimeline,
            )
            Spacer(Modifier.height(8.dp))
            ActionSheetRow(
                icon = Icons.Default.VisibilityOff,
                title = stringResource(R.string.albums_hide_album),
                onClick = { close(onHide) },
            )
            Spacer(Modifier.height(8.dp))
            ActionSheetRow(
                icon = if (isExcludedFromGrid) Icons.Default.GridOn else Icons.Default.GridOff,
                title = stringResource(
                    if (isExcludedFromGrid) R.string.albums_show_in_albums else R.string.albums_exclude_from_albums,
                ),
                onClick = { close(onToggleExcludedFromGrid) },
            )
            if (onReorder != null) {
                Spacer(Modifier.height(8.dp))
                ActionSheetRow(
                    icon = Icons.Default.DragHandle,
                    title = stringResource(R.string.albums_reorder),
                    onClick = { close(onReorder) },
                )
            }

            if (!album.isSharedWithMe) {
                // Deleting takes the album off Drive, so it keeps the rule above it and the red
                // treatment it carries everywhere else.
                HorizontalDivider(color = colors.line2, modifier = Modifier.padding(vertical = 16.dp))
                ActionSheetRow(
                    icon = Icons.Default.DeleteOutline,
                    title = stringResource(R.string.delete_button_permanently),
                    onClick = { close(onDelete) },
                    destructive = true,
                )
            }
        }
    }
}

// ── Album cards ────────────────────────────────────────────────────────────────

private fun shareBadgeOf(album: Album): AlbumShareBadge = when {
    album.isSharedWithMe -> AlbumShareBadge.SharedWithMe
    album.isShared       -> AlbumShareBadge.SharedByMe
    else                 -> AlbumShareBadge.None
}

@Composable
private fun CloudAlbumCard(
    album: Album,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongClick: () -> Unit = {},
    interactionsEnabled: Boolean = true,
    selected: Boolean? = null,
    resolveCoverGif: suspend (String) -> String? = { null },
) {
    // Cloud Album entity has no per-mime-type breakdown, so we only have a total to show.
    // Using the media-neutral count_items_plural keeps "1 item" / "N items" pluralisation
    // correct without promising a photos-vs-videos split we can't compute without per-album
    // child fetches.
    // With cover autoplay on, swap the still thumbnail for the resolved full-res GIF so the default
    // loader animates it; every other case keeps the static thumbnail unchanged.
    val coverModel = rememberCoverGifModel(album.coverLinkId, album.coverThumbnailUrl, resolveCoverGif)
    UnifiedAlbumCard(
        coverModel  = coverModel,
        title       = album.name,
        metaText    = androidx.compose.ui.res.pluralStringResource(
            R.plurals.count_items_plural, album.photoCount, album.photoCount,
        ),
        shareBadge  = shareBadgeOf(album),
        cloudBadge  = AlbumCloudBadge.Cloud,
        interactionsEnabled = interactionsEnabled,
        selected    = selected,
        onClick     = onClick,
        onLongClick = onLongClick,
        modifier    = modifier,
    )
}

/** [CloudAlbumCard] as a list row. The options button opens the album's sheet and a long press selects
 *  the row, except while [arranging], when the row is the arrangement's to move. */
@Composable
private fun CloudAlbumRow(
    album: Album,
    onClick: () -> Unit,
    onOptionsClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    selected: Boolean? = null,
    arranging: Boolean = false,
    resolveCoverGif: suspend (String) -> String? = { null },
) {
    val coverModel = rememberCoverGifModel(album.coverLinkId, album.coverThumbnailUrl, resolveCoverGif)
    UnifiedAlbumRow(
        coverModel     = coverModel,
        title          = album.name,
        metaText       = pluralStringResource(R.plurals.count_items_plural, album.photoCount, album.photoCount),
        shareBadge     = shareBadgeOf(album),
        cloudBadge     = AlbumCloudBadge.Cloud,
        arranging      = arranging,
        selected       = selected,
        onClick        = onClick,
        onLongClick    = onLongClick,
        onOptionsClick = onOptionsClick,
        modifier       = modifier,
    )
}

/**
 * The row of small tiles that opens the Collection and the other ways to browse the library, first in
 * the album grid while [albumsCollectionCardShown] holds. It is one full-width item, so the albums
 * after it keep their place whatever the number of tiles. [padded] adds the page's side margin for the
 * list view, whose rows carry their own.
 */
@Composable
private fun LibraryViewsRow(
    padded: Boolean,
    peopleVisible: Boolean,
    onMemoriesClick: () -> Unit,
    onMapClick: () -> Unit,
    onCalendarClick: () -> Unit,
    onPeopleClick: (() -> Unit)?,
    onOfflineClick: (() -> Unit)?,
    onSharedClick: (() -> Unit)?,
    sharedBadge: Boolean,
    onHiddenClick: (() -> Unit)?,
) {
    val context = LocalContext.current
    val savedOrder by remember {
        context.settingsDataStore.data.map { it[SettingsKeys.ALBUMS_TILE_ORDER] }
    }.collectAsState(initial = null)
    val hidden by remember {
        context.settingsDataStore.data.map { it[SettingsKeys.ALBUMS_TILE_HIDDEN] ?: emptySet() }
    }.collectAsState(initial = emptySet())
    val tiles = remember(savedOrder, hidden, peopleVisible, onPeopleClick, onOfflineClick, onSharedClick, onHiddenClick) {
        resolveTileOrder(savedOrder).filter { tile ->
            tile.name !in hidden && when (tile) {
                LibraryTile.People -> peopleVisible && onPeopleClick != null
                LibraryTile.Offline -> onOfflineClick != null
                LibraryTile.Shared -> onSharedClick != null
                LibraryTile.Hidden -> onHiddenClick != null
                else -> true
            }
        }
    }
    // A swipe along the strip belongs to the strip. When the tiles all fit it turns nothing; when they
    // overflow, a drag that is scrolling them stays with the strip even once it reaches an end, so the
    // tab behind does not follow it, and only a fresh drag from that end turns the tab.
    val scrollState = rememberScrollState()
    val stripOwnsDrag = remember(scrollState) {
        object : NestedScrollConnection {
            private var scrolled = false

            override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                if (consumed.x != 0f) scrolled = true
                return if (scrolled) Offset(available.x, 0f) else Offset.Zero
            }

            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                val owned = scrolled
                scrolled = false
                return if (owned) available else Velocity.Zero
            }
        }
    }
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .nestedScroll(stripOwnsDrag)
            .pointerInput(scrollState) {
                detectHorizontalDragGestures { change, dragAmount ->
                    val overflows = scrollState.maxValue > 0
                    val canMove = (dragAmount < 0 && scrollState.canScrollForward) ||
                        (dragAmount > 0 && scrollState.canScrollBackward)
                    if (!overflows || canMove) change.consume()
                }
            },
    ) {
        val gap = 12.dp
        val sidePad = if (padded) 20.dp else 0.dp
        // With more tiles than fit, they are sized so the last one shows only in part and fades out,
        // which says the strip scrolls. Few enough tiles keep their plain size. The width is capped so a
        // wide screen keeps the tiles close together instead of stretching the gaps between the icons.
        val tileWidth = if (tiles.size > 4) ((maxWidth - sidePad * 2 - gap * 3) / 3.5f).coerceAtMost(100.dp) else 72.dp
        val fadeColor = AppColors.current.bg0
        val scrolledAway by remember { derivedStateOf { scrollState.value > 0 } }
        val moreAhead by remember { derivedStateOf { scrollState.value < scrollState.maxValue } }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                .padding(horizontal = sidePad)
                .padding(bottom = if (padded) 12.dp else 0.dp),
            horizontalArrangement = Arrangement.spacedBy(gap),
        ) {
            tiles.forEach { tile ->
                val onClick = when (tile) {
                    LibraryTile.Collection -> onMemoriesClick
                    LibraryTile.Shared -> onSharedClick ?: {}
                    LibraryTile.Hidden -> onHiddenClick ?: {}
                    LibraryTile.Map -> onMapClick
                    LibraryTile.Calendar -> onCalendarClick
                    LibraryTile.People -> onPeopleClick ?: {}
                    LibraryTile.Offline -> onOfflineClick ?: {}
                }
                ViewTile(tile.icon, tile.label, onClick, badge = tile == LibraryTile.Shared && sharedBadge, width = tileWidth)
            }
        }
        if (moreAhead) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .width(44.dp)
                    .fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(Color.Transparent, fadeColor))),
            )
        }
        if (scrolledAway) {
            Box(
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .width(44.dp)
                    .fillMaxHeight()
                    .background(Brush.horizontalGradient(listOf(fadeColor, Color.Transparent))),
            )
        }
    }
}

@Composable
internal fun ViewTile(
    icon: ImageVector,
    @StringRes label: Int,
    onClick: () -> Unit,
    badge: Boolean = false,
    width: Dp = 72.dp,
) {
    Column(
        modifier = Modifier
            .width(width)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            modifier = Modifier
                .size(64.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Bg2),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = FgDim, modifier = Modifier.size(26.dp))
            if (badge) {
                Box(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(8.dp)
                        .size(10.dp)
                        .background(Accent, CircleShape),
                )
            }
        }
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(label),
            color = FgPrimary,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/** A bulk action on selected albums waiting for the user's yes. */
private sealed interface AlbumBulkAsk {
    val ids: List<String>
    data class Delete(override val ids: List<String>) : AlbumBulkAsk
    data class Hide(override val ids: List<String>) : AlbumBulkAsk
}

/**
 * The photo grids' selection drawer over selected albums. Each action is offered only when it
 * applies to every album picked ([AlbumBulk.offer]), and More actions, for one album, opens that
 * album's own sheet.
 */
@Composable
private fun AlbumSelectionDrawer(
    albums: List<Album>,
    selectableCount: Int,
    bulkRun: AlbumBulkRun?,
    glass: eu.akoos.photos.presentation.common.GlassBackdrop?,
    contentScrolling: () -> Boolean,
    onDismiss: () -> Unit,
    onSelectAll: () -> Unit,
    onDownload: () -> Unit,
    onHide: () -> Unit,
    onDelete: () -> Unit,
    onMore: (Album) -> Unit,
    modifier: Modifier = Modifier,
) {
    val offer = AlbumBulk.offer(albums)
    val busy = bulkRun != null
    fun progressOf(kind: AlbumBulkKind): Float? =
        bulkRun?.takeIf { it.kind == kind && it.total > 0 }?.let { it.done.toFloat() / it.total }
    val actions = buildList {
        if (offer.download) {
            add(
                SelectionAction(
                    icon = Icons.Default.FileDownload,
                    label = stringResource(R.string.sel_label_download),
                    onClick = onDownload,
                    enabled = !busy,
                    working = bulkRun?.kind == AlbumBulkKind.Download,
                    progress = progressOf(AlbumBulkKind.Download),
                ),
            )
        }
        if (offer.hide) {
            add(
                SelectionAction(
                    icon = Icons.Default.VisibilityOff,
                    label = stringResource(R.string.albums_bulk_hide_label),
                    onClick = onHide,
                    enabled = !busy,
                ),
            )
        }
        albums.singleOrNull()?.let { album ->
            add(
                SelectionAction(
                    icon = Icons.Default.MoreVert,
                    label = stringResource(R.string.albums_more_actions),
                    onClick = { onMore(album) },
                    enabled = !busy,
                ),
            )
        }
        if (offer.delete) {
            add(
                SelectionAction(
                    icon = Icons.Default.DeleteOutline,
                    label = stringResource(R.string.sel_label_delete),
                    onClick = onDelete,
                    tint = ErrorColor,
                    enabled = !busy,
                    working = bulkRun?.kind == AlbumBulkKind.Delete,
                    progress = progressOf(AlbumBulkKind.Delete),
                    slot = PrimarySlot.Delete,
                ),
            )
        }
    }
    // The strip shows each album's cover, keyed by the album, since two albums may share a cover photo.
    val items = remember(albums) {
        albums.map { album ->
            eu.akoos.photos.domain.entity.GalleryItem.CloudOnly(
                eu.akoos.photos.domain.entity.CloudPhoto(
                    linkId = album.linkId,
                    shareId = "",
                    volumeId = album.volumeId.orEmpty(),
                    captureTime = 0L,
                    displayName = album.name,
                    mimeType = "image/jpeg",
                    sizeBytes = 0L,
                    thumbnailUrl = album.coverThumbnailUrl,
                    revisionId = "",
                ),
            )
        }
    }
    val selectAllCount = if (busy) null else selectAllCountFor(total = selectableCount, selected = albums.size)
    SelectionDrawer(
        backdrop = glass,
        visible = albums.isNotEmpty(),
        items = items,
        actions = actions,
        onDismiss = onDismiss,
        contentScrollingProvider = contentScrolling,
        modifier = modifier,
        selectAllCount = selectAllCount,
        onSelectAll = if (selectAllCount != null) onSelectAll else null,
        countLabel = pluralStringResource(R.plurals.albums_selected_count, albums.size, albums.size),
    )
}
