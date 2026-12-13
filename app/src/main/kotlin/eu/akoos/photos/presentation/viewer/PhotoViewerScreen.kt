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

package eu.akoos.photos.presentation.viewer

import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.Panorama
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import eu.akoos.photos.presentation.common.AppModalSheet
import eu.akoos.photos.presentation.common.GlassBackdrop
import eu.akoos.photos.presentation.common.HiddenKind
import eu.akoos.photos.presentation.common.HiddenPhotoActions
import eu.akoos.photos.presentation.common.LocalGlassBackdrop
import eu.akoos.photos.presentation.common.glassPanel
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.pillSurface
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import kotlinx.coroutines.delay
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import android.os.Build
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.draw.blur
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.DriveFileMove
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.Gif
import androidx.compose.material.icons.filled.PrivacyTip
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.MotionPhotosOn
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import eu.akoos.photos.R
import eu.akoos.photos.presentation.common.ConfirmDialog
import eu.akoos.photos.presentation.common.anyMetadataEditable
import eu.akoos.photos.presentation.common.rememberAddLabelsAction
import eu.akoos.photos.presentation.gallery.MetadataStripPickerDialog
import eu.akoos.photos.presentation.gallery.MoveToFolderHost
import eu.akoos.photos.presentation.common.SecureScreenEffect
import eu.akoos.photos.presentation.common.UndoAction
import eu.akoos.photos.presentation.common.snackbarAboveBars
import eu.akoos.photos.presentation.common.snackbarObstacle
import eu.akoos.photos.presentation.lock.LocalAppLock
import eu.akoos.photos.presentation.lock.runWhenOpen
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import coil.compose.AsyncImage
import coil.compose.AsyncImagePainter
import coil.request.ImageRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.CloudUpload
import androidx.compose.material.icons.filled.OfflinePin
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.RemoveCircleOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.outlined.DeleteForever
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.RestoreFromTrash
import eu.akoos.photos.data.hidden.VaultMove
import eu.akoos.photos.data.image.ULTRA_HDR_TAG
import eu.akoos.photos.data.image.decodeUltraHdr
import eu.akoos.photos.data.ocr.InteractiveTextReads
import eu.akoos.photos.data.ocr.OcrModelPreparation
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.usecase.DeletePhotoUseCase
import eu.akoos.photos.presentation.common.LocalVideoThumb
import eu.akoos.photos.presentation.common.rememberLocalVideoThumbnail
import eu.akoos.photos.presentation.gallery.LocalThumbnailUrls
import eu.akoos.photos.presentation.gallery.rememberStoreThumbnailUrl
import eu.akoos.photos.presentation.people.NameOrMergeSheet
import eu.akoos.photos.presentation.people.NameOrMergeSubject
import eu.akoos.photos.presentation.theme.Accent
import eu.akoos.photos.presentation.theme.Bg0
import eu.akoos.photos.presentation.theme.CloudBadgeSurface
import eu.akoos.photos.presentation.theme.cloudBadgeTint
import eu.akoos.photos.presentation.theme.SheetBg
import eu.akoos.photos.presentation.theme.ErrorColor
import eu.akoos.photos.presentation.theme.FgDim
import eu.akoos.photos.presentation.theme.FgPrimary
import eu.akoos.photos.presentation.theme.PillBg
import eu.akoos.photos.presentation.theme.PillBgOpaque
import eu.akoos.photos.presentation.theme.PillBorder
import eu.akoos.photos.presentation.util.appLocale
import eu.akoos.photos.presentation.util.findActivity
import eu.akoos.photos.util.cityCountryLabel
import eu.akoos.photos.util.copySensitiveText

internal val bubbleShape = CircleShape
internal val infoPillShape = RoundedCornerShape(999.dp)

/** Local-side URI of an item that carries one (LocalOnly / Synced), else null. Used to re-pair a
 *  snapshot LocalOnly with the Synced twin it became once its upload landed. */
private fun GalleryItem.localUriOrNull(): String? = when (this) {
    is GalleryItem.LocalOnly -> local.uri
    is GalleryItem.Synced    -> local.uri
    is GalleryItem.CloudOnly -> null
}

/** How many replacements in a row one photo is followed through, a guard against a loop. */
private const val MAX_REPLACEMENT_HOPS = 8

/**
 * Reconcile the static [snapshot] handed to the viewer against the [live] timeline so the open
 * viewer reflects a photo finishing upload (LocalOnly → Synced) and any metadata refresh, without
 * losing the user's place.
 *
 * Each snapshot item is re-resolved against [live] by its stable id, or — for a snapshot
 * `LocalOnly` whose upload landed and turned it into a `Synced` (new stable id) — by a local-uri
 * match. The resolved live version is swapped in; an item absent from [live] is kept as-is. The
 * list shape and order are preserved (same size, same positions), so this is safe for every
 * surface the viewer opens from: the caller already hands a filtered list (the gallery strips
 * hidden / timeline-excluded items, albums hand their own membership), and reconciliation never
 * injects an item that wasn't in that list. Returns [snapshot] unchanged until [live] first emits.
 *
 * A Drive photo [replaced] by an edited copy (original link to copy) resolves to that copy, followed
 * through a later replacement of the copy too: the original is in the trash and the live timeline no
 * longer carries it, and a Drive-only photo has no local uri to find the copy by.
 */
internal fun reconcileViewerItems(
    snapshot: List<GalleryItem>,
    live: List<GalleryItem>,
    replaced: Map<String, String> = emptyMap(),
): List<GalleryItem> {
    if (live.isEmpty() || snapshot.isEmpty()) return distinctViewerItems(snapshot)
    val byStableId = live.associateBy { it.stableId }
    val byLocalUri = live.asSequence()
        .mapNotNull { item -> item.localUriOrNull()?.let { it to item } }
        .toMap()

    fun copyOf(stableId: String): GalleryItem? {
        var link = stableId
        repeat(MAX_REPLACEMENT_HOPS) {
            link = replaced[link] ?: return null
            byStableId[link]?.let { return it }
        }
        return null
    }

    fun resolve(item: GalleryItem): GalleryItem =
        byStableId[item.stableId]
            ?: item.localUriOrNull()?.let { byLocalUri[it] }
            ?: copyOf(item.stableId)
            ?: item

    // A device file and a Drive photo the snapshot held apart both resolve to the pair once linked.
    val resolved = distinctViewerItems(snapshot.map(::resolve))
    // Keep a STABLE list identity across no-op re-emits. The timeline feed backing the
    // gallery viewer re-emits many times a second during the cold listing / thumbnail
    // decrypt burst, yet those ticks rarely change any item the viewer is currently showing.
    // Returning a fresh list every time would retrigger the page-resync effect in
    // PhotoViewerScreen and can yank an in-flight swipe back to the previous photo. Hand back
    // the original instance when reconciliation changed nothing.
    return if (resolved == snapshot) snapshot else resolved
}

/** [items] with one page per photo (pager and filmstrip throw on a repeated key), the paired item kept over its halves. */
internal fun distinctViewerItems(items: List<GalleryItem>): List<GalleryItem> {
    if (items.size < 2) return items
    val claimed = HashSet<String>(items.size * 2)
    if (items.all { claimed.claimPhoto(it) }) return items
    claimed.clear()
    val kept = BooleanArray(items.size)
    for (pairedFirst in booleanArrayOf(true, false)) {
        items.forEachIndexed { i, item ->
            if ((item is GalleryItem.Synced) == pairedFirst) kept[i] = claimed.claimPhoto(item)
        }
    }
    return items.filterIndexed { i, _ -> kept[i] }
}

/** Claims [item]'s stable id and device file, false when either is taken; a device-only id is its file. */
private fun HashSet<String>.claimPhoto(item: GalleryItem): Boolean {
    val uri = item.localUriOrNull()
    if (item.stableId in this || (uri != null && uri in this)) return false
    add(item.stableId)
    if (uri != null) add(uri)
    return true
}

/** The page of [after] showing the photo on [page] of [before], or [page] when it is gone (its slot goes to the next one). */
internal fun pageOfSamePhoto(before: List<GalleryItem>, page: Int, after: List<GalleryItem>): Int {
    if (after.isEmpty()) return 0
    val fallback = page.coerceIn(0, after.lastIndex)
    val current = before.getOrNull(page) ?: return fallback
    if (after.getOrNull(page)?.let { isSamePhoto(it, current.stableId) } == true) return page
    val byId = after.indexOfFirst { it.stableId == current.stableId }
    if (byId >= 0) return byId
    val uri = current.localUriOrNull() ?: return fallback
    return after.indexOfFirst { it.localUriOrNull() == uri }.takeIf { it >= 0 } ?: fallback
}

/** Whether [item] is the photo [key] names, by stable id or by the device file a device-only key is. */
private fun isSamePhoto(item: GalleryItem, key: String): Boolean =
    item.stableId == key || item.localUriOrNull() == key

/** The list the pager last laid out, held without being read by composition. */
private class LastPagedItems(var items: List<GalleryItem>)

/**
 * [items] with every vaulted photo the vault has [moves]d pointed at the file's new path, under the
 * name it now carries.
 *
 * A rename and a capture-date edit both move a vault file, because a vaulted photo keeps its name and
 * its date IN that name. The uri is therefore not stable for these photos the way a MediaStore one is,
 * and the reconciliation above cannot help: it re-resolves each item against the live timeline, which
 * leaves vaulted photos out. Without this the page goes on naming a file that is gone, and every action
 * offered from it — share, reveal, delete, another edit — lands on that dead path.
 *
 * Returns [items] unchanged when nothing on the page moved, keeping the stable list identity
 * [reconcileViewerItems] goes out of its way to preserve.
 */
internal fun applyVaultMoves(
    items: List<GalleryItem>,
    moves: Map<String, VaultMove>,
): List<GalleryItem> {
    if (moves.isEmpty() || items.isEmpty()) return items
    val moved = items.map { item ->
        // A vaulted photo reaches the viewer as a device-only item whatever it was before it was
        // hidden: vaulting takes its MediaStore row away, so nothing pairs it with a cloud half here.
        // A cloud photo has no device file at all, and its own hide leaves that file where it is.
        if (item !is GalleryItem.LocalOnly) return@map item
        val move = moves[item.local.uri] ?: return@map item
        GalleryItem.LocalOnly(
            item.local.copy(uri = move.uri, displayName = move.displayName ?: item.local.displayName),
        )
    }
    return if (moved == items) items else moved
}

/**
 * What the naming sheet asks about when [person]'s face tag or People pill is tapped, or null for a
 * named person, whose page opens instead.
 *
 * A single Unsorted face is named on its own, never as the whole bucket. An unnamed group is asked about
 * as the group, headed by its face as it appears on this photo. [faceSource] is the model the viewer draws
 * the photo from, the one the face is cropped out of.
 */
internal fun nameOrMergeSubjectFor(
    person: PhotoViewerViewModel.ViewerPerson,
    faceSource: Any?,
): NameOrMergeSubject? = when {
    person.isOther -> NameOrMergeSubject.Face(person.faceId, faceSource, person.faceBox)
    person.name.isNullOrBlank() -> NameOrMergeSubject.Group(
        personId = person.personId,
        photoCount = person.photoCount,
        coverSource = faceSource,
        faceBox = person.faceBox,
    )
    else -> null
}

/** One press's outcome for the viewer's hand-rolled tap detector: a lift (a tap), a hold past the
 *  long-press time, or a cancel (a move past touch slop, or a second finger for a pinch). */
private sealed interface ViewerTapOutcome {
    data class Lifted(val change: androidx.compose.ui.input.pointer.PointerInputChange) : ViewerTapOutcome
    object HeldLong : ViewerTapOutcome
    object Cancelled : ViewerTapOutcome
}

/** Waits out one press on [pointerId]. The caller reads the down with requireUnconsumed = false, so a
 *  first press whose down a lower node consumed (the pager arresting its snap as a page lands) is
 *  still seen; consumption is ignored from here so that settle is not mistaken for a cancel. */
private suspend fun androidx.compose.ui.input.pointer.AwaitPointerEventScope.awaitViewerTapOutcome(
    pointerId: androidx.compose.ui.input.pointer.PointerId,
    downPosition: Offset,
    slop: Float,
    longPressMs: Long,
): ViewerTapOutcome {
    var lifted: androidx.compose.ui.input.pointer.PointerInputChange? = null
    val cancelled = withTimeoutOrNull(longPressMs) {
        var result: Boolean? = null
        while (result == null) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == pointerId }
            result = when {
                event.changes.count { it.pressed } > 1 -> true
                change == null -> true
                !change.pressed -> { lifted = change; false }
                (change.position - downPosition).getDistance() > slop -> true
                else -> null
            }
        }
        result
    }
    return when (cancelled) {
        null -> ViewerTapOutcome.HeldLong
        true -> ViewerTapOutcome.Cancelled
        else -> ViewerTapOutcome.Lifted(lifted!!)
    }
}

/** Whether [item] is a still image rather than a video. */
private fun isImageMedia(item: GalleryItem?): Boolean = when (item) {
    is GalleryItem.LocalOnly -> item.local.mimeType.startsWith("image/")
    is GalleryItem.Synced -> item.local.mimeType.startsWith("image/")
    is GalleryItem.CloudOnly -> item.cloud.mimeType.startsWith("image/")
    null -> false
}

/** Whether the editors take [item]: an image or a video, from its device file or its Drive copy. */
private fun isEditableMedia(item: GalleryItem?): Boolean = when (item) {
    is GalleryItem.LocalOnly -> item.local.mimeType.let { it.startsWith("image/") || it.startsWith("video/") }
    is GalleryItem.Synced -> item.local.mimeType.let { it.startsWith("image/") || it.startsWith("video/") }
    is GalleryItem.CloudOnly -> item.cloud.mimeType.let { it.startsWith("image/") || it.startsWith("video/") }
    null -> false
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun PhotoViewerScreen(
    items: List<GalleryItem>,
    initialIndex: Int,
    /** Closes the viewer, carrying the photo it settled on so the grid underneath can put the user
     *  back on it. Null when there is nothing to return to: the viewer never opened, the photo was
     *  deleted, or the user left on the very photo they came in on and the grid is already there. */
    onBack: (settledKey: String?) -> Unit,
    sourceAlbumLinkId: String? = null,
    /** True for a shared-with-me album: suppresses every mutating affordance (delete, set cover,
     *  rename, edit) since the backend rejects them from the wrong share id. Save + Info stay. */
    isReadOnlyAlbum: Boolean = false,
    /** Whether this user may take the photo back out of [sourceAlbumLinkId]. Removing is an edit, so
     *  it follows the album's write grant rather than plain ownership, which makes it a separate
     *  question from [isReadOnlyAlbum]: an editor on a shared album keeps this one affordance while
     *  the rest of the mutating menu stays hidden. */
    canRemoveFromAlbum: Boolean = false,
    /** Editor pop-back timestamp, keyed into the page-load effect so the viewer drops its bitmap
     *  cache and re-reads fresh bytes after a save. */
    editedAt: Long = 0L,
    /** Cloud linkIds whose local twin is in the Hidden vault; those items get a blur + "Hidden"
     *  overlay over the full-res surface. */
    hiddenCloudLinkIds: Set<String> = emptySet(),
    /** Hidden-vault session: marks the viewer window FLAG_SECURE so full-res hidden photos stay
     *  out of screenshots and the recent-apps preview, like the vault grid itself. */
    secure: Boolean = false,
    /** Opens straight into the slideshow, for an entry point that asked for one (an album's menu).
     *  Only seeds the initial value — the play/pause pill owns it from there. */
    startSlideshow: Boolean = false,
    onEditItem: (GalleryItem) -> Unit = {},
    /** Hands the current video's local URI to the GIF maker. Offered only for a video with a device
     *  file: the encoder reads frames with MediaMetadataRetriever, which a cloud-only video lacks. */
    onCreateGif: (item: GalleryItem) -> Unit = {},
    /** Opens the date + place metadata editor for the current item. Suppressed for a shared-with-me
     *  album (the sheet hides the affordance), mirroring the rename gate. */
    onEditMetadata: (GalleryItem) -> Unit = {},
    /** Opens the page of the person the face index grouped, from the "people in this photo" bar. */
    onOpenPerson: (Long) -> Unit = {},
    /** Opens an album the photo is in, from a cover in the details panel's Albums box. */
    onOpenAlbum: (Album) -> Unit = {},
    /** Opens a device folder by its name, from the cover in the details panel's Folder box. */
    onOpenDeviceFolder: (String) -> Unit = {},
    /** Opened from a named person's page: make the photo on screen that person's cover, or take it off
     *  them. Null anywhere else, which leaves both out of the menu. */
    onSetPersonCover: ((GalleryItem) -> Unit)? = null,
    onRemoveFromPerson: ((GalleryItem) -> Unit)? = null,
    /** Opens the full map centred on the photo's place, from the map box in the details panel. */
    onOpenMapAt: (latitude: Double, longitude: Double) -> Unit = { _, _ -> },
    /** True when the viewer was opened from the Trash screen: adds a Restore / Delete-forever bar to
     *  the bottom chrome. The mutating chrome is already suppressed through [isReadOnlyAlbum]. */
    trashMode: Boolean = false,
    /** Hands the settled trashed item back to the Trash screen to restore, then closes the viewer. */
    onTrashRestore: (GalleryItem) -> Unit = {},
    /** Hands the settled trashed item back to the Trash screen to delete forever, then closes. */
    onTrashDeleteForever: (GalleryItem) -> Unit = {},
    viewModel: PhotoViewerViewModel = hiltViewModel(),
) {
    if (items.isEmpty()) { onBack(null); return }

    if (secure) SecureScreenEffect()

    // Live reconciliation: the caller hands a static snapshot captured at click time, so a photo
    // finishing upload (LocalOnly → Synced) or any metadata refresh would never reflect here. Swap
    // each snapshot item for its live version in place (same order + size), keeping items not in
    // the live merge as-is. See [reconcileViewerItems].
    val liveItems by viewModel.liveItems.collectAsStateWithLifecycle()
    // A vaulted photo keeps its name and its date in its file name, so both edits MOVE the file and
    // change the uri the snapshot holds it under. The live merge leaves vaulted photos out, so the
    // vault reports its own moves and they are applied on top. See [applyVaultMoves].
    val vaultMoves by viewModel.vaultMoves.collectAsStateWithLifecycle()
    // A Drive photo replaced by an edited copy while the viewer is open: the page moves to the copy.
    val cloudReplacements by viewModel.cloudReplacements.collectAsStateWithLifecycle()
    // Copies the editor saved from a photo in this list go in right after it. See [insertSavedCopies].
    val savedEditCopies by viewModel.savedEditCopies.collectAsStateWithLifecycle()
    // Worked out off the main thread: on a library of a hundred thousand photos the two lookup maps and the list
    // compare took long enough to drop frames as the viewer opened. The viewer opens on the snapshot at once and
    // takes the reconciled list when it is ready; where reconciliation changed nothing that is the same instance.
    val openingItems = remember(items) { distinctViewerItems(items) }
    val openingIndex = remember(items, initialIndex) { pageOfSamePhoto(items, initialIndex, openingItems) }
    var matched by remember(openingItems) { mutableStateOf(openingItems) }
    var insertedCopies by remember(openingItems) { mutableIntStateOf(0) }
    // Twins reconciliation folded into one page, which shifts the photos after them like a removal.
    var foldedTwins by remember(openingItems) { mutableIntStateOf(0) }
    LaunchedEffect(openingItems, liveItems, cloudReplacements, savedEditCopies) {
        val (list, withCopiesSize) = withContext(Dispatchers.Default) {
            val withCopies = insertSavedCopies(openingItems, savedEditCopies, liveItems)
            reconcileViewerItems(withCopies, liveItems, cloudReplacements) to withCopies.size
        }
        matched = list
        insertedCopies = withCopiesSize - openingItems.size
        foldedTwins = withCopiesSize - list.size
    }
    // The vault's moves are applied on the spot, not with the matching: a moved file's page effects start in the
    // composition that sees the move, and they must find the new path in the list they read.
    val reconciled = remember(matched, vaultMoves) { applyVaultMoves(matched, vaultMoves) }
    // Photos deleted from inside the viewer. The snapshot the caller handed us cannot shrink on its
    // own (reconciliation swaps items in place and deliberately keeps ones the live merge no longer
    // carries, since an album view legitimately holds photos the timeline does not), so a delete has
    // to drop its photo here. Filtering rather than closing is what lets the user keep paging: the
    // pager is keyed by stableId, so removing the item at the current index leaves that index
    // holding the NEXT photo, with no scroll to perform.
    val removedIds = remember { mutableStateListOf<String>() }
    val visible = remember(reconciled, removedIds.size) {
        // Hand back the same instance while nothing is removed, preserving the stable list identity
        // reconcileViewerItems goes out of its way to keep.
        // A hash set for the walk: a lookup in the removed list itself scans it for every photo of the library.
        if (removedIds.isEmpty()) reconciled
        else removedIds.toHashSet().let { removed -> reconciled.filterNot { it.stableId in removed } }
    }
    // Render off the reconciled list; every per-page lookup below reads from `items` so alias it.
    @Suppress("NAME_SHADOWING") val items = visible
    // Changes whenever the set of dropped photos does, a vaulted photo moves to a new path, or an editor
    // copy is put in (which shifts the photos after it). Each
    // per-page effect below keys on the page INDEX, which a removal or a move leaves as it is: a removal
    // deliberately leaves the next photo in the deleted one's slot, and a move leaves the same photo in
    // its own. So on their own neither changes anything those effects can see, and the viewer would
    // keep the state it built for a file that is no longer there: the photo would be drawn, but never
    // loaded at full resolution, never zoomable, and a video would never start.
    val pageGeneration = removedIds.size + vaultMoves.size + insertedCopies + foldedTwins
    // An undone delete or album removal puts its photo back where it was. Drop exactly the ids that
    // undo restored, so a photo deleted earlier in this session, whose own undo window has since
    // been taken over, stays gone.
    LaunchedEffect(Unit) {
        viewModel.undoRestored.collect { action ->
            when (action) {
                is UndoAction.Delete ->
                    removedIds.removeAll((action.cloudLinkIds + action.localTrashedUris).toSet())
                // Inert when the removal targeted an album this viewer is not showing, because no
                // id was dropped for it in the first place.
                is UndoAction.AlbumRemove -> removedIds.removeAll(action.photoLinkIds.toSet())
                else -> Unit
            }
        }
    }

    val clampedInitial = openingIndex.coerceIn(0, items.lastIndex)
    val pagerState = rememberPagerState(initialPage = clampedInitial) { items.size }
    // Keeps the user on their photo in the same frame a list change moves it to another page.
    val lastPaged = remember { LastPagedItems(items) }
    SideEffect {
        val before = lastPaged.items
        if (before === items) return@SideEffect
        lastPaged.items = items
        if (pagerState.isScrollInProgress) return@SideEffect
        val page = pageOfSamePhoto(before, pagerState.currentPage, items)
        if (page != pagerState.currentPage) pagerState.requestScrollToPage(page)
    }
    // Identity of the page the user is settled on, remembered so that — should a future live
    // change ever alter the list length — we can re-find the photo by key and keep the user on it.
    // With the in-place swap the index is stable, so the scroll-back below is normally inert; the
    // pager `key` (further down) is what makes a LocalOnly → Synced swap rebind cleanly.
    var anchorKey by remember { mutableStateOf(items.getOrNull(clampedInitial)?.stableId) }
    // The photo the viewer opened on. The grid underneath restores itself to this one on its own,
    // so only a different photo at exit is worth reporting back.
    val openedKey = remember { items.getOrNull(clampedInitial)?.stableId }
    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        items.getOrNull(pagerState.settledPage)?.stableId?.let { anchorKey = it }
    }
    LaunchedEffect(items) {
        // Never re-sync mid-gesture: a live re-emit that lands during a swipe must not cancel
        // the in-flight fling (that is the "snaps back to the previous photo" timeline bug). The
        // settle handler above updates anchorKey once the gesture finishes, so a genuine list
        // change still re-anchors on the next settled frame.
        if (pagerState.isScrollInProgress) return@LaunchedEffect
        val key = anchorKey ?: return@LaunchedEffect
        // The usual case, the photo still on its page, needs no walk of the whole list.
        if (items.getOrNull(pagerState.currentPage)?.let { isSamePhoto(it, key) } == true) return@LaunchedEffect
        val newIndex = items.indexOfFirst { isSamePhoto(it, key) }
        if (newIndex >= 0 && newIndex != pagerState.currentPage) {
            pagerState.scrollToPage(newIndex)
        }
    }
    // An editor save lands on its copy, as long as the user is still on the photo it was made from.
    LaunchedEffect(items, savedEditCopies) {
        if (pagerState.isScrollInProgress) return@LaunchedEffect
        val landing = savedCopyLanding(items, savedEditCopies, viewModel.seenCopySeqs, pagerState.settledPage)
            ?: return@LaunchedEffect
        viewModel.seenCopySeqs += landing.seen
        val goTo = landing.goTo ?: return@LaunchedEffect
        anchorKey = items[goTo].stableId
        pagerState.scrollToPage(goTo)
    }
    val state by viewModel.state.collectAsStateWithLifecycle()
    // Master AI-features gate, still required by the people-in-this-photo action alongside the
    // per-feature face switch below.
    val aiFeaturesEnabled by viewModel.aiFeaturesEnabled.collectAsStateWithLifecycle()
    // Copy-text gate: the master switch and the per-feature Copy text opt-in together. With it off the
    // long press to read is inert, so no OCR model is ever fetched from the viewer.
    val copyTextEnabled by viewModel.copyTextEnabled.collectAsStateWithLifecycle()
    // Settings, Appearance: a long press opens the top-right menu instead of selecting text.
    val longPressOpensMenu by viewModel.longPressOpensMenu.collectAsStateWithLifecycle()
    // Per-feature face gate: the people-in-this-photo action needs this AND the master switch.
    val faceEnabled by viewModel.faceEnabled.collectAsStateWithLifecycle()
    val peopleVisible by viewModel.peopleVisible.collectAsStateWithLifecycle()
    // The people the face index found on the settled photo, and whether their name tags are pinned over
    // the faces. Reset on every page settle so tags never carry a previous photo's faces.
    val peopleInPhoto by viewModel.peopleInPhoto.collectAsStateWithLifecycle()
    // The photo that list was read for, so the details panel shows only the settled photo's people.
    val peopleInPhotoKey by viewModel.peopleInPhotoKey.collectAsStateWithLifecycle()
    // The people the photo was added to by hand, shown in the details panel beside the faces found.
    val manualPeopleInPhoto by viewModel.manualPeopleInPhoto.collectAsStateWithLifecycle()
    var facesMode by remember { mutableStateOf(false) }
    // The nameless face or group a face tag or a People pill was tapped for, or null while the naming
    // sheet is closed.
    var nameOrMergeSubject by remember { mutableStateOf<NameOrMergeSubject?>(null) }
    var notPersonFace by remember { mutableStateOf<PhotoViewerViewModel.ViewerPerson?>(null) }
    // The settled photo's decoded pixel size, shared by the tags and the long-press face hit-test.
    var settledImageSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // Once any settled photo decodes to HDR, hold the window in HDR colour mode for the rest of the
    // viewer session instead of toggling it per photo. A per-page effect flipped the window colour mode
    // DEFAULT->HDR on every swipe (the old effect reset to DEFAULT when a page left and the next page set
    // HDR again), and each colour-mode change reconfigures the display with a visible white flash. This
    // one session-scoped effect switches at most once and resets to DEFAULT only when the viewer closes;
    // an SDR photo renders fine in an HDR-capable window.
    var viewerEverHdr by remember { mutableStateOf(false) }
    HdrWindowColorMode(enabled = viewerEverHdr)
    // The playing video's on-screen frame size, so face tags pin over a video the same way they do over
    // a still. Set by the player's size callback, cleared on settle.
    var videoFrameSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    val noFacesFoundMsg = stringResource(R.string.viewer_face_none_found)
    val isDownloading by viewModel.isDownloading.collectAsStateWithLifecycle()
    val downloadProgress by viewModel.downloadProgress.collectAsStateWithLifecycle()
    val fullResBlockedByMetered by viewModel.fullResBlockedByMetered.collectAsStateWithLifecycle()
    // The metered "full quality" hint is dismissable per viewer session — once X'd it stays gone
    // while the user keeps browsing on the same metered link.
    var meteredHintDismissed by remember { mutableStateOf(false) }
    val metadata by viewModel.metadata.collectAsStateWithLifecycle()
    val detailsPlace by viewModel.detailsPlace.collectAsStateWithLifecycle()
    val detailsGps by viewModel.detailsGps.collectAsStateWithLifecycle()
    val detailsAlbums by viewModel.detailsAlbums.collectAsStateWithLifecycle()
    val cloudVideoMeta by viewModel.cloudVideoMeta.collectAsStateWithLifecycle()
    val cloudFullResSize by viewModel.cloudFullResSize.collectAsStateWithLifecycle()
    val isStrippingMetadata by viewModel.isStrippingMetadata.collectAsStateWithLifecycle()
    val photoTags by viewModel.currentPhotoTags.collectAsStateWithLifecycle()
    val isHidden by viewModel.isHidden.collectAsStateWithLifecycle()
    val isFavorite by viewModel.isFavorite.collectAsStateWithLifecycle()
    val isSavingToDrive by viewModel.isSavingToDrive.collectAsStateWithLifecycle()
    val isOffline by viewModel.isOffline.collectAsStateWithLifecycle()
    // Null userId is the local-only session; ANDed into the cloud-only viewer actions below.
    val isSignedIn by viewModel.isSignedIn.collectAsStateWithLifecycle()
    val isMotionPhoto by viewModel.isMotionPhoto.collectAsStateWithLifecycle()
    val motionVideoFile by viewModel.motionVideoFile.collectAsStateWithLifecycle()
    val isExtractingMotion by viewModel.isExtractingMotion.collectAsStateWithLifecycle()
    val isPanorama by viewModel.isPanorama.collectAsStateWithLifecycle()
    val isPanoramaMode by viewModel.isPanoramaMode.collectAsStateWithLifecycle()
    val albums by viewModel.albums.collectAsStateWithLifecycle()
    val isAddingToAlbum by viewModel.isAddingToAlbum.collectAsStateWithLifecycle()
    val isSavingToDevice by viewModel.isSavingToDevice.collectAsStateWithLifecycle()
    val isSharing by viewModel.isSharing.collectAsStateWithLifecycle()
    // Live cloud→device twin map: flips the bottom badge to "synced" once a download persists a
    // SyncState, which the static `items` snapshot can't reflect.
    val localUriByLinkId by viewModel.localUriByLinkId.collectAsStateWithLifecycle()
    // Which vaulted photos kept a Drive copy, for the status badge on the info pill. A vaulted photo
    // opens here as LocalOnly however it was reached, so its own type cannot answer this.
    val pairedVaultUris by viewModel.pairedVaultUris.collectAsStateWithLifecycle()

    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        val item = items.getOrNull(pagerState.settledPage)
        if (item != null) {
            // Item-aware so a hidden cloud photo (hidden by linkId, no device uri) also resolves as
            // hidden and the menu offers Unhide instead of Hide.
            viewModel.checkIfHidden(item)
            viewModel.checkIfFavorite(item)
        }
    }

    // Whether the photo on screen is one the vault holds, and what that leaves it able to do. Read
    // off the item itself rather than off the surface the viewer was opened from, so the answer is
    // the same however the photo was reached. See [PhotoViewerVaultGate].
    val gatedItem = items.getOrNull(pagerState.settledPage)
    val isVaultedItem = remember(gatedItem) {
        PhotoViewerVaultGate.vaultUriOf(gatedItem, viewModel::isVaultUri) != null
    }
    // Hidden here is read off the item and the screen the viewer came from, never off the per-page
    // check, which lags a page behind and would offer Edit or Share for a moment on a hidden photo.
    val hiddenLinks by viewModel.hiddenLinks.collectAsStateWithLifecycle()
    val hiddenKind = remember(gatedItem, isVaultedItem, hiddenLinks, hiddenCloudLinkIds, secure, sourceAlbumLinkId) {
        HiddenPhotoActions.kindOf(
            item = gatedItem,
            vaulted = isVaultedItem,
            hiddenLinkIds = hiddenLinks.photoIds + hiddenCloudLinkIds,
            inHiddenArea = secure || (sourceAlbumLinkId != null && sourceAlbumLinkId in hiddenLinks.albumIds),
        )
    }
    val outbound = remember(gatedItem, hiddenKind) {
        PhotoViewerVaultGate.outboundActions(gatedItem, hiddenKind)
    }

    LaunchedEffect(Unit) { viewModel.loadAlbums() }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    // The same Add labels sheet the selection drawer opens, held here so it outlives the menu and the
    // details panel that open it, and adds to the photo on screen, its current labels counting to the cap.
    LaunchedEffect(gatedItem) { gatedItem?.let { viewModel.loadLabels(it) } }
    val addLabelsAction = rememberAddLabelsAction(listOfNotNull(gatedItem)) { message ->
        scope.launch { snackbarHostState.showSnackbar(message) }
    }

    val transientError by viewModel.transientError.collectAsStateWithLifecycle()
    LaunchedEffect(transientError) {
        val msg = transientError ?: return@LaunchedEffect
        snackbarHostState.showSnackbar(msg)
        viewModel.clearTransientError()
    }
    // These collectors share one repeatOnLifecycle(STARTED) wrap so they pause together when the
    // viewer is backgrounded (otherwise a mid-background emit snackbars against a hidden host).
    val addedToAlbumTemplate = stringResource(R.string.viewer_added_to_album)
    val coverUpdatedMessage = stringResource(R.string.album_cover_updated)
    val shareChooserTitle = stringResource(R.string.share_chooser_title)
    val setAsChooserTitle = stringResource(R.string.viewer_set_as)
    val shareContext = LocalContext.current
    val appLock = LocalAppLock.current
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    LaunchedEffect(Unit) {
        lifecycleOwner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            launch {
                viewModel.addToAlbumDone.collect { albumName ->
                    snackbarHostState.showSnackbar(String.format(addedToAlbumTemplate, albumName))
                }
            }
            launch {
                viewModel.setCoverDone.collect {
                    snackbarHostState.showSnackbar(coverUpdatedMessage)
                }
            }
            launch {
                viewModel.offlineMessage.collect { msg ->
                    snackbarHostState.showSnackbar(msg)
                }
            }
            launch {
                viewModel.saveToDriveMessage.collect { msg ->
                    snackbarHostState.showSnackbar(msg)
                }
            }
            // In the STARTED block so a backgrounded viewer doesn't pop the chooser over another screen.
            // A share that lands under the app lock waits for the unlock, as the chooser would open
            // above the lock.
            launch {
                viewModel.shareIntent.collect { intent ->
                    appLock.runWhenOpen {
                        shareContext.startActivity(eu.akoos.photos.util.ShareIntentBuilder.chooser(shareContext, intent, shareChooserTitle))
                    }
                }
            }
            launch {
                viewModel.setAsIntent.collect { intent ->
                    appLock.runWhenOpen {
                        runCatching { shareContext.startActivity(Intent.createChooser(intent, setAsChooserTitle)) }
                    }
                }
            }
        }
    }

    LaunchedEffect(pagerState.settledPage, pageGeneration, editedAt) {
        // editedAt bumps after an editor save, re-running this effect to re-read fresh bytes
        // (the URI's Coil memory cache was nuked in invalidateImageCache, so this reads from disk).
        when (val item = items.getOrNull(pagerState.settledPage)) {
            is GalleryItem.LocalOnly  -> viewModel.loadLocal(item.local.uri, item.local.mimeType)
            is GalleryItem.Synced     -> viewModel.loadLocal(item.local.uri, item.local.mimeType)
            is GalleryItem.CloudOnly  -> viewModel.loadCloud(item.cloud)
            null -> {}
        }
    }

    // People-in-this-photo bar: fold it away on every settle, then read the settled photo's grouped
    // faces. The read is a no-op with AI off, so nothing is queried for a user who never opted in.
    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        facesMode = false
        settledImageSize = androidx.compose.ui.unit.IntSize.Zero
        videoFrameSize = androidx.compose.ui.unit.IntSize.Zero
        items.getOrNull(pagerState.settledPage)?.let { viewModel.loadPeopleInPhoto(it) }
    }

    // Keyed on `state` (not just the page) so detection runs once the still is actually showing —
    // a cloud image only becomes a file:// after the full-res download lands.
    LaunchedEffect(state, pagerState.settledPage, pageGeneration) {
        val item = items.getOrNull(pagerState.settledPage) ?: return@LaunchedEffect
        val s = state as? PhotoViewerViewModel.ViewerState.ShowImage ?: return@LaunchedEffect
        val mime = when (item) {
            is GalleryItem.LocalOnly -> item.local.mimeType
            is GalleryItem.Synced    -> item.local.mimeType
            is GalleryItem.CloudOnly -> item.cloud.mimeType
        }
        if (!mime.startsWith("image/")) return@LaunchedEffect
        // Only a real on-disk/content URI is probeable — the CDN thumbnail URL (a remote
        // String model) isn't a motion-photo source, so skip until the full-res lands.
        val model = s.model
        if (model is Uri) {
            viewModel.detectMotionPhoto(
                uri = model.toString(),
                itemKey = s.itemKey,
            )
        }
    }
    // Stop inline motion playback (and delete the extracted temp) when the viewer leaves the
    // composition, so a clip can't outlive the screen.
    DisposableEffect(Unit) { onDispose { viewModel.stopMotionPhoto() } }

    // Panorama probe (image items only); the VM scans off-thread, guarded against a mid-scan swipe.
    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        val item = items.getOrNull(pagerState.settledPage)
        val (uri, itemKey, isImage) = when (item) {
            is GalleryItem.LocalOnly -> Triple(
                Uri.parse(item.local.uri), item.local.uri, item.local.mimeType.startsWith("image/"),
            )
            is GalleryItem.Synced -> Triple(
                Uri.parse(item.local.uri), item.local.uri, item.local.mimeType.startsWith("image/"),
            )
            is GalleryItem.CloudOnly -> Triple(
                null, item.cloud.linkId, item.cloud.mimeType.startsWith("image/"),
            )
            null -> Triple(null, null, false)
        }
        // For a cloud-only photo there's no local Uri to scan; detectPanorama still inspects
        // the Panoramas server tag in that branch.
        if (isImage) viewModel.detectPanorama(item, uri, itemKey)
    }

    var scale  by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    // How far the settled page may zoom: further for a photo the deep zoom reads at its own detail.
    var maxZoom by remember { mutableFloatStateOf(DEFAULT_MAX_SCALE) }
    // Composition reads this, not [scale], so a pinch recomposes the screen only at the fit boundary.
    val atFit by remember { derivedStateOf { scale <= 1f } }
    var containerSize by remember { mutableStateOf(androidx.compose.ui.unit.IntSize.Zero) }
    // The zoom and pan the page was sitting at when text mode took it over. Text mode moves the
    // photo for its own reasons, so leaving it hands back what the user had rather than the
    // fit the mode chose. Null whenever there is nothing owed back.
    var textZoomBefore by remember { mutableStateOf<ViewerZoom?>(null) }
    LaunchedEffect(pagerState.settledPage, pageGeneration) { scale = 1f; offset = Offset.Zero; maxZoom = DEFAULT_MAX_SCALE }

    val onZoomPan by rememberUpdatedState<(Float, Offset, Offset) -> Unit>({ zoomChange, panChange, centroid ->
        // The user's own fingers on the photo outrank anything text mode set up: from here the page
        // is theirs and there is no earlier zoom left to restore.
        textZoomBefore = null
        val newScale = (scale * zoomChange).coerceIn(1f, maxZoom)
        if (newScale > 1f) {
            // Zoom toward the pinch point (the centroid between the fingers), not the view centre, then
            // add the finger pan. Both surfaces scale around the view centre (graphicsLayer for a still,
            // view.scaleX for a video), so to keep the content under the centroid fixed as the scale goes
            // from `scale` to `newScale`: offset' = (centroid - centre) * (1 - z) + z * offset, where
            // z = newScale/scale is the zoom actually applied after clamping. This matches the double-tap
            // zoomToward. Reachable pan is +/-(viewport * (newScale - 1) / 2).
            val z = if (scale != 0f) newScale / scale else 1f
            val cx = containerSize.width / 2f
            val cy = containerSize.height / 2f
            val maxX = (containerSize.width  * (newScale - 1f)) / 2f
            val maxY = (containerSize.height * (newScale - 1f)) / 2f
            scale = newScale
            offset = Offset(
                ((centroid.x - cx) * (1f - z) + z * offset.x + panChange.x).coerceIn(-maxX, maxX),
                ((centroid.y - cy) * (1f - z) + z * offset.y + panChange.y).coerceIn(-maxY, maxY),
            )
            // A zoomed photo never pages to its neighbour: panning past the edge just stops at the
            // bound. An accidental sideways drag at the edge cannot swap the photo, and no page
            // animation runs while still zoomed, so the neighbour never flashes underneath.
            // To change photo, zoom back out first, exactly as a phone gallery does.
        } else {
            scale = newScale
            offset = Offset.Zero
        }
    })

    // Per-page full-res image cache: keeps the last loaded image so non-settled pages
    // don't visually drop quality to thumbnail while the exit animation is still playing.
    val pageImageCache = remember { mutableMapOf<Int, Any>() }
    // An inserted copy or a folded twin moves later photos to another page, so the cached images no longer match their pages.
    LaunchedEffect(insertedCopies, foldedTwins) { pageImageCache.clear() }
    // When the editor pops back after a save, drop everything we cached for the touched
    // page — otherwise the bitmap held in this map is the stale one rendered by Coil
    // BEFORE the cache wipe and the user sees the pre-edit version until they page away.
    LaunchedEffect(editedAt) {
        if (editedAt != 0L) {
            pageImageCache.remove(pagerState.settledPage)
        }
    }
    LaunchedEffect(state, pagerState.settledPage, pageGeneration) {
        val shown = state as? PhotoViewerViewModel.ViewerState.ShowImage ?: return@LaunchedEffect
        val page = pagerState.settledPage
        // Cache only when the loaded image actually belongs to the item now settled on this page.
        // During a settle onto a new page, `state` still holds the PREVIOUS page's ShowImage for a
        // frame while settledPage has already flipped, so an unguarded write files the neighbour's
        // model under the new page's index. A photo self-corrects a frame later when its own
        // ShowImage lands and overwrites it, but a VIDEO never emits ShowImage (it goes straight to
        // ShowVideo), so the neighbour's model stays cached under the video's index and the
        // non-settled block below repaints it as a "wrong photo" flash every time the video page is
        // swiped past. Matching the loaded image's itemKey to the settled item's key drops the
        // mismatched neighbour before it can poison the cache.
        val settledKey = when (val settled = items.getOrNull(page)) {
            is GalleryItem.LocalOnly -> settled.local.uri
            is GalleryItem.Synced    -> settled.local.uri
            is GalleryItem.CloudOnly -> settled.cloud.linkId
            null -> null
        }
        if (shown.itemKey != settledKey) return@LaunchedEffect
        pageImageCache[page] = shown.model
        // Bound the cache to a small window around the current page so paging a large album
        // doesn't retain one full-res model per visited page for the whole viewer session.
        pageImageCache.keys.retainAll { it in (page - 2)..(page + 2) }
    }

    // Video state — reset when page changes
    var videoStarted  by remember { mutableStateOf(false) }
    var currentPlayer by remember { mutableStateOf<ExoPlayer?>(null) }
    var currentTracks by remember { mutableStateOf<VideoTracksState?>(null) }
    var isVideoPlaying by remember { mutableStateOf(false) }
    // Flipped true the instant a back is initiated, BEFORE the pop animation runs, so the live
    // PlayerView surface is torn out of the composition immediately and the already-drawn
    // thumbnail/background fades instead of a lingering video frame. The route's popExitTransition
    // would otherwise keep the surface alive through its 180ms fade.
    var exiting by remember { mutableStateOf(false) }
    // Pause the current player and drop the video surface a frame before the back navigation, so
    // the fade animates over a still rather than a playing surface.
    val startExit = {
        currentPlayer?.let { runCatching { it.playWhenReady = false } }
        exiting = true
        onBack(anchorKey.takeIf { it != openedKey })
    }
    // Route the system/gesture back through the same teardown so a hardware back doesn't leave the
    // playing surface to linger through the pop fade either. A zoomed photo takes back to zoom OUT
    // first, like a phone gallery, so an accidental zoom is undone by back instead of closing the
    // viewer; only an un-zoomed photo's back tears it down.
    androidx.activity.compose.BackHandler(enabled = !exiting) {
        if (scale > 1f) { scale = 1f; offset = Offset.Zero } else startExit()
    }

    // ── Read the text on the photo ────────────────────────────────────────────
    var textState by remember { mutableStateOf<ViewerTextState>(ViewerTextState.Idle) }
    var textJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // Whether the user has any of the read words picked out, filled in by the selectable layer. A tap
    // means one thing while something is picked and another while nothing is, and the two are told
    // apart by what is actually selected rather than by counting taps, so a photo the user has
    // selected nothing in still leaves on the first one.
    val textSelection = remember { ViewerTextSelection() }
    // Handing the container its focus back is what the platform itself treats as the end of a
    // selection: the handles and the floating toolbar go with it, and the words stay up.
    val textFocus = androidx.compose.ui.platform.LocalFocusManager.current
    // Registered after the exit handler above on purpose: back dispatch runs handlers in reverse
    // registration order, so this one gets first refusal while highlights are up and back still
    // closes the viewer at every other moment.
    androidx.activity.compose.BackHandler(enabled = textState !is ViewerTextState.Idle) {
        textJob?.cancel()
        textJob = null
        textState = ViewerTextState.Idle
    }
    // Highlights belong to the photo they were read from, so a swipe drops them and any read still
    // in flight with them.
    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        textJob?.cancel()
        textJob = null
        textState = ViewerTextState.Idle
        // A page change puts the page back at fit-to-screen on its own, so there is no earlier zoom
        // left to give back and nothing to animate towards.
        textZoomBefore = null
    }
    val textRecognizer = rememberTextRecognizer()
    val showingText = textState as? ViewerTextState.Showing
    // Raised when the detection model is not on the device yet: the fetch is several megabytes and
    // is never started without an answer.
    var askForTextModel by remember { mutableStateOf(false) }
    val textContext = LocalContext.current
    val textHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val textNoneMsg = stringResource(R.string.viewer_text_none)
    val textNeedsFullSizeMsg = stringResource(R.string.viewer_text_needs_full_size)
    val textNotImageMsg = stringResource(R.string.viewer_text_not_image)
    val textUnavailableMsg = stringResource(R.string.viewer_text_unavailable)
    val textTooLargeMsg = stringResource(R.string.viewer_text_too_large)
    val textModelFailedMsg = stringResource(R.string.viewer_text_model_failed)
    // What the bars actually take on this device, asked of the platform rather than assumed: a
    // cutout, a three-button navigation bar and a gesture pill all give different answers, and the
    // squeeze is only exact if it is the device's own numbers.
    val textInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    val textInsetDensity = LocalDensity.current
    val textInsetDirection = androidx.compose.ui.platform.LocalLayoutDirection.current
    val textInsetLeft = textInsets.getLeft(textInsetDensity, textInsetDirection).toFloat()
    val textInsetTop = textInsets.getTop(textInsetDensity).toFloat()
    val textInsetRight = textInsets.getRight(textInsetDensity, textInsetDirection).toFloat()
    // The mode pill sits at the foot of the page on top of the navigation bar, so the squeeze has to
    // give up its band too. Without it the pill covers the photo's last line, which on a screenshot
    // is exactly the text the squeeze exists to bring into view.
    val textInsetBottom = textInsets.getBottom(textInsetDensity).toFloat() +
        with(textInsetDensity) { ViewerTextPillReserve.toPx() }
    // A viewer page runs edge to edge, so at fit-to-screen the top line of a screenshot sits behind
    // the status bar and its bottom behind the gesture area. Entering text mode squeezes the photo
    // into what the bars leave alone so every run the reader found can actually be read, and leaving
    // walks the page back to whatever zoom and pan the user had before it.
    LaunchedEffect(showingText) {
        // Every way out of text mode passes through here, and the layer that owns the answer is on
        // its way off screen, so this is where a stale pick is dropped.
        if (showingText == null) textSelection.active = false
        val live = { ViewerZoom(scale, offset.x, offset.y) }
        val onFrame: (ViewerZoom) -> Unit = { zoom ->
            scale = zoom.scale
            offset = Offset(zoom.offsetX, zoom.offsetY)
        }
        if (showingText != null) {
            if (containerSize.width <= 0 || containerSize.height <= 0) return@LaunchedEffect
            textZoomBefore = live()
            animateViewerZoom(
                from = live(),
                to = fitPhotoInsideInsets(
                    imageWidth = showingText.imageWidth,
                    imageHeight = showingText.imageHeight,
                    containerW = containerSize.width.toFloat(),
                    containerH = containerSize.height.toFloat(),
                    insetLeft = textInsetLeft,
                    insetTop = textInsetTop,
                    insetRight = textInsetRight,
                    insetBottom = textInsetBottom,
                ),
                onFrame = onFrame,
            )
        } else {
            val restore = textZoomBefore ?: return@LaunchedEffect
            textZoomBefore = null
            animateViewerZoom(from = live(), to = restore, onFrame = onFrame)
        }
    }
    val readTextOnPhoto = {
        val settled = items.getOrNull(pagerState.settledPage)
        val settledLinkId = when (settled) {
            is GalleryItem.CloudOnly -> settled.cloud.linkId
            is GalleryItem.Synced    -> settled.cloud.linkId
            else -> null
        }
        // A panorama and an inline motion clip each put their own frame on screen under their own
        // placement, so the fit the overlay works from would not be the one the user is looking at.
        // A photo the device hide keeps behind a blur is not one to lift words off either.
        val blocked = viewerTextReadBlocked(
            panorama = isPanoramaMode,
            motionClip = motionVideoFile != null,
            hiddenBlurred = settledLinkId != null && settledLinkId in hiddenCloudLinkIds,
        )
        if (!blocked) {
            textHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress)
            textJob?.cancel()
            textJob = scope.launch {
                // The models come first, and only once per install. Their own stages on the pill: a
                // twenty megabyte fetch announced as "reading" looks like a hung read.
                textState = ViewerTextState.Working(ViewerTextStage.PreparingModel)
                val prepared = textRecognizer.prepare {
                    textState = ViewerTextState.Working(ViewerTextStage.DownloadingModel)
                }
                if (prepared != OcrModelPreparation.Ready) {
                    textState = ViewerTextState.Idle
                    if (prepared == OcrModelPreparation.NeedsConsent) {
                        askForTextModel = true
                    } else {
                        snackbarHostState.showSnackbar(textModelFailedMsg)
                    }
                    return@launch
                }
                textState = ViewerTextState.Working(ViewerTextStage.Detecting)
                val failure = try {
                    val pixels = ViewerPixels.capture(textContext, state)
                    when (pixels) {
                        is ViewerPixels.Ok -> {
                            // Read before the recycle below: a recycled bitmap refuses to report its
                            // own size, and the blocks mean nothing without the frame they index.
                            val frameW = pixels.width
                            val frameH = pixels.height
                            val found = try {
                                InteractiveTextReads.run {
                                    textRecognizer.recognize(pixels.bitmap) { stage ->
                                        textState = ViewerTextState.Working(stage.asViewerStage())
                                    }
                                }
                            } finally {
                                // A 4096px frame as ARGB_8888 is tens of megabytes, on top of the
                                // full-res bitmap and the cached neighbours this viewer already
                                // holds. Nothing needs it once the blocks are out.
                                pixels.bitmap.recycle()
                            }
                            if (found.isEmpty()) {
                                textNoneMsg
                            } else {
                                textState = ViewerTextState.Showing(found, frameW, frameH)
                                null
                            }
                        }
                        ViewerPixels.NoFullResolution -> textNeedsFullSizeMsg
                        ViewerPixels.NotAnImage -> textNotImageMsg
                        ViewerPixels.Unavailable -> textUnavailableMsg
                        ViewerPixels.OutOfMemory -> textTooLargeMsg
                    }
                } catch (_: OutOfMemoryError) {
                    textTooLargeMsg
                }
                if (failure != null) {
                    textState = ViewerTextState.Idle
                    snackbarHostState.showSnackbar(failure)
                }
            }
        }
    }
    if (askForTextModel) {
        ViewerTextModelDialog(
            downloadBytes = textRecognizer.downloadBytes,
            onConfirm = {
                askForTextModel = false
                // The recognizer takes the answer before it is written to storage, so the read this
                // starts cannot outrun the write and ask a second time. Re-checked so a switch flipped
                // off while the consent dialog was up cannot start a read.
                textRecognizer.allowModelDownload()
                if (copyTextEnabled) readTextOnPhoto()
            },
            onDismiss = { askForTextModel = false },
        )
    }

    // Latches true the first time ExoPlayer reports it's actually playing on this page,
    // so the loading badge keeps showing through download + prepare + first-paint and
    // then disappears for good (ordinary pause/resume after that doesn't bring it back).
    var videoEverPlayed by remember { mutableStateOf(false) }
    // Set when the settled page's player cannot show its video; a lasting message replaces the loading pill.
    var videoUnplayable by remember { mutableStateOf(false) }
    LaunchedEffect(pagerState.settledPage, pageGeneration) {
        // Reset playback flags but DO NOT null currentPlayer here. The composable for the
        // new page builds a fresh ExoPlayer in its own remember(uri) block and the previous
        // page's player is released by its DisposableEffect onDispose — nulling here added
        // a third source-of-truth race where the new page would re-bind to `null` after the
        // remember had already set it to the new player, leaving the control pill with no
        // handle and the surface stuck on the previous frame.
        videoStarted  = false
        isVideoPlaying = false
        videoEverPlayed = false
        videoUnplayable = false
    }
    LaunchedEffect(isVideoPlaying) {
        if (isVideoPlaying) videoEverPlayed = true
    }
    // Auto-start playback once the full-res video URI arrives — matches native gallery
    // behavior where a tapped video begins playing immediately instead of asking for a
    // second tap on a play overlay. Without this, tapping the play pill leaves a black
    // frame because the player is still in the paused first-frame state. The
    // pause/resume toggle still works after auto-start.
    LaunchedEffect(state) {
        if (state is PhotoViewerViewModel.ViewerState.ShowVideo) {
            videoStarted = true
        }
    }
    // Poll the actual ExoPlayer isPlaying flag so the bottom bar reacts to pause/resume.
    LaunchedEffect(currentPlayer) {
        val p = currentPlayer
        if (p == null) { isVideoPlaying = false; return@LaunchedEffect }
        while (true) {
            isVideoPlaying = p.isPlaying
            delay(200)
        }
    }

    // Slideshow play/pause — saved across rotation so the user doesn't lose their state.
    var isPlaying by rememberSaveable { mutableStateOf(startSlideshow) }

    // Overlay visibility: tap image to toggle. Deliberately NOT reset on page change —
    // once the user hides the chrome they stay in immersive browsing across swipes
    // until they tap again.
    var showOverlays by remember { mutableStateOf(true) }

    // Reading the text on a photo is a focused mode, so the bars step out of the way for it: the
    // photo runs on behind them, which is exactly where a highlight near the edge would otherwise
    // land, and a filmstrip competes with the words the user asked to see. Derived from the same
    // flag the tap gesture toggles rather than written into it, so leaving text mode gives back
    // whatever the user had before it.
    val showChrome = showOverlays && textState !is ViewerTextState.Showing

    // Immersive browsing follows the tap that hid the chrome, not text mode: text recognition
    // still needs the system bars for its inset squeeze, while a plain hide drops them and
    // fades the page to pitch black with the chrome.
    val immersive = !showOverlays
    val viewerBg by animateColorAsState(
        targetValue = if (immersive) Color.Black else Bg0,
        animationSpec = tween(durationMillis = 220),
        label = "viewerImmersiveBg",
    )
    ViewerImmersiveSystemUi(immersive = immersive, themeBackground = Bg0)

    // Pause if the user single-taps anywhere on a photo (the same gesture that
    // toggles chrome). We do this by observing [showOverlays] — when it flips from
    // hidden to visible while playing, the user just tapped, so stop the slideshow.
    // (Overlay visibility persists across page changes, so only a real tap can flip
    //  it to visible while the slideshow runs.)
    LaunchedEffect(showOverlays, isPlaying) {
        if (isPlaying && showOverlays) {
            // Give the user 1 second to see the chrome before re-hiding it. If they
            // tap to pause the slideshow, isPlaying flips to false first and this
            // effect cancels before the delay completes — chrome stays visible.
            delay(1000)
            if (isPlaying) showOverlays = false
        }
    }

    // A playing video takes the chrome down on its own a moment after it starts, as a tap would.
    val viewerTouches = rememberViewerTouches()
    VideoChromeAutoHide(
        chromeVisible = showChrome,
        videoPlaying = isVideoPlaying,
        slideshowRunning = isPlaying,
        settledPage = pagerState.settledPage,
        touches = viewerTouches,
        onHide = { showOverlays = false },
    )

    // Tick: every 4 seconds, advance to the next page. Loops back to 0 from the end.
    // For VIDEOS we hold the advance until either the clip ends (player flips out of
    // playing state on its own) or the player hasn't started playing within the first
    // 8 seconds (defensive timeout — covers a stuck-buffering edge case so a single
    // broken file can't freeze the slideshow). Photos still advance on the steady
    // 4-second tick. Key on [settledPage] (not currentPage) so the timer doesn't
    // restart mid-animation when currentPage briefly flips as the pager crosses the
    // threshold.
    LaunchedEffect(isPlaying, pagerState.settledPage, pageGeneration) {
        if (!isPlaying) return@LaunchedEffect
        val settledItem = items.getOrNull(pagerState.settledPage)
        val isVideoItem = when (settledItem) {
            is GalleryItem.LocalOnly -> settledItem.local.mimeType.startsWith("video/")
            is GalleryItem.Synced    -> settledItem.local.mimeType.startsWith("video/")
            is GalleryItem.CloudOnly -> settledItem.cloud.mimeType.startsWith("video/")
            null -> false
        }
        if (isVideoItem) {
            // Give the player up to 8 seconds to start; once playing, wait for it to
            // actually stop (clip ended, or buffer underrun → not-playing). Avoids the
            // 4-second forced-skip mid-clip.
            val startDeadline = System.currentTimeMillis() + 8_000L
            while (isPlaying && !isVideoPlaying && System.currentTimeMillis() < startDeadline) {
                delay(200)
            }
            // Wait while the video keeps playing — exits when isVideoPlaying drops to
            // false (natural end of clip OR REPEAT_MODE_ONE loop boundary; the latter
            // would otherwise lock the slideshow forever, so we bail after a max-watch
            // ceiling tied to slideshow_video_max_secs below).
            val maxWatchMs = 60_000L
            val watchDeadline = System.currentTimeMillis() + maxWatchMs
            while (isPlaying && isVideoPlaying && System.currentTimeMillis() < watchDeadline) {
                delay(200)
            }
        } else {
            delay(4000)
        }
        if (isPlaying) {
            val next = (pagerState.settledPage + 1) % items.size
            pagerState.animateScrollToPage(next)
        }
    }

    var showMetadata by remember { mutableStateOf(false) }
    var metadataPages by remember { mutableStateOf(listOf(DetailsPage.Main)) }
    // Every trash action confirms in-app, since a device delete under MANAGE_MEDIA runs with no OS
    // dialog. Null hides the confirm; "restore" or "delete" name the pending action.
    var trashConfirmAction by remember { mutableStateOf<String?>(null) }
    var showRenameDialog by remember { mutableStateOf(false) }
    var pendingPersonCover by remember { mutableStateOf<GalleryItem?>(null) }
    // Compress on Drive for the photo on screen, when it lives only on Drive and is the user's own.
    val compressItem = items.getOrNull(pagerState.settledPage)
        ?.takeIf { !isReadOnlyAlbum && !trashMode && outbound.compress }
    val compressAction = eu.akoos.photos.presentation.common.rememberCloudCompressAction(
        listOfNotNull(compressItem), isSignedIn,
    )
    var pendingPersonRemove by remember { mutableStateOf<GalleryItem?>(null) }
    val renameState by viewModel.renameState.collectAsStateWithLifecycle()
    val metadataSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    var showDeleteSheet by remember { mutableStateOf(false) }
    var showRemoveFromAlbumConfirm by remember { mutableStateOf(false) }
    // stableId of the photo the running delete will take off the screen, or null when the running
    // delete only converts it (see DeletePhotoUseCase.removesFromGallery). Captured when the sheet's
    // button is pressed rather than read back when the delete finishes, so nothing depends on where
    // the pager happens to sit by then.
    var pendingRemoval by remember { mutableStateOf<String?>(null) }
    var showAddToAlbumSheet by remember { mutableStateOf(false) }
    // "Move to folder" for the single on-device photo the viewer is showing.
    var showMoveSheet by remember { mutableStateOf(false) }
    // Set when "New album" is tapped in the add-to-album sheet: holds the photo to drop into the
    // album the create dialog makes.
    var newAlbumForPhoto by remember { mutableStateOf<GalleryItem?>(null) }
    val deleteState by viewModel.deleteState.collectAsStateWithLifecycle()

    // Unified single-photo share drawer (Send to app / Share with people / Public link).
    var showShareSheet by remember { mutableStateOf(false) }
    val shareSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    // The dedicated public-link management sheet, opened from the drawer's "Public link" row.
    var showManageLinkSheet by remember { mutableStateOf(false) }
    val manageLinkSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val publicLinkState by viewModel.publicLinkState.collectAsStateWithLifecycle()
    val linkCopiedMsg = stringResource(R.string.share_link_copied)
    val passwordSetMsg = stringResource(R.string.share_password_set)
    val passwordRemovedMsg = stringResource(R.string.share_password_removed)

    // Android 11+ system trash dialog launcher
    val deletePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            viewModel.onDeletePermissionGranted()
        } else {
            // Declining leaves the photo where it was, so the id noted for its removal has to go
            // with the decision. This lands on Idle, which the state handler passes over, so
            // clearing it there would never happen and the next hide would take this photo instead.
            pendingRemoval = null
            viewModel.resetDeleteState()
        }
    }

    // Android 10+ write-permission dialog launcher for stripping metadata from a
    // non-app-owned file (mirrors the delete launcher above).
    val stripState by viewModel.stripState.collectAsStateWithLifecycle()
    val stripPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.retryPendingStrip()
        else viewModel.resetStripState()
    }
    // Android 11+ write-permission dialog for renaming a non-app-owned file in place.
    val renamePermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) viewModel.retryPendingRename()
        else viewModel.resetRenameState()
    }
    LaunchedEffect(stripState) {
        val ss = stripState
        if (ss is PhotoViewerViewModel.StripState.NeedsPermission) {
            // An OEM that throws on the system sender, or a sender already spent across a
            // configuration change, would otherwise take the app down here.
            runCatching {
                stripPermissionLauncher.launch(
                    IntentSenderRequest.Builder(ss.pendingIntent.intentSender).build()
                )
            }.onFailure { viewModel.resetStripState() }
        }
    }

    // Handle delete state changes
    LaunchedEffect(deleteState) {
        when (val ds = deleteState) {
            is PhotoViewerViewModel.DeleteState.Done -> {
                viewModel.resetDeleteState()
                val removed = pendingRemoval
                pendingRemoval = null
                when {
                    // Nothing left to look at, and the photo that was on screen is the one just
                    // deleted, so there is nowhere to send the grid back to.
                    removed != null && items.size <= 1 -> {
                        viewModel.keepUndoThroughClose()
                        onBack(null)
                    }
                    removed != null -> {
                        // Cached full-res images are keyed by page index, and every index past the
                        // deleted one is about to shift down, so a stale entry would paint the
                        // deleted photo over its successor.
                        pageImageCache.clear()
                        // Bumps pageGeneration, which re-runs every per-page effect against the
                        // photo that now holds this index (including the one that re-anchors).
                        removedIds.add(removed)
                    }
                    // A delete that only converted the photo (freeing its device copy, or trashing
                    // its cloud copy) leaves it on screen in its new form. Stay on it.
                    else -> Unit
                }
            }
            is PhotoViewerViewModel.DeleteState.NeedsPermission -> {
                // Launch the Android system "Move to trash" dialog
                runCatching {
                    deletePermissionLauncher.launch(
                        IntentSenderRequest.Builder(ds.pendingIntent.intentSender).build()
                    )
                }.onFailure { pendingRemoval = null; viewModel.resetDeleteState() }
            }
            is PhotoViewerViewModel.DeleteState.Failed -> {
                // Surface the failure as a themed snackbar (same in-app pattern as the
                // other viewer feedback) and reset the state so the delete-overlay
                // spinner doesn't get pinned to the screen forever (the "Not signed in"
                // case in particular ended up with a permanent Failed overlay that the
                // user couldn't dismiss). The reset moves us back to Idle so the next
                // user action can proceed.
                // The photo is still there, so the id noted for its removal must go: hiding drives
                // the same Done state without noting one of its own, and it would have read this
                // stale id and taken the wrong photo out of the pager.
                pendingRemoval = null
                snackbarHostState.showSnackbar(ds.message)
                viewModel.resetDeleteState()
            }
            else -> {}
        }
    }

    // A photo taken out of the album this viewer is showing leaves the pager the same way a deleted
    // one does. Read through rememberUpdatedState because the collector below is started once and
    // would otherwise measure the list as it stood at first composition.
    val currentItems by rememberUpdatedState(items)
    // Not lifecycle-gated, unlike the snackbar collectors: the signal carries no replay, so a viewer
    // paused mid-removal would miss it and keep showing a photo the album no longer holds.
    LaunchedEffect(sourceAlbumLinkId) {
        val albumLinkId = sourceAlbumLinkId ?: return@LaunchedEffect
        viewModel.removeFromAlbumDone.collect { removal ->
            // The add-to-album sheet can remove from any album the photo belongs to, and only the
            // one the viewer was opened from decides what this pager holds.
            if (removal.albumLinkId != albumLinkId) return@collect
            if (currentItems.size <= 1) {
                // Nothing left to look at, and the photo on screen is the one just taken out, so
                // there is nowhere to send the grid back to.
                viewModel.keepUndoThroughClose()
                onBack(null)
            } else {
                // Cached full-res images are keyed by page index, and every index past the removed
                // one is about to shift down, so a stale entry would paint the removed photo over
                // its successor.
                pageImageCache.clear()
                // Bumps pageGeneration, which re-runs every per-page effect against the photo that
                // now holds this index (including the one that re-anchors).
                removedIds.add(removal.photoLinkId)
            }
        }
    }

    // Every viewer gesture is detected here on the stable root box, not on the per-page box inside
    // the pager. On a fresh open (and the instant a swipe settles) the pager rebuilds the current
    // page's box as it lands, so a first tap or long press arriving in that window is lost on a
    // per-page detector. This root box is not rebuilt by that settle, so it catches the very first
    // press. The pager and the image transform sit below and take horizontal swipes and pinch first;
    // a tap, double tap, long press, or upward drag they do not consume lands here.
    val rootReadText   by rememberUpdatedState(readTextOnPhoto)
    val rootCopyTextOn by rememberUpdatedState(copyTextEnabled)
    val rootOpensMenu  by rememberUpdatedState(longPressOpensMenu)
    val rootTextState  by rememberUpdatedState(textState)
    val rootMetaShown  by rememberUpdatedState(showMetadata)
    val rootSlideshow  by rememberUpdatedState(isPlaying)
    val rootPlayer     by rememberUpdatedState(currentPlayer)
    val rootIsVideo    by rememberUpdatedState(
        when (val item = items.getOrNull(pagerState.settledPage)) {
            is GalleryItem.LocalOnly -> item.local.mimeType.startsWith("video/")
            is GalleryItem.Synced    -> item.local.mimeType.startsWith("video/")
            is GalleryItem.CloudOnly -> item.cloud.mimeType.startsWith("video/")
            null -> false
        },
    )
    // The label of a double tap that seeked a video, shown on the side it went to.
    var seekFlash by remember { mutableStateOf<VideoSeekFlash?>(null) }
    // The speed a held side of a video plays it at, null while nothing is held.
    var holdSpeed by remember { mutableStateOf<Float?>(null) }
    // The top-right menu's open state, held here so a long press opens the same menu the button does. The
    // bars' bounds tell a press on a control from one on the photo, and are zero while a bar is not shown.
    var menuExpanded by remember { mutableStateOf(false) }
    var topBarBounds by remember { mutableStateOf(Rect.Zero) }
    var bottomBarBounds by remember { mutableStateOf(Rect.Zero) }
    var viewerOrigin by remember { mutableStateOf(Offset.Zero) }
    val rootTopBar by rememberUpdatedState(topBarBounds)
    val rootBottomBar by rememberUpdatedState(bottomBarBounds)
    val rootOrigin by rememberUpdatedState(viewerOrigin)
    // The photo as the viewer's pills frost it, when the frosted pills are on.
    val glass = rememberGlassBackdrop(Bg0)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(viewerBg)
            .onSizeChanged { containerSize = it }
            .onGloballyPositioned { viewerOrigin = it.positionInRoot() }
            // Sees every press and lift first and consumes none, for the video chrome's auto-hide.
            .observeTouches(viewerTouches)
            .pointerInput("viewer-taps") {
                // Hand-rolled tap, double tap and long press. The down is read even if a lower node
                // consumed it (so the first press on a freshly landed page is not lost), and a tap
                // acts only when its up was not consumed, so a chrome button keeps its own tap.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val slop = viewConfiguration.touchSlop
                    val longPressMs = viewConfiguration.longPressTimeoutMillis
                    val longPress = { pressAt: Offset ->
                        val onControls = rootTopBar.translate(-rootOrigin).contains(pressAt) ||
                            rootBottomBar.translate(-rootOrigin).contains(pressAt)
                        when (viewerLongPressAction(
                            opensMenu = rootOpensMenu,
                            trashMode = trashMode,
                            copyTextEnabled = rootCopyTextOn,
                            textShowing = rootTextState is ViewerTextState.Showing,
                            metadataShown = rootMetaShown,
                            onControls = onControls,
                        )) {
                            ViewerLongPressAction.ReadText -> rootReadText()
                            ViewerLongPressAction.OpenMenu -> {
                                textHaptics.performHapticFeedback(
                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                                )
                                // The menu hangs off the top bar, so the bar comes up with it, and a
                                // running slideshow stops as it does for a tap rather than turning the
                                // page under an open menu.
                                if (rootSlideshow) isPlaying = false
                                showOverlays = true
                                menuExpanded = true
                            }
                            ViewerLongPressAction.None -> Unit
                        }
                    }
                    val toggleChrome = {
                        if (rootTextState is ViewerTextState.Showing) {
                            when (viewerTextTap(textSelection.active)) {
                                ViewerTextTap.ClearSelection -> textFocus.clearFocus()
                                ViewerTextTap.LeaveTextMode -> textState = ViewerTextState.Idle
                            }
                        } else if (rootSlideshow) {
                            isPlaying = false
                            showOverlays = true
                        } else {
                            showOverlays = !showOverlays
                        }
                    }
                    val zoomToward = { p: Offset ->
                        textZoomBefore = null
                        if (scale > 1f) {
                            scale = 1f
                            offset = Offset.Zero
                        } else {
                            val newScale = 2.5f
                            val cx = containerSize.width / 2f
                            val cy = containerSize.height / 2f
                            val maxX = (containerSize.width * (newScale - 1f)) / 2f
                            val maxY = (containerSize.height * (newScale - 1f)) / 2f
                            scale = newScale
                            offset = Offset(
                                ((cx - p.x) * (newScale - 1f)).coerceIn(-maxX, maxX),
                                ((cy - p.y) * (newScale - 1f)).coerceIn(-maxY, maxY),
                            )
                        }
                    }
                    // On a video the outer thirds seek back or forward instead; the middle still zooms.
                    val doubleTapAt = { p: Offset ->
                        val player = rootPlayer?.takeIf { rootIsVideo }
                        val tap = if (player == null) VideoDoubleTap.Zoom else videoDoubleTap(p.x, containerSize.width.toFloat(), scale)
                        when (tap) {
                            VideoDoubleTap.Zoom -> zoomToward(p)
                            VideoDoubleTap.Back, VideoDoubleTap.Forward -> {
                                val forward = tap == VideoDoubleTap.Forward
                                val delta = if (forward) VIDEO_SEEK_STEP_MS else -VIDEO_SEEK_STEP_MS
                                runCatching { player!!.seekTo(videoSeekTarget(player.currentPosition, delta, player.duration)) }
                                seekFlash = nextVideoSeekFlash(seekFlash, forward)
                            }
                        }
                    }
                    when (val first = awaitViewerTapOutcome(down.id, down.position, slop, longPressMs)) {
                        ViewerTapOutcome.HeldLong -> {
                            val player = rootPlayer?.takeIf { rootIsVideo }
                            // A press on the controls (the video's scrubber, the bars) belongs to them, as it does
                            // for the long press: holding there never speeds the video up.
                            val onControls = rootTopBar.translate(-rootOrigin).contains(down.position) ||
                                rootBottomBar.translate(-rootOrigin).contains(down.position)
                            if (player != null && !onControls &&
                                videoHoldPlaysFaster(down.position.x, containerSize.width.toFloat(), scale)
                            ) {
                                // A held side plays the video faster (as fast as this phone decodes it smoothly)
                                // until the finger lifts, then it goes
                                // back to its own speed, and to a pause if it was paused. The events are
                                // taken first so the pager does not turn the page under a moving finger.
                                val wasPlaying = player.isPlaying
                                val speed = player.playbackParameters.speed
                                val fast = runCatching { videoHoldSpeedOf(player) }.getOrDefault(VIDEO_HOLD_SPEEDS.first())
                                runCatching { player.setPlaybackSpeed(fast); player.play() }
                                textHaptics.performHapticFeedback(
                                    androidx.compose.ui.hapticfeedback.HapticFeedbackType.LongPress,
                                )
                                holdSpeed = fast
                                try {
                                    do {
                                        val event = awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial)
                                        event.changes.forEach { it.consume() }
                                    } while (event.changes.any { it.pressed })
                                } finally {
                                    holdSpeed = null
                                    runCatching {
                                        player.setPlaybackSpeed(speed)
                                        if (!wasPlaying) player.pause()
                                    }
                                }
                            } else {
                                longPress(down.position)
                            }
                        }
                        ViewerTapOutcome.Cancelled -> Unit
                        // A tap whose up a control consumed (a chrome button) belongs to that control,
                        // so tapping the top or bottom bar uses the button without also hiding the bar.
                        is ViewerTapOutcome.Lifted -> if (!first.change.isConsumed) {
                            val second = withTimeoutOrNull(viewConfiguration.doubleTapTimeoutMillis) {
                                awaitFirstDown(requireUnconsumed = false)
                            }
                            if (second == null) {
                                toggleChrome()
                            } else when (awaitViewerTapOutcome(second.id, second.position, slop, longPressMs)) {
                                is ViewerTapOutcome.Lifted -> doubleTapAt(second.position)
                                ViewerTapOutcome.HeldLong -> { toggleChrome(); longPress(second.position) }
                                ViewerTapOutcome.Cancelled -> toggleChrome()
                            }
                        }
                    }
                }
            }
            .pointerInput("viewer-swipe-up") {
                // Swipe up opens details when not zoomed and not reading text. Its own detector so it
                // does not disturb the tap gesture above.
                detectVerticalDragGestures { _, dragAmount ->
                    if (scale <= 1f && !rootMetaShown && dragAmount < -40f &&
                        rootTextState !is ViewerTextState.Showing
                    ) {
                        showMetadata = true
                        showOverlays = true
                    }
                }
            }
            .pointerInput("viewer-pinch") {
                // Pinch to zoom, and one-finger pan while zoomed, detected on the stable root box so the
                // first gesture on a freshly settled page is not swallowed by the per-page node that
                // rebuilds at settle (#113). Engages only on two fingers, or one finger once already
                // zoomed and moved past slop, so a single-finger swipe at rest is left to the pager and a
                // tap to the tap detector (including double tap to zoom back out while zoomed).
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false)
                    val touchSlop = viewConfiguration.touchSlop
                    var engaged = false
                    var accumPan = Offset.Zero
                    do {
                        val event = awaitPointerEvent()
                        val pressedCount = event.changes.count { it.pressed }
                        if (pressedCount == 0) break
                        if (!engaged) {
                            if (pressedCount >= 2) {
                                engaged = true
                            } else if (pressedCount == 1 && scale > 1f) {
                                accumPan += event.calculatePan()
                                if (accumPan.getDistance() > touchSlop) engaged = true
                            }
                        }
                        if (engaged) {
                            val zoomChange = event.calculateZoom()
                            val panChange = event.calculatePan()
                            if (zoomChange != 1f || panChange != Offset.Zero) {
                                // Pass the pinch centroid so the zoom focuses on the point between the
                                // fingers (in the same root-box coords as containerSize), not the centre.
                                onZoomPan(zoomChange, panChange, event.calculateCentroid())
                            }
                            event.changes.forEach { if (it.pressed) it.consume() }
                        }
                    } while (event.changes.any { it.pressed })
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        // ── Pager ──────────────────────────────────────────────────────────────
        HorizontalPager(
            state = pagerState,
            // Compose and load one page either side, so swiping onto a neighbour finds its thumbnail
            // already decoded instead of a blank Bg0 frame while it loads.
            beyondViewportPageCount = 1,
            modifier = Modifier.fillMaxSize().glassSource(glass),
            // Key each page slot to its item's stable identity so a live reconcile rebinds per-page
            // state (video flags, painted-thumb gate) to the photo rather than the position. When a
            // LocalOnly is swapped for the Synced it became, its stable id changes (uri → linkId)
            // and that one page rebuilds cleanly against the now-backed-up item while the user stays
            // on it.
            key = { page -> items.getOrNull(page)?.stableId ?: page },
            // Page-swipe is suppressed while zoomed (scale > 1f), while panorama mode is active so its
            // own horizontal drag doesn't fight the pager, and while recognised text is up: a selection
            // is dragged horizontally, so paging there would swap the photo out from under the words the
            // user is picking.
            userScrollEnabled = atFit && !isPanoramaMode && textState !is ViewerTextState.Showing,
        ) { page ->
            val item      = items.getOrNull(page)
            val isSettled = page == pagerState.settledPage

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    // Theme-reactive page background while the chrome is up (near-black in
                    // dark mode, light in light mode); fades to pitch black with immersive
                    // browsing. Also covers the one-frame window between the thumb hiding
                    // and the full-res draw, so no off-theme flash can show through.
                    .background(viewerBg),
                contentAlignment = Alignment.Center,
            ) {
                // The poster is the SAME thumbnail the grid and the bottom reel show for this item, so
                // paging onto a video shows the video's OWN thumbnail while it loads, not a blank or a
                // neighbour: a device photo or video decodes from its own file (Coil's VideoFrameDecoder
                // grabs a frame for a video), and a cloud-only item uses its cloud thumbnail resolved from
                // the shared store (falling back to any URL still on the item, e.g. an album row).
                val storeThumbUrl by rememberStoreThumbnailUrl((item as? GalleryItem.CloudOnly)?.cloud?.linkId)
                val thumbModel: Any? = when (item) {
                    is GalleryItem.LocalOnly -> Uri.parse(item.local.uri)
                    is GalleryItem.Synced -> Uri.parse(item.local.uri)
                    is GalleryItem.CloudOnly -> storeThumbUrl ?: item.cloud.thumbnailUrl
                    null -> null
                }
                // Skip the AsyncImage poster for local videos once the user has tapped Play.
                // Reason: for video URIs Coil uses VideoFrameDecoder → MediaMetadataRetriever
                // which spins up a hardware decoder instance for poster extraction. That
                // contends with ExoPlayer's MediaCodec init at the exact moment we want a
                // clean first-frame paint, causing visible startup stutter on real devices.
                // While videoStarted is still false we keep the poster (user is staring at
                // a frozen still); once playback begins PlayerView's surface paints over it
                // anyway so the AsyncImage was just dead memory + decoder contention.
                val isVideoItemThumb = when (item) {
                    is GalleryItem.LocalOnly -> item.local.mimeType.startsWith("video/")
                    is GalleryItem.Synced    -> item.local.mimeType.startsWith("video/")
                    is GalleryItem.CloudOnly -> item.cloud.mimeType.startsWith("video/")
                    null -> false
                }
                // Keep the thumbnail drawn UNDER the player until the first decoded frame
                // actually paints (videoEverPlayed latches on the first reported isPlaying).
                // The default SurfaceView is opaque black and punches a hole through the Compose
                // layer, so on a light theme — and on any cold open — there's a black flash
                // through download → prepare → first-paint; the poster covers it. Suppressing the
                // moment ShowVideo lands (the old behaviour) re-opened that gap, so gate on the
                // painted-a-frame signal instead.
                val suppressThumbForVideo = isSettled && isVideoItemThumb && videoEverPlayed
                // Identity of the item currently bound to this page (same expression the
                // settled-block uses below for stateMatchesPage). Lifted here so the thumb
                // gate can check whether the full-res image is actually rendering for *this*
                // page before we hide the placeholder.
                val currentItemKey: String? = when (item) {
                    is GalleryItem.LocalOnly -> item.local.uri
                    is GalleryItem.Synced    -> item.local.uri
                    is GalleryItem.CloudOnly -> item.cloud.linkId
                    null -> null
                }
                val stateMatchesPage = state.itemKey == null || state.itemKey == currentItemKey
                // Keep the blurry thumb drawn UNDER the full-res the whole time this photo is shown,
                // carrying the exact same pinch-zoom transform (below) so it sits precisely beneath the
                // full-res at any scale and never peeks at the edges. Being always underneath, it covers
                // the Bg0 background through the full-res decode AND its crossfade-in, at scale 1 or zoomed
                // alike, so the background can never flash through while the sharp image morphs in. Hidden
                // only for a video once its first frame has painted (the player takes over there).
                // Key the poster to THIS page's item so a recycled LazyLayout slot cannot hand it a
                // neighbouring page's retained image while this video's own poster loads.
                key(currentItemKey) {
                // For a device video, prefer the OS thumbnail (rotation-correct and instant, exactly what
                // the grid shows) over Coil's VideoFrameDecoder frame, which can pop in sideways or late for
                // a portrait/rotated clip. While it loads, draw nothing so the Bg0 page background covers
                // rather than kicking off a frame decode; a pre-Q device with no OS thumbnail falls back to
                // the URI. Photos and cloud items keep their normal model.
                val localVideoUri: String? = if (isVideoItemThumb) when (item) {
                    is GalleryItem.LocalOnly -> item.local.uri
                    is GalleryItem.Synced -> item.local.uri
                    else -> null
                } else null
                val osVideoThumb = if (localVideoUri != null) {
                    rememberLocalVideoThumbnail(localVideoUri, 1024).value
                } else null
                val posterModel: Any? = when (osVideoThumb) {
                    is LocalVideoThumb.Loaded -> osVideoThumb.bitmap
                    LocalVideoThumb.Loading -> null
                    LocalVideoThumb.Unavailable -> thumbModel
                    null -> thumbModel
                }
                if (posterModel != null && !suppressThumbForVideo) {
                    val thumbCtx = LocalContext.current
                    AsyncImage(
                        // No crossfade on the thumb itself: it is the instant base the full-res morphs over.
                        model = remember(posterModel) {
                            ImageRequest.Builder(thumbCtx).data(posterModel).crossfade(false).build()
                        },
                        // On a cache miss (this video's own poster not yet decoded) paint the themed
                        // background at once, never the image a recycled pager slot kept from a neighbour.
                        placeholder = ColorPainter(viewerBg),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            // Only the CURRENT page carries the pinch-zoom transform. scale/offset are
                            // shared viewer state, so applying them to every page's thumb blows the
                            // neighbour's thumb up by the current zoom and bleeds it into this page; a
                            // neighbour must stay at identity until it becomes the settled page.
                            .then(
                                if (isSettled) {
                                    Modifier.graphicsLayer {
                                        scaleX = scale; scaleY = scale
                                        translationX = offset.x; translationY = offset.y
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                    )
                }
                }
                // Non-settled pages: show cached full-res so they don't visually
                // downgrade to thumbnail during the exit swipe animation. Never on a video
                // page: a video has no full-res still of its own to cache, so the only thing
                // the page-index cache could hold there is a neighbour's model, and painting
                // it is exactly the "wrong photo before the video" flash. The video's own
                // poster frame (above) is the correct base while the player prepares.
                if (!isSettled && !isVideoItemThumb) {
                    val cached = pageImageCache[page]
                    if (cached != null) {
                        val cachedCtx = LocalContext.current
                        AsyncImage(
                            // Same reason as the thumb: no fade over the Bg0 background.
                            model = remember(cached) {
                                ImageRequest.Builder(cachedCtx).data(cached).crossfade(false).build()
                            },
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                if (isSettled) {
                    // currentItemKey + stateMatchesPage are hoisted above the thumb block so
                    // both the placeholder gate and the full-res renderer use the same
                    // page-identity check. The stateMatchesPage guard handles the one-frame
                    // window during a swipe A → B where settledPage flips to B but `state`
                    // still references A's loaded image — without it, B would flash A.
                    when (val s = state) {
                        is PhotoViewerViewModel.ViewerState.ShowImage ->
                            if (stateMatchesPage) {
                                val motionFile = motionVideoFile
                                if (isMotionPhoto && motionFile != null) {
                                    // Inline motion-photo playback: the extracted embedded clip
                                    // plays once over the still through the shared VideoPlayer,
                                    // then onEnded drops us back to the image.
                                    VideoPlayer(
                                        uri = Uri.fromFile(motionFile),
                                        autoPlay = true,
                                        onEnded = { viewModel.stopMotionPhoto() },
                                        pageBackground = viewerBg,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else if (isPanoramaMode) {
                                    // Immersive panorama: the still fills viewport height and
                                    // overflows horizontally (FillHeight crops width), and a
                                    // horizontal drag scrolls along the strip. Kept on a dedicated
                                    // offset + gesture so the normal pinch-zoom transform (with its
                                    // edge-paging) is left untouched.
                                    PanoramaPager(
                                        model = s.model,
                                        deepZoomSource = s.deepZoomSource(),
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                } else {
                                    // Fade the full-res in over the thumb for a subtle blurry->sharp morph.
                                    // Safe now that the thumb stays drawn underneath at scale 1 (see the
                                    // suppress rule above): the fade reveals the sharp full-res over the
                                    // still-visible blurry thumb, not over the Bg0 background, so it
                                    // dissolves smoothly with no white flash. Coil skips the fade on a
                                    // memory-cache hit, so a photo paged back to snaps in at once. The
                                    // transform stays on this element so pinch-zoom is unaffected.
                                    val imageContext = LocalContext.current
                                    val fullResRequest = remember(s.model) {
                                        ImageRequest.Builder(imageContext)
                                            .data(s.model)
                                            .crossfade(220)
                                            // The one request in the app that asks for the gain map
                                            // to survive the decode. An HDR bitmap costs the base
                                            // image plus a gain map plane, so it stays scoped to the
                                            // photo actually filling the screen; the thumb underlay
                                            // and the off-page render above keep the plain decode.
                                            .decodeUltraHdr()
                                            .build()
                                    }
                                    // A corrupt or unsupported file gives Coil nothing to decode, so only the
                                    // preview shows; a notice says so. Re-armed per item.
                                    var fullResFailed by remember(currentItemKey) { mutableStateOf(false) }
                                    var fullResHasGainMap by remember(currentItemKey) { mutableStateOf<Boolean?>(null) }
                                    AsyncImage(
                                        model = fullResRequest,
                                        contentDescription = null,
                                        contentScale = ContentScale.Fit,
                                        onState = { st ->
                                            when (st) {
                                                is AsyncImagePainter.State.Success -> {
                                                    fullResFailed = false
                                                    fullResHasGainMap = st.result.drawable.hasGainMap()
                                                    // Latch the session into HDR colour mode the first
                                                    // time a settled photo carries a gain map, and never
                                                    // back, so the window mode is not toggled per page.
                                                    if (st.result.drawable.hasGainMap()) viewerEverHdr = true
                                                    // Only the settled page feeds the shared size the
                                                    // face tags + long-press hit-test read.
                                                    if (isSettled) settledImageSize =
                                                        androidx.compose.ui.unit.IntSize(
                                                            st.result.drawable.intrinsicWidth,
                                                            st.result.drawable.intrinsicHeight,
                                                        )
                                                }
                                                is AsyncImagePainter.State.Error -> fullResFailed = true
                                                else -> Unit
                                            }
                                        },
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = scale; scaleY = scale
                                                translationX = offset.x; translationY = offset.y
                                            },
                                    )
                                    // The photo's own pixels while zoomed in, from the original on the device or the
                                    // downloaded one, never the thumbnail. A photo with a gain map keeps the decode
                                    // above, the one that carries its HDR.
                                    val deepZoomSource = s.deepZoomSource()
                                    if (isSettled && deepZoomSource != null && fullResHasGainMap == false) {
                                        DeepZoomLayer(
                                            source = deepZoomSource,
                                            container = containerSize,
                                            scale = { scale },
                                            offset = { offset },
                                            onImageSize = { size -> maxZoom = deepZoomMaxScale(size, containerSize) },
                                            modifier = Modifier.fillMaxSize(),
                                        )
                                    }
                                    if (fullResFailed) {
                                        FullSizeUnavailableNotice(Modifier.align(Alignment.TopCenter).padding(top = 104.dp))
                                    }
                                }
                            }
                        is PhotoViewerViewModel.ViewerState.ShowVideo -> {
                            // Drop the player the frame a back starts (`exiting`) so the live
                            // surface swaps out for the already-drawn thumbnail/background before
                            // the route's pop fade runs — otherwise the playing surface lingers
                            // through the 180ms animation.
                            if (stateMatchesPage && !exiting) {
                                // Render the player as soon as a full-res video URI is
                                // available — gating on `videoStarted` meant the ExoPlayer
                                // wasn't built until the user tapped the pill, but because
                                // that tap fires onPlay → videoStarted=true → only THEN
                                // does the player initialise, the press feels dead for the
                                // second it takes to prepare the MediaSource. Build the
                                // player upfront with playWhenReady gated on videoStarted
                                // so the first frame appears immediately and the play tap
                                // just flips the play/pause state on an already-prepared
                                // source. Also covers downloaded cloud videos that never
                                // started — they were waiting on a tap that the play
                                // overlay never surfaced.
                                VideoPlayer(
                                    uri = s.uri,
                                    autoPlay = videoStarted,
                                    // After an Overwrite-save the URI string is unchanged, so
                                    // a uri-only remember would reuse the ExoPlayer holding
                                    // the pre-edit MediaItem (cached buffers + indexes). Mix
                                    // editedAt into the player's identity so a save forces a
                                    // fresh prepare() against the freshly-written bytes.
                                    reloadKey = editedAt,
                                    onPlayerReady = { currentPlayer = it },
                                    onTracks = { currentTracks = it },
                                    // The frame size the face tags letterbox to; a still uses its decoded
                                    // size, a video reports its own here.
                                    onVideoSize = { videoFrameSize = it },
                                    // Keep the screen awake while the clip actually plays; the
                                    // polled flag drops to false on pause/stop/close so it clears.
                                    keepOn = isVideoPlaying,
                                    // Same pinch-zoom transform the still uses: the shared per-page
                                    // scale/offset (reset on settledPage change) with edge-paging,
                                    // panning only once zoomed in. Passed as parameters because the
                                    // SurfaceView surface is transformed on the PlayerView itself, not
                                    // via a Compose graphicsLayer (which does not scale a SurfaceView).
                                    scale = scale,
                                    offset = offset,
                                    // Letterbox/shutter follow immersive black with the page.
                                    pageBackground = viewerBg,
                                    onUnplayable = { videoUnplayable = true },
                                    modifier = Modifier.fillMaxSize(),
                                )
                            }
                            // No play overlay — play button is in the VideoControlPill below filmstrip
                        }
                        is PhotoViewerViewModel.ViewerState.Loading ->
                            if (thumbModel == null)
                                CircularProgressIndicator(color = FgDim, strokeWidth = 2.dp)
                        is PhotoViewerViewModel.ViewerState.Error ->
                            if (stateMatchesPage) Text(s.message ?: stringResource(R.string.viewer_error_loading_photo), color = ErrorColor, fontSize = 14.sp)
                    }

                    // Recognised text sits over the still, and ahead of the device-hide blur below,
                    // so a hidden photo can never end up with readable words drawn on top of it.
                    // The dim and the lit words first, then the invisible layer the platform's own
                    // selection is taken from, which has to be nearest the finger to get the long
                    // press before anything under it does. Pinch to zoom still works over it because the
                    // root box detector reads the gesture whether or not this layer consumes it.
                    if (showingText != null && stateMatchesPage) {
                        val textTransform = viewerTransform(containerSize, scale, offset)
                        ViewerTextOverlay(
                            showing = showingText,
                            transform = textTransform,
                        )
                        ViewerTextSelectionLayer(
                            showing = showingText,
                            transform = textTransform,
                            selection = textSelection,
                        )
                    }
                    (textState as? ViewerTextState.Working)?.let { ViewerTextProgress(it.stage) }

                    // Face name tags over the settled photo or video when the menu has them on, placed
                    // through the same fit and zoom the media rides so each tag stays on its face while
                    // panning and pinching. A video uses its decoded frame size once the player reports
                    // it, a still its decoded size; the still's size stands in until then. A tap opens a
                    // named person, or the sheet that names a nameless face. Drawn under the hidden-blur
                    // below so a hidden item never shows tags on top.
                    val faceOverlaySize = if (
                        state is PhotoViewerViewModel.ViewerState.ShowVideo &&
                        videoFrameSize.width > 0 && videoFrameSize.height > 0
                    ) videoFrameSize else settledImageSize
                    if (facesMode && stateMatchesPage && peopleInPhoto.isNotEmpty() && !trashMode &&
                        faceOverlaySize.width > 0 && faceOverlaySize.height > 0
                    ) {
                        ViewerFaceTags(
                            imageSize = faceOverlaySize,
                            containerSize = containerSize,
                            scale = scale,
                            offset = offset,
                            people = peopleInPhoto,
                            onFaceClick = { person ->
                                // A nameless face opens the naming sheet, cropped from this page's model as
                                // the People box crops it, and the overlay STAYS up so the next face in a
                                // group photo can be tagged without reopening it. A named person's page
                                // navigates away, so there the overlay is dropped.
                                val subject = nameOrMergeSubjectFor(person, thumbModel)
                                if (subject != null) {
                                    nameOrMergeSubject = subject
                                } else {
                                    facesMode = false
                                    onOpenPerson(person.personId)
                                }
                            },
                            onFaceLongClick = { person -> notPersonFace = person },
                        )
                    }

                    // Video-only download badge. Shown from "download starts" all the way
                    // through "ExoPlayer prepares + first frame paints" — anything in between
                    // looks like a dead player to the user. videoEverPlayed flips true the
                    // first time the player reports isPlaying after a settle; after that the
                    // pill stays hidden through ordinary pause/resume cycles. Without this
                    // continuity the pill disappears at 100% but the video takes another
                    // second to start, leaving an empty black frame in between.
                    val showsUnplayableVideo = isVideoItemThumb && videoUnplayable && stateMatchesPage &&
                        state is PhotoViewerViewModel.ViewerState.ShowVideo
                    val isVideoLoading = isVideoItemThumb && !showsUnplayableVideo && (
                        isDownloading ||
                        (state is PhotoViewerViewModel.ViewerState.ShowVideo && !videoEverPlayed)
                    )
                    // Hidden-on-device overlay — when the currently rendered cloud photo's
                    // linkId is in [hiddenCloudLinkIds], blur the full-res surface and
                    // show a localized "Hidden on this device" label so the user can't
                    // peek at the content from the regular viewer either. Mirrors the
                    // gallery cell treatment, scaled up for the full-screen pager.
                    val pageCloudLinkId: String? = when (item) {
                        is GalleryItem.CloudOnly -> item.cloud.linkId
                        is GalleryItem.Synced -> item.cloud.linkId
                        else -> null
                    }
                    if (pageCloudLinkId != null && pageCloudLinkId in hiddenCloudLinkIds) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
                                        Modifier.blur(56.dp)
                                    else
                                        Modifier,
                                )
                                .background(Color.Black.copy(alpha = 0.78f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Default.VisibilityOff,
                                    contentDescription = null,
                                    tint = FgPrimary,
                                    modifier = Modifier.size(40.dp),
                                )
                                Spacer(Modifier.height(12.dp))
                                Text(
                                    stringResource(R.string.viewer_hidden_label),
                                    color = FgPrimary,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.SemiBold,
                                )
                            }
                        }
                    }

                    if (isVideoLoading) {
                        val pct = downloadProgress?.let { p ->
                            if (p.totalBytes > 0L) (p.doneBytes * 100 / p.totalBytes).toInt() else null
                        }
                        Row(
                            modifier = Modifier
                                .background(PillBgOpaque, RoundedCornerShape(999.dp))
                                .border(0.5.dp, PillBorder, RoundedCornerShape(999.dp))
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            CircularProgressIndicator(
                                color = FgPrimary,
                                strokeWidth = 2.dp,
                                modifier = Modifier.size(14.dp),
                            )
                            // "Downloading…" only when there's a cloud download in flight;
                            // otherwise it's the player decoding a local file, where the right
                            // word is "Loading". Otherwise the user sees a Downloading flash
                            // on every device-local video which is misleading.
                            val statusText = when {
                                pct != null -> stringResource(R.string.viewer_downloading_pct, pct)
                                isDownloading -> stringResource(R.string.viewer_downloading)
                                else -> stringResource(R.string.viewer_loading)
                            }
                            Text(
                                statusText,
                                color = FgPrimary, fontSize = 12.sp,
                            )
                        }
                    }
                    if (showsUnplayableVideo) {
                        Row(
                            modifier = Modifier
                                .padding(horizontal = 24.dp)
                                .widthIn(max = 360.dp)
                                .background(PillBgOpaque, RoundedCornerShape(16.dp))
                                .border(0.5.dp, PillBorder, RoundedCornerShape(16.dp))
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = FgPrimary,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                stringResource(R.string.viewer_video_unplayable),
                                color = FgPrimary, fontSize = 13.sp,
                            )
                        }
                    }

                    // Motion-photo "play" and panorama "view" affordances live in the bottom
                    // control pills (next to the video pill) so the open still stays
                    // unobstructed while browsing. Only the panorama exit chip stays
                    // top-anchored here, so it is reachable while panning with the bottom
                    // chrome hidden.
                    if (isPanoramaMode && stateMatchesPage) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .statusBarsPadding()
                                .padding(top = 64.dp),
                            contentAlignment = Alignment.TopCenter,
                        ) {
                            Row(
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(PillBgOpaque, RoundedCornerShape(999.dp))
                                    .border(0.5.dp, PillBorder, RoundedCornerShape(999.dp))
                                    .clickable { viewModel.exitPanorama() }
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Icon(
                                    Icons.Default.Close,
                                    contentDescription = stringResource(R.string.cd_exit_panorama),
                                    tint = FgPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    stringResource(R.string.viewer_exit_panorama),
                                    color = FgPrimary, fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        }

        val isLandscapeNow = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE
        // Share, favourite, details, edit and delete: share and delete as round buttons either side of one pill.
        // Upright they sit under the filmstrip; turned sideways they are the compact form in the top bar, which
        // leaves the foot of the short screen to the filmstrip and a video's controls.
        val actionRow: @Composable (Boolean) -> Unit = actionRow@{ compact ->
            val settledItem = items.getOrNull(pagerState.settledPage)
            val canShare = settledItem != null && outbound.anyShareRoute
            val canFavorite = settledItem != null && !isReadOnlyAlbum
            val canEdit = settledItem != null && isEditableMedia(settledItem) && !isReadOnlyAlbum && outbound.edit
            val canDelete = settledItem != null && !isReadOnlyAlbum
            val onDrive = settledItem is GalleryItem.CloudOnly || settledItem is GalleryItem.Synced
            // A photo in an album someone shared goes into this user's own Drive from here: the album's own
            // save copies the whole album, and the share can end.
            val canSaveToDrive = isReadOnlyAlbum && sourceAlbumLinkId != null && isSignedIn && onDrive
            // Where the user may take photos out of a shared album, that is the one change offered there; it
            // stands where delete does in their own albums.
            val canRemoveHere = isReadOnlyAlbum && sourceAlbumLinkId != null && canRemoveFromAlbum && onDrive
            // A shared album the user can only look at: save, details and share fill the three places.
            val sharedViewer = canSaveToDrive && !canRemoveHere

            val shareButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
                ViewerBubble(size = size, onClick = {
                    viewModel.loadPublicLink(settledItem!!)
                    showShareSheet = true
                }) {
                    Icon(Icons.Default.Share, stringResource(R.string.share_action),
                        tint = FgPrimary, modifier = Modifier.size(18.dp))
                }
            }
            val saveButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
                ViewerBubble(size = size, onClick = { viewModel.saveToMyDrive(settledItem!!, sourceAlbumLinkId!!) }) {
                    if (isSavingToDrive) {
                        CircularProgressIndicator(color = Accent, strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp))
                    } else {
                        Icon(Icons.Default.CloudDownload, stringResource(R.string.viewer_save_to_drive),
                            tint = FgPrimary, modifier = Modifier.size(18.dp))
                    }
                }
            }
            val removeButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
                ViewerBubble(size = size, onClick = { if (!isAddingToAlbum) showRemoveFromAlbumConfirm = true }) {
                    Icon(Icons.Default.RemoveCircleOutline, stringResource(R.string.album_remove_from_album),
                        tint = FgPrimary, modifier = Modifier.size(18.dp))
                }
            }
            val deleteButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
                ViewerBubble(size = size, onClick = {
                    if (deleteState !is PhotoViewerViewModel.DeleteState.Working) showDeleteSheet = true
                }) {
                    Icon(Icons.Default.DeleteOutline, stringResource(R.string.viewer_menu_delete),
                        tint = FgPrimary, modifier = Modifier.size(18.dp))
                }
            }
            val infoButton: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size ->
                ViewerBubble(size = size, onClick = { showMetadata = true }) {
                    Icon(Icons.Default.Info, stringResource(R.string.viewer_menu_details),
                        tint = FgPrimary, modifier = Modifier.size(20.dp))
                }
            }

            if (compact) {
                // Turned sideways: the actions as round buttons in the top bar, the size of the buttons beside
                // them. Favourite and edit go in the menu.
                Row(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (canShare) shareButton(40.dp)
                    if (canSaveToDrive) saveButton(40.dp)
                    infoButton(40.dp)
                    if (canRemoveHere) removeButton(40.dp)
                    if (canDelete) deleteButton(40.dp)
                }
                return@actionRow
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                // Left corner: save in a shared album the user only views, otherwise share.
                when {
                    sharedViewer -> saveButton(48.dp)
                    canShare -> shareButton(48.dp)
                    else -> Spacer(Modifier.size(48.dp))
                }
                Row(
                    modifier = Modifier
                        .height(48.dp)
                        .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (canFavorite) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape)
                                .clickable { viewModel.toggleFavorite(settledItem!!) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                stringResource(
                                    if (isFavorite) R.string.cd_favorite_remove else R.string.cd_favorite_add,
                                ),
                                tint = if (isFavorite) Color(0xFFFF3B30) else FgPrimary,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                    if (canSaveToDrive && !sharedViewer) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape).clickable {
                                viewModel.saveToMyDrive(settledItem!!, sourceAlbumLinkId!!)
                            },
                            contentAlignment = Alignment.Center,
                        ) {
                            if (isSavingToDrive) {
                                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp,
                                    modifier = Modifier.size(18.dp))
                            } else {
                                Icon(Icons.Default.CloudDownload, stringResource(R.string.viewer_save_to_drive),
                                    tint = FgPrimary, modifier = Modifier.size(20.dp))
                            }
                        }
                    }
                    Box(
                        modifier = Modifier.size(40.dp).clip(CircleShape).clickable { showMetadata = true },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Default.Info, stringResource(R.string.viewer_menu_details),
                            tint = FgPrimary, modifier = Modifier.size(20.dp))
                    }
                    if (canEdit) {
                        Box(
                            modifier = Modifier.size(40.dp).clip(CircleShape)
                                .clickable { onEditItem(settledItem!!) },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(Icons.Default.Tune, stringResource(R.string.cd_viewer_edit),
                                tint = FgPrimary, modifier = Modifier.size(20.dp))
                        }
                    }
                }
                // Right corner: share beside the save in a shared album the user only views, taking a photo out
                // of one the user may edit, otherwise delete.
                when {
                    sharedViewer -> if (canShare) shareButton(48.dp) else Spacer(Modifier.size(48.dp))
                    canRemoveHere -> removeButton(48.dp)
                    canDelete -> deleteButton(48.dp)
                    else -> Spacer(Modifier.size(48.dp))
                }
            }
        }

        // The photo's date, with its cloud state and its place in the list, centred in the top bar. A tap opens
        // the details, where the old info pill at the bottom did.
        val datePill: @Composable () -> Unit = {
            val currentItem = items.getOrNull(pagerState.currentPage)
            Row(
                modifier = Modifier
                    .height(40.dp)
                    .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                    .clickable { showMetadata = true }
                    .padding(horizontal = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Cloud/device badge, as the gallery cells show it: green when the photo is on Drive and on this
                // device, white when it is on Drive only, none when it is on the device only. A cloud-only
                // photo whose linkId is mirrored to a device file, and a vaulted photo whose Drive copy the
                // vault's records still name, read as synced, though the item snapshot cannot say so.
                val effectiveSynced = currentItem is GalleryItem.Synced ||
                    (currentItem is GalleryItem.CloudOnly &&
                        localUriByLinkId.containsKey(currentItem.cloud.linkId)) ||
                    (currentItem is GalleryItem.LocalOnly &&
                        currentItem.local.uri in pairedVaultUris)
                when {
                    effectiveSynced -> Icon(
                        Icons.Default.Cloud,
                        contentDescription = stringResource(R.string.cd_status_backed_up_device),
                        // Green (or the accent, when the cloud is set to take it), as in the grid, so a photo on Drive
                        // and on the device reads differently from one on Drive only (white); the grid's green is too
                        // pale on the light theme's pill, so the pill takes a deeper one.
                        tint = when {
                            !eu.akoos.photos.presentation.theme.AppColors.current.isLight ->
                                cloudBadgeTint(CloudBadgeSurface.DarkChip)
                            eu.akoos.photos.presentation.theme.LocalTintCloudWithAccent.current ->
                                cloudBadgeTint(CloudBadgeSurface.Pill)
                            else -> androidx.compose.ui.graphics.Color(0xFF1E9E48)
                        },
                        modifier = Modifier.size(16.dp),
                    )
                    currentItem is GalleryItem.CloudOnly -> Icon(
                        Icons.Default.Cloud,
                        contentDescription = stringResource(R.string.cd_status_cloud_only),
                        tint = FgPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    else -> Unit
                }
                if (currentItem != null) {
                    Text(formatItemDate(currentItem), color = FgPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(
                        eu.akoos.photos.presentation.util.formatTimeOfDay(
                            currentItem.captureTimeMs,
                            eu.akoos.photos.presentation.util.appLocale(),
                            eu.akoos.photos.presentation.util.LocalIs24Hour.current,
                        ),
                        color = FgDim, fontSize = 13.sp, maxLines = 1,
                    )
                }
            }
        }

        VideoSeekFlashLabel(flash = seekFlash, onDone = { seekFlash = null })
        VideoHoldSpeedLabel(speed = holdSpeed)

        // ── Top bar (fades with overlays) ─────────────────────────────────────
        CompositionLocalProvider(LocalGlassBackdrop provides glass) {
        AnimatedVisibility(
            visible = showChrome,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.align(Alignment.TopStart),
        ) {
            DisposableEffect(Unit) { onDispose { topBarBounds = Rect.Zero } }
            Box(
                modifier = Modifier
                    .onGloballyPositioned { topBarBounds = it.boundsInRoot() }
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 12.dp, vertical = 12.dp),
            ) {
                Box(modifier = Modifier.align(Alignment.CenterStart)) {
                    ViewerBubble(onClick = startExit) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.onboarding_back),
                            tint = FgPrimary, modifier = Modifier.size(20.dp))
                    }
                }
                // Centred on the screen, not in what is left between the buttons: turned sideways the right-hand
                // group is wider, and a pill that took the room left over would slide off the middle.
                Box(
                    modifier = Modifier
                        .align(Alignment.Center)
                        .padding(horizontal = if (isLandscapeNow) 196.dp else 56.dp),
                ) { datePill() }
                Row(
                    modifier = Modifier.align(Alignment.CenterEnd),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val isDeleting = deleteState is PhotoViewerViewModel.DeleteState.Working
                    val settledItem = items.getOrNull(pagerState.settledPage)

                    // A trashed item has no overflow actions (people, save to device, hide, delete),
                    // so the More menu and its trigger are left out entirely in trash mode.
                    if (isLandscapeNow && !trashMode) actionRow(true)
                    if (trashMode) Spacer(Modifier.size(40.dp))
                    if (!trashMode) {
                    Box {
                        val appColors = eu.akoos.photos.presentation.theme.AppColors.current
                        // The open state outlives this button, so the menu still closes when the bar
                        // goes away under it.
                        DisposableEffect(Unit) { onDispose { menuExpanded = false } }
                        ViewerBubble(onClick = { menuExpanded = true }) {
                            val anyInFlight = isDeleting || isSavingToDevice || isSharing
                            if (anyInFlight) {
                                CircularProgressIndicator(color = Accent, strokeWidth = 2.dp,
                                    modifier = Modifier.size(16.dp))
                            } else {
                                Icon(Icons.Default.MoreVert, stringResource(R.string.viewer_menu_more),
                                    tint = FgPrimary, modifier = Modifier.size(20.dp))
                            }
                        }
                        // The menu opens in a window of its own, over a photo that stands still while it is open,
                        // so its glass frosts one picture of the photo taken as it opens.
                        val liveGlass = LocalGlassBackdrop.current
                        var menuGlass by remember { mutableStateOf<GlassBackdrop?>(null) }
                        LaunchedEffect(menuExpanded, liveGlass) {
                            menuGlass = if (menuExpanded) liveGlass?.freeze() else null
                        }
                        val menuShape = RoundedCornerShape(18.dp)
                        androidx.compose.material3.DropdownMenu(
                            expanded = menuExpanded,
                            onDismissRequest = { menuExpanded = false },
                            shape = menuShape,
                            containerColor = if (menuGlass != null) Color.Transparent else appColors.cardBg,
                            border = androidx.compose.foundation.BorderStroke(
                                0.5.dp,
                                if (menuGlass != null) Color.White.copy(alpha = 0.10f) else appColors.pillBorder,
                            ),
                            modifier = Modifier.glassPanel(menuGlass, appColors.cardBg, menuShape),
                        ) {
                            // Menu order: the favourite and edit listed turned sideways, then the people and
                            // metadata cluster, then the album and storage actions, then playback, and hide
                            // at the bottom where an accidental tap is least likely.

                            // Synced / CloudOnly carry a Drive linkId, LocalOnly does not, so the
                            // album actions below need a cloud-backed item.
                            val isCloudItem = settledItem is GalleryItem.Synced ||
                                settledItem is GalleryItem.CloudOnly

                            // The menu holds what the buttons around the photo do not show. Share, details, save to
                            // Drive, taking a photo out of a shared album and delete are buttons in both layouts;
                            // favourite and edit are buttons only upright, so turned sideways they are listed here.
                            if (isLandscapeNow && settledItem != null && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(
                                        if (isFavorite) R.string.cd_favorite_remove else R.string.cd_favorite_add,
                                    ), color = FgPrimary) },
                                    leadingIcon = { Icon(
                                        if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                                        null,
                                        tint = if (isFavorite) Color(0xFFFF3B30) else Accent,
                                        modifier = Modifier.size(20.dp),
                                    ) },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.toggleFavorite(settledItem)
                                    },
                                )
                                if (isEditableMedia(settledItem) && outbound.edit) {
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(stringResource(R.string.cd_viewer_edit), color = FgPrimary) },
                                        leadingIcon = { Icon(Icons.Default.Tune, null,
                                            tint = Accent, modifier = Modifier.size(20.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            onEditItem(settledItem)
                                        },
                                    )
                                }
                            }
                            // People in this photo: detect the faces on this photo (if not already) and
                            // pin their name tags, or take them down. The reliable path when a long
                            // press is awkward, and the only one on a photo not yet scanned.
                            if (viewerOffersPeopleInPhoto(
                                    faceFeaturesOn = aiFeaturesEnabled && faceEnabled,
                                    readOnlyAlbum = isReadOnlyAlbum,
                                    secure = secure,
                                    vaulted = isVaultedItem,
                                    hidden = isHidden || !outbound.faces,
                                )
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_people_in_photo),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Face, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        if (facesMode) {
                                            facesMode = false
                                        } else {
                                            val s = items.getOrNull(pagerState.settledPage)
                                            if (s != null) {
                                                facesMode = true
                                                scope.launch {
                                                    val found = viewModel.detectFacesNow(s)
                                                    if (found.isEmpty()) {
                                                        facesMode = false
                                                        snackbarHostState.showSnackbar(noFacesFoundMsg)
                                                    }
                                                }
                                            }
                                        }
                                    },
                                )
                            }
                            // Add labels opens the selection drawer's sheet for the photo on screen.
                            // Offered where the details sheet shows the labels box: not on a vaulted,
                            // hidden or shared photo.
                            val menuLinkId = when (val s = settledItem) {
                                is GalleryItem.CloudOnly -> s.cloud.linkId
                                is GalleryItem.Synced -> s.cloud.linkId
                                else -> null
                            }
                            if (addLabelsAction != null && !trashMode && !isReadOnlyAlbum && !secure &&
                                !isHidden && outbound.labels
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(addLabelsAction.label, color = FgPrimary) },
                                    leadingIcon = { Icon(addLabelsAction.icon, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        addLabelsAction.onClick()
                                    },
                                )
                            }
                            // From a person's page the photo can be made their cover or taken off them right
                            // here, the same two actions (and confirms) the page's own selection offers.
                            if (settledItem != null && !trashMode && !secure) {
                                onSetPersonCover?.let { setCover ->
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(stringResource(R.string.person_set_cover), color = FgPrimary) },
                                        leadingIcon = { Icon(Icons.Default.AccountCircle, null,
                                            tint = Accent, modifier = Modifier.size(20.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            pendingPersonCover = settledItem
                                        },
                                    )
                                }
                                onRemoveFromPerson?.let {
                                    androidx.compose.material3.DropdownMenuItem(
                                        text = { Text(stringResource(R.string.person_remove_from), color = FgPrimary) },
                                        leadingIcon = { Icon(Icons.Default.PersonRemove, null,
                                            tint = Accent, modifier = Modifier.size(20.dp)) },
                                        onClick = {
                                            menuExpanded = false
                                            pendingPersonRemove = settledItem
                                        },
                                    )
                                }
                            }
                            // Recognize text runs the read the long press starts, so it is in reach however the
                            // long press is set. Offered for an image shown as itself, not a panorama, an inline
                            // motion clip, or a photo the device hide keeps behind a blur. With Copy text off the
                            // item says where to turn it on, so no model is fetched from here.
                            if (isImageMedia(settledItem) && !viewerTextReadBlocked(
                                    panorama = isPanoramaMode,
                                    motionClip = motionVideoFile != null,
                                    hiddenBlurred = menuLinkId != null && menuLinkId in hiddenCloudLinkIds,
                                )
                            ) {
                                val copyTextOffMessage = stringResource(R.string.viewer_text_off)
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_recognize_text), color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.TextFields, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        if (copyTextEnabled) readTextOnPhoto()
                                        else scope.launch { snackbarHostState.showSnackbar(copyTextOffMessage) }
                                    },
                                )
                            }
                            // Edit the capture date and place. Offered when the item is editable (a
                            // device photo, a cloud or backed-up image the corrected-copy replace can
                            // rewrite, or a cloud / synced video whose capture date it can change) outside
                            // a shared-with-me album, matching the multi-select gate.
                            val editItem = settledItem
                            if (editItem != null && !isReadOnlyAlbum &&
                                anyMetadataEditable(listOf(editItem))
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.metadata_editor_edit_metadata),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.EditNote, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        settledItem?.let { onEditMetadata(it) }
                                    },
                                )
                            }
                            // Strip metadata needs the device bytes, so it is offered only for a photo
                            // that is on this device (LocalOnly, or the local side of a Synced pair).
                            if (settledItem is GalleryItem.LocalOnly || settledItem is GalleryItem.Synced) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.gallery_strip_metadata),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.PrivacyTip, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        // The details sheet's own page: what this file holds, each group
                                        // picked on its own, rather than a fixed list of checkboxes.
                                        metadataPages = listOf(DetailsPage.Main, DetailsPage.Private)
                                        showMetadata = true
                                    },
                                )
                            }
                            // Make GIF turns a short video into an animated GIF. A device video feeds
                            // the encoder from its local file; a cloud-only video downloads first the
                            // way the video editor's cloud path does (NavGraph routes on the item).
                            // Every photo is left out.
                            val gifVideo: GalleryItem? = when (val s = settledItem) {
                                is GalleryItem.LocalOnly ->
                                    if (s.local.mimeType.startsWith("video/")) s else null
                                is GalleryItem.Synced ->
                                    if (s.local.mimeType.startsWith("video/")) s else null
                                is GalleryItem.CloudOnly ->
                                    // Mirror the Edit-video gate: a cloud video downloads first, so it
                                    // is offered only when the album is not read-only (a shared-with-me
                                    // video is view-only).
                                    if (!isReadOnlyAlbum && s.cloud.mimeType.startsWith("video/")) s else null
                                null -> null
                            }
                            if (gifVideo != null && outbound.makeGif) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.action_make_gif),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Gif, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        onCreateGif(gifVideo)
                                    },
                                )
                            }
                            // Add to album — available for any item with at least a local OR cloud
                            // representation. Cloud / Synced → cloud album add (addPhotosToAlbum API).
                            // LocalOnly / Synced → local virtual-album membership (DataStore write,
                            // no file move so DATE_TAKEN survives Android Q+ MediaProvider restrictions).
                            // Hidden for shared-with-me viewers: the call needs cloud-side share access
                            // that does not bridge the recipient/owner volume boundary. A vaulted photo
                            // is left out too: a Drive album add uploads the device-only file first,
                            // which is the one thing the vault exists to prevent.
                            if (settledItem != null && !isReadOnlyAlbum && outbound.addToAlbum && isSignedIn) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.gallery_add_to_album),
                                        color = FgPrimary) },
                                    leadingIcon = {
                                        if (isAddingToAlbum) {
                                            CircularProgressIndicator(color = Accent, strokeWidth = 2.dp,
                                                modifier = Modifier.size(18.dp))
                                        } else {
                                            Icon(Icons.Default.LibraryAdd, null,
                                                tint = Accent, modifier = Modifier.size(20.dp))
                                        }
                                    },
                                    enabled = !isAddingToAlbum,
                                    onClick = {
                                        menuExpanded = false
                                        showAddToAlbumSheet = true
                                    },
                                )
                            }
                            // Move to folder: a device photo is relocated into another DCIM folder, and the
                            // Drive albums of mirrored folders follow a backed-up one. Q+ only (the relocation
                            // uses MediaStore), and only for an item with a device file (LocalOnly / Synced);
                            // a cloud-only photo has none, and a vaulted one's file is the vault's, in no folder.
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !isVaultedItem &&
                                (settledItem is GalleryItem.LocalOnly || settledItem is GalleryItem.Synced)
                            ) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.move_to_folder),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.AutoMirrored.Filled.DriveFileMove, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        showMoveSheet = true
                                    },
                                )
                            }
                            // Make available offline — cloud-only photos only. A Synced/LocalOnly item
                            // already has its bytes on the device, so there's nothing to pin. The label
                            // names the press rather than the state, so a pinned photo announces the
                            // removal the tap would do.
                            if (settledItem is GalleryItem.CloudOnly && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(
                                        if (isOffline) R.string.offline_remove
                                        else R.string.offline_make_available,
                                    ), color = FgPrimary) },
                                    leadingIcon = { Icon(
                                        if (isOffline) Icons.Filled.OfflinePin else Icons.Outlined.OfflinePin,
                                        null,
                                        tint = if (isOffline) Accent else FgDim,
                                        modifier = Modifier.size(20.dp),
                                    ) },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.toggleOfflinePin(settledItem)
                                    },
                                )
                            }
                            // "Set as album cover" is offered only when the viewer was opened from
                            // an album. No-op when the user owns the album but the cover is
                            // unchanged, because setAlbumCover is idempotent server-side.
                            if (sourceAlbumLinkId != null && isCloudItem && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.album_set_as_album_cover),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(
                                        Icons.Default.PhotoLibrary,
                                        null,
                                        tint = Accent,
                                        modifier = Modifier.size(20.dp),
                                    ) },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.setCurrentAsAlbumCover(settledItem, sourceAlbumLinkId)
                                    },
                                )
                            }
                            // Taking the photo back out of the album it was opened from, the one
                            // route that does not mean backing out to the grid and long-pressing.
                            // An editor on a shared album has this as a button beside the photo, so
                            // the menu lists it for the albums the user owns.
                            if (sourceAlbumLinkId != null && canRemoveFromAlbum && isCloudItem && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.album_remove_from_album),
                                        color = ErrorColor) },
                                    leadingIcon = { Icon(Icons.Default.RemoveCircleOutline, null,
                                        tint = ErrorColor, modifier = Modifier.size(20.dp)) },
                                    enabled = !isAddingToAlbum,
                                    onClick = {
                                        menuExpanded = false
                                        showRemoveFromAlbumConfirm = true
                                    },
                                )
                            }
                            // A photo inside an album someone else shared is not copied out to the
                            // device from here; saving that album into your own library is the route
                            // to a copy. Matches the album's own dock and the offline bubble above.
                            if (settledItem is GalleryItem.CloudOnly && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_menu_save_to_device),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.FileDownload, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    enabled = !isSavingToDevice,
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.downloadToDevice(settledItem)
                                    },
                                )
                            }
                            // Set as hands a still to the system's wallpaper and contact-photo setters, the
                            // way a share hands it to another app, so it is offered wherever sharing is.
                            if (isImageMedia(settledItem)) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.viewer_set_as), color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.Wallpaper, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    enabled = !isSharing,
                                    onClick = {
                                        menuExpanded = false
                                        settledItem?.let { viewModel.setAsItem(it) }
                                    },
                                )
                            }
                            compressAction?.let { action ->
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(action.label, color = FgPrimary) },
                                    leadingIcon = { Icon(action.icon, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        action.onClick()
                                    },
                                )
                            }
                            // Back up: force-upload a not-yet-backed-up local photo. Only
                            // LocalOnly qualifies; Synced / CloudOnly are already on Drive.
                            // A vaulted photo never does: uploading it undoes the hide. Same
                            // wording the selection drawers give the same action.
                            if (settledItem is GalleryItem.LocalOnly && outbound.backUpToDrive && isSignedIn) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(R.string.sel_label_back_up),
                                        color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.CloudUpload, null,
                                        tint = Accent, modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        viewModel.backUpItem(settledItem)
                                    },
                                )
                            }
                            if (items.size > 1) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(
                                        if (isPlaying) R.string.viewer_pause_slideshow
                                        else R.string.viewer_play_slideshow,
                                    ), color = FgPrimary) },
                                    leadingIcon = { Icon(
                                        if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                                        null,
                                        tint = Accent,
                                        modifier = Modifier.size(20.dp),
                                    ) },
                                    onClick = {
                                        menuExpanded = false
                                        isPlaying = !isPlaying
                                    },
                                )
                            }
                            // Hide is offered for any settled item: a photo with a device file moves
                            // into the vault, a cloud-only one hides client-side by linkId. Unhide is
                            // offered for any already-hidden item, device or cloud; [unhideItem] picks
                            // the reveal path (drop the linkId, or restore the vaulted file) per item
                            // kind. Both rows name the destination rather than the bare verb, in the
                            // wording the selection drawers carry, since what "hidden" costs a photo
                            // is that it leaves the device gallery for Hidden Photos.
                            //
                            // Not offered inside someone else's album. Hiding is a filter over this
                            // user's own library, so applying it to a photo that only exists in a
                            // shared album writes a device-global entry that hides nothing the user
                            // can see anyway. It reads as a moderation action it is not.
                            if (settledItem != null && !isReadOnlyAlbum) {
                                androidx.compose.material3.DropdownMenuItem(
                                    text = { Text(stringResource(
                                        if (isHidden) R.string.sel_label_unhide
                                        else R.string.sel_label_hide,
                                    ), color = FgPrimary) },
                                    leadingIcon = { Icon(Icons.Default.VisibilityOff, null,
                                        tint = Accent,
                                        modifier = Modifier.size(20.dp)) },
                                    onClick = {
                                        menuExpanded = false
                                        val item = settledItem ?: return@DropdownMenuItem
                                        if (isHidden) {
                                            viewModel.unhideItem(item)
                                            // Same teardown as any other way out, so the video
                                            // surface goes with it and the grid gets told where
                                            // the user ended up.
                                            startExit()
                                        } else {
                                            viewModel.hideItem(item)
                                        }
                                    },
                                )
                            }
                        }
                    }
                    }
                }
            }
        }

        }

        // ── Bottom section — hidden when overlays are off ────────────────────
        CompositionLocalProvider(LocalGlassBackdrop provides glass) {
        AnimatedVisibility(
            visible = showChrome,
            modifier = Modifier.align(Alignment.BottomCenter),
            enter = fadeIn(),
            exit = fadeOut(),
        ) {
        // A landscape screen is short: the controls of a video take less of it, and its info pill shares the
        // control pill's row, so the stack covers less of the picture. A photo's controls stay as they were.
        val chromeSettled = items.getOrNull(pagerState.settledPage)
        val chromeLandscape = androidx.compose.ui.platform.LocalConfiguration.current.orientation ==
            android.content.res.Configuration.ORIENTATION_LANDSCAPE &&
            when (chromeSettled) {
                is GalleryItem.LocalOnly -> chromeSettled.local.mimeType.startsWith("video/")
                is GalleryItem.Synced    -> chromeSettled.local.mimeType.startsWith("video/")
                is GalleryItem.CloudOnly -> chromeSettled.cloud.mimeType.startsWith("video/")
                null -> false
            }
        DisposableEffect(Unit) { onDispose { bottomBarBounds = Rect.Zero } }
        Column(
            modifier = Modifier
                .onGloballyPositioned { bottomBarBounds = it.boundsInRoot() }
                // Snackbars (the undo bar of a delete among them) sit above these controls while they
                // show, and drop to the bottom edge once immersive browsing hides them.
                .snackbarObstacle()
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(bottom = if (chromeLandscape) 4.dp else 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (chromeLandscape) 4.dp else 10.dp),
        ) {
            // Full-quality-paused hint — sits with the bottom controls and is dismissable, shown
            // only while the Wi-Fi-only-for-fullres preference skipped the auto-download on a
            // metered link. The VM flag already tracks the settled item.
            if (fullResBlockedByMetered && !meteredHintDismissed) {
                Row(
                    modifier = Modifier
                        .pillSurface(PillBgOpaque, RoundedCornerShape(999.dp), border = PillBorder)
                        .padding(start = 14.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.viewer_wifi_for_full_quality),
                        color = FgPrimary, fontSize = 12.sp,
                    )
                    Icon(
                        Icons.Default.Close,
                        contentDescription = stringResource(R.string.close),
                        tint = FgPrimary.copy(alpha = 0.6f),
                        modifier = Modifier
                            .size(18.dp)
                            .clickable { meteredHintDismissed = true },
                    )
                }
            }

            // Video control pill — above filmstrip, visible as soon as item is a video
            val settledItem = items.getOrNull(pagerState.settledPage)
            val isVideoItem = when (settledItem) {
                is GalleryItem.LocalOnly -> settledItem.local.mimeType.startsWith("video/")
                is GalleryItem.Synced    -> settledItem.local.mimeType.startsWith("video/")
                is GalleryItem.CloudOnly -> settledItem.cloud.mimeType.startsWith("video/")
                null -> false
            }
            // Shared across the pill and the reel filmstrip so a drag on either hides the pill's
            // paused-only frame-step buttons (a seek briefly reports the player as not playing).
            var isScrubbing by remember { mutableStateOf(false) }
            if (offersVideoControls(isVideoItem, videoUnplayable)) {
                if (chromeLandscape) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        VideoControlPill(
                            player       = currentPlayer,
                            videoStarted = videoStarted,
                            isScrubbing  = isScrubbing,
                            onScrubbingChange = { isScrubbing = it },
                            onPlay       = { videoStarted = true },
                            modifier     = Modifier.weight(1f),
                            tracks       = currentTracks?.takeIf { it.player === currentPlayer },
                        )
                        Spacer(Modifier.width(12.dp))
                    }
                } else {
                    VideoControlPill(
                        player       = currentPlayer,
                        videoStarted = videoStarted,
                        isScrubbing  = isScrubbing,
                        onScrubbingChange = { isScrubbing = it },
                        onPlay       = { videoStarted = true },
                        tracks       = currentTracks?.takeIf { it.player === currentPlayer },
                    )
                }
            }

            // Motion-photo control pill — play or stop the embedded clip from the bottom
            // chrome (mirrors the video pill) so the open still stays unobstructed while
            // browsing. Fades with the chrome like every other bottom affordance.
            if (isMotionPhoto && !isVideoItem &&
                state is PhotoViewerViewModel.ViewerState.ShowImage) {
                val motionKey = when (settledItem) {
                    is GalleryItem.CloudOnly -> settledItem.cloud.linkId
                    is GalleryItem.Synced    -> settledItem.cloud.linkId
                    is GalleryItem.LocalOnly -> settledItem.local.displayName
                    null -> ""
                }
                val motionPlaying = motionVideoFile != null
                Row(
                    modifier = Modifier
                        .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                        .clickable(enabled = !isExtractingMotion) {
                            if (motionPlaying) viewModel.stopMotionPhoto()
                            else viewModel.playMotionPhoto(motionKey)
                        }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (isExtractingMotion) {
                        CircularProgressIndicator(
                            color = FgPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        Icon(
                            Icons.Default.MotionPhotosOn,
                            contentDescription = null,
                            tint = if (motionPlaying) Accent else FgPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    Text(
                        stringResource(
                            if (motionPlaying) R.string.cd_stop_motion_photo
                            else R.string.cd_play_motion_photo,
                        ),
                        color = FgPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Panorama control pill — enter the immersive pan view from the bottom chrome.
            if (isPanorama && !isMotionPhoto && !isPanoramaMode && !isVideoItem &&
                state is PhotoViewerViewModel.ViewerState.ShowImage) {
                Row(
                    modifier = Modifier
                        .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                        .clickable { viewModel.enterPanorama() }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        Icons.Default.Panorama,
                        contentDescription = null,
                        tint = FgPrimary,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        stringResource(R.string.viewer_view_panorama),
                        color = FgPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    )
                }
            }

            // Filmstrip reel — the active video's slot widens into a frame scrubber in place.
            // Detect the current item straight from the pager index (not the settled player) so a
            // page change flips the slot immediately: the frames come from the current item's own
            // URI, so the previous video never flashes through and a photo drops back to a plain
            // thumbnail at once. A cloud video has no local item URI until it downloads, so it falls
            // back to the player's media URI.
            val reelItem = items.getOrNull(pagerState.currentPage)
            val reelVideoUri: Uri? = when (reelItem) {
                is GalleryItem.LocalOnly ->
                    if (reelItem.local.mimeType.startsWith("video/")) Uri.parse(reelItem.local.uri) else null
                is GalleryItem.Synced ->
                    if (reelItem.local.mimeType.startsWith("video/")) Uri.parse(reelItem.local.uri) else null
                is GalleryItem.CloudOnly ->
                    if (reelItem.cloud.mimeType.startsWith("video/")) currentPlayer?.currentMediaItem?.localConfiguration?.uri else null
                null -> null
            }
            val reelScrubs = offersVideoControls(
                isVideo = reelVideoUri != null,
                unplayable = videoUnplayable && pagerState.currentPage == pagerState.settledPage,
            )
            Filmstrip(
                items = items,
                currentPage = pagerState.currentPage,
                player = if (reelScrubs) currentPlayer else null,
                videoUri = if (reelScrubs) reelVideoUri else null,
                onScrubbingChange = { isScrubbing = it },
                onThumbnailClick = { idx ->
                    scope.launch { pagerState.animateScrollToPage(idx) }
                },
            )

            if (!isLandscapeNow && !trashMode) actionRow(false)

            // Trash action bar with Restore + Delete forever for the settled item, shown only when the
            // viewer was opened from Trash. Fades with the chrome; the Trash screen behind us runs the
            // action once we hand the item back and close.
            if (trashMode) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                            .clickable { if (settledItem != null) trashConfirmAction = "restore" }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.RestoreFromTrash,
                            contentDescription = null,
                            tint = FgPrimary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.trash_restore),
                            color = FgPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                    Row(
                        modifier = Modifier
                            .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
                            .clickable { if (settledItem != null) trashConfirmAction = "delete" }
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            Icons.Outlined.DeleteForever,
                            contentDescription = null,
                            tint = ErrorColor,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            stringResource(R.string.trash_delete_forever_confirm),
                            color = ErrorColor, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        }
        } // AnimatedVisibility
        }

        // Text mode takes the viewer's own chrome down, so this is the only thing on screen that
        // names the mode and the only control it needs; everything the user does with the words
        // themselves is the platform's, off the selectable layer over the photo.
        //
        // Low and centred, where the viewer's other floating controls sit. The device's own
        // selection toolbar goes above the words it belongs to whenever there is room, so the foot
        // of the screen is the one band it rarely reaches for.
        if (showingText != null) {
            ViewerTextModePill(
                onDismiss = {
                    textJob?.cancel()
                    textJob = null
                    textState = ViewerTextState.Idle
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(horizontal = 24.dp, vertical = ViewerTextPillPadding)
                    .snackbarObstacle(),
            )
        }

        // Bottom-anchored themed snackbar — keeps add-to-album / set-as-cover
        // confirmations + delete-failure errors inside the app's visual language
        // instead of the OS Toast popup that ignored our theme + sat below the
        // navigation bar. Placed like the app-wide undo bar: above the bottom controls
        // while they show, at the bottom edge while they are hidden.
        eu.akoos.photos.presentation.common.ThemedSnackbarHost(
            snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .snackbarAboveBars(24.dp),
        )
    }

    // Restore and Delete forever both confirm in-app for both item kinds. A device delete under
    // MANAGE_MEDIA runs silently with no OS dialog, so the viewer confirms it itself, matching the
    // Trash screen. Strings pick device vs cloud wording off the settled item's type.
    if (trashConfirmAction != null) {
        val item = items.getOrNull(pagerState.settledPage)
        if (item == null) {
            trashConfirmAction = null
        } else {
            val isDevice = item is GalleryItem.LocalOnly
            val isRestore = trashConfirmAction == "restore"
            ConfirmDialog(
                title = if (isRestore) pluralStringResource(R.plurals.trash_restore_title, 1, 1)
                    else pluralStringResource(R.plurals.trash_delete_forever_title, 1, 1),
                message = if (isRestore) {
                    if (isDevice) stringResource(R.string.trash_restore_device_message)
                    else stringResource(R.string.trash_restore_cloud_message)
                } else {
                    if (isDevice) stringResource(R.string.trash_delete_forever_message)
                    else pluralStringResource(R.plurals.trash_cloud_empty_confirm_message, 1, 1)
                },
                confirmLabel = if (isRestore) stringResource(R.string.trash_restore)
                    else stringResource(R.string.trash_delete_forever_confirm),
                dismissLabel = stringResource(R.string.cancel),
                onConfirm = {
                    val a = trashConfirmAction
                    trashConfirmAction = null
                    if (a == "restore") onTrashRestore(item) else onTrashDeleteForever(item)
                },
                onDismiss = { trashConfirmAction = null },
                destructive = !isRestore,
            )
        }
    }

    // Taking a photo out of the album it was opened from, asked before it happens whichever control started it.
    if (showRemoveFromAlbumConfirm) {
        val removeItem = items.getOrNull(pagerState.settledPage)
        val removeAlbumId = sourceAlbumLinkId
        if (removeItem == null || removeAlbumId == null) {
            showRemoveFromAlbumConfirm = false
        } else {
            ConfirmDialog(
                title = stringResource(R.string.album_remove_confirm_title),
                // In an album someone shared, the photo may exist nowhere in this library, so the usual line that the
                // photo stays in the timeline would be untrue.
                message = stringResource(
                    if (isReadOnlyAlbum) R.string.viewer_remove_shared_confirm_body
                    else R.string.album_remove_confirm_body,
                ),
                confirmLabel = stringResource(R.string.album_remove_from_album),
                dismissLabel = stringResource(R.string.cancel),
                onConfirm = {
                    showRemoveFromAlbumConfirm = false
                    viewModel.removeFromAlbum(removeAlbumId, removeItem)
                },
                onDismiss = { showRemoveFromAlbumConfirm = false },
                destructive = true,
            )
        }
    }

    // ── Metadata sheet ─────────────────────────────────────────────────────────
    if (showMetadata) {
        val item = items.getOrNull(pagerState.settledPage)
        LaunchedEffect(item) {
            if (item != null) {
                viewModel.loadDetailsPlace(item)
                viewModel.loadDetailsAlbums(item)
            }
        }
        // A face crop or a pin on the map gives away what a vaulted or hidden photo shows, and the
        // viewer blurs a photo hidden on this device, so neither box is drawn for one.
        val detailsLinkId = when (item) {
            is GalleryItem.CloudOnly -> item.cloud.linkId
            is GalleryItem.Synced -> item.cloud.linkId
            else -> null
        }
        val detailsPrivate = secure || hiddenKind != HiddenKind.NONE || isHidden ||
            (detailsLinkId != null && detailsLinkId in hiddenCloudLinkIds)
        val showPeopleBox = !trashMode && !detailsPrivate && peopleVisible &&
            peopleBelongTo(peopleInPhotoKey, item)
        // The model the pager draws this photo from, so each face is cropped out of the image on screen.
        val detailsThumbUrls = LocalThumbnailUrls.current.value
        val faceSource: Any? = when (item) {
            is GalleryItem.LocalOnly -> Uri.parse(item.local.uri)
            is GalleryItem.Synced -> Uri.parse(item.local.uri)
            is GalleryItem.CloudOnly -> detailsThumbUrls[item.cloud.linkId] ?: item.cloud.thumbnailUrl
            null -> null
        }
        // "City, Country" for the Place row and the map caption, the country named in the app language.
        val locale = appLocale()
        val placeLabel = remember(detailsPlace, locale) {
            detailsPlace?.let { cityCountryLabel(it.city, it.countryCode, it.countryName, locale) }
        }
        // Albums live on Drive, so the Albums box needs an account; like labels, none on a vaulted or hidden
        // photo, in the trash, or in someone else's album.
        val showAlbumsBox = item != null && isSignedIn && !trashMode && !detailsPrivate && !isReadOnlyAlbum
        val albumMembers = remember(albums, detailsAlbums) {
            detailsMemberAlbums(albums, detailsAlbums.albumIds, detailsAlbums.queuedAlbumIds)
        }
        // Without an account the albums' place holds the device folder the file is in.
        val showFolderBox = detailsFolderBoxShown(item, isSignedIn, trashMode, detailsPrivate, isReadOnlyAlbum)
        val folderUri = detailsDeviceUri(item)
        LaunchedEffect(folderUri, showFolderBox) { viewModel.loadDetailsFolders(folderUri.takeIf { showFolderBox }) }
        val detailsFolders by viewModel.detailsFolders.collectAsStateWithLifecycle()
        val detailsLoading by viewModel.detailsLoading.collectAsStateWithLifecycle()
        val shownFolder = folderUri?.takeIf { showFolderBox }?.let { uri ->
            detailsShownFolder(uri, detailsDeviceBucket(item), detailsFolders)
        }
        val canMoveFolder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        AppModalSheet(
            onDismissRequest = { showMetadata = false; metadataPages = listOf(DetailsPage.Main) },
            sheetState = metadataSheetState,
            containerColor = SheetBg,
            scrimColor = Color.Black.copy(alpha = 0.5f),
            onBackStep = {
                (metadataPages.size > 1).also { stepped -> if (stepped) metadataPages = metadataPages.dropLast(1) }
            },
        ) {
            PhotoMetadataSheet(
                item = item,
                pages = metadataPages,
                onPagesChange = { metadataPages = it },
                exif = metadata,
                place = placeLabel,
                resolvedGps = detailsGps,
                localFolder = shownFolder?.name ?: detailsAlbums.localFolder,
                cloudAlbums = detailsAlbums.cloudAlbums,
                cloudVideoMeta = cloudVideoMeta,
                isStripping = isStrippingMetadata,
                cloudSizeFallback = cloudFullResSize,
                detailsLoading = detailsLoading,
                photoTags = photoTags,
                hasCloudCopy = item is GalleryItem.LocalOnly && item.local.uri in pairedVaultUris,
                onToggleTag = { tagId, add -> item?.let { viewModel.setPhotoTag(it, tagId, add) } },
                onStripFields = { config ->
                    val uri = when (item) {
                        is GalleryItem.LocalOnly -> item.local.uri
                        is GalleryItem.Synced -> item.local.uri
                        else -> null
                    }
                    if (uri != null) viewModel.stripMetadataFromLocal(uri, config)
                },
                // Date and place: none on a shared-with-me album, and none for an item no editor can change, so
                // the Adjust buttons show exactly where the multi-select entry does.
                metadataEditable = !isReadOnlyAlbum && item != null && anyMetadataEditable(listOf(item)),
                isReadOnlyAlbum = isReadOnlyAlbum,
                onMetadataSaved = {
                    when (item) {
                        is GalleryItem.LocalOnly -> viewModel.loadMetadata(item.local.uri)
                        is GalleryItem.Synced -> viewModel.loadMetadata(item.local.uri)
                        else -> Unit
                    }
                    item?.let { viewModel.loadDetailsPlace(it) }
                },
                // Labels are the user's own: none on a vaulted or hidden photo, nor on someone else's.
                labelsSection = if (item != null && !detailsPrivate && !isReadOnlyAlbum) {
                    { onEdit -> DetailsLabels(viewModel, item, onEdit = onEdit) }
                } else null,
                labelsPage = if (item != null && !detailsPrivate && !isReadOnlyAlbum) {
                    { close -> DetailsLabelsPage(viewModel, item, onClose = close) }
                } else null,
                albumsSection = if (showAlbumsBox && item != null) {
                    { onOpen ->
                        DetailsAlbumsSection(
                            albumMembers,
                            busy = isAddingToAlbum,
                            onOpen = onOpen,
                            onOpenAlbum = onOpenAlbum,
                            onRemove = { album -> viewModel.removeFromAlbum(album.linkId, item) },
                            onAdd = { showAddToAlbumSheet = true },
                        )
                    }
                } else if (showFolderBox && (shownFolder != null || canMoveFolder)) {
                    { onOpen ->
                        DetailsFolderSection(shownFolder, onOpen = onOpen.takeIf { canMoveFolder }, onOpenFolder = onOpenDeviceFolder)
                    }
                } else null,
                albumsPage = if (showAlbumsBox && item != null) {
                    { close ->
                        DetailsAlbumsPage(
                            member = albumMembers,
                            busy = isAddingToAlbum,
                            onBack = close,
                            onRemove = { album -> viewModel.removeFromAlbum(album.linkId, item) },
                            onAdd = { showAddToAlbumSheet = true },
                        )
                    }
                } else if (showFolderBox && canMoveFolder && folderUri != null) {
                    { close ->
                        DetailsFolderPage(
                            folders = detailsFolders?.takeIf { it.uri == folderUri }?.folders.orEmpty(),
                            current = shownFolder?.name,
                            onBack = close,
                            onMove = { name -> viewModel.moveToFolder(folderUri, name) },
                            onCreate = { name -> viewModel.createFolderWith(folderUri, name) },
                        )
                    }
                } else null,
                // Rename is a node-level mutation a guest of a shared-with-me album is not granted.
                renamePage = if (item == null || isReadOnlyAlbum) null else {
                    { _ ->
                        RenameForm(
                            currentName = when (item) {
                                is GalleryItem.LocalOnly -> item.local.displayName
                                is GalleryItem.Synced -> item.local.displayName
                                is GalleryItem.CloudOnly -> item.cloud.displayName
                            },
                            isCloud = item is GalleryItem.CloudOnly,
                            isVaulted = isVaultedItem,
                            isWorking = renameState is PhotoViewerViewModel.RenameState.Working,
                            errorMessage = (renameState as? PhotoViewerViewModel.RenameState.Failed)?.message,
                            onConfirm = { newName, replaceOriginal ->
                                viewModel.renameItem(item, newName, replaceOriginal, sourceAlbumLinkId)
                            },
                            copiesOnDrive = HiddenPhotoActions.copiesOnDrive(item, driveHidden = hiddenKind == HiddenKind.CLOUD),
                        )
                    }
                },
                peopleBox = {
                    if (showPeopleBox) {
                        DetailsPeopleBox(
                            people = DetailsPeopleRow.withManual(peopleInPhoto, manualPeopleInPhoto),
                            faceSource = faceSource,
                            onPersonClick = { person ->
                                // The details sheet goes first, so the naming sheet never opens over it.
                                showMetadata = false
                                val subject = nameOrMergeSubjectFor(person, faceSource)
                                if (subject != null) {
                                    nameOrMergeSubject = subject
                                } else {
                                    onOpenPerson(person.personId)
                                }
                            },
                        )
                    }
                },
                showMapBox = !detailsPrivate,
                // Inert in trash, where the photo is on its way out rather than something to explore.
                onOpenMap = if (trashMode) null else {
                    { latitude: Double, longitude: Double ->
                        showMetadata = false
                        onOpenMapAt(latitude, longitude)
                    }
                },
            )
        }
    }

    pendingPersonCover?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.person_set_cover_confirm_title),
            message = stringResource(R.string.person_set_cover_confirm_body),
            confirmLabel = stringResource(R.string.person_set_cover),
            dismissLabel = stringResource(R.string.cancel),
            onConfirm = {
                onSetPersonCover?.invoke(item)
                pendingPersonCover = null
            },
            onDismiss = { pendingPersonCover = null },
        )
    }
    pendingPersonRemove?.let { item ->
        ConfirmDialog(
            title = stringResource(R.string.person_remove_confirm_title),
            message = stringResource(R.string.person_remove_confirm_body),
            confirmLabel = stringResource(R.string.person_remove_confirm),
            dismissLabel = stringResource(R.string.cancel),
            destructive = true,
            onConfirm = {
                onRemoveFromPerson?.invoke(item)
                pendingPersonRemove = null
            },
            onDismiss = { pendingPersonRemove = null },
        )
    }

    // ── Rename dialog ─────────────────────────────────────────────────────────
    if (showRenameDialog) {
        val item = items.getOrNull(pagerState.settledPage)
        if (item != null) {
            val currentName = when (item) {
                is GalleryItem.LocalOnly -> item.local.displayName
                is GalleryItem.Synced    -> item.local.displayName
                is GalleryItem.CloudOnly -> item.cloud.displayName
            }
            RenameDialog(
                currentName = currentName,
                isCloud = item is GalleryItem.CloudOnly,
                isVaulted = isVaultedItem,
                isWorking = renameState is PhotoViewerViewModel.RenameState.Working,
                errorMessage = (renameState as? PhotoViewerViewModel.RenameState.Failed)?.message,
                onDismiss = {
                    showRenameDialog = false
                    viewModel.resetRenameState()
                },
                onConfirm = { newName, replaceOriginal ->
                    viewModel.renameItem(item, newName, replaceOriginal, sourceAlbumLinkId)
                },
                copiesOnDrive = HiddenPhotoActions.copiesOnDrive(item, driveHidden = hiddenKind == HiddenKind.CLOUD),
            )
        }
    }

    // Close the dialog and reset state when the rename finishes. Drop the renamed item's
    // cached bytes so the stale original (old name / trashed cloud copy) stops showing
    // immediately — same invalidation the editor does after a save.
    LaunchedEffect(renameState) {
        val rs = renameState
        if (rs is PhotoViewerViewModel.RenameState.Done) {
            items.getOrNull(pagerState.settledPage)?.let { viewModel.invalidateAfterRename(it) }
            showRenameDialog = false
            if (metadataPages.lastOrNull() == DetailsPage.Rename) metadataPages = listOf(DetailsPage.Main)
            viewModel.resetRenameState()
        } else if (rs is PhotoViewerViewModel.RenameState.NeedsPermission) {
            runCatching {
                renamePermissionLauncher.launch(
                    IntentSenderRequest.Builder(rs.pendingIntent.intentSender).build()
                )
            }.onFailure { viewModel.resetRenameState() }
        }
    }

    // ── Add to album ──────────────────────────────────────────────────────────────
    // The picker every multi-select uses, with the photo on screen as its selection. A tap on an album the
    // photo is already in takes it out through the viewer, so the details sheet follows at once.
    if (showAddToAlbumSheet) {
        items.getOrNull(pagerState.settledPage)?.let { settledItem ->
            eu.akoos.photos.presentation.gallery.GalleryAddToAlbumDialog(
                selectedItems = remember(settledItem) { setOf(settledItem) },
                cloudAlbums = remember(albums) { albums.filter { it.canAddPhotos } },
                onCreateNew = {
                    newAlbumForPhoto = settledItem
                    showAddToAlbumSheet = false
                },
                onCloudAlbumSelected = { album ->
                    showAddToAlbumSheet = false
                    viewModel.addToAlbum(album.linkId, settledItem)
                },
                onCloudAlbumRemove = { album ->
                    if (!isAddingToAlbum) viewModel.removeFromAlbum(album.linkId, settledItem)
                },
                onDismiss = { showAddToAlbumSheet = false },
            )
        }
    }

    // New album from the add-to-album picker: create it and drop the photo in (same dialog the
    // gallery uses).
    newAlbumForPhoto?.let { photo ->
        eu.akoos.photos.presentation.gallery.GalleryNewAlbumDialog(
            onDismiss = { newAlbumForPhoto = null },
            onCreate = { name ->
                viewModel.createCloudAlbumAndAdd(name, photo)
                newAlbumForPhoto = null
            },
        )
    }

    // ── Move to folder host (single on-device photo) ──────────────────
    // The picker, the new-folder name dialog, the write-consent launcher a foreign-file move needs
    // and the completion snackbar. Mounts only while the settled photo has a device file, and
    // relocates that one photo's uri.
    run {
        val settledItem = items.getOrNull(pagerState.settledPage)
        val currentUri = when (settledItem) {
            is GalleryItem.LocalOnly -> settledItem.local.uri
            is GalleryItem.Synced    -> settledItem.local.uri
            else -> null
        }
        if (currentUri != null) {
            val moveTargetFolders by viewModel.moveTargetFolders.collectAsStateWithLifecycle()
            val pendingMoveIntent by viewModel.pendingMoveIntent.collectAsStateWithLifecycle()
            MoveToFolderHost(
                targetFolders = moveTargetFolders,
                show = showMoveSheet,
                pendingMoveIntent = pendingMoveIntent,
                moveConfirmation = viewModel.moveConfirmation,
                onPick = { name -> viewModel.moveToFolder(currentUri, name) },
                onCreate = { name -> viewModel.createFolderWith(currentUri, name) },
                onGranted = { viewModel.onMovePermissionGranted() },
                onClear = { viewModel.clearPendingMove() },
                onDismiss = { showMoveSheet = false },
                snackbarHostState = snackbarHostState,
            )
        }
    }

    // ── Share drawer ────────────────────────────────────────────────────────────
    if (showShareSheet) {
        val settledItem = items.getOrNull(pagerState.settledPage)
        // Public link only exists for cloud-backed photos; a LocalOnly item shows the
        // "back up first" note instead of opening the manage-link sheet.
        val canCreateLink = settledItem is GalleryItem.Synced ||
            settledItem is GalleryItem.CloudOnly
        PhotoShareSheet(
            sheetState = shareSheetState,
            canCreateLink = canCreateLink,
            localUploadEnabled = outbound.publicLink,
            // Inside an album someone else shared, only "Send to another app" survives: it moves
            // bytes the viewer can already see and grants nobody access to the album. Creating a
            // public link or inviting people publishes someone else's photo, which is the album
            // owner's call, and Drive refuses it from a guest. The album's own selection dock
            // draws the same line. A vaulted photo comes down to the same one row for a different
            // reason: both of the others upload it before they can share it at all.
            showPublicLink = !isReadOnlyAlbum && outbound.publicLink && isSignedIn,
            showShareWithPeople = !isReadOnlyAlbum && outbound.shareWithPeople && isSignedIn,
            onDismiss = { showShareSheet = false },
            onSendToApp = {
                showShareSheet = false
                settledItem?.let { viewModel.shareItem(it) }
            },
            onShareWithPeople = {
                // Proton shares photos with people by adding them to a shared album, so
                // this hands off to the viewer's existing add-to-album sheet.
                showShareSheet = false
                showAddToAlbumSheet = true
            },
            onManagePublicLink = {
                // Hand off to the dedicated manage-link sheet. The public-link lookup was
                // already kicked off when the drawer opened (loadPublicLink), so the manage
                // sheet renders the current state immediately.
                showShareSheet = false
                showManageLinkSheet = true
            },
        )
    }

    // ── Manage public link sheet ─────────────────────────────────────────────────
    if (showManageLinkSheet) {
        val settledItem = items.getOrNull(pagerState.settledPage)
        ManagePublicLinkSheet(
            sheetState = manageLinkSheetState,
            publicLinkState = publicLinkState,
            onDismiss = { showManageLinkSheet = false },
            onCreateLink = { viewModel.createPublicLink() },
            needsUpload = settledItem is GalleryItem.LocalOnly,
            onUploadAndCreate = { settledItem?.let { viewModel.uploadAndCreateViewedLink(it) } },
            onCopyLink = {
                viewModel.currentPublicLinkUrl()?.let { url ->
                    copySensitiveText(shareContext, "Photo link", url)
                    scope.launch { snackbarHostState.showSnackbar(linkCopiedMsg) }
                }
            },
            onRemoveLink = { viewModel.revokePublicLink() },
            onSetExpiry = { viewModel.setLinkExpiry(it) },
            onSetPassword = { password ->
                viewModel.setLinkPassword(password)
                // Confirm the change; a failure still surfaces in the sheet's Error state.
                val msg = if (password.isNullOrBlank()) passwordRemovedMsg else passwordSetMsg
                scope.launch { snackbarHostState.showSnackbar(msg) }
            },
        )
    }

    // ── Delete confirmation sheet ───────────────────────────────────────────────
    if (showDeleteSheet) {
        val item = items.getOrNull(pagerState.settledPage)
        if (item != null) {
            val deleteSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
            AppModalSheet(
                onDismissRequest = { showDeleteSheet = false },
                sheetState = deleteSheetState,
                containerColor = SheetBg,
                scrimColor = Color.Black.copy(alpha = 0.5f),
            ) {
                DeleteConfirmSheet(
                    item    = item,
                    onDismiss = { showDeleteSheet = false },
                    onDelete  = { freeUpSpace, deleteFromCloud ->
                        showDeleteSheet = false
                        if (isVaultedItem) {
                            // The vault file is the whole photo, so its delete always takes the
                            // item off the screen and never has a cloud side to weigh.
                            pendingRemoval = item.stableId
                            viewModel.deleteVaultedItem(item)
                        } else {
                            pendingRemoval = item.stableId.takeIf {
                                DeletePhotoUseCase.removesFromGallery(item, freeUpSpace, deleteFromCloud)
                            }
                            viewModel.deleteItem(item, freeUpSpace, deleteFromCloud)
                        }
                    },
                    isVaulted = isVaultedItem,
                )
            }
        }
    }

    notPersonFace?.let { face ->
        val faceName = face.name.orEmpty()
        ConfirmDialog(
            title = stringResource(R.string.viewer_not_person_title, faceName),
            message = stringResource(R.string.viewer_not_person_body, faceName),
            confirmLabel = stringResource(R.string.viewer_not_person_confirm, faceName),
            dismissLabel = stringResource(R.string.cancel),
            destructive = true,
            onConfirm = {
                items.getOrNull(pagerState.settledPage)?.let { viewModel.markFaceNotThisPerson(it, face) }
                notPersonFace = null
            },
            onDismiss = { notPersonFace = null },
        )
    }

    // ── Name a nameless face tapped in the tags overlay or the People box ──────
    // A single Unsorted face goes to a picked or typed person; an unnamed group takes a name or joins
    // someone. Once done, the settled photo's people are read again so its tags and pills show the name.
    nameOrMergeSubject?.let { subject ->
        NameOrMergeSheet(
            subject = subject,
            onDismiss = { nameOrMergeSubject = null },
            onOpenGroup = { personId ->
                facesMode = false
                onOpenPerson(personId)
            },
            onDone = { _ -> items.getOrNull(pagerState.settledPage)?.let { viewModel.loadPeopleInPhoto(it) } },
        )
    }
}

/** The photo the deep zoom may read: the original on the device or the downloaded one, never the thumbnail. */
private fun PhotoViewerViewModel.ViewerState.ShowImage.deepZoomSource(): Uri? =
    (model as? Uri)?.takeIf { isFullRes || it.scheme == "content" }

/**
 * True when this decoded drawable is a bitmap carrying an Ultra HDR gain map. Reads the result Coil
 * already handed over, so nothing re-opens the file to answer it.
 */
private fun Drawable.hasGainMap(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE &&
        (this as? BitmapDrawable)?.bitmap?.hasGainmap() == true

/**
 * Puts the hosting window into HDR while [enabled], and back to the default color mode the moment it
 * is not. Without this a gain-map bitmap still renders SDR, since the window never asked for the
 * extra headroom.
 *
 * The restore runs from `onDispose`, so every exit path is covered by construction: paging to a
 * photo without a gain map, the back gesture, the system back, and the viewer leaving the tree.
 */
@Composable
private fun HdrWindowColorMode(enabled: Boolean) {
    val context = LocalContext.current
    DisposableEffect(context, enabled) {
        val window = context.findActivity()?.window
        window?.colorMode =
            if (enabled) ActivityInfo.COLOR_MODE_HDR else ActivityInfo.COLOR_MODE_DEFAULT
        android.util.Log.d(ULTRA_HDR_TAG, "window color mode hdr=$enabled")
        onDispose { window?.colorMode = ActivityInfo.COLOR_MODE_DEFAULT }
    }
}

/** Said over the preview when the photo's own file cannot be drawn here, so the blurry preview is not taken for the photo. */
@Composable
private fun FullSizeUnavailableNotice(modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .padding(horizontal = 16.dp)
            .height(44.dp)
            .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
            .padding(start = 8.dp, end = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(28.dp).clip(CircleShape).background(Accent.copy(alpha = 0.18f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Default.Info, contentDescription = null, tint = Accent, modifier = Modifier.size(18.dp))
        }
        Text(
            stringResource(R.string.viewer_full_size_unavailable),
            color = FgPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Hides the status and navigation bars while immersive browsing is on, and brings them back with
 * the chrome. A swipe from the edge still flashes the bars briefly; icons stay light over the
 * pitch-black page. Leaving the viewer always restores the bars.
 *
 * Applied in a [SideEffect] so it wins over MainActivity's theme-driven bar-icon contrast on the
 * same frame.
 */
@Composable
private fun ViewerImmersiveSystemUi(immersive: Boolean, themeBackground: Color) {
    val view = LocalView.current
    val restoreLightIcons = themeBackground.luminance() > 0.5f
    val currentRestoreLightIcons by rememberUpdatedState(restoreLightIcons)
    SideEffect {
        val window = view.context.findActivity()?.window ?: return@SideEffect
        val controller = WindowCompat.getInsetsController(window, view)
        if (immersive) {
            controller.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.isAppearanceLightStatusBars = false
            controller.isAppearanceLightNavigationBars = false
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.isAppearanceLightStatusBars = restoreLightIcons
            controller.isAppearanceLightNavigationBars = restoreLightIcons
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
    DisposableEffect(view) {
        onDispose {
            val window = view.context.findActivity()?.window ?: return@onDispose
            val controller = WindowCompat.getInsetsController(window, view)
            controller.isAppearanceLightStatusBars = currentRestoreLightIcons
            controller.isAppearanceLightNavigationBars = currentRestoreLightIcons
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }
}
