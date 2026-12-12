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

package eu.akoos.photos.navigation

import androidx.compose.animation.core.tween
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import eu.akoos.photos.presentation.theme.AppColors
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import eu.akoos.photos.presentation.util.findActivity
import eu.akoos.photos.BuildConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.proton.core.accountmanager.domain.AccountManager
import androidx.datastore.preferences.core.edit
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.preferences.setContinueWithoutAccount
import eu.akoos.photos.data.repository.drive.ThumbnailDecryptScheduler
import eu.akoos.photos.data.repository.drive.ThumbnailUrlStore
import eu.akoos.photos.presentation.common.LocalViewerReturnKey
import eu.akoos.photos.presentation.common.ViewerReturnTarget
import eu.akoos.photos.presentation.common.resolve
import eu.akoos.photos.presentation.common.MapStyleChooserDialog
import eu.akoos.photos.presentation.gallery.GridThumbnailRequester
import eu.akoos.photos.presentation.gallery.LocalCoverThumbnailRequester
import eu.akoos.photos.presentation.gallery.LocalGridThumbnailRequester
import eu.akoos.photos.presentation.gallery.LocalThumbnailUrls
import androidx.compose.runtime.CompositionLocalProvider
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.usecase.LocatedItem
import androidx.compose.runtime.mutableIntStateOf
import eu.akoos.photos.presentation.albums.AlbumDetailScreen
import eu.akoos.photos.presentation.albums.AlbumOpenAction
import eu.akoos.photos.presentation.albums.AlbumPhotoPickerScreen
import eu.akoos.photos.presentation.albums.AlbumPhotoPickerViewModel
import eu.akoos.photos.presentation.albums.LibraryTile
import eu.akoos.photos.presentation.auth.SignInScreen
import eu.akoos.photos.presentation.calendar.CalendarScreen
import eu.akoos.photos.presentation.calendar.DayDetailScreen
import eu.akoos.photos.presentation.editor.PhotoEditorScreen
import eu.akoos.photos.presentation.editor.VideoEditorScreen
import eu.akoos.photos.presentation.folders.DeviceFolderDetailScreen
import eu.akoos.photos.presentation.folders.DeviceFolderOpenAction
import eu.akoos.photos.presentation.gallery.GalleryScreen
import eu.akoos.photos.presentation.gallery.GalleryPickScreen
import eu.akoos.photos.presentation.gallery.localVideoUri
import eu.akoos.photos.presentation.gallery.videoCloudPhoto
import eu.akoos.photos.presentation.hidden.HiddenAlbumScreen
import eu.akoos.photos.presentation.importer.ImportScreen
import eu.akoos.photos.presentation.lock.LocalAppLock
import eu.akoos.photos.presentation.lock.runWhenOpen
import eu.akoos.photos.presentation.offline.OfflinePhotosScreen
import eu.akoos.photos.presentation.people.PeopleScreen
import eu.akoos.photos.presentation.people.ReviewSuggestionsScreen
import eu.akoos.photos.presentation.person.PersonDetailScreen
import eu.akoos.photos.presentation.person.PersonDetailViewModel
import eu.akoos.photos.presentation.places.PlaceCityScreen
import eu.akoos.photos.presentation.places.PlaceCountryScreen
import eu.akoos.photos.presentation.places.PlacesScreen
import eu.akoos.photos.presentation.memories.MemoriesScreen
import eu.akoos.photos.presentation.memories.MemoryCategory
import eu.akoos.photos.presentation.memories.MemoryCategoryScreen
import eu.akoos.photos.presentation.collage.CollageScreen
import eu.akoos.photos.presentation.gifmaker.GifMakerScreen
import eu.akoos.photos.presentation.metadata.MetadataEditorScreen
import eu.akoos.photos.presentation.onboarding.OnboardingScreen
import eu.akoos.photos.presentation.settings.AboutScreen
import eu.akoos.photos.presentation.settings.DriveBackupPrompt
import eu.akoos.photos.presentation.settings.DriveBackupPromptViewModel
import eu.akoos.photos.presentation.settings.SdkInfoNext
import eu.akoos.photos.presentation.settings.SdkInfoPrompt
import eu.akoos.photos.presentation.settings.SdkInfoPromptViewModel
import eu.akoos.photos.presentation.whatsnew.ThankYouDialog
import eu.akoos.photos.presentation.whatsnew.ThankYouViewModel
import eu.akoos.photos.presentation.settings.AccountScreen
import eu.akoos.photos.presentation.settings.FaqScreen
import eu.akoos.photos.presentation.settings.AiSettingsScreen
import eu.akoos.photos.presentation.settings.FaceRecognitionScreen
import eu.akoos.photos.presentation.settings.SemanticSearchScreen
import eu.akoos.photos.presentation.settings.AppearanceSettingsScreen
import eu.akoos.photos.presentation.settings.LandingTabScreen
import eu.akoos.photos.presentation.settings.ClockFormatScreen
import eu.akoos.photos.presentation.settings.ViewerSettingsScreen
import eu.akoos.photos.presentation.settings.LanguageSettingsScreen
import eu.akoos.photos.presentation.settings.NotificationSettingsScreen
import eu.akoos.photos.presentation.settings.PendingDeleteHandler
import eu.akoos.photos.presentation.settings.SettingsScreen
import eu.akoos.photos.presentation.settings.ExcludedFoldersScreen
import eu.akoos.photos.presentation.settings.SyncFoldersScreen
import eu.akoos.photos.presentation.settings.TimelineFilterScreen
import eu.akoos.photos.presentation.settings.TimelineLayoutScreen
import eu.akoos.photos.presentation.settings.TimelineOnThisDayScreen
import eu.akoos.photos.presentation.settings.TimelineCategoriesScreen
import eu.akoos.photos.presentation.settings.TimelineAlbumsScreen
import eu.akoos.photos.presentation.settings.TimelineDeviceFoldersScreen
import eu.akoos.photos.presentation.settings.AlbumsSettingsScreen
import eu.akoos.photos.presentation.settings.PeopleSettingsScreen
import eu.akoos.photos.presentation.settings.BackupProcessingScreen
import eu.akoos.photos.presentation.settings.SyncSettingsScreen
import eu.akoos.photos.presentation.map.MAP_FOCUS_LAT_ARG
import eu.akoos.photos.presentation.map.MAP_FOCUS_LON_ARG
import eu.akoos.photos.presentation.map.MapFocus
import eu.akoos.photos.presentation.map.MapScreen
import eu.akoos.photos.presentation.map.mapFocusRoute
import eu.akoos.photos.presentation.map.parseMapFocus
import eu.akoos.photos.presentation.map.vector.CustomMapScreen
import eu.akoos.photos.presentation.search.SearchScreen
import eu.akoos.photos.presentation.search.SearchViewModel
import eu.akoos.photos.presentation.settings.TrashScreen
import eu.akoos.photos.presentation.viewer.PhotoViewerScreen
import eu.akoos.photos.presentation.news.NewsScreen
import eu.akoos.photos.presentation.whatsnew.WhatsNewHistoryScreen
import eu.akoos.photos.presentation.whatsnew.WhatsNewScreen
import javax.inject.Inject
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import eu.akoos.photos.R
import eu.akoos.photos.presentation.common.ThemedSnackbarHost
import eu.akoos.photos.presentation.common.LocalSnackbarClearance
import eu.akoos.photos.presentation.common.SnackbarClearance
import eu.akoos.photos.presentation.common.snackbarAboveBars
import eu.akoos.photos.presentation.common.UndoAction
import eu.akoos.photos.presentation.common.UndoBarViewModel
import kotlinx.coroutines.withTimeoutOrNull

sealed class Screen(val route: String) {
    data object Gallery : Screen("gallery")
    data object Settings : Screen("settings")
    data object Shared : Screen("shared")
    data object MoreSettings : Screen("more_settings")
    data object SyncSettings : Screen("sync_settings")
    data object BackupProcessing : Screen("backup_processing")
    data object Activity : Screen("activity")
    data object StorageSettings : Screen("storage_settings")
    data object AiSettings : Screen("ai_settings")
    data object FaceRecognition : Screen("face_recognition")
    data object SemanticSearch : Screen("semantic_search")
    data object FaceExclusions : Screen("face_exclusions")
    data object UnreadableFiles : Screen("unreadable_files")
    data object FreeUpSpace : Screen("free_up_space")
    data object PrivacySecuritySettings : Screen("privacy_security_settings")
    data object Permissions : Screen("permissions")
    data object Viewer : Screen("viewer")
    data object AlbumDetail : Screen("album_detail")
    data object AlbumPhotoPicker : Screen("album_photo_picker")
    data object ExternalPick : Screen("external_pick")
    data object SyncFolders : Screen("sync_folders")
    data object DeviceFolderDetail : Screen("device_folder_detail")
    data object ExcludedFolders : Screen("excluded_folders")
    data object Trash : Screen("trash")
    data object Import : Screen("import")
    data object DuplicateFinder : Screen("duplicate_finder")
    data object HiddenAlbum : Screen("hidden_album")
    data object Offline : Screen("offline_photos")
    data object PhotoEditor : Screen("photo_editor")
    data object MetadataEditor : Screen("metadata_editor")
    data object Collage : Screen("collage")
    data object CollagePhotoPicker : Screen("collage_photo_picker")
    data object GifMaker : Screen("gif_maker")
    data object LocalFolderPhotoPicker : Screen("local_folder_photo_picker")
    data object EditorVideoPicker : Screen("editor_video_picker")
    data object Loading : Screen("loading")
    data object Login : Screen("login")
    data object About : Screen("about")
    data object Faq : Screen("faq")
    data object Account : Screen("account_settings")
    data object Onboarding : Screen("onboarding")
    data object WhatsNew : Screen("whats_new")

    /** The update history list, and one release read from it. */
    data object WhatsNewHistory : Screen("whats_new_history")
    data object News : Screen("news")

    data object WhatsNewRelease : Screen("whats_new_release/{version}") {
        fun route(version: String) = "whats_new_release/$version"
    }
    data object AppearanceSettings : Screen("appearance_settings")
    data object LandingTab : Screen("landing_tab")
    data object ThemeSettings : Screen("theme_settings")
    data object AppIcon : Screen("app_icon_settings")
    data object LanguageSettings : Screen("language_settings")
    data object ViewerSettings : Screen("viewer_settings")
    data object ClockFormatSettings : Screen("clock_format_settings")
    data object NotificationSettings : Screen("notification_settings")
    data object SdkSettings : Screen("sdk_settings")
    data object TimelineFilter : Screen("timeline_filter")
    data object TimelineLayout : Screen("timeline_layout")
    data object TimelineOnThisDay : Screen("timeline_on_this_day")
    data object TimelineCategories : Screen("timeline_categories")
    data object TimelineAlbums : Screen("timeline_albums")
    data object TimelineDeviceFolders : Screen("timeline_device_folders")

    /** The Albums tab's settings page, from the tab's filter sheet and from Appearance. */
    data object AlbumsSettings : Screen("albums_settings")
    data object PeopleSettings : Screen("people_settings")
    data object LabelsSettings : Screen("labels_settings")
    data object LabelPhotoPicker : Screen("label_photo_picker")
    data object Search : Screen("search")

    /** The classic map. Entry points navigate to the plain route; the destination registers [PATTERN],
     *  whose optional `lat` / `lon` open it centred on one place (see [mapFocusRoute]). */
    data object Map : Screen("map") {
        const val PATTERN = "map?lat={lat}&lon={lon}"
    }

    /** Spike: the custom vector world map, reached from the osmdroid [Map] screen. Registered as
     *  [PATTERN], with the same optional focus as [Map]. */
    data object CustomMap : Screen("custom_map") {
        const val PATTERN = "custom_map?lat={lat}&lon={lon}"
    }
    data object Calendar : Screen("calendar")
    data object Memories : Screen("memories")
    data object MemoryCategory : Screen("memory_category/{type}") {
        fun create(type: String) = "memory_category/$type"
    }
    data object DayDetail : Screen("day_detail")
    data object People : Screen("people")
    data object ReviewSuggestions : Screen("review_suggestions")
    data object PersonDetail : Screen("person_detail/{personId}") {
        fun create(personId: Long) = "person_detail/$personId"
    }
    data object PersonPhotoPicker : Screen("person_photo_picker/{personId}") {
        fun create(personId: Long) = "person_photo_picker/$personId"
    }
    data object FindMorePhotos : Screen("find_more_photos/{personId}") {
        fun create(personId: Long) = "find_more_photos/$personId"
    }

    /** Full-screen page of every photo taken in one place, reached by a coordinate. The doubles ride
     *  as string path segments (a coordinate's toString never contains a slash). */
    data object PlaceCity : Screen("place_city/{lat}/{lon}") {
        fun create(lat: Double, lon: Double) = "place_city/$lat/$lon"
    }

    /** The photos of one map pin on the place page; the pin's point is its fallback when the photos are gone. */
    data object MapPinPhotos : Screen("map_pin_photos/{lat}/{lon}") {
        fun create(lat: Double, lon: Double) = "map_pin_photos/$lat/$lon"
    }

    /** Top of the Places browser: a grid of the countries with located photos. */
    data object Places : Screen("places")

    /** One country's cities, reached by its ISO code. */
    data object PlaceCountry : Screen("place_country/{countryCode}") {
        fun create(code: String) = "place_country/$code"
    }
}

enum class StartupRoute { Unknown, NotLoggedIn, NeedsOnboarding, Ready, LocalOnly }

/**
 * What the metadata editor is bound to, handed over in nav scope because a [GalleryItem] can't be
 * serialized into a nav argument. The photos and their read-only state travel as one value, so the
 * editor always shows the state of the navigation that opened it: a call site that supplies items
 * has to state their read-only state in the same expression, and no earlier navigation can leave a
 * flag behind for the next one to pick up.
 */
private data class MetadataEditorRequest(
    val items: List<GalleryItem>,
    /** True only for a photo reached through an album shared with the user, where every field is
     *  read-only and the screen shows its shared-album note in place of the controls. */
    val isReadOnlyAlbum: Boolean,
)

@HiltViewModel
class NavViewModel @Inject constructor(
    accountManager: AccountManager,
    @ApplicationContext context: Context,
) : ViewModel() {
    val isLoggedIn: StateFlow<Boolean?> = accountManager.getPrimaryUserId()
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * Combined router signal: whether the user has authenticated AND finished the
     * post login onboarding wizard, plus whether a logged-out user chose local-only
     * mode. NavGraph reads this once to land them on the right destination after the
     * Loading splash. The local-only branch only decides a logged-out outcome: a
     * signed-in user still routes purely on the onboarding flag. `Unknown` is the cold
     * start value before the signals have emitted, so the LaunchedEffect can wait
     * before issuing the first navigate.
     */
    val startupRoute: StateFlow<StartupRoute> = combine(
        accountManager.getPrimaryUserId().map { it != null },
        context.settingsDataStore.data.map { it[SettingsKeys.ONBOARDING_COMPLETE] == true },
        context.settingsDataStore.data.map { it[SettingsKeys.CONTINUE_WITHOUT_ACCOUNT] == true },
    ) { loggedIn, onboarded, localOnly ->
        when {
            loggedIn && !onboarded -> StartupRoute.NeedsOnboarding
            loggedIn -> StartupRoute.Ready
            localOnly -> StartupRoute.LocalOnly
            else -> StartupRoute.NotLoggedIn
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, StartupRoute.Unknown)
}

/**
 * Exposes the app-scoped [ThumbnailUrlStore] map to the composition. Obtained once at the nav root
 * so every screen below inherits the live linkId -> thumbnail URL map through [LocalThumbnailUrls];
 * a decrypt that lands mid-scroll then repaints just the affected cell on any of them without each
 * screen wiring the store itself. [requestCover] backs [LocalCoverThumbnailRequester] the same way.
 */
@HiltViewModel
class ThumbnailUrlsViewModel @Inject constructor(
    store: ThumbnailUrlStore,
    private val thumbnailDecryptScheduler: ThumbnailDecryptScheduler,
    private val accountManager: AccountManager,
    private val drivePhotoRepository: eu.akoos.photos.domain.repository.DrivePhotoRepository,
) : ViewModel() {
    val urls: StateFlow<Map<String, String>> = store.urls

    private val signedInUser: StateFlow<me.proton.core.domain.entity.UserId?> =
        accountManager.getPrimaryUserId().stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The timeline's own request path, for the grids that have no view model wired to it. Nothing for a guest. */
    val gridRequester = GridThumbnailRequester(
        request = { linkId -> signedInUser.value?.let { drivePhotoRepository.requestThumbnailDecrypt(it, linkId) } },
        cancel = { linkId -> drivePhotoRepository.cancelThumbnailDecrypt(linkId) },
    )

    /** Decrypt and keep a face cover's thumbnail. A guest has no cloud photos, so nothing to ask for. */
    fun requestCover(linkId: String) {
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first() ?: return@launch
            thumbnailDecryptScheduler.requestPinnedCover(userId, linkId)
        }
    }
}

/** Encodes a single trash viewer action as the "action|kind|key" string the Trash screen parses and
 *  runs. A Synced item never appears in trash, so it maps to an empty no-op. */
/** The route argument naming a Collection grouping's see-all page. */
private fun memoryCategoryRouteType(category: MemoryCategory): String = when (category) {
    MemoryCategory.ON_THIS_DAY -> "onthisday"
    MemoryCategory.SEASONS -> "seasons"
    MemoryCategory.THEMES -> "themes"
}

private fun trashActionString(action: String, item: GalleryItem): String = when (item) {
    is GalleryItem.LocalOnly -> "$action|device|${item.local.uri}"
    is GalleryItem.CloudOnly -> "$action|cloud|${item.cloud.linkId}"
    else -> ""
}

/** What the GIF maker was opened with: a device video's URI, or a cloud-only video to download first. */
private sealed interface GifMakerSource {
    data class LocalUri(val uri: String) : GifMakerSource
    data class Cloud(val photo: CloudPhoto) : GifMakerSource
}

@Composable
fun NavGraph(
    onStartLogin: () -> Unit = {},
    /** Set by MainHostActivity when the user taps the home-screen photo widget. The Gallery
     *  composable receives this and (once the items flow has populated) navigates straight
     *  to the viewer for the matching photo. Null on regular cold starts. */
    widgetPhotoUri: String? = null,
    onWidgetPhotoConsumed: () -> Unit = {},
    /** Forwarded to [SettingsScreen]'s "Check for updates" row. MainHostActivity owns the
     *  call into the singleton UpdateOrchestrator + the Toast feedback so the UI layer
     *  doesn't need to hold an Activity reference. */
    onCheckForUpdates: () -> Unit = {},
    /** Set by MainHostActivity when the user opens an external image/video via the system
     *  "Open with" / "Edit with" chooser. After we reach the Ready startup state, the
     *  request is captured into Nav-scope state and the editor route is pushed on top
     *  of Gallery so the back press lands the user on their gallery. */
    externalEditRequest: ExternalEditRequest? = null,
    onExternalEditConsumed: () -> Unit = {},
    /** Set by MainHostActivity when another app asks for a photo (GET_CONTENT / PICK). The album picker
     *  opens as the only screen, and [onExternalPickDone] hands its photos back. */
    externalPickRequest: eu.akoos.photos.presentation.picker.PickRequest? = null,
    externalPickWorking: Boolean = false,
    onExternalPickDone: (List<GalleryItem>) -> Unit = {},
    onExternalPickCancel: () -> Unit = {},
    navViewModel: NavViewModel = hiltViewModel(),
) {
    val navController = rememberNavController()
    val appColors = AppColors.current
    // Live linkId -> decrypted thumbnail URL from the app-scoped store, provided once below as a
    // stable State so every screen's gallery cells resolve their cloud thumbnail without threading
    // the store in, and a decrypt mid-scroll rebinds only the changed tiles, not the nav root.
    val thumbnailUrlsViewModel: ThumbnailUrlsViewModel = hiltViewModel()
    val thumbnailUrlsState = thumbnailUrlsViewModel.urls.collectAsStateWithLifecycle()
    val coverThumbnailRequester = remember(thumbnailUrlsViewModel) { thumbnailUrlsViewModel::requestCover }
    // One-time 2.5.0 thank-you popup. The view-model shares a @Singleton controller with the About
    // screen's hidden preview trigger, so either place can raise the dialog rendered here at the root.
    val thankYouVm: ThankYouViewModel = hiltViewModel()
    val thanksVisible by thankYouVm.visible.collectAsStateWithLifecycle()
    val driveBackupPromptVm: DriveBackupPromptViewModel = hiltViewModel()
    val driveBackupPromptItems by driveBackupPromptVm.items.collectAsStateWithLifecycle()
    val sdkInfoVm: SdkInfoPromptViewModel = hiltViewModel()
    val sdkInfoVisible by sdkInfoVm.visible.collectAsStateWithLifecycle()
    val sdkInfoNext by sdkInfoVm.next.collectAsStateWithLifecycle()
    // A dialog raised on its own opens above the app lock, so the thank-you waits for the unlock.
    val appLock = LocalAppLock.current
    // Which map the entry points open: false (default) = the modern world map, true = the classic OSM map.
    val mapEntryCtx = LocalContext.current
    val mapStyleOsm by remember(mapEntryCtx) {
        mapEntryCtx.settingsDataStore.data.map { it[SettingsKeys.MAP_STYLE_OSM] ?: false }
    }.collectAsStateWithLifecycle(initialValue = false)
    // Whether the one-time map-style chooser has already been answered. Until it has, a map entry
    // point raises the chooser instead of navigating, so the style is picked at the moment it matters.
    val mapStylePrompted by remember(mapEntryCtx) {
        mapEntryCtx.settingsDataStore.data.map { it[SettingsKeys.MAP_STYLE_PROMPTED] ?: false }
    }.collectAsStateWithLifecycle(initialValue = false)
    var showMapStyleChooser by remember { mutableStateOf(false) }
    // When the chooser was raised by the on-map switch button (not the first-run prompt), the registered
    // route pattern of the map it came from, so a switch REPLACES that map instead of stacking a second
    // one; null means the first-run prompt, which opens the chosen map fresh.
    var mapStyleSwitchFrom by remember { mutableStateOf<String?>(null) }
    // The place the chosen map opens centred on: the photo's place when the viewer's details raised the
    // chooser, or the place the switched-from map was opened on; null for a plain open.
    var mapStyleFocus by remember { mutableStateOf<MapFocus?>(null) }
    var selectedViewerItems by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
    // The person page that last opened the viewer, with the very list it handed over. A viewer opened from
    // anywhere else hands over another list, so the pair no longer matches and the viewer offers no
    // person actions, without every other opener having to clear it.
    var viewerPersonFor by remember { mutableStateOf<Pair<ViewerPerson, List<GalleryItem>>?>(null) }
    // The photos last opened from a row beside a grid (a timeline memory, a search idle row), matched the
    // same way.
    var viewerRowItems by remember { mutableStateOf<List<GalleryItem>?>(null) }
    var selectedViewerIndex by remember { mutableIntStateOf(0) }
    // The return leg of the line above: the photo the viewer closed on, for the grid underneath to
    // land on. Held as the State itself rather than a delegate because it is handed down through
    // [LocalViewerReturnKey], which every photo grid reads and clears once it has acted.
    val viewerReturnKey = remember { mutableStateOf<ViewerReturnTarget?>(null) }
    // Cloud linkIds whose local-side photo is in the Hidden vault — captured from the
    // gallery state at viewer-open time so the viewer can blur + label them too. Without
    // this, opening a hidden cloud counterpart from the photos page showed the un-blurred
    // full-res image — a privacy leak.
    var selectedViewerHiddenLinkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // True when the viewer was opened from the Hidden vault, so the viewer window is marked
    // FLAG_SECURE and full-res hidden photos stay out of screenshots and the recent-apps preview.
    var viewerSecure by remember { mutableStateOf(false) }
    var selectedAlbum by remember { mutableStateOf<Album?>(null) }
    // True when the album was opened to be shared rather than browsed, so the album screen raises its
    // share drawer on arrival. Cleared the moment that screen acts on it, so a return from the viewer
    // does not raise the drawer a second time.
    var albumOpenedToShare by remember { mutableStateOf(false) }
    // Set when the album was opened to be downloaded, played or added to rather than browsed, so the
    // album screen carries that action out on arrival. Cleared the moment that screen acts on it, so
    // a return from the viewer does not start a second download.
    var albumOpenAction by remember { mutableStateOf<AlbumOpenAction?>(null) }
    // Cloud linkIds already in the album being added to — handed from AlbumDetail at picker-open
    // time so the picker pre-filters them out (no re-adding duplicates).
    var pickerExcludeLinkIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    // True when the viewer was opened from an album detail (not from the main gallery).
    // Suppresses the per-photo "Save to device" button — the album has its own "Download all".
    var viewerFromAlbum by remember { mutableStateOf(false) }
    // True only while the viewer was opened from the Trash screen, so it renders read-only
    // (no delete / favourite / rename / add-to-album / edit). Set at every viewer-open site
    // like viewerFromAlbum, so a later non-trash open can never inherit a stale true.
    var viewerTrashMode by remember { mutableStateOf(false) }
    // True when the entry point asked for a slideshow rather than a single photo, so the viewer
    // opens already playing. Cleared on the way out, like viewerSecure, so an ordinary photo tap
    // afterwards opens still.
    var viewerAutoplay by remember { mutableStateOf(false) }

    // Selected item handed to the editor. Carries local URI + display name OR a CloudPhoto.
    var editorItem by remember { mutableStateOf<GalleryItem?>(null) }

    // What the metadata (date + place) editor is bound to: one photo from the viewer, or a whole
    // multi-select from the grid. Same nav-scope hand-off as the photo editor above, with the
    // read-only state carried alongside the items so it is always written by the navigation that
    // opens the editor.
    var metadataEditorRequest by remember { mutableStateOf<MetadataEditorRequest?>(null) }
    // The photos handed to the collage editor, in nav scope because a GalleryItem list can't be a
    // nav argument (same hand-off the metadata editor uses).
    var collageItems by remember { mutableStateOf<List<GalleryItem>>(emptyList()) }
    // The photos of the map pin last tapped, in nav scope for the same reason.
    var mapPinPhotos by remember { mutableStateOf<List<LocatedItem>>(emptyList()) }
    // Photos the in-app picker returned to add to the open collage.
    var collagePicked by remember { mutableStateOf<List<GalleryItem>?>(null) }
    // The labels the photo picker opened from the Labels settings adds the picked photos to.
    var labelPickerTargets by remember { mutableStateOf<List<String>>(emptyList()) }
    // The source manager's confirmed selection returned to the open video editor. Null (the initial and
    // post-consume value) is the no-pick sentinel; a non-null list is a real return, so an empty one still
    // removes every deselected source rather than reading as "nothing picked".
    var editorVideoPicked by remember { mutableStateOf<List<GalleryItem>?>(null) }
    // Keys already on the timeline (pre-selected in the manager) and the primary's key (locked, never
    // deselectable), handed to the picker each time the "+" opens it.
    var editorVideoPreselected by remember { mutableStateOf(emptyList<String>()) }
    var editorVideoLocked by remember { mutableStateOf(emptyList<String>()) }
    // The source handed to the GIF maker, in nav scope because it reaches the screen the same way the
    // collage items do. A device video carries its URI; a cloud-only video carries the CloudPhoto so the
    // maker downloads it first, exactly the way the video editor's cloud path does.
    var gifMakerSource by remember { mutableStateOf<GifMakerSource?>(null) }
    val navigateToGifMaker: (String) -> Unit = { uri ->
        gifMakerSource = GifMakerSource.LocalUri(uri)
        navController.navigate(Screen.GifMaker.route)
    }
    val navigateToGifMakerCloud: (CloudPhoto) -> Unit = { photo ->
        gifMakerSource = GifMakerSource.Cloud(photo)
        navController.navigate(Screen.GifMaker.route)
    }
    // Routes a gallery item to the GIF maker: a device video plays from its local file, a cloud-only
    // video downloads first. A cloud-only item only exists when signed in, so guests stay on the local
    // path with no extra gate.
    val navigateToGifMakerForItem: (GalleryItem) -> Unit = { item ->
        val local = item.localVideoUri()
        if (local != null) navigateToGifMaker(local)
        else item.videoCloudPhoto()?.let { navigateToGifMakerCloud(it) }
    }
    // The name typed for a new device folder, and the device photos the picker returned to fill it
    // (logged-out New folder flow). Nav scope so the value survives the picker round-trip.
    var pendingLocalFolderName by remember { mutableStateOf<String?>(null) }
    var localFolderPicked by remember { mutableStateOf<List<GalleryItem>?>(null) }

    // Captured from the MainHostActivity-owned request once we reach the Ready startup state.
    // Held in Nav scope so the PhotoEditor composable can read it without piping the value
    // through every screen on the back stack.
    var pendingExternalEdit by remember { mutableStateOf<ExternalEditRequest?>(null) }

    /**
     * Leave the viewer or the editor: step back if there is anywhere to step back to, and otherwise
     * end the activity.
     *
     * The fallback is what an external open needs. A photo handed over by another app opens with
     * nothing of ours underneath it, so `popBackStack` finds no entry, answers false and does
     * nothing; without the finish the close button would be dead and only the system back would
     * work. Ending the activity there is what returns the user to the app that sent them, which is
     * where a back press from a handed-over photo belongs.
     *
     * For an ordinary in-app open there is always an entry below, so this is exactly `popBackStack`
     * and nothing changes. One rule covers both rather than each exit having to know which kind of
     * open it is closing.
     */
    val navContext = LocalContext.current
    val scope = rememberCoroutineScope()
    val hostActivity = remember(navContext) { navContext.findActivity() }
    val leaveOverlayScreen: () -> Unit = {
        if (!navController.popBackStack()) hostActivity?.finish()
    }

    // ISO date string (yyyy-MM-dd) handed from Calendar to DayDetail. Held here so the
    // composable-level rememberSaveable inside DayDetailScreen isn't the source of truth
    // (nav between days from the calendar root needs to push fresh dates onto this state).
    var selectedDayDate by remember { mutableStateOf<String?>(null) }
    // The device folder (MediaStore bucket name) the user tapped on the device-folder browser.
    var selectedDeviceFolder by remember { mutableStateOf<String?>(null) }
    // Set when the folder was opened to be backed up or played rather than browsed, so the folder
    // screen carries that action out on arrival. Cleared the moment that screen acts on it, so a
    // return from the viewer does not start the slideshow a second time.
    var deviceFolderOpenAction by remember { mutableStateOf<DeviceFolderOpenAction?>(null) }
    // Which card opened that folder. A folder the vault holds only part of has one on the Albums grid
    // and one in the vault, holding disjoint photos, so the screen has to be told which it is showing.
    var deviceFolderFromVault by remember { mutableStateOf(false) }

    // One-shot latch for the post-update "What's new" gate. Flipped the first time the Gallery
    // route mounts so the version check + navigate fires at most once per process, even if the
    // user navigates back to the gallery from a sub-screen. The persisted seen-version pref is
    // the durable guard across launches; this just prevents a re-fire before the async write lands.
    var whatsNewChecked by remember { mutableStateOf(false) }

    val isLoggedIn = navViewModel.isLoggedIn

    // Combined Loading → (Login | Onboarding | Gallery) router. Waits for both the
    // session and onboarding flags to emit before navigating so we don't briefly
    // flash the Gallery for users who still need the wizard. popUpTo Loading with
    // inclusive=true keeps the back stack clean — pressing back from Login /
    // Onboarding / Gallery cannot land on the Loading spinner.
    LaunchedEffect(Unit) {
        navViewModel.startupRoute.collect { route ->
            when (route) {
                StartupRoute.Unknown -> return@collect
                StartupRoute.NotLoggedIn -> {
                    navController.navigate(Screen.Login.route) {
                        popUpTo(Screen.Loading.route) { inclusive = true }
                    }
                }
                StartupRoute.NeedsOnboarding -> {
                    navController.navigate(Screen.Onboarding.route) {
                        popUpTo(Screen.Loading.route) { inclusive = true }
                    }
                }
                StartupRoute.Ready -> {
                    navController.navigate(Screen.Gallery.route) {
                        // Pop the ENTIRE graph, not just Loading: on a fresh sign-in the
                        // NotLoggedIn step already consumed Loading and left Login on the stack,
                        // so a Loading-only pop leaves Login under Gallery and back lands on it.
                        // Popping the graph root clears Loading / Login / Onboarding uniformly, so
                        // back from Gallery exits the app.
                        popUpTo(navController.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                }
                StartupRoute.LocalOnly -> {
                    navController.navigate(Screen.Gallery.route) {
                        // Same whole-graph pop as Ready: a no-account user lands on the gallery
                        // with nothing beneath it, so back from the gallery exits the app.
                        popUpTo(navController.graph.id) { inclusive = true }
                        launchSingleTop = true
                    }
                }
            }
        }
    }

    // Mirror the MainHostActivity-held request into Nav scope, then clear the Activity-side
    // reference so a re-creation (config change) doesn't replay it.
    LaunchedEffect(externalEditRequest) {
        val req = externalEditRequest ?: return@LaunchedEffect
        pendingExternalEdit = req
        onExternalEditConsumed()
    }

    // External deep route: once the startup gate clears (Ready) and a request is pending, make the
    // right destination the ONLY entry on the back stack, clearing the Gallery the startup route
    // just put there. A photo handed over by another app is that app's photo, so a back press
    // belongs to whoever sent it; leaving Gallery underneath made the first back land in our own
    // timeline and only the second return to the caller. Nothing further is needed to get there:
    // the activity declares no launchMode, so it runs inside the calling task, and emptying our own
    // stack is the whole of it. Branch:
    //   - ACTION_VIEW (system "Open with" chooser, file managers, gallery apps) or a camera's
    //     review of its last shot → push the photo viewer with a synthetic single-item list
    //     wrapping the foreign URI.
    //   - ACTION_EDIT ("Edit with" chooser, edit affordances in other apps) → push the
    //     editor, which handles the foreign URI and saves any edits as a new copy.
    val startupRouteForExternal by navViewModel.startupRoute.collectAsStateWithLifecycle()
    LaunchedEffect(pendingExternalEdit, startupRouteForExternal) {
        val req = pendingExternalEdit ?: return@LaunchedEffect
        // A guest opens it too: the viewer and the editor read and save the foreign URI on the device.
        if (startupRouteForExternal != StartupRoute.Ready && startupRouteForExternal != StartupRoute.LocalOnly) {
            return@LaunchedEffect
        }
        if (req.isViewOnly) {
            // Synthesise a one-item LocalOnly GalleryItem from the foreign URI so the
            // viewer can render it through its existing local-uri path. The dateTaken
            // defaults to "now" — we never see the original EXIF capture time on a
            // content:// URI we don't own, and the viewer's info pill falls back to a
            // sensible label rather than crashing on a missing field.
            selectedViewerItems = listOf(
                GalleryItem.LocalOnly(
                    LocalMediaItem(
                        uri = req.uri,
                        dateTaken = System.currentTimeMillis(),
                        displayName = req.displayName,
                        mimeType = req.mimeType,
                        sizeBytes = 0L,
                        bucketName = null,
                    ),
                ),
            )
            selectedViewerIndex = 0
            selectedViewerHiddenLinkIds = emptySet()
            viewerFromAlbum = false
            viewerTrashMode = false
            navController.navigate(Screen.Viewer.route) {
                popUpTo(navController.graph.id) { inclusive = true }
            }
            // Viewer reads its data from `selectedViewerItems`, not pendingExternalEdit,
            // so we can drop the request right here. Doing so keeps the LaunchedEffect
            // from re-firing on a future recomposition that happens to land before the
            // viewer is fully on the back stack.
            pendingExternalEdit = null
        } else {
            navController.navigate(Screen.PhotoEditor.route) {
                popUpTo(navController.graph.id) { inclusive = true }
            }
        }
    }

    // Another app asking for a photo gets the album picker as the only screen, so back returns to it,
    // signed in or not. An app not set up yet answers with nothing rather than open sign-in or the
    // setup wizard inside the asking app.
    LaunchedEffect(externalPickRequest, startupRouteForExternal) {
        if (externalPickRequest == null) return@LaunchedEffect
        when (startupRouteForExternal) {
            StartupRoute.Ready, StartupRoute.LocalOnly -> navController.navigate(Screen.ExternalPick.route) {
                popUpTo(navController.graph.id) { inclusive = true }
            }
            StartupRoute.NotLoggedIn, StartupRoute.NeedsOnboarding -> onExternalPickCancel()
            StartupRoute.Unknown -> Unit
        }
    }

    // The bottom bars of whichever screen is up report here, so no snackbar (the undo bar included)
    // lands on a control the next tap was meant for.
    val snackbarClearance = remember { SnackbarClearance() }
    Box(modifier = Modifier.fillMaxSize()) {
    CompositionLocalProvider(
        LocalThumbnailUrls provides thumbnailUrlsState,
        LocalCoverThumbnailRequester provides coverThumbnailRequester,
        LocalGridThumbnailRequester provides thumbnailUrlsViewModel.gridRequester,
        LocalViewerReturnKey provides viewerReturnKey,
        LocalSnackbarClearance provides snackbarClearance,
    ) {
    // Search as the dock opens it over the timeline, and as its own destination from other pages.
    val searchScreen: @Composable (onBack: () -> Unit, vm: SearchViewModel, shown: Boolean) -> Unit = { onBack, vm, shown ->
        val openSearchViewer = { items: List<GalleryItem>, index: Int ->
            selectedViewerItems = items
            selectedViewerIndex = index
            selectedViewerHiddenLinkIds = emptySet()
            viewerFromAlbum = false
            viewerTrashMode = false
            navController.navigate(Screen.Viewer.route)
        }
        SearchScreen(
            vm = vm,
            shown = shown,
            onBack = onBack,
            onPhotoClick = openSearchViewer,
            onRowPhotoClick = { items, index ->
                viewerRowItems = items
                openSearchViewer(items, index)
            },
            onEditMetadata = { selection ->
                // Search covers only the user's own library, so the editor's per-item rules decide what is writable.
                metadataEditorRequest = MetadataEditorRequest(selection, isReadOnlyAlbum = false)
                navController.navigate(Screen.MetadataEditor.route)
            },
            onCreateCollage = { selection ->
                collageItems = selection
                navController.navigate(Screen.Collage.route)
            },
            onOpenPerson = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
            onOpenAlbum = { album ->
                selectedAlbum = album
                albumOpenedToShare = false
                albumOpenAction = null
                navController.navigate(Screen.AlbumDetail.route)
            },
            onOpenDeviceFolder = { bucketName ->
                selectedDeviceFolder = bucketName
                deviceFolderOpenAction = null
                deviceFolderFromVault = false
                navController.navigate(Screen.DeviceFolderDetail.route)
            },
            // The pages the Albums tab's shortcut tiles lead to, by the same routes.
            onOpenDestination = { tile ->
                when (tile) {
                    LibraryTile.Collection -> navController.navigate(Screen.Memories.route)
                    LibraryTile.Hidden -> navController.navigate(Screen.HiddenAlbum.route)
                    LibraryTile.Shared -> navController.navigate(Screen.Shared.route)
                    LibraryTile.Map ->
                        if (!mapStylePrompted) showMapStyleChooser = true
                        else navController.navigate(if (mapStyleOsm) Screen.Map.route else Screen.CustomMap.route)
                    LibraryTile.Calendar -> navController.navigate(Screen.Calendar.route)
                    LibraryTile.People -> navController.navigate(Screen.People.route)
                    LibraryTile.Offline -> navController.navigate(Screen.Offline.route)
                }
            },
        )
    }
    // Routes that open with their own full-width slide from the side (Search, the third tab of the dock), so
    // the screen behind them holds still and is covered or uncovered by it, instead of moving too.
    val scaleOpenRoutes = setOf(Screen.Search.route)
    NavHost(
        navController = navController,
        startDestination = Screen.Loading.route,
        modifier = Modifier.fillMaxSize().background(appColors.bg0),
        // A gentle directional shared-axis: the incoming screen fades in while sliding a short way from
        // the forward edge, and back reverses it, so navigation reads as motion rather than a flat cut.
        // The slide is small (a sixth of the width) so it also suits full-screen routes like the viewer.
        enterTransition = { fadeIn(tween(220)) + slideInHorizontally(tween(220)) { it / 6 } },
        exitTransition = {
            if (targetState.destination.route in scaleOpenRoutes) ExitTransition.None
            else fadeOut(tween(220)) + slideOutHorizontally(tween(220)) { -it / 12 }
        },
        popEnterTransition = {
            if (initialState.destination.route in scaleOpenRoutes) EnterTransition.None
            else fadeIn(tween(220)) + slideInHorizontally(tween(220)) { -it / 12 }
        },
        popExitTransition = { fadeOut(tween(220)) + slideOutHorizontally(tween(220)) { it / 6 } },
    ) {
        composable(Screen.Loading.route) {
            Box(Modifier.fillMaxSize().background(appColors.bg0), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = appColors.accent)
            }
        }

        composable(Screen.Login.route) {
            SignInScreen(
                onSignInClick = {
                    // A prior local-only choice is consumed when the user chooses to sign in, so a
                    // later sign-out returns to this screen rather than back into local-only mode.
                    scope.launch { navContext.setContinueWithoutAccount(false) }
                    onStartLogin()
                },
                onContinueWithoutAccount = {
                    scope.launch { navContext.setContinueWithoutAccount(true) }
                },
            )
        }

        composable(Screen.Onboarding.route) {
            OnboardingScreen(
                onComplete = {
                    // ONBOARDING_COMPLETE write inside the wizard re-fires the
                    // startupRoute combine downstream, which navigates to Gallery
                    // automatically via the top-level LaunchedEffect. We still
                    // popUpTo here as belt-and-suspenders for the rare case where
                    // the user back-presses out of Gallery — they should not land
                    // back on the wizard.
                    navController.navigate(Screen.Gallery.route) {
                        popUpTo(Screen.Onboarding.route) { inclusive = true }
                    }
                },
            )
        }

        composable(Screen.WhatsNew.route) {
            // The screen marks the version seen internally (markSeen) before invoking onDone, on
            // the button, the arrow and its own BackHandler, so every exit settles the gate. Without
            // that handler a system back popped this composable here instead, leaving the version
            // unseen and the screen due again on the next launch.
            WhatsNewScreen(
                onDone = {
                    navController.popBackStack()
                    sdkInfoVm.afterWhatsNew()
                },
            )
        }

        composable(Screen.WhatsNewHistory.route) {
            WhatsNewHistoryScreen(
                onBack = { navController.popBackStack() },
                onOpenRelease = { version -> navController.navigate(Screen.WhatsNewRelease.route(version)) },
            )
        }

        composable(Screen.News.route) {
            NewsScreen(onBack = { navController.popBackStack() })
        }

        composable(
            Screen.WhatsNewRelease.route,
            arguments = listOf(navArgument("version") { type = NavType.StringType }),
        ) { entry ->
            // An unknown version resolves to the newest rather than showing an empty pager, so a
            // stale link or a removed catalog entry cannot strand the user on a blank screen.
            WhatsNewScreen(
                onDone = { navController.popBackStack() },
                version = entry.arguments?.getString("version"),
            )
        }

        composable(Screen.Gallery.route) {
            // Foreground drain for the upload worker's pending delete queue. Mounted
            // here on the Gallery route so it lives for the entire authenticated
            // session and renders nothing of its own until there is actually a queue
            // to surface to the user.
            PendingDeleteHandler()
            // Once, after the first start that found every hidden photo encrypted: what local encryption covers.
            eu.akoos.photos.presentation.settings.LocalEncryptionNotice()
            // One-time post-update highlights. The startup router only lands here once the user is
            // fully Ready (logged in AND onboarded), so reaching this composable already implies
            // that gate. We read the seen-version pref once and, if this build's versionCode is
            // newer, push the What's-new screen on top of the gallery. The latch + the pref check
            // together keep it to a single show: markSeen() (called on every exit) raises the
            // stored version so the condition is false on the next launch.
            val whatsNewContext = LocalContext.current
            LaunchedEffect(Unit) {
                if (whatsNewChecked) return@LaunchedEffect
                whatsNewChecked = true
                val seen = whatsNewContext.settingsDataStore.data.first()[SettingsKeys.WHATS_NEW_SEEN_VERSION] ?: 0
                val whatsNewPending = seen < BuildConfig.VERSION_CODE
                if (thankYouVm.shouldShow()) {
                    // On the 2.5.0 update the thank-you leads: it shows first, and What's New (if still
                    // pending) opens when it is dismissed. showReal marks it seen at once, so it is a
                    // single lifetime appearance, raised only once the app lock is open so it is not
                    // marked seen behind the lock. The whatsNewChecked latch keeps this to one run.
                    appLock.runWhenOpen { thankYouVm.showReal(thenWhatsNew = whatsNewPending) }
                } else if (whatsNewPending) {
                    navController.navigate(Screen.WhatsNew.route)
                }
            }
            val openTimelineViewer = { items: List<GalleryItem>, index: Int, hiddenCloudLinkIds: Set<String> ->
                selectedViewerItems = items
                selectedViewerIndex = index
                selectedViewerHiddenLinkIds = hiddenCloudLinkIds
                viewerFromAlbum = false
                viewerTrashMode = false
                navController.navigate(Screen.Viewer.route)
            }
            var searchOpen by rememberSaveable { mutableStateOf(false) }
            SearchOverlay(
                open = searchOpen,
                onClose = { searchOpen = false },
                warmUp = { ViewModelProvider(this)[SearchViewModel::class.java] },
                onEnd = { ViewModelProvider(this)[SearchViewModel::class.java].resetForNextOpen() },
                under = {
                    GalleryScreen(
                        onPhotoClick = openTimelineViewer,
                        onMemoryClick = { items, index, hiddenCloudLinkIds ->
                            viewerRowItems = items
                            openTimelineViewer(items, index, hiddenCloudLinkIds)
                        },
                        onAlbumClick = { album ->
                            selectedAlbum = album
                            albumOpenedToShare = false
                            albumOpenAction = null
                            navController.navigate(Screen.AlbumDetail.route)
                        },
                        onAlbumShareClick = { album ->
                            selectedAlbum = album
                            albumOpenedToShare = true
                            albumOpenAction = null
                            navController.navigate(Screen.AlbumDetail.route)
                        },
                        onAlbumActionClick = { album, action ->
                            selectedAlbum = album
                            albumOpenedToShare = false
                            albumOpenAction = action
                            navController.navigate(Screen.AlbumDetail.route)
                        },
                        onDeviceFolderClick = { bucketName ->
                            selectedDeviceFolder = bucketName
                            deviceFolderOpenAction = null
                            deviceFolderFromVault = false
                            navController.navigate(Screen.DeviceFolderDetail.route)
                        },
                        onDeviceFolderActionClick = { bucketName, action ->
                            selectedDeviceFolder = bucketName
                            deviceFolderOpenAction = action
                            deviceFolderFromVault = false
                            navController.navigate(Screen.DeviceFolderDetail.route)
                        },
                        onSettingsClick = { navController.navigate(Screen.Settings.route) },
                        onOpenUploads = { navController.navigate("activity?tab=uploads") },
                        onOpenDownloads = { navController.navigate("activity?tab=downloads") },
                        onHiddenAlbumClick = { navController.navigate(Screen.HiddenAlbum.route) },
                        onSearchClick = { searchOpen = true },
                        onCalendarClick = { navController.navigate(Screen.Calendar.route) },
                        onMemoriesClick = { navController.navigate(Screen.Memories.route) },
                        onOpenMap = {
                            if (!mapStylePrompted) {
                                showMapStyleChooser = true
                            } else {
                                navController.navigate(if (mapStyleOsm) Screen.Map.route else Screen.CustomMap.route)
                            }
                        },
                        onOpenPeople = { navController.navigate(Screen.People.route) },
                        onOpenOffline = { navController.navigate(Screen.Offline.route) },
                        onOpenShared = { navController.navigate(Screen.Shared.route) },
                        onOpenTimelineFilter = { navController.navigate(Screen.TimelineFilter.route) },
                        onOpenAlbumsSettings = { navController.navigate(Screen.AlbumsSettings.route) },
                        onEditMetadata = { selection ->
                            // A timeline selection is the user's own library, so the editor's per-item rules decide.
                            metadataEditorRequest = MetadataEditorRequest(selection, isReadOnlyAlbum = false)
                            navController.navigate(Screen.MetadataEditor.route)
                        },
                        onCreateCollage = { selection ->
                            collageItems = selection
                            navController.navigate(Screen.Collage.route)
                        },
                        onCreateGif = navigateToGifMakerForItem,
                        onStartNewFolderPick = { name ->
                            pendingLocalFolderName = name
                            navController.navigate(Screen.LocalFolderPhotoPicker.route)
                        },
                        newFolderPickedItems = localFolderPicked,
                        newFolderPickedName = pendingLocalFolderName,
                        onNewFolderPickConsumed = {
                            localFolderPicked = null
                            pendingLocalFolderName = null
                        },
                        pendingWidgetPhotoUri = widgetPhotoUri,
                        onPendingWidgetPhotoConsumed = onWidgetPhotoConsumed,
                    )
                },
            ) { kept, open ->
                searchScreen({ searchOpen = false }, viewModel(viewModelStoreOwner = kept), open)
            }
        }

        composable(Screen.Calendar.route) {
            CalendarScreen(
                onBack = { navController.popBackStack() },
                onDayClick = { date ->
                    selectedDayDate = date
                    navController.navigate(Screen.DayDetail.route)
                },
                onOpenSearch = {
                    navController.navigate(Screen.Search.route) {
                        popUpTo(Screen.Calendar.route) { inclusive = true }
                        launchSingleTop = true
                    }
                },
            )
        }

        composable(Screen.Memories.route) {
            MemoriesScreen(
                onBack = { navController.popBackStack() },
                onPhotoClick = { items, index ->
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    navController.navigate(Screen.Viewer.route)
                },
                onSeeAll = { cat ->
                    navController.navigate(Screen.MemoryCategory.create(memoryCategoryRouteType(cat)))
                },
                onPersonClick = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
                onSeeAllPeople = { navController.navigate(Screen.People.route) },
                onPlaceClick = { lat, lon -> navController.navigate(Screen.PlaceCity.create(lat, lon)) },
                onSeeAllPlaces = { navController.navigate(Screen.Places.route) },
            )
        }

        composable(Screen.People.route) {
            PeopleScreen(
                onBack = { navController.popBackStack() },
                onOpenDisplaySettings = { navController.navigate(Screen.PeopleSettings.route) },
                onPersonClick = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
                onOpenAiSettings = { navController.navigate(Screen.AiSettings.route) },
                onReviewSuggestions = { navController.navigate(Screen.ReviewSuggestions.route) },
                onOpenExcluded = { navController.navigate(Screen.FaceExclusions.route) },
            )
        }
        composable(Screen.ReviewSuggestions.route) {
            ReviewSuggestionsScreen(
                onBack = { navController.popBackStack() },
                onOpenCluster = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
            )
        }

        composable(
            Screen.MemoryCategory.route,
            arguments = listOf(navArgument("type") { type = NavType.StringType }),
        ) { backStackEntry ->
            val category = when (backStackEntry.arguments?.getString("type")) {
                "seasons" -> MemoryCategory.SEASONS
                "themes" -> MemoryCategory.THEMES
                else -> MemoryCategory.ON_THIS_DAY
            }
            MemoryCategoryScreen(
                category = category,
                onBack = { navController.popBackStack() },
                onPhotoClick = { items, index ->
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    navController.navigate(Screen.Viewer.route)
                },
                onSwitchCategory = { cat ->
                    navController.navigate(Screen.MemoryCategory.create(memoryCategoryRouteType(cat))) {
                        popUpTo(Screen.MemoryCategory.route) { inclusive = true }
                    }
                },
            )
        }

        composable(Screen.DayDetail.route) {
            val date = selectedDayDate
            if (date == null) {
                navController.popBackStack()
            } else {
                DayDetailScreen(
                    date = date,
                    onBack = { navController.popBackStack() },
                    onPhotoClick = { items, idx ->
                        selectedViewerItems = items
                        selectedViewerIndex = idx
                        selectedViewerHiddenLinkIds = emptySet()
                        viewerFromAlbum = false
                        viewerTrashMode = false
                        navController.navigate(Screen.Viewer.route)
                    },
                )
            }
        }

        composable(
            Screen.PersonDetail.route,
            arguments = listOf(navArgument("personId") { type = NavType.LongType }),
        ) { backStackEntry ->
            val personId = backStackEntry.arguments?.getLong("personId") ?: -1L
            val personVm = hiltViewModel<PersonDetailViewModel>()
            LaunchedEffect(personId) { personVm.load(personId); personVm.loadMergeSuggestion(personId) }
            val personState by personVm.uiState.collectAsStateWithLifecycle()
            val mergeCandidates by personVm.mergeCandidates.collectAsStateWithLifecycle()
            val mergeSuggestion by personVm.mergeSuggestion.collectAsStateWithLifecycle()
            val personMessage by personVm.message.collectAsStateWithLifecycle()
            val personCtx = androidx.compose.ui.platform.LocalContext.current
            val personResources = androidx.compose.ui.platform.LocalResources.current
            LaunchedEffect(personMessage) {
                personMessage?.let {
                    android.widget.Toast.makeText(personCtx, personResources.getString(it), android.widget.Toast.LENGTH_SHORT).show()
                    personVm.clearMessage()
                }
            }
            PersonDetailScreen(
                state = personState,
                mergeCandidates = mergeCandidates,
                onLoadMergeCandidates = { personVm.loadMergeCandidates(personId) },
                onMergeName = { name -> personVm.mergeWith(personId, name); navController.popBackStack() },
                onIgnorePerson = { personVm.ignorePerson(personId) { navController.popBackStack() } },
                onHidePerson = { personVm.hidePerson(personId) { navController.popBackStack() } },
                onBack = { navController.popBackStack() },
                onOpenPhoto = { item ->
                    // Same viewer the timeline / location detail open, over this person's whole set
                    // so the user can swipe between their photos. These are the user's own library,
                    // not an album's members, so viewerFromAlbum stays false.
                    val items = personState.items
                    selectedViewerItems = items
                    viewerPersonFor = ViewerPerson(personId, named = personState.personName != null) to items
                    selectedViewerIndex = items.indexOfFirst { it.stableId == item.stableId }.coerceAtLeast(0)
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    navController.navigate(Screen.Viewer.route)
                },
                onRename = { name -> personVm.rename(personId, name) { navController.popBackStack() } },
                onAddPhotos = { navController.navigate(Screen.PersonPhotoPicker.create(personId)) },
                onRemovePhotos = { keys -> personVm.removePhotos(personId, keys) },
                onMoveSelectionToPerson = { keys, name -> personVm.moveSelectedToPerson(personId, keys, name) },
                onMarkSelectionNotPerson = { keys -> personVm.markSelectedNotPerson(personId, keys) },
                onSetCover = { key -> personVm.setCover(personId, key) },
                mergeSuggestion = mergeSuggestion,
                onAcceptSuggestion = { candidateId -> personVm.acceptMergeSuggestion(personId, candidateId) },
                onDismissSuggestion = { candidateId -> personVm.dismissMergeSuggestion(personId, candidateId) },
                onLeaveSuggestion = { personVm.clearMergeSuggestion() },
                onPreviewCandidate = { candidateId -> navController.navigate(Screen.PersonDetail.create(candidateId)) },
                onMergedInto = { targetId ->
                    // Only while this page is on top, so a late result never pops another screen. When the
                    // page below is already the person the group joined (it was opened from that person's
                    // merge suggestion), going back to it is enough.
                    if (navController.currentBackStackEntry?.id == backStackEntry.id) {
                        val revealedPersonId = navController.previousBackStackEntry
                            ?.takeIf { it.destination.route == Screen.PersonDetail.route }
                            ?.arguments?.getLong("personId")
                        navController.popBackStack()
                        if (eu.akoos.photos.presentation.person.opensMergedPerson(revealedPersonId, targetId)) {
                            navController.navigate(Screen.PersonDetail.create(targetId))
                        }
                    }
                },
                onFindMore = { navController.navigate(Screen.FindMorePhotos.create(personId)) },
            )
        }

        composable(
            Screen.PersonPhotoPicker.route,
            arguments = listOf(navArgument("personId") { type = NavType.LongType }),
        ) { backStackEntry ->
            // The album picker in "return" mode: it hands the picked photos to the person instead of
            // adding them to an album. A fresh ViewModel here just performs the write; the person
            // detail in the back stack re-observes and shows them on return.
            val personId = backStackEntry.arguments?.getLong("personId") ?: -1L
            val personVm = hiltViewModel<PersonDetailViewModel>()
            LaunchedEffect(personId) { personVm.loadKeys(personId) }
            val excludeKeys by personVm.keysForPicker.collectAsStateWithLifecycle()
            AlbumPhotoPickerScreen(
                titleRes = R.string.person_add_photos_title,
                excludeKeys = excludeKeys,
                onBack = { navController.popBackStack() },
                onPick = { picked ->
                    personVm.addPhotos(personId, picked.map { it.stableId })
                    navController.popBackStack()
                },
            )
        }

        composable(
            Screen.FindMorePhotos.route,
            arguments = listOf(navArgument("personId") { type = NavType.LongType }),
        ) { backStackEntry ->
            val personId = backStackEntry.arguments?.getLong("personId") ?: -1L
            val findVm = hiltViewModel<eu.akoos.photos.presentation.person.FindMorePhotosViewModel>()
            LaunchedEffect(personId) { findVm.start(personId) }
            val findState by findVm.uiState.collectAsStateWithLifecycle()
            eu.akoos.photos.presentation.person.FindMorePhotosScreen(
                state = findState,
                onBack = { navController.popBackStack() },
                onAdd = { faceIds ->
                    findVm.addSelected(personId, faceIds)
                    navController.popBackStack()
                },
            )
        }

        composable(Screen.Viewer.route) { backStackEntry ->
            // The viewer's photos and flags arrive through the nav-scope state above, which a viewer
            // opened on top of this one (from a person or a place page) rewrites. Each viewer entry
            // takes its own copy the first time it composes and reads only that from then on, so
            // backing out to it shows what it was opened with.
            val inputsHolder = viewModel(viewModelStoreOwner = backStackEntry) {
                ViewerInputsHolder(
                    ViewerInputs(
                        items = selectedViewerItems,
                        initialIndex = selectedViewerIndex,
                        hiddenCloudLinkIds = selectedViewerHiddenLinkIds,
                        fromAlbum = viewerFromAlbum,
                        album = selectedAlbum,
                        trashMode = viewerTrashMode,
                        secure = viewerSecure,
                        autoplay = viewerAutoplay,
                        person = viewerPersonFor?.takeIf { it.second === selectedViewerItems }?.first,
                        fromRow = viewerRowItems === selectedViewerItems,
                    ),
                )
            }
            val inputs = inputsHolder.inputs
            // A person page's own actions on the photo on screen. The calls write to the face tables, which
            // the person page underneath reads, so it follows without being told.
            val viewerPerson = inputs.person?.takeIf { it.named }
            val personActions = viewerPerson?.let { hiltViewModel<PersonDetailViewModel>(backStackEntry) }
            val personActionMessage = personActions?.message?.collectAsStateWithLifecycle()?.value
            val personActionCtx = androidx.compose.ui.platform.LocalContext.current
            val personActionResources = androidx.compose.ui.platform.LocalResources.current
            LaunchedEffect(personActionMessage) {
                personActionMessage?.let {
                    android.widget.Toast.makeText(personActionCtx, personActionResources.getString(it), android.widget.Toast.LENGTH_SHORT).show()
                    personActions.clearMessage()
                }
            }
            // When the viewer was opened from an album, propagate the album linkId to the
            // viewer + editor so edited/renamed copies land back in the same album.
            val sourceAlbumLinkId = if (inputs.fromAlbum) inputs.album?.linkId else null
            // A non-null `sharedByEmail` on the album means the user is a guest on someone else's
            // album. Held as one value so every screen the viewer opens is handed the same answer.
            val readOnlyAlbum = inputs.fromAlbum && inputs.album?.sharedByEmail != null
            // Editor writes a timestamp to this entry's savedStateHandle on save; we observe
            // it so the viewer can force a re-load when we pop back into it.
            val editedAt by backStackEntry.savedStateHandle
                .getStateFlow("photoEditedAt", 0L)
                .collectAsStateWithLifecycle()
            PhotoViewerScreen(
                items = inputs.items,
                initialIndex = inputs.initialIndex,
                onBack = { settledKey ->
                    viewerSecure = false
                    viewerAutoplay = false
                    viewerTrashMode = false
                    // The same resets on this entry's own copy, which is what the leaving viewer reads.
                    inputsHolder.close()
                    viewerReturnKey.value = inputs.returnTarget(settledKey, navController.previousBackStackEntry?.id)
                    leaveOverlayScreen()
                },
                sourceAlbumLinkId = sourceAlbumLinkId,
                // Every mutating affordance in the viewer (delete / set-as-cover / favorite /
                // rename / add-to-album / edit) collapses into a no-op + hides itself behind
                // this flag.
                isReadOnlyAlbum = readOnlyAlbum || inputs.trashMode,
                // Taking a photo out of an album is an edit, so it follows the same right as
                // adding rather than plain ownership. That makes it a separate question from
                // isReadOnlyAlbum: an editor on a shared album may remove, and is exactly the
                // person with no other route to it.
                canRemoveFromAlbum = inputs.fromAlbum && inputs.album?.canAddPhotos == true,
                editedAt = editedAt,
                hiddenCloudLinkIds = inputs.hiddenCloudLinkIds,
                secure = inputs.secure,
                startSlideshow = inputs.autoplay,
                onEditItem = { item ->
                    // The editor reads the album context from nav scope, so this viewer's own goes back
                    // there first, in case a viewer opened on top of this one rewrote it.
                    viewerFromAlbum = inputs.fromAlbum
                    if (inputs.fromAlbum) selectedAlbum = inputs.album
                    editorItem = item
                    navController.navigate(Screen.PhotoEditor.route)
                },
                onCreateGif = navigateToGifMakerForItem,
                onEditMetadata = { item ->
                    metadataEditorRequest = MetadataEditorRequest(listOf(item), readOnlyAlbum)
                    navController.navigate(Screen.MetadataEditor.route)
                },
                onOpenPerson = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
                onOpenAlbum = { album ->
                    selectedAlbum = album
                    albumOpenedToShare = false
                    albumOpenAction = null
                    navController.navigate(Screen.AlbumDetail.route)
                },
                onOpenDeviceFolder = { bucketName ->
                    selectedDeviceFolder = bucketName
                    deviceFolderOpenAction = null
                    deviceFolderFromVault = false
                    navController.navigate(Screen.DeviceFolderDetail.route)
                },
                onSetPersonCover = if (viewerPerson != null && personActions != null) {
                    { item -> personActions.setCover(viewerPerson.personId, item.stableId) }
                } else null,
                onRemoveFromPerson = if (viewerPerson != null && personActions != null) {
                    { item -> personActions.removePhotos(viewerPerson.personId, listOf(item.stableId)) }
                } else null,
                // The map in the user's style, centred on the photo's place. Before a style has ever been
                // picked the one-time chooser comes first and carries the place through to the chosen map.
                onOpenMapAt = { lat, lon ->
                    val focus = MapFocus(lat, lon)
                    if (!mapStylePrompted) {
                        mapStyleFocus = focus
                        showMapStyleChooser = true
                    } else {
                        navController.navigate(
                            mapFocusRoute(if (mapStyleOsm) Screen.Map.route else Screen.CustomMap.route, focus),
                        )
                    }
                },
                trashMode = inputs.trashMode,
                // The Trash screen owns both actions (device via its MediaStore launchers, cloud via
                // its ViewModel), so the viewer records the action on the Trash back-stack entry and
                // closes the same way onBack does.
                onTrashRestore = { item ->
                    navController.previousBackStackEntry?.savedStateHandle?.set(
                        "trashViewerAction", trashActionString("restore", item),
                    )
                    viewerTrashMode = false
                    inputsHolder.endTrashMode()
                    leaveOverlayScreen()
                },
                onTrashDeleteForever = { item ->
                    navController.previousBackStackEntry?.savedStateHandle?.set(
                        "trashViewerAction", trashActionString("delete", item),
                    )
                    viewerTrashMode = false
                    inputsHolder.endTrashMode()
                    leaveOverlayScreen()
                },
            )
        }

        composable(Screen.PhotoEditor.route) {
            val external = pendingExternalEdit
            if (external != null) {
                // External entry: route to the appropriate editor based on the request's mime
                // type. Save flow inside the editor always lands as a new copy under
                // DCIM/Camera (never overwrites the foreign URI).
                //
                // We deliberately do NOT clear pendingExternalEdit inside onBack / onSaved.
                // Doing so triggers a recomposition that hits the editorItem == null branch
                // below BEFORE NavHost finishes the back navigation, double-popping the back
                // stack and leaving the user on an empty screen. Instead the DisposableEffect
                // at the end of this branch clears the request once the composable actually
                // leaves the back stack, so the next internal navigation (Gallery → Viewer →
                // Edit) sees a clean state.
                if (external.isVideo) {
                    VideoEditorScreen(
                        localUri         = external.uri,
                        localDisplayName = external.displayName,
                        localMimeType    = external.mimeType,
                        externalRequest  = external,
                        primaryGalleryKey = null,
                        onBack           = leaveOverlayScreen,
                        onSaved          = leaveOverlayScreen,
                        pendingAddVideos = editorVideoPicked,
                        onPendingAddVideosConsumed = { editorVideoPicked = null },
                        onAddVideoRequested = { pre, lock -> editorVideoPreselected = pre; editorVideoLocked = lock; navController.navigate(Screen.EditorVideoPicker.route) },
                    )
                } else {
                    PhotoEditorScreen(
                        localUri          = external.uri,
                        localDisplayName  = external.displayName,
                        localMimeType     = external.mimeType,
                        // A foreign "Open with" file has no known capture time.
                        localCaptureTimeMs = null,
                        cloudPhoto        = null,
                        sourceAlbumLinkId = null,
                        externalRequest   = external,
                        onBack            = leaveOverlayScreen,
                        onSaved           = leaveOverlayScreen,
                    )
                }
                androidx.compose.runtime.DisposableEffect(Unit) {
                    onDispose { pendingExternalEdit = null }
                }
                return@composable
            }
            val item = editorItem
            val sourceAlbumLinkId = if (viewerFromAlbum) selectedAlbum?.linkId else null
            when (item) {
                is GalleryItem.LocalOnly -> {
                    val isVideo = (item.local.mimeType).startsWith("video/")
                    if (isVideo) {
                        VideoEditorScreen(
                            localUri         = item.local.uri,
                            localDisplayName = item.local.displayName,
                            localMimeType    = item.local.mimeType,
                            primaryGalleryKey = AlbumPhotoPickerViewModel.stableKeyOf(item),
                            pendingAddVideos = editorVideoPicked,
                            onPendingAddVideosConsumed = { editorVideoPicked = null },
                            onAddVideoRequested = { pre, lock -> editorVideoPreselected = pre; editorVideoLocked = lock; navController.navigate(Screen.EditorVideoPicker.route) },
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    } else {
                        PhotoEditorScreen(
                            localUri         = item.local.uri,
                            localDisplayName = item.local.displayName,
                            localMimeType    = item.local.mimeType,
                            // Inherit the original capture time so a Copy sorts next to the original.
                            localCaptureTimeMs = item.local.dateTaken,
                            cloudPhoto       = null,
                            sourceAlbumLinkId = sourceAlbumLinkId,
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    }
                }
                is GalleryItem.Synced -> {
                    val isVideo = (item.local.mimeType).startsWith("video/")
                    if (isVideo) {
                        VideoEditorScreen(
                            localUri         = item.local.uri,
                            localDisplayName = item.local.displayName,
                            localMimeType    = item.local.mimeType,
                            // Edit source is the device file — cloudPhoto stays null so
                            // bytes come from MediaStore, NOT a fresh download. The cloud
                            // counterpart is wired separately so save() also propagates
                            // the edit to Drive.
                            cloudPhoto       = null,
                            sourceAlbumLinkId = sourceAlbumLinkId,
                            syncedCloudCounterpart = item.cloud,
                            primaryGalleryKey = AlbumPhotoPickerViewModel.stableKeyOf(item),
                            pendingAddVideos = editorVideoPicked,
                            onPendingAddVideosConsumed = { editorVideoPicked = null },
                            onAddVideoRequested = { pre, lock -> editorVideoPreselected = pre; editorVideoLocked = lock; navController.navigate(Screen.EditorVideoPicker.route) },
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    } else {
                        PhotoEditorScreen(
                            localUri         = item.local.uri,
                            localDisplayName = item.local.displayName,
                            localMimeType    = item.local.mimeType,
                            // The date the timeline shows (the Drive copy's capture time): the device file of
                            // an earlier PNG or WebP edit carries no capture date of its own.
                            localCaptureTimeMs = item.captureTimeMs,
                            // Edit source is the device file — cloudPhoto stays null so the
                            // bytes come from MediaStore, NOT a fresh download. The cloud
                            // counterpart is wired separately so the save also propagates
                            // the edit to Drive.
                            cloudPhoto       = null,
                            syncedCloudCounterpart = item.cloud,
                            sourceAlbumLinkId = sourceAlbumLinkId,
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    }
                }
                is GalleryItem.CloudOnly -> {
                    val isVideo = item.cloud.mimeType.startsWith("video/")
                    if (isVideo) {
                        // Cloud video flow: VideoEditorScreen handles download → edit →
                        // re-upload internally. The localUri stays null but cloudPhoto is
                        // set so loadCloud picks the cloud path.
                        VideoEditorScreen(
                            localUri         = null,
                            localDisplayName = item.cloud.displayName,
                            localMimeType    = item.cloud.mimeType,
                            cloudPhoto       = item.cloud,
                            sourceAlbumLinkId = sourceAlbumLinkId,
                            primaryGalleryKey = AlbumPhotoPickerViewModel.stableKeyOf(item),
                            pendingAddVideos = editorVideoPicked,
                            onPendingAddVideosConsumed = { editorVideoPicked = null },
                            onAddVideoRequested = { pre, lock -> editorVideoPreselected = pre; editorVideoLocked = lock; navController.navigate(Screen.EditorVideoPicker.route) },
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    } else {
                        PhotoEditorScreen(
                            localUri         = null,
                            localDisplayName = null,
                            localMimeType    = null,
                            cloudPhoto       = item.cloud,
                            sourceAlbumLinkId = sourceAlbumLinkId,
                            onBack           = { navController.popBackStack() },
                            onSaved          = {
                                // Tell the viewer behind us to drop its bitmap cache + reload —
                                // otherwise Coil's still serving the pre-edit bytes by URI key.
                                navController.previousBackStackEntry
                                    ?.savedStateHandle
                                    ?.set("photoEditedAt", System.currentTimeMillis())
                                navController.popBackStack()
                            },
                        )
                    }
                }
                null -> { navController.popBackStack() }
            }
        }

        composable(Screen.MetadataEditor.route) {
            val request = metadataEditorRequest
            if (request == null || request.items.isEmpty()) {
                navController.popBackStack()
            } else {
                MetadataEditorScreen(
                    items = request.items,
                    // Mirrors the viewer's guest gate: a photo in an album shared with the user is
                    // fully read-only, so the editor surfaces its date + place without controls.
                    isReadOnlyAlbum = request.isReadOnlyAlbum,
                    onBack = { navController.popBackStack() },
                )
            }
        }

        composable(Screen.Collage.route) {
            val items = collageItems
            if (items.isEmpty()) {
                navController.popBackStack()
            } else {
                CollageScreen(
                    items = items,
                    onClose = { navController.popBackStack() },
                    onRequestAddPhotos = { navController.navigate(Screen.CollagePhotoPicker.route) },
                    pendingAdd = collagePicked ?: emptyList(),
                    onPendingAddConsumed = { collagePicked = null },
                )
            }
        }

        composable(Screen.GifMaker.route) {
            when (val src = gifMakerSource) {
                is GifMakerSource.LocalUri -> GifMakerScreen(
                    videoUri = src.uri,
                    onBack = { navController.popBackStack() },
                )
                is GifMakerSource.Cloud -> GifMakerScreen(
                    cloudPhoto = src.photo,
                    onBack = { navController.popBackStack() },
                )
                null -> LaunchedEffect(Unit) { navController.popBackStack() }
            }
        }

        composable(Screen.CollagePhotoPicker.route) {
            // The album picker in "return" mode: it hands the selected photos back to the collage
            // instead of adding them to an album.
            AlbumPhotoPickerScreen(
                onBack = { navController.popBackStack() },
                onPick = { picked ->
                    collagePicked = picked
                    navController.popBackStack()
                },
            )
        }

        composable(Screen.LocalFolderPhotoPicker.route) {
            // The album picker in device-only "return" mode: it hands the picked device photos back to
            // the gallery, which moves them into the new DCIM/<name>/ folder.
            AlbumPhotoPickerScreen(
                deviceOnly = true,
                titleRes = R.string.album_add_photos,
                onBack = { navController.popBackStack() },
                onPick = { picked ->
                    localFolderPicked = picked
                    navController.popBackStack()
                },
            )
        }

        composable(Screen.EditorVideoPicker.route) {
            // The video editor's source manager: the album picker in "return" mode, filtered to videos,
            // seeded with the videos already on the timeline (pre-selected) and the primary locked. The
            // confirmed selection returns as the full desired set, reconciled against the timeline as a diff.
            AlbumPhotoPickerScreen(
                videosOnly = true,
                maxSelectable = eu.akoos.photos.presentation.editor.MAX_VIDEO_SOURCES,
                preselectedKeys = editorVideoPreselected.toSet(),
                lockedKeys = editorVideoLocked.toSet(),
                titleRes = R.string.video_editor_add_video,
                onBack = { navController.popBackStack() },
                onPick = {
                    editorVideoPicked = it
                    navController.popBackStack()
                },
            )
        }

        composable(Screen.AlbumDetail.route) {
            val album = selectedAlbum
            if (album != null) {
                AlbumDetailScreen(
                    albumLinkId = album.linkId,
                    albumName = album.name,
                    shareId = album.sharingShareId,
                    sharedByEmail = album.sharedByEmail,
                    volumeId = album.volumeId,
                    coverThumbnailUrl = album.coverThumbnailUrl,
                    coverLinkId = album.coverLinkId,
                    openShareSheet = albumOpenedToShare,
                    onShareSheetRequestConsumed = { albumOpenedToShare = false },
                    openAction = albumOpenAction,
                    onOpenActionConsumed = { albumOpenAction = null },
                    onPhotoClick = { items, index ->
                        // Items arrive already typed (Synced when a local copy exists, else
                        // CloudOnly) so the viewer's delete sheet offers the right options.
                        selectedViewerItems = items
                        selectedViewerIndex = index
                        // Album views don't carry the hidden-cloud overlay — clear the
                        // set in case the user just came from the photos page where it
                        // was populated.
                        selectedViewerHiddenLinkIds = emptySet()
                        viewerFromAlbum = true
                        viewerTrashMode = false
                        navController.navigate(Screen.Viewer.route)
                    },
                    onSlideshowClick = { items ->
                        // Same viewer, same album context — it just opens on the first photo with
                        // the slideshow already running.
                        selectedViewerItems = items
                        selectedViewerIndex = 0
                        selectedViewerHiddenLinkIds = emptySet()
                        viewerFromAlbum = true
                        viewerTrashMode = false
                        viewerAutoplay = true
                        navController.navigate(Screen.Viewer.route)
                    },
                    onAddPhotosClick = { currentLinkIds ->
                        // Capture the album's current members so the picker hides them.
                        pickerExcludeLinkIds = currentLinkIds
                        navController.navigate(Screen.AlbumPhotoPicker.route)
                    },
                    onEditMetadata = { items ->
                        // A photo reached through an album someone shared with the user is read-only;
                        // an own album's photos take the editor's own per-item rules.
                        metadataEditorRequest = MetadataEditorRequest(
                            items,
                            isReadOnlyAlbum = selectedAlbum?.sharedByEmail != null,
                        )
                        navController.navigate(Screen.MetadataEditor.route)
                    },
                    onBack = { navController.popBackStack() },
                )
            }
        }

        composable(Screen.AlbumPhotoPicker.route) { entry ->
            val album = selectedAlbum
            if (album == null) {
                navController.popBackStack()
            } else {
                // The gallery itself in picking mode, drawn from the gallery's own view model so its
                // filters and categories are the ones the timeline has.
                val galleryEntry = remember(entry) {
                    runCatching { navController.getBackStackEntry(Screen.Gallery.route) }.getOrNull()
                }
                GalleryPickScreen(
                    albumLinkId = album.linkId,
                    albumName = album.name,
                    excludeLinkIds = pickerExcludeLinkIds,
                    onBack = { navController.popBackStack() },
                    // The album observes the add via AlbumListEventBus and refreshes itself.
                    onAdded = { navController.popBackStack() },
                    viewModel = if (galleryEntry != null) hiltViewModel(galleryEntry) else hiltViewModel(),
                )
            }
        }

        composable(Screen.ExternalPick.route) {
            val request = externalPickRequest
            if (request == null) {
                LaunchedEffect(Unit) { onExternalPickCancel() }
            } else {
                GalleryPickScreen(
                    albumLinkId = "",
                    albumName = stringResource(
                        if (request.allowMultiple) R.string.picker_title_many else R.string.picker_title_one,
                    ),
                    excludeLinkIds = emptySet(),
                    onBack = onExternalPickCancel,
                    onAdded = {},
                    viewModel = hiltViewModel(),
                    onDone = onExternalPickDone,
                    doneWorking = externalPickWorking,
                    singlePick = !request.allowMultiple,
                )
            }
        }

        val settingsPage: @Composable (Boolean) -> Unit = { more ->
            SettingsScreen(
                more                      = more,
                onMoreSettingsClick       = { navController.navigate(Screen.MoreSettings.route) },
                onBack                    = { navController.popBackStack() },
                onSyncSettingsClick       = { navController.navigate(Screen.SyncSettings.route) },
                onActivityClick           = { navController.navigate(Screen.Activity.route) },
                onStorageClick            = { navController.navigate(Screen.StorageSettings.route) },
                onAiClick                 = { navController.navigate(Screen.AiSettings.route) },
                onPrivacySecurityClick    = { navController.navigate(Screen.PrivacySecuritySettings.route) },
                onPermissionsClick        = { navController.navigate(Screen.Permissions.route) },
                onNotificationsClick      = { navController.navigate(Screen.NotificationSettings.route) },
                onSdkClick                = { navController.navigate(Screen.SdkSettings.route) },
                onLabelsClick             = { navController.navigate(Screen.LabelsSettings.route) },
                onRecentlyDeletedClick    = { navController.navigate(Screen.Trash.route) },
                onFindDuplicatesClick     = { navController.navigate(Screen.DuplicateFinder.route) },
                onDebugNavigate           = { route -> navController.navigate(route) },
                onImportClick             = { navController.navigate(Screen.Import.route) },
                onAppearanceClick         = { navController.navigate(Screen.AppearanceSettings.route) },
                onLanguageClick           = { navController.navigate(Screen.LanguageSettings.route) },
                onAboutClick              = { navController.navigate(Screen.About.route) },
                onNewsClick               = { navController.navigate(Screen.News.route) },
                onAccountClick            = { navController.navigate(Screen.Account.route) },
                onSignIn                  = { navController.navigate(Screen.Login.route) },
                // Inline settings search opens a result by its route; the screen resets its own query.
                onOpenRoute               = { route -> navController.navigate(route) },
            )
        }
        composable(Screen.Settings.route) { settingsPage(false) }
        composable(Screen.MoreSettings.route) { settingsPage(true) }

        composable(Screen.Shared.route) { entry ->
            // The gallery has loaded the shared list already, so the page reads that one instead of
            // loading it again behind a skeleton.
            val galleryEntry = remember(entry) { navController.getBackStackEntry(Screen.Gallery.route) }
            val sharedViewModel: eu.akoos.photos.presentation.shared.SharedViewModel = hiltViewModel(galleryEntry)
            eu.akoos.photos.presentation.shared.SharedPage(
                viewModel = sharedViewModel,
                onBack = { navController.popBackStack() },
                onAlbumClick = { album ->
                    selectedAlbum = album
                    albumOpenedToShare = false
                    albumOpenAction = null
                    navController.navigate(Screen.AlbumDetail.route)
                },
            )
        }

        composable(Screen.Permissions.route) {
            eu.akoos.photos.presentation.settings.PermissionsScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.About.route) {
            AboutScreen(
                onBack = { navController.popBackStack() },
                onWhatsNewClick = { navController.navigate(Screen.WhatsNewHistory.route) },
                onFaqClick = { navController.navigate(Screen.Faq.route) },
                onCheckForUpdatesClick = onCheckForUpdates,
            )
        }

        composable(Screen.Faq.route) {
            FaqScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.AppearanceSettings.route) {
            AppearanceSettingsScreen(
                onBack = { navController.popBackStack() },
                onThemeClick = { navController.navigate(Screen.ThemeSettings.route) },
                onAppIconClick = { navController.navigate(Screen.AppIcon.route) },
                onLanguageClick = { navController.navigate(Screen.LanguageSettings.route) },
                onTimeFormatClick = { navController.navigate(Screen.ClockFormatSettings.route) },
                onTimelineFilterClick = { navController.navigate(Screen.TimelineFilter.route) },
                onAlbumsSettingsClick = { navController.navigate(Screen.AlbumsSettings.route) },
                onPeopleSettingsClick = { navController.navigate(Screen.PeopleSettings.route) },
                onLandingTabClick = { navController.navigate(Screen.LandingTab.route) },
                onViewerClick = { navController.navigate(Screen.ViewerSettings.route) },
            )
        }

        composable(Screen.ViewerSettings.route) {
            ViewerSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.LabelsSettings.route) {
            eu.akoos.photos.presentation.settings.LabelsSettingsScreen(
                onBack = { navController.popBackStack() },
                onAddPhotos = { labelNames ->
                    labelPickerTargets = labelNames
                    navController.navigate(Screen.LabelPhotoPicker.route)
                },
            )
        }

        composable(Screen.LabelPhotoPicker.route) {
            // The album picker in "return" mode: it hands the picked photos to the labels chosen in the Labels
            // settings, leaving out the photos that already carry all of them. It closes once the labels are written.
            val targets = labelPickerTargets
            if (targets.isEmpty()) {
                LaunchedEffect(Unit) { navController.popBackStack() }
            } else {
                val labelsVm = hiltViewModel<eu.akoos.photos.presentation.common.AddLabelsViewModel>()
                val pickerContext = LocalContext.current
                val pickerResources = LocalResources.current
                var alreadyLabelled by remember(targets) { mutableStateOf<Set<String>>(emptySet()) }
                LaunchedEffect(targets) {
                    alreadyLabelled = eu.akoos.photos.presentation.settings.photosCarryingAll(
                        targets.map { labelsVm.photoKeysOf(it) },
                    )
                }
                AlbumPhotoPickerScreen(
                    title = if (targets.size == 1) {
                        pickerResources.getString(R.string.label_picker_title, targets.single())
                    } else {
                        pickerResources.getString(R.string.label_picker_title_many)
                    },
                    showUnfiledFilter = false,
                    excludeKeys = alreadyLabelled,
                    onBack = { navController.popBackStack() },
                    onPick = { picked ->
                        labelsVm.add(picked, targets) { result ->
                            val message = eu.akoos.photos.presentation.common.labelBulkMessage(result)
                                .resolve(pickerContext.resources)
                            android.widget.Toast.makeText(pickerContext, message, android.widget.Toast.LENGTH_SHORT).show()
                            if (navController.currentDestination?.route == Screen.LabelPhotoPicker.route) {
                                navController.popBackStack()
                            }
                        }
                    },
                )
            }
        }

        composable(Screen.LandingTab.route) {
            LandingTabScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.ThemeSettings.route) {
            eu.akoos.photos.presentation.settings.ThemeSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.AppIcon.route) {
            eu.akoos.photos.presentation.settings.appicon.AppIconSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.LanguageSettings.route) {
            LanguageSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.SdkSettings.route) {
            eu.akoos.photos.presentation.settings.SdkSettingsScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.ClockFormatSettings.route) {
            ClockFormatScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.SyncSettings.route) {
            SyncSettingsScreen(
                onBack                 = { navController.popBackStack() },
                onBackupFoldersClick   = { navController.navigate(Screen.SyncFolders.route) },
                onExcludedFoldersClick = { navController.navigate(Screen.ExcludedFolders.route) },
                onProcessingClick      = { navController.navigate(Screen.BackupProcessing.route) },
            )
        }

        composable(Screen.BackupProcessing.route) {
            BackupProcessingScreen(onBack = { navController.popBackStack() })
        }

        composable(
            route = "activity?tab={tab}",
            arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "uploads" }),
        ) { backStackEntry ->
            val tab = when (backStackEntry.arguments?.getString("tab")) {
                "downloads" -> eu.akoos.photos.presentation.settings.ActivityTab.Downloads
                else -> eu.akoos.photos.presentation.settings.ActivityTab.Uploads
            }
            eu.akoos.photos.presentation.settings.ActivityScreen(
                onBack = { navController.popBackStack() },
                initialTab = tab,
            )
        }

        composable(Screen.StorageSettings.route) {
            eu.akoos.photos.presentation.settings.StorageSettingsScreen(
                onBack       = { navController.popBackStack() },
                onOpenTrash  = { cloud -> navController.navigate("trash?tab=" + if (cloud) "cloud" else "device") },
                onFreeUpSpace = { navController.navigate(Screen.FreeUpSpace.route) },
            )
        }

        composable(Screen.FreeUpSpace.route) {
            eu.akoos.photos.presentation.settings.FreeUpSpaceScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.AiSettings.route) {
            AiSettingsScreen(
                onBack = { navController.popBackStack() },
                onFaceRecognitionClick = { navController.navigate(Screen.FaceRecognition.route) },
                onSemanticSearchClick = { navController.navigate(Screen.SemanticSearch.route) },
            )
        }

        composable(Screen.FaceRecognition.route) {
            FaceRecognitionScreen(
                onBack = { navController.popBackStack() },
                onOpenPerson = { personId -> navController.navigate(Screen.PersonDetail.create(personId)) },
                onOpenExcluded = { navController.navigate(Screen.FaceExclusions.route) },
                onOpenUnreadable = { navController.navigate(Screen.UnreadableFiles.route) },
            )
        }

        composable(Screen.UnreadableFiles.route) {
            eu.akoos.photos.presentation.settings.UnreadableFilesScreen(
                onBack = { navController.popBackStack() },
                onOpenPhoto = { items, index ->
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    navController.navigate(Screen.Viewer.route)
                },
            )
        }

        composable(Screen.SemanticSearch.route) {
            SemanticSearchScreen(
                onBack = { navController.popBackStack() },
                onOpenUnreadable = { navController.navigate(Screen.UnreadableFiles.route) },
            )
        }

        composable(Screen.FaceExclusions.route) {
            val exclusionsVm = hiltViewModel<eu.akoos.photos.presentation.people.FaceExclusionsViewModel>()
            LaunchedEffect(Unit) { exclusionsVm.load() }
            val exclusionsState by exclusionsVm.uiState.collectAsStateWithLifecycle()
            val hiddenPeople by exclusionsVm.hiddenPeople.collectAsStateWithLifecycle()
            eu.akoos.photos.presentation.people.FaceExclusionsScreen(
                state = exclusionsState,
                onBack = { navController.popBackStack() },
                onUndoNotThisPerson = { name, faceId -> exclusionsVm.undoNotThisPerson(name, faceId) },
                onUndoIgnored = { faceId -> exclusionsVm.undoIgnored(faceId) },
                hiddenPeople = hiddenPeople,
                onShowPerson = { personId -> exclusionsVm.showPerson(personId) },
            )
        }

        composable(Screen.PrivacySecuritySettings.route) {
            eu.akoos.photos.presentation.settings.PrivacySecuritySettingsScreen(
                onBack = { navController.popBackStack() },
                onHiddenAlbumClick = { navController.navigate(Screen.HiddenAlbum.route) },
            )
        }

        composable(Screen.Account.route) {
            val settingsVm: eu.akoos.photos.presentation.settings.SettingsViewModel = hiltViewModel()
            AccountScreen(
                onBack = { navController.popBackStack() },
                onSignOut = { vault -> settingsVm.signOut(vault) },
                viewModel = settingsVm,
            )
        }

        composable(Screen.HiddenAlbum.route) {
            HiddenAlbumScreen(
                onBack = { navController.popBackStack() },
                onOpenAlbum = { album ->
                    selectedAlbum = album
                    navController.navigate(Screen.AlbumDetail.route)
                },
                onOpenFolder = { bucketName ->
                    // The same route the Albums grid opens a folder with. A hidden folder card is
                    // still a folder, so it opens on its own screen rather than a reduced view — on
                    // the vault's side of it, which is what this card counts and covers.
                    selectedDeviceFolder = bucketName
                    deviceFolderOpenAction = null
                    deviceFolderFromVault = true
                    navController.navigate(Screen.DeviceFolderDetail.route)
                },
                onPhotoClick = { items, index ->
                    // Pass the entire hidden list to the viewer so the user can swipe between
                    // hidden photos like in the main gallery. Each item is wrapped as a
                    // LocalOnly GalleryItem because hidden photos live as file:// URIs in
                    // app-private storage, not as MediaStore content URIs.
                    selectedViewerItems = items.map { eu.akoos.photos.domain.entity.GalleryItem.LocalOnly(it) }
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    viewerSecure = true
                    navController.navigate(Screen.Viewer.route)
                },
                onCloudPhotoClick = { items, index ->
                    // Revealed cloud photos are already CloudOnly GalleryItems. Open the secure
                    // viewer over the whole hidden-cloud list so the user can swipe between them,
                    // matching the device group's FLAG_SECURE viewer.
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    viewerSecure = true
                    navController.navigate(Screen.Viewer.route)
                },
                onEditMetadata = { selection ->
                    metadataEditorRequest = MetadataEditorRequest(selection, isReadOnlyAlbum = false)
                    navController.navigate(Screen.MetadataEditor.route)
                },
            )
        }

        composable(Screen.Offline.route) {
            OfflinePhotosScreen(
                onBack = { navController.popBackStack() },
                onPhotoClick = { items, index ->
                    // Pinned items are already cloud GalleryItems — open the normal (non-secure)
                    // viewer over the whole offline list so the user can swipe between them.
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    viewerSecure = false
                    navController.navigate(Screen.Viewer.route)
                },
            )
        }

        composable(Screen.SyncFolders.route) {
            SyncFoldersScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.DeviceFolderDetail.route) {
            // Each folder screen keeps the folder it was opened on, so a folder opened over it (from a
            // viewer's Folder box) does not repoint it.
            val bucketName = rememberSaveable { mutableStateOf(selectedDeviceFolder) }.value
            val fromVault = rememberSaveable { deviceFolderFromVault }
            if (bucketName == null) {
                navController.popBackStack()
            } else {
                DeviceFolderDetailScreen(
                    bucketName = bucketName,
                    openAction = deviceFolderOpenAction,
                    onOpenActionConsumed = { deviceFolderOpenAction = null },
                    fromVault = fromVault,
                    onPhotoClick = { items, index ->
                        selectedViewerItems = items
                        selectedViewerIndex = index
                        selectedViewerHiddenLinkIds = emptySet()
                        viewerFromAlbum = false
                        viewerTrashMode = false
                        // A folder reached from the Hidden area lists vaulted photos, so its viewer
                        // gets the same FLAG_SECURE window the vault grid's own viewer gets. The flag
                        // has to be set on both branches: it survives across navigations, so leaving
                        // it alone would hand a hidden photo whichever value the last viewer used.
                        viewerSecure = fromVault
                        navController.navigate(Screen.Viewer.route)
                    },
                    onEditMetadata = { selection ->
                        // A device folder holds the user's own files, never an album someone shared
                        // with them, so the editor's own per-item rules decide what is writable.
                        metadataEditorRequest = MetadataEditorRequest(selection, isReadOnlyAlbum = false)
                        navController.navigate(Screen.MetadataEditor.route)
                    },
                    onSlideshowClick = { folderItems ->
                        // Same viewer a photo tap opens, on the first photo of the folder's current
                        // order with the slideshow already running. viewerFromAlbum stays false: the
                        // photos are the user's own device files, not an album's members.
                        selectedViewerItems = folderItems
                        selectedViewerIndex = 0
                        selectedViewerHiddenLinkIds = emptySet()
                        viewerFromAlbum = false
                        viewerTrashMode = false
                        viewerAutoplay = true
                        viewerSecure = fromVault
                        navController.navigate(Screen.Viewer.route)
                    },
                    onBack = { navController.popBackStack() },
                )
            }
        }

        composable(Screen.ExcludedFolders.route) {
            ExcludedFoldersScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.TimelineFilter.route) {
            TimelineFilterScreen(
                onBack = { navController.popBackStack() },
                isSignedIn = navViewModel.isLoggedIn.collectAsStateWithLifecycle().value == true,
                onOpenLayout = { navController.navigate(Screen.TimelineLayout.route) },
                onOpenOnThisDay = { navController.navigate(Screen.TimelineOnThisDay.route) },
                onOpenCategories = { navController.navigate(Screen.TimelineCategories.route) },
                onOpenAlbums = { navController.navigate(Screen.TimelineAlbums.route) },
                onOpenDeviceFolders = { navController.navigate(Screen.TimelineDeviceFolders.route) },
            )
        }

        composable(Screen.TimelineLayout.route) {
            TimelineLayoutScreen(
                onBack = { navController.popBackStack() },
                onOpenOnThisDay = { navController.navigate(Screen.TimelineOnThisDay.route) },
            )
        }

        composable(Screen.TimelineOnThisDay.route) {
            TimelineOnThisDayScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.TimelineCategories.route) {
            TimelineCategoriesScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.TimelineAlbums.route) {
            TimelineAlbumsScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.TimelineDeviceFolders.route) {
            TimelineDeviceFoldersScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.PeopleSettings.route) {
            PeopleSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.AlbumsSettings.route) {
            AlbumsSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable(Screen.NotificationSettings.route) {
            NotificationSettingsScreen(onBack = { navController.popBackStack() })
        }

        composable(
            route = "trash?tab={tab}",
            arguments = listOf(navArgument("tab") { type = NavType.StringType; defaultValue = "device" }),
        ) { backStackEntry ->
            val tab = backStackEntry.arguments?.getString("tab")
            // Restore / Delete-forever chosen inside the read-only viewer lands here as an
            // "action|kind|key" string on this entry's savedStateHandle; TrashScreen runs it.
            val viewerAction by backStackEntry.savedStateHandle
                .getStateFlow<String?>("trashViewerAction", null)
                .collectAsStateWithLifecycle()
            TrashScreen(
                onBack = { navController.popBackStack() },
                initialTab = if (tab == "cloud")
                    eu.akoos.photos.presentation.settings.TrashTab.Cloud
                else
                    eu.akoos.photos.presentation.settings.TrashTab.Device,
                onOpenItem = { items, index ->
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = true
                    navController.navigate(Screen.Viewer.route)
                },
                pendingViewerAction = viewerAction,
                onViewerActionHandled = { backStackEntry.savedStateHandle["trashViewerAction"] = null },
            )
        }

        composable(Screen.DuplicateFinder.route) {
            eu.akoos.photos.presentation.duplicates.DuplicateFinderScreen(
                onBack = { navController.popBackStack() },
            )
        }

        composable(Screen.Import.route) {
            ImportScreen(onBack = { navController.popBackStack() })
        }

        composable(
            Screen.Search.route,
            // Search opened from another page slides in over it and leaves the same way.
            enterTransition = { slideInHorizontally(animationSpec = tween(300)) { it } },
            exitTransition = { fadeOut(animationSpec = tween(160)) },
            popEnterTransition = { fadeIn(animationSpec = tween(200)) },
            popExitTransition = { slideOutHorizontally(animationSpec = tween(260)) { it } },
        ) {
            searchScreen({ navController.popBackStack() }, hiltViewModel(), true)
        }

        composable(
            Screen.Map.PATTERN,
            arguments = listOf(
                navArgument(MAP_FOCUS_LAT_ARG) { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument(MAP_FOCUS_LON_ARG) { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
            // A live osmdroid MapView jumps its tiles when scaled, so the classic map fades in flat.
            enterTransition = { fadeIn(animationSpec = tween(240)) },
            exitTransition = { fadeOut(animationSpec = tween(180)) },
        ) { backStackEntry ->
            val focus = parseMapFocus(
                backStackEntry.arguments?.getString(MAP_FOCUS_LAT_ARG),
                backStackEntry.arguments?.getString(MAP_FOCUS_LON_ARG),
            )
            MapScreen(
                onBack = { navController.popBackStack() },
                onOpenPlace = { lat, lon -> navController.navigate(Screen.PlaceCity.create(lat, lon)) },
                onOpenPin = { pin ->
                    mapPinPhotos = pin.photos
                    navController.navigate(Screen.MapPinPhotos.create(pin.latitude, pin.longitude))
                },
                onSwitchStyle = {
                    mapStyleSwitchFrom = Screen.Map.PATTERN
                    mapStyleFocus = focus
                    showMapStyleChooser = true
                },
                focus = focus,
            )
        }

        composable(
            Screen.CustomMap.PATTERN,
            arguments = listOf(
                navArgument(MAP_FOCUS_LAT_ARG) { type = NavType.StringType; nullable = true; defaultValue = null },
                navArgument(MAP_FOCUS_LON_ARG) { type = NavType.StringType; nullable = true; defaultValue = null },
            ),
            // Container-transform feel: opening the globe from the Search map card grows the screen up
            // from roughly the card's spot, and backing out shrinks it back there, so the card reads as
            // enlarging into the globe rather than a plain page push.
            enterTransition = {
                scaleIn(animationSpec = tween(340), initialScale = 0.80f, transformOrigin = TransformOrigin(0.5f, 0.28f)) +
                    fadeIn(animationSpec = tween(240))
            },
            exitTransition = { fadeOut(animationSpec = tween(180)) },
            popEnterTransition = { fadeIn(animationSpec = tween(220)) },
            popExitTransition = {
                scaleOut(animationSpec = tween(300), targetScale = 0.80f, transformOrigin = TransformOrigin(0.5f, 0.28f)) +
                    fadeOut(animationSpec = tween(240))
            },
        ) { backStackEntry ->
            val focus = parseMapFocus(
                backStackEntry.arguments?.getString(MAP_FOCUS_LAT_ARG),
                backStackEntry.arguments?.getString(MAP_FOCUS_LON_ARG),
            )
            CustomMapScreen(
                onBack = { navController.popBackStack() },
                onCountryClick = { code -> navController.navigate(Screen.PlaceCountry.create(code)) },
                onCityClick = { lat, lon -> navController.navigate(Screen.PlaceCity.create(lat, lon)) },
                onPinClick = { pin ->
                    mapPinPhotos = pin.photos
                    navController.navigate(Screen.MapPinPhotos.create(pin.latitude, pin.longitude))
                },
                onSwitchStyle = {
                    mapStyleSwitchFrom = Screen.CustomMap.PATTERN
                    mapStyleFocus = focus
                    showMapStyleChooser = true
                },
                focus = focus,
            )
        }

        // The place page opens on a coordinate, or on one map pin's photos named after where they were taken.
        fun NavGraphBuilder.placePage(route: String, photos: () -> List<LocatedItem>?) = composable(
            route,
            arguments = listOf(
                navArgument("lat") { type = NavType.StringType },
                navArgument("lon") { type = NavType.StringType },
            ),
        ) { backStackEntry ->
            val lat = backStackEntry.arguments?.getString("lat")?.toDoubleOrNull() ?: 0.0
            val lon = backStackEntry.arguments?.getString("lon")?.toDoubleOrNull() ?: 0.0
            PlaceCityScreen(
                latitude = lat,
                longitude = lon,
                photos = photos(),
                onBack = { navController.popBackStack() },
                onPhotoClick = { items, index ->
                    selectedViewerItems = items
                    selectedViewerIndex = index
                    selectedViewerHiddenLinkIds = emptySet()
                    viewerFromAlbum = false
                    viewerTrashMode = false
                    navController.navigate(Screen.Viewer.route)
                },
                onEditMetadata = { selection ->
                    // A place runs over the user's own library, never an album someone shared with
                    // them, so the editor's own per-item rules decide what is writable.
                    metadataEditorRequest = MetadataEditorRequest(selection, isReadOnlyAlbum = false)
                    navController.navigate(Screen.MetadataEditor.route)
                },
            )
        }
        placePage(Screen.PlaceCity.route) { null }
        // Empty after the process was reclaimed: the page then falls back to the place at the pin's point.
        placePage(Screen.MapPinPhotos.route) { mapPinPhotos.takeIf { it.isNotEmpty() } }

        composable(Screen.Places.route) {
            PlacesScreen(
                onCountryClick = { code -> navController.navigate(Screen.PlaceCountry.create(code)) },
                onCityClick = { lat, lon -> navController.navigate(Screen.PlaceCity.create(lat, lon)) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(
            Screen.PlaceCountry.route,
            arguments = listOf(navArgument("countryCode") { type = NavType.StringType }),
        ) { backStackEntry ->
            val countryCode = backStackEntry.arguments?.getString("countryCode").orEmpty()
            PlaceCountryScreen(
                countryCode = countryCode,
                onCityClick = { lat, lon -> navController.navigate(Screen.PlaceCity.create(lat, lon)) },
                onBack = { navController.popBackStack() },
            )
        }

    }
    }

        // Once, after a guest without a Hidden password hides a photo, on whichever screen the hide ran.
        eu.akoos.photos.presentation.settings.GuestHideWarning()

        // First-run map-style chooser, raised by either map entry point before the style has ever
        // been picked and then never again. A choice mirrors into the Settings map-style toggle and
        // opens that map; a dismiss keeps the globe default. Both mark the prompt answered so it stays
        // a one-time ask. A map opened on one place keeps that place through the choice.
        if (showMapStyleChooser) {
            MapStyleChooserDialog(
                onChoose = { classic ->
                    showMapStyleChooser = false
                    scope.launch {
                        navContext.settingsDataStore.edit {
                            it[SettingsKeys.MAP_STYLE_OSM] = classic
                            it[SettingsKeys.MAP_STYLE_PROMPTED] = true
                        }
                    }
                    // The switch pops by the registered pattern, which names the map destination exactly
                    // whatever focus its entry carries, rather than leaning on a plain route resolving
                    // through the optional query arguments.
                    val target = if (classic) Screen.Map.PATTERN else Screen.CustomMap.PATTERN
                    val targetRoute = mapFocusRoute(
                        if (classic) Screen.Map.route else Screen.CustomMap.route,
                        mapStyleFocus,
                    )
                    val from = mapStyleSwitchFrom
                    mapStyleSwitchFrom = null
                    mapStyleFocus = null
                    when {
                        // First-run prompt, raised before any map is open: open the chosen map.
                        from == null -> navController.navigate(targetRoute)
                        // Switched to the OTHER style while on a map: replace that map so the two never
                        // stack, and backing out leaves the screen behind the map rather than the old style.
                        from != target -> navController.navigate(targetRoute) {
                            popUpTo(from) { inclusive = true }
                            launchSingleTop = true
                        }
                        // Re-picked the style already showing: nothing to do beyond closing the sheet.
                        else -> Unit
                    }
                },
                onDismiss = {
                    // Dismissing is not a choice: from the first-run prompt it leaves the prompt unanswered
                    // so it returns on the next map open, and from the on-map switch it just closes; either
                    // way neither apply a style nor navigate anywhere.
                    showMapStyleChooser = false
                    mapStyleSwitchFrom = null
                    mapStyleFocus = null
                },
            )
        }

        // One-time 2.5.0 thank-you popup, rendered at the nav root so it sits over whatever route is on
        // top (the gallery on update, or the About screen for the owner's hidden preview). Held back
        // while the app lock shows, since its window would open above the lock's.
        if (thanksVisible && !appLock.isLocked) {
            ThankYouDialog(
                onDismiss = {
                    // Dismissing the thank-you opens What's New next when it is still pending (the
                    // first-run order: thank-you first, highlights after).
                    if (thankYouVm.dismiss()) {
                        navController.navigate(Screen.WhatsNew.route)
                    }
                },
                onOpenUrl = { url ->
                    val intent = Intent(Intent.ACTION_VIEW, url.toUri())
                    runCatching { navContext.startActivity(intent) }
                },
            )
        }

        if (sdkInfoVisible && !appLock.isLocked) {
            SdkInfoPrompt(
                onAnswer = { openSettings ->
                    sdkInfoVm.answer(openSettings)
                    if (openSettings) navController.navigate(Screen.SdkSettings.route)
                },
            )
        }
        // The Drive backup question follows the Drive library note, after its settings page if that was opened.
        LaunchedEffect(sdkInfoNext) {
            val next = sdkInfoNext ?: return@LaunchedEffect
            if (next == SdkInfoNext.AFTER_SETTINGS) {
                navController.currentBackStackEntryFlow
                    .dropWhile { it.destination.route != Screen.SdkSettings.route }
                    .first { it.destination.route != Screen.SdkSettings.route }
            }
            sdkInfoVm.nextTaken()
            driveBackupPromptVm.afterWhatsNew()
        }
        driveBackupPromptItems?.let { items ->
            if (!appLock.isLocked) DriveBackupPrompt(items, onAnswer = driveBackupPromptVm::answer)
        }

        // One app-wide undo bar: any screen's reversible action shows here, over whatever route is
        // on top, and a route change consumes it so it never lingers or re-appears elsewhere.
        // Above the screen's own bottom bar when it shows one (the viewer's controls, the dock, the
        // selection drawer), so deleting one photo after another never taps Undo by mistake.
        CompositionLocalProvider(LocalSnackbarClearance provides snackbarClearance) {
            UndoSnackbarHost(
                navController = navController,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .snackbarAboveBars(24.dp),
            )
        }
    }
}

/**
 * The single snackbar host for [UndoController]. Renders the pending undoable action for a ~5s
 * self-dismissing window; tapping Undo runs the restore, and navigating away (or the timeout)
 * clears it. Lives at the nav-graph root so a delete from the viewer or an album is still undoable
 * after that screen closes, and the bar is never bound to one screen's lifecycle.
 */
@Composable
private fun UndoSnackbarHost(
    navController: NavController,
    modifier: Modifier = Modifier,
    undoBarViewModel: UndoBarViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val pending by undoBarViewModel.pending.collectAsStateWithLifecycle()
    val hostState = remember { SnackbarHostState() }

    // A destination change consumes the pending action so a stale bar cannot reappear on another
    // screen when the user comes back.
    DisposableEffect(navController) {
        val listener = NavController.OnDestinationChangedListener { _, _, _ -> undoBarViewModel.onNavigated() }
        navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }

    LaunchedEffect(pending) {
        val action = pending ?: return@LaunchedEffect
        val message = when (action) {
            is UndoAction.Hide -> context.resources.getQuantityString(
                R.plurals.gallery_hidden_snackbar, action.count, action.count)
            is UndoAction.Delete -> context.resources.getQuantityString(
                R.plurals.gallery_moved_to_trash_snackbar, action.count, action.count)
            is UndoAction.AlbumRemove -> context.resources.getQuantityString(
                R.plurals.album_removed_undo_snackbar, action.count, action.count)
            is UndoAction.PersonVisibility -> resources.getString(
                if (action.nowHidden) R.string.person_hidden_snackbar else R.string.person_shown_snackbar)
        }
        val result = withTimeoutOrNull(5000L) {
            hostState.showSnackbar(
                message = message,
                actionLabel = resources.getString(R.string.gallery_undo),
                duration = SnackbarDuration.Indefinite,
            )
        }
        if (result == SnackbarResult.ActionPerformed) undoBarViewModel.undo() else undoBarViewModel.dismiss()
    }

    // The restore runs after the bar is gone, so a photo that could not come back has no other way
    // to be reported. Collected here rather than per screen: the undo outlives the screen that
    // raised it, and this host is the one surface that is always up.
    LaunchedEffect(Unit) {
        undoBarViewModel.undoFailed.collect { failed ->
            if (failed <= 0) return@collect
            hostState.showSnackbar(
                context.resources.getQuantityString(R.plurals.hidden_restore_failed_some, failed, failed),
            )
        }
    }

    ThemedSnackbarHost(hostState, modifier = modifier)
}
