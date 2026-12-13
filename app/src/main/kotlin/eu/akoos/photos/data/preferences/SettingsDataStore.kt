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

package eu.akoos.photos.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import eu.akoos.photos.data.localcrypto.encryptedPreferencesDataStore
import eu.akoos.photos.util.MetadataStripConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

/**
 * The settings. A change that cannot be written encrypted is not saved and does not reach the caller: the user is
 * told instead ([eu.akoos.photos.data.localcrypto.GuardedPreferencesStore]). A write whose correctness depends on
 * landing goes through [settingsDataStoreStrict].
 */
val Context.settingsDataStore: DataStore<Preferences> by encryptedPreferencesDataStore(name = "settings")

/**
 * The same settings, with a change that cannot be written encrypted thrown back to the caller as
 * [eu.akoos.photos.data.localcrypto.SettingsWriteRefusedException]: for a write the code later trusts as stored
 * (the Hidden vault's records, the sign-out markers), whose caller handles the failure.
 */
val Context.settingsDataStoreStrict: DataStore<Preferences>
    get() = (settingsDataStore as? eu.akoos.photos.data.localcrypto.GuardedPreferencesStore)?.strict ?: settingsDataStore

object SettingsKeys {
    val AUTO_SYNC = booleanPreferencesKey("auto_sync")
    val SYNC_WIFI_ONLY = booleanPreferencesKey("sync_wifi_only")

    /** When false, the gallery hides the "On this day" memories carousel. Default true. */
    val SHOW_ON_THIS_DAY = booleanPreferencesKey("show_on_this_day")

    /** How many whole days either side of today's date count as "On this day", 0 to 3. Absent reads as 0:
     *  only the day itself. */
    val ON_THIS_DAY_WINDOW_DAYS = intPreferencesKey("on_this_day_window_days")

    /** When true, a floating month/year label fades in over the Photos timeline while it is
     *  actively scrolling, giving a time reference for the topmost visible photo. Off by default. */
    val SHOW_SCROLL_DATE = booleanPreferencesKey("show_scroll_date")

    /** When true, the Photos timeline is flipped so the oldest photos sit at the top and the
     *  newest at the bottom (scroll up for older). Off by default — the timeline stays newest-first.
     *  Display-only: the shared item sort that also feeds Search and Calendar is untouched. */
    val REVERSE_TIMELINE_ORDER = booleanPreferencesKey("reverse_timeline_order")

    /** When true, the Photos timeline uses a staggered (masonry) grid where each tile keeps its
     *  photo's aspect ratio — portrait photos appear taller. Off by default: the timeline stays on
     *  the fixed square grid. Display-only and limited to the Photos tab. */
    val MOSAIC_GRID = booleanPreferencesKey("mosaic_grid")

    /** When true, the Photos timeline uses an edge-to-edge (seamless) grid: no outer side padding,
     *  square-cornered tiles, and a hair-thin inter-tile gap. Off by default: the timeline keeps the
     *  padded, rounded tiles. Display-only and limited to the Photos tab; applies to both the fixed
     *  and mosaic grids. */
    val SEAMLESS_GRID = booleanPreferencesKey("seamless_grid")

    /** Albums-tab filter default, an AlbumDisplayFilter ordinal (0 = All, 1 = Cloud, 2 = Local).
     *  Absent = 0 (All). Applied when [ALBUMS_REMEMBER_LAST_FILTER] is off. */
    val ALBUMS_DEFAULT_FILTER = intPreferencesKey("albums_default_filter")
    /** When true, the Albums tab opens on the last filter the user picked ([ALBUMS_LAST_FILTER])
     *  instead of [ALBUMS_DEFAULT_FILTER]. Off by default. */
    val ALBUMS_REMEMBER_LAST_FILTER = booleanPreferencesKey("albums_remember_last_filter")
    /** Last Albums-tab filter the user selected, an AlbumDisplayFilter ordinal. Absent = 0 (All).
     *  Restored on entry when [ALBUMS_REMEMBER_LAST_FILTER] is on. */
    val ALBUMS_LAST_FILTER = intPreferencesKey("albums_last_filter")

    /** Albums-grid sort mode, an AlbumSortMode ordinal (0 = Custom, 1 = NameAsc, 2 = LastActivity,
     *  3 = PhotoCount). Absent = LastActivity, which is the order the album cache is read in, so an
     *  install that never picks a mode keeps the grid it already had. */
    val ALBUMS_SORT_MODE = intPreferencesKey("albums_sort_mode")

    /** When false, the Albums grid drops the pinned Collection card from its first cell; the people,
     *  places and On this day behind it stay reachable from Search. Absent = true (shown). A view
     *  preference of the phone rather than of the account, like [ALBUM_GRID_COLUMNS]: it holds in a
     *  guest session and survives a sign-out. */
    val ALBUMS_SHOW_COLLECTION = booleanPreferencesKey("albums_show_collection")

    /** How the Albums tab lays out its albums and device folders, an AlbumsViewMode ordinal
     *  (0 = Grid, 1 = List). Absent = Grid. A view preference of the phone rather than of the
     *  account, like [ALBUMS_SHOW_COLLECTION]: it holds in a guest session and survives a sign-out. */
    val ALBUMS_VIEW_MODE = intPreferencesKey("albums_view_mode")

    /** When true, the People page lays its people out as the Albums tab lays out its albums, by
     *  [ALBUMS_VIEW_MODE] and [ALBUM_GRID_COLUMNS]; when false, by [PEOPLE_VIEW_MODE] and
     *  [PEOPLE_GRID_COLUMNS]. Absent = true. A view preference of the phone, like the Albums ones. */
    val PEOPLE_FOLLOW_ALBUMS = booleanPreferencesKey("people_follow_albums")

    /** The People page's own layout while [PEOPLE_FOLLOW_ALBUMS] is off, an AlbumsViewMode ordinal.
     *  Absent = Grid. */
    val PEOPLE_VIEW_MODE = intPreferencesKey("people_view_mode")

    /** The People page's own cards per row (2, 3 or 4) while [PEOPLE_FOLLOW_ALBUMS] is off. Absent = 2. */
    val PEOPLE_GRID_COLUMNS = intPreferencesKey("people_grid_columns")

    /** How the Calendar is laid out, a CalendarLayout stored value ("month" or "scroll"). Absent =
     *  "month". A view preference of the phone, like the Albums ones; not in the settings sync, as the
     *  desktop keeps its own. */
    val CALENDAR_LAYOUT = stringPreferencesKey("calendar_layout")

    /** Direction the photos inside an album are listed in, an AlbumPhotoSortMode ordinal
     *  (0 = NewestFirst, 1 = OldestFirst). Absent = NewestFirst, the order albums have always
     *  opened on. One global choice every album shares: a per-album key would grow with the
     *  library and rewrite the whole preferences file on each change. */
    val ALBUM_PHOTO_SORT_MODE = intPreferencesKey("album_photo_sort_mode")

    /** Direction the photos inside a device folder are listed in, an AlbumPhotoSortMode ordinal
     *  (0 = NewestFirst, 1 = OldestFirst). Absent = NewestFirst, the order a folder opens on. Its
     *  own key rather than [ALBUM_PHOTO_SORT_MODE]: a folder and an album are browsed for different
     *  reasons, so a direction chosen in one has no claim on the other. The default a folder with no choice of its own follows; a choice made on one folder is kept apart, per folder. */
    val DEVICE_FOLDER_PHOTO_SORT_MODE = intPreferencesKey("device_folder_photo_sort_mode")

    /** Span of dates each header inside an album gathers, an AlbumPhotoGrouping ordinal
     *  (0 = Month, 1 = Day, 2 = Year). Absent = Month, the headers albums have always shown. One
     *  global choice every album shares: a per-album key would grow with the library and rewrite
     *  the whole preferences file on each change. */
    val ALBUM_PHOTO_GROUPING = intPreferencesKey("album_photo_grouping")

    /** Span of dates each header inside a device folder gathers, an AlbumPhotoGrouping ordinal
     *  (0 = Month, 1 = Day, 2 = Year). Absent = Month, the headers a folder has always shown. Its
     *  own key rather than [ALBUM_PHOTO_GROUPING]: a folder and an album are browsed for different
     *  reasons, so a grouping chosen in one has no claim on the other. The default a folder with no choice of its own follows; a choice made on one folder is kept apart, per folder. */
    val DEVICE_FOLDER_PHOTO_GROUPING = intPreferencesKey("device_folder_photo_grouping")

    /** The albums whose photo direction was chosen on that album, entries "ordinal:linkId". Only the
     *  albums that differ from [ALBUM_PHOTO_SORT_MODE] have one. */
    val ALBUM_PHOTO_SORT_OVERRIDES = stringSetPreferencesKey("album_photo_sort_overrides")

    /** The albums whose header span was chosen on that album, entries "ordinal:linkId". */
    val ALBUM_PHOTO_GROUPING_OVERRIDES = stringSetPreferencesKey("album_photo_grouping_overrides")

    /** The device folders whose photo direction was chosen on that folder, entries "ordinal:folderName". */
    val DEVICE_FOLDER_PHOTO_SORT_OVERRIDES = stringSetPreferencesKey("device_folder_photo_sort_overrides")

    /** The device folders whose header span was chosen on that folder, entries "ordinal:folderName". */
    val DEVICE_FOLDER_PHOTO_GROUPING_OVERRIDES = stringSetPreferencesKey("device_folder_photo_grouping_overrides")

    /** The user's own Albums-grid arrangement, a '|'-separated list of album linkIds, read only
     *  when [ALBUMS_SORT_MODE] is Custom. Absent or empty = no arrangement yet, which Custom
     *  resolves as LastActivity. '|' matches [PENDING_ORPHAN_DELETES] and the widget's id lists,
     *  since a Drive linkId is base64 and can end in '=' padding. Holds ids the grid is not
     *  currently showing, so a hidden album, or one taken off the grid with [ALBUMS_GRID_EXCLUDED],
     *  keeps its slot for its return; never pruned against what is on screen. */
    val ALBUMS_CUSTOM_ORDER = stringPreferencesKey("albums_custom_order")

    /**
     * Albums and device folders the user took off the Albums grid, one entry per card: "album:" and
     * a cloud album's linkId, or "folder:" and a device folder's MediaStore bucket display name, the
     * identity every per-folder preference here uses. The prefixes keep the two kinds apart, so a
     * folder named like an album's id never matches it. Read and written through
     * [eu.akoos.photos.presentation.albums.AlbumsGridExclusion].
     *
     * Only the grid reads it, and its Excluded filter lists these entries so each can be put back.
     * Nothing else changes: the files stay where they are, backup and the timeline carry on, and
     * every picker and search still finds the album. Deliberately NOT [HIDDEN_ALBUM_IDS] or
     * [HIDDEN_FOLDER_NAMES], which also take the photos out of every listing and move a folder's
     * photos into the vault.
     *
     * Device-wide rather than per account, like [ALBUMS_SHOW_COLLECTION]: it holds in a guest session
     * and survives a sign-out, and an id of an album the signed-in account does not hold matches no
     * card.
     */
    val ALBUMS_GRID_EXCLUDED = stringSetPreferencesKey("albums_grid_excluded")

    /** When true (default), the viewer + editor will NOT auto-download cloud full-res
     *  blobs on metered networks. Wifi-only is the data-conscious default; users on
     *  unlimited mobile plans can flip it off in Settings → Sync. Does not affect the
     *  thumbnail layer (those are tiny and load freely). */
    val FULLRES_WIFI_ONLY = booleanPreferencesKey("fullres_wifi_only")
    /**
     * Legacy app-lock timeout in minutes. Superseded by [APP_LOCK_TIMEOUT_SECONDS]; kept only so old
     * installs migrate cleanly (read-side: seconds = minutes * 60 when the seconds key is absent).
     */
    val APP_LOCK_TIMEOUT_MINUTES = intPreferencesKey("app_lock_timeout_minutes")
    /**
     * App-lock timeout in seconds: how long the app can be in the background before re-locking on
     * resume. 0 = lock immediately (the default before this option existed). Larger values mean the
     * user can quickly switch to another app and back without re-authenticating.
     * Common picks: 0 (immediate), 5, 10, 30, 60, 300, 600, 900, 3600.
     */
    val APP_LOCK_TIMEOUT_SECONDS = intPreferencesKey("app_lock_timeout_seconds")
    val AUTO_FREE_UP = booleanPreferencesKey("auto_free_up")
    val FREE_UP_INTERVAL = stringPreferencesKey("free_up_interval")
    /**
     * 3-state theme mode: "system" | "light" | "dark". Replaces legacy [DARK_MODE] boolean.
     * If absent, falls back to the boolean DARK_MODE; if both absent, defaults to "system".
     */
    val THEME_MODE = stringPreferencesKey("theme_mode")
    /** Legacy — kept only so old installs migrate cleanly to [THEME_MODE]. */
    val DARK_MODE = booleanPreferencesKey("dark_mode")
    /** One-shot flag for [settleThemeDefault]: set on the first start that knows the "system" default. */
    val THEME_DEFAULT_SETTLED = booleanPreferencesKey("theme_default_settled")
    /**
     * Accent-color palette selection. Independent of [THEME_MODE] — palette only swaps
     * the accent/accent2 tokens, never the light/dark base surfaces. Default value is
     * the historical Proton purple so installs upgrading through this commit see no
     * visual change until they pick a different palette.
     */
    val THEME_PALETTE = stringPreferencesKey("theme_palette")
    /**
     * When true and the app is in dark mode, the base surfaces are forced to true black
     * (#000000) instead of the near-black defaults, saving power on OLED panels. Ignored in
     * light mode. Independent of [THEME_PALETTE] — palette only shifts accent tokens, never the
     * base surfaces. Default false so existing installs keep the near-black dark theme.
     */
    val AMOLED_BLACK = booleanPreferencesKey("amoled_black")

    /** Frosted pills: the menu, the top bar's pills and the photo viewer's blur what is under them. Off by
     *  default, and only offered on Android 12 and newer. */
    val LIQUID_GLASS = booleanPreferencesKey("liquid_glass")

    /** The festive app logo inside the app during a holiday season. Absent means on. */
    val SEASONAL_LOGO = booleanPreferencesKey("seasonal_logo")

    /** When true, the green "backed up" cloud badges are tinted with the palette accent colour instead of
     *  the fixed green. Off by default, so the badges stay green unless the user turns it on. */
    val TINT_CLOUD_WITH_ACCENT = booleanPreferencesKey("tint_cloud_with_accent")

    /** When true, GIFs animate in the timeline, album, and device-folder grids; off shows a still first
     *  frame instead. Off by default so grids stay calm unless the user opts in. */
    val GIF_AUTOPLAY_GRID = booleanPreferencesKey("gif_autoplay_grid")

    /** When true, an album cover that is a GIF animates; off shows a still first frame. Off by default. */
    val GIF_AUTOPLAY_COVERS = booleanPreferencesKey("gif_autoplay_covers")

    /** When true, a long press on the photo in the viewer opens the top-right menu, the one its button
     *  opens, instead of selecting the text on the photo. Off by default, so the long press keeps selecting
     *  text unless the user switches it. */
    val VIEWER_LONG_PRESS_OPENS_MENU = booleanPreferencesKey("viewer_long_press_opens_menu")

    /** true = the classic OpenStreetMap tile map; false (default) = the modern world map. */
    val MAP_STYLE_OSM = booleanPreferencesKey("map_style_osm")

    /** True once the one-time map-style chooser has been answered or dismissed, the first time a map
     *  entry point is opened. Absent/false = the chooser still surfaces on the next map open, so the
     *  choice between the modern world map and the classic tile map is offered at the moment it
     *  matters instead of only living in Settings. */
    val MAP_STYLE_PROMPTED = booleanPreferencesKey("map_style_prompted")
    val LAST_SYNC_MS = longPreferencesKey("last_sync_ms")

    /** Wall-clock millis of the last successful GitHub release check. Used to throttle
     *  the auto-check to once per 24h so the 60 req/hr unauthenticated rate limit
     *  never matters in practice. */
    val UPDATE_LAST_CHECK_MS = longPreferencesKey("update_last_check_ms")

    /** versionName of an update the last fresh check found still available. Persisted so the
     *  avatar update indicator survives a relaunch (the dot stays lit while an update exists),
     *  cleared once a check confirms the app is up to date. Reuses the former dismissed-version
     *  key slot; there is no permanent per-version dismissal anymore. */
    val UPDATE_AVAILABLE_VERSION = stringPreferencesKey("update_dismissed_version")

    /** When false, the periodic background release check is cancelled and no update notification
     *  is posted. Absent = on: an app that is rarely opened is exactly the one that needs to be
     *  told about a new version. The manual Settings check is unaffected either way. */
    val UPDATE_BACKGROUND_CHECK = booleanPreferencesKey("update_background_check")

    /** versionName the update notification has already been posted for. The background check keeps
     *  finding the same release every period, so this is what keeps one announcement from becoming
     *  a recurring one. Cleared once a check confirms the app is up to date. */
    val UPDATE_NOTIFIED_VERSION = stringPreferencesKey("update_notified_version")

    /** versionName of an APK the background check has already downloaded, alongside
     *  [UPDATE_STAGED_FILE] holding where it sits. Persisted because the download happens with the
     *  app closed, so the in-memory handle the update prompt normally holds is long gone by the
     *  time the user opens the app. Both are cleared once the archive is installed, superseded or
     *  found missing. */
    val UPDATE_STAGED_VERSION = stringPreferencesKey("update_staged_version")
    val UPDATE_STAGED_FILE = stringPreferencesKey("update_staged_file")

    /** User's custom order for the timeline category rail, a CSV of GalleryFilter enum names.
     *  Absent = the default Drive-web order. Reordered by long-pressing a chip and dragging. */
    val CATEGORY_RAIL_ORDER = stringPreferencesKey("category_rail_order")

    /** GalleryFilter enum names the user has hidden from the timeline category rail, toggled with
     *  the eye button on the Timeline filter screen. Absent / empty = every category shows. */
    val CATEGORY_RAIL_HIDDEN = stringSetPreferencesKey("category_rail_hidden")

    /** User's order for the shortcut tiles on the Albums tab, a CSV of LibraryTile enum names. Absent =
     *  the default order. */
    val ALBUMS_TILE_ORDER = stringPreferencesKey("albums_tile_order")

    /** LibraryTile enum names the user has hidden from the Albums tab's shortcut row. Absent / empty =
     *  every tile shows. */
    val ALBUMS_TILE_HIDDEN = stringSetPreferencesKey("albums_tile_hidden")

    val LANGUAGE = stringPreferencesKey("language")

    /** How the time of day is written: [eu.akoos.photos.presentation.util.ClockFormat] key `auto`, `24h` or
     *  `12h`. Absent = auto, the phone's own 12 or 24 hour setting. Independent of [LANGUAGE]. */
    val CLOCK_FORMAT = stringPreferencesKey("clock_format")

    /** Which top-level gallery tab opens on app start: 0 = Photos, 1 = Albums, 2 = Shared.
     *  Default 0 keeps the historical Photos-first behaviour. Applied once per cold start;
     *  manual tab swipes within a session are not written back here. */
    val LANDING_TAB = intPreferencesKey("landing_tab")

    /** Photo grid: fixed default columns per row. Drives the album / device-folder / hidden grids,
     *  and the timeline's opening zoom when [GRID_REMEMBER_LAST] is off. */
    val GRID_DEFAULT_COLUMNS = intPreferencesKey("grid_default_columns")
    /** When true, the timeline opens at the last pinched zoom level instead of [GRID_DEFAULT_COLUMNS]. */
    val GRID_REMEMBER_LAST = booleanPreferencesKey("grid_remember_last")
    /** Last pinched timeline zoom level index; restored on launch when [GRID_REMEMBER_LAST] is on. */
    val GRID_LAST_LEVEL = intPreferencesKey("grid_last_level")
    /** Albums tab: how many album/folder COVERS sit per row (default 2). Distinct from
     *  [GRID_DEFAULT_COLUMNS], which is the PHOTO density inside an album / folder / hidden. */
    val ALBUM_GRID_COLUMNS = intPreferencesKey("album_grid_columns")

    /** When on, tapping a different bottom tab keeps that page where it was last scrolled; only
     *  re-tapping the already-active tab returns it to the top. Off by default, so any tab tap
     *  resets that tab to the top as before. */
    val KEEP_SCROLL_ON_TAB_SWITCH = booleanPreferencesKey("keep_scroll_on_tab_switch")

    /** Folders selected for backup. null (key absent) = back up nothing (first-run default). */
    val SYNC_FOLDER_NAMES = stringSetPreferencesKey("sync_folder_names")

    /**
     * When true, the reconcile + upload pipeline ignores [SYNC_FOLDER_NAMES] entirely and
     * backs up EVERY MediaStore image / video the device has — matching the "back up
     * everything" mode of Google Photos / iCloud Photos. Users who don't want to think
     * about per-folder selection toggle this on once and forget. Default: false (the
     * existing folder-picker model stays the opt-in default so nothing changes for
     * users who already configured folders).
     */
    val BACKUP_EVERYTHING = booleanPreferencesKey("backup_everything")

    /**
     * Bucket names the user has carved out of [BACKUP_EVERYTHING]. When backup-everything
     * is ON, reconcile drops any local item whose bucket appears here — useful for
     * keeping Screenshots / Movies / WhatsApp-Status out of Drive without abandoning the
     * "everything else" guarantee. Empty set (or key absent) = back up everything,
     * no exclusions. Ignored entirely when [BACKUP_EVERYTHING] is OFF — the per-folder
     * picker is its own model.
     *
     * NOTE: matches MediaStore bucket display names, which can collide across paths
     * (two "Movies" folders on different mount points both get excluded). This is the
     * same limitation [SYNC_FOLDER_NAMES] has — disambiguating would mean tracking
     * BUCKET_ID, which loses meaning across device factory resets.
     */
    val EXCLUDED_FOLDER_NAMES = stringSetPreferencesKey("excluded_folder_names")

    /**
     * hiddenUri → cloudFileId mapping persisted as a set of "hiddenUri|cloudFileId"
     * strings (DataStore lacks a native Map type). Read at unhide time so the restored
     * MediaStore entry can inherit the original cloud linkId on its new SyncState row,
     * letting reconcile pair them via byId on the next pass instead of treating the
     * restored file as a fresh upload candidate. Without this mapping, a Synced photo
     * that round-trips through Hidden silently gets re-uploaded as a new Drive entry —
     * a visible duplicate in Drive.
     */
    val HIDDEN_URI_CLOUD_ID_MAP = stringSetPreferencesKey("hidden_uri_cloud_id_map")

    /**
     * hiddenUri → source-folder mapping persisted as a set of "hiddenUri|folderName"
     * strings (same flatten as [HIDDEN_URI_CLOUD_ID_MAP], since DataStore lacks a Map).
     * Captured at hide time from the source file's MediaStore RELATIVE_PATH (or its bucket
     * name as a fallback). Read at unhide so the restored MediaStore entry lands back in the
     * folder it came from instead of the Pictures/Movies root. The entry is removed after a
     * successful restore. Absent for items hidden before this map existed — those keep the
     * Pictures/Movies-root default.
     */
    val HIDDEN_URI_SOURCE_FOLDER_MAP = stringSetPreferencesKey("hidden_uri_source_folder_map")

    /**
     * hiddenUri → original-display-name mapping persisted as a set of "hiddenUri|originalName"
     * strings (same flatten as [HIDDEN_URI_SOURCE_FOLDER_MAP]). Captured at hide time from the
     * source item's display name and read at unhide so the restored MediaStore entry keeps its
     * original filename instead of a generated one. The entry is removed after a successful
     * restore. Absent for items hidden before this map existed.
     */
    val HIDDEN_URI_ORIGINAL_NAME_MAP = stringSetPreferencesKey("hidden_uri_original_name_map")

    /** The optional vault password, encrypted under a key that never leaves the Android Keystore (see
     *  VaultPasswordStore). Absent when no password is set. Machine-level: it survives a sign-out. */
    val VAULT_PASSWORD_BLOB = stringPreferencesKey("vault_password_blob")

    /** User ids whose sign-out cleanup started and has not finished, so the next launch can finish it
     *  (see SignOutCleanup.replayPlan). Machine-level: never part of the account-scoped wipe. */
    val SIGN_OUT_CLEANUP_PENDING = stringSetPreferencesKey("sign_out_cleanup_pending")

    /**
     * hiddenUri → everything else the hidden photo owned that is keyed by its device uri, as a set of
     * "hiddenUri|sourceUri|favourite|userTags|coverFolder|albums" strings (same flatten as the maps
     * above, one entry per hidden photo that has anything to carry).
     *
     * A hide changes the photo's uri twice — content:// to file:// and on to a fresh content:// — so
     * every store keyed by that uri loses the photo unless the hide copies the answer forward. The
     * favourite heart, the categories the user chose, the folder cover they pinned and the albums the
     * photo is queued to join are all such answers, and none of them can be worked out again from the
     * bytes. Written before the original is deleted and read back onto the restored uri, so a round
     * trip through the vault leaves the photo exactly as it went in. Encoded and decoded through
     * [eu.akoos.photos.data.hidden.HiddenVaultCarry].
     */
    val HIDDEN_URI_CARRIED_MAP = stringSetPreferencesKey("hidden_uri_carried_map")

    /**
     * Hides that have copied their bytes into the vault but not yet had their MediaStore original
     * removed, as a set of "hiddenUri|sourceUri" strings (same flatten as the maps above).
     *
     * Written BEFORE the delete and cleared right after it, so the window a process death can land in
     * always leaves a record of what was being moved. Kept apart from [HIDDEN_PHOTO_URIS] so an entry
     * that has not confirmed yet cannot read as an ordinary hidden photo. The source uri is the whole
     * payload: it is what tells a later reconciliation whether the delete ever happened.
     */
    val HIDDEN_PENDING_HIDES = stringSetPreferencesKey("hidden_pending_hides")

    /**
     * When each journalled hide asked for its original to be deleted, as "hiddenUri|epochMs" strings.
     *
     * The system delete prompt outlives the screen and even the process that opened it, and tapping
     * Allow later still removes the original. While a prompt may still be answered, a vault copy whose
     * original is still on the device is kept: dropping it then would leave the photo nowhere.
     */
    val HIDDEN_DELETE_REQUESTS = stringSetPreferencesKey("hidden_delete_requests")

    /**
     * Accounts whose sign-out from Settings started and has not reached the end, where the account is
     * disabled. Written before the first step, so a process that dies part way leaves the next launch the
     * work of finishing it (see [eu.akoos.photos.util.SignOutCleanup.userSignOutReplayPlan]).
     */
    val USER_SIGN_OUT_PENDING = stringSetPreferencesKey("user_sign_out_pending")

    /**
     * Vault uris whose file was changed in place (an edit, an EXIF write) after it was hidden. A Drive
     * copy recorded for one of them holds only the version before the change, so a sign-out treats the
     * file as the only copy of what it now holds.
     */
    val HIDDEN_URI_EDITED = stringSetPreferencesKey("hidden_uri_edited")

    /**
     * mediaUri → capture-date-ms mapping for files whose MediaStore DATE_TAKEN is missing or
     * wrong, stored as a set of "mediaUri|captureMs" strings (DataStore lacks a Map).
     * MediaStore only derives DATE_TAKEN from the embedded date for JPEG/HEIF images (and video
     * mvhd); for a PNG/WebP/GIF download it refuses the column, leaving DATE_TAKEN = 0, so the
     * file would read as its download date once its cloud twin is gone. The download writes the
     * real capture date here when the read-back shows the column did not stick, and the local
     * media scan reports an entry ahead of the column, so a downloaded PNG keeps its true date
     * even after its cloud copy is deleted. Entries for files no longer present are pruned
     * during the scan, so the map stays bounded.
     */
    // The download wording is kept for continuity with the entries already stored on devices.
    val DOWNLOAD_DATE_OVERRIDES = stringSetPreferencesKey("download_date_overrides")

    /**
     * folderName → cover-uri mapping for device folders whose cover the user pinned, stored as a set
     * of "folderName|coverUri" strings (same flatten as [HIDDEN_URI_SOURCE_FOLDER_MAP]). The key is
     * the MediaStore bucket display name, matching every other per-folder preference here. A folder
     * with no entry, or one whose pinned photo is not among its current items, falls back to its
     * newest photo. Entries are read and written through [eu.akoos.photos.util.FolderCoverMap], and
     * pruned during the local media scan once it proves the pinned file is gone.
     */
    val FOLDER_COVER_URI_MAP = stringSetPreferencesKey("folder_cover_uri_map")

    /**
     * User-declared local folder names that aren't backed by an existing MediaStore bucket yet.
     * Shown in Backup Folders so the user can pre-tick a folder and have future photos in it
     * sync automatically. Cleaned up when the same name appears as a populated bucket.
     */
    val MANUAL_LOCAL_FOLDER_NAMES = stringSetPreferencesKey("manual_local_folder_names")

    /**
     * Persists bucket-name → Drive-album-linkId mappings across sessions to prevent
     * duplicate album creation when name decryption fails on a subsequent run.
     * Each entry is "bucketName=albumLinkId". No userId prefix — one Drive account per app.
     */
    val ALBUM_BUCKET_MAP = stringSetPreferencesKey("album_bucket_map")

    /**
     * Local-only photos the user added to a cloud album before they finished backing up.
     * Each entry is "localUri=albumLinkId" (same key=value flatten as [ALBUM_BUCKET_MAP]).
     * The upload pipeline reads this after a successful upload and joins the freshly-uploaded
     * cloud file to the queued album linkId(s), then removes the entry. A drain at the start of
     * each upload pass also covers photos that already finished uploading before their album-add
     * succeeded, so the add is eventually consistent across restarts and partial failures.
     * No userId prefix — one Drive account per app.
     */
    val PENDING_ALBUM_ADDS = stringSetPreferencesKey("pending_album_adds")

    /**
     * Sentinel album-linkId used in a [PENDING_ALBUM_ADDS] entry ("localUri=<sentinel>") that
     * means "force this local-only photo to upload, but it joins no album". It reuses the same
     * forced-upload bypass as a real album-add (the upload pipeline treats any URI present in
     * PENDING_ALBUM_ADDS as forced, so it backs up even from a folder outside the backup
     * selection), while the upload pipeline recognises this value and skips the album-join step,
     * just removing the entry once the photo is backed up. A real Drive album linkId never
     * collides with this value.
     */
    const val PENDING_ALBUM_ADD_NO_ALBUM = "__force_upload_no_album__"

    /**
     * How many upload passes a queued add to an album shared with this user has missed, one
     * "count|albumLinkId|localUri" entry per queued pair. Such an add is a copy under a new link id,
     * so the album's children cannot confirm it the way they confirm an add to an owned album; the
     * pair is let go after a bounded number of misses instead of being retried on every pass.
     */
    val FOREIGN_ALBUM_JOIN_MISSES = stringSetPreferencesKey("foreign_album_join_misses")

    /**
     * Folder names the user opted in to mirror as Drive albums. When a photo is uploaded
     * from a device bucket whose name is in this set, the upload pipeline also creates
     * (or reuses) a matching Drive album and adds the photo. Names not in this set never
     * trigger album creation, even if matching Drive albums already exist — the photo
     * still uploads to the user's stream, it just doesn't land in a bucket-name album.
     *
     * Can include forward-declared names (e.g. "Trip 2026") that don't exist on the
     * device yet; when a photo with that bucket name eventually arrives, the mirror
     * kicks in.
     *
     * Independent of [SYNC_FOLDER_NAMES] / [EXCLUDED_FOLDER_NAMES] (which control which
     * photos upload at all). A folder can be both backed up AND mirror as an album, OR
     * backed up but NOT mirrored.
     */
    val ALBUM_OPT_IN_FOLDER_NAMES = stringSetPreferencesKey("album_opt_in_folder_names")

    /** Folders the user switched the album off for while "Back up everything" makes every folder one; see [AlbumMirrorFolders]. */
    val ALBUM_OPT_OUT_FOLDER_NAMES = stringSetPreferencesKey("album_opt_out_folder_names")

    /** Set when "Back up everything" is turned on (or picked in the setup): every folder becomes a Drive album unless switched off. Absent on an install that already had it on. */
    val ALBUM_ALL_BY_DEFAULT = booleanPreferencesKey("album_all_by_default")

    /**
     * One-shot migration flag. False on first launch after the opt-in feature ships;
     * the migration in `App.kt` seeds [ALBUM_OPT_IN_FOLDER_NAMES] from [ALBUM_BUCKET_MAP]
     * keys (existing users keep mirroring the folders that already have Drive albums),
     * then flips this to true so the migration never re-runs.
     */
    val ALBUM_OPT_IN_MIGRATED = booleanPreferencesKey("album_opt_in_migrated")

    /**
     * One-shot flag guarding the DataStore → DB import of the legacy [PENDING_ALBUM_ADDS] set into
     * the explicit upload queue (sync_state.queued + the upload_album_target table). Set true only
     * after every DB row is written AND the [PENDING_ALBUM_ADDS] key is removed, so a kill mid-import
     * re-runs cleanly (the DB writes are idempotent). Flipped by
     * [eu.akoos.photos.data.upload.PendingAlbumAddsImporter].
     */
    val PENDING_ALBUM_ADDS_MIGRATED = booleanPreferencesKey("pending_album_adds_migrated")

    fun eventAnchorKey(userId: String, volumeId: String) =
        stringPreferencesKey("event_anchor_${userId}_$volumeId")

    /** Resume cursor for the full photo-stream listing walk: the PreviousPageLastLinkID to send
     *  on the next page fetch. Persisted after every page so an interrupted walk (a page that
     *  throws partway through a large library) continues from where it stopped on the next run
     *  instead of restarting from the newest photo each time. Cleared once the walk reaches the
     *  final page. */
    fun photoListingCursorKey(userId: String, volumeId: String) =
        stringPreferencesKey("photo_listing_cursor_${userId}_$volumeId")

    /** True once the photo-stream listing has been walked end to end AND every detail batch landed,
     *  i.e. the DB holds the whole library in full. Decides whether the next walk starts fresh or
     *  resumes the saved cursor, and whether the missing-anchor account polls its newest page. Reset
     *  to false at the start of a walk and left false on any page or batch failure so the next run
     *  keeps walking older photos. The event anchor is gated separately and more loosely, on the
     *  listing alone — see `PhotoStreamService.lastFullRefreshComplete`. */
    fun photoListingCompleteKey(userId: String, volumeId: String) =
        booleanPreferencesKey("photo_listing_complete_${userId}_$volumeId")

    /** Sticky companion to [photoListingCompleteKey]. Set true the first time the full listing walk
     *  finishes cleanly and NOT reset at the start of later walks (only cleared on sign-out), so the
     *  upload path can tell "the whole cloud library has been listed at least once" from "a refresh
     *  is mid-walk". The bulk upload waits on this after a reinstall so photos already on Drive —
     *  whose listing rows haven't been re-fetched yet — aren't re-uploaded as duplicates. */
    /** The app version code the one-off display pair repair last started in, see
     *  [eu.akoos.photos.worker.DisplayPairRepairWorker]. */
    val PAIR_REPAIR_RAN_FOR_VERSION = intPreferencesKey("display_pair_repair_ran_for_version")

    fun photoListingEverCompleteKey(userId: String, volumeId: String) =
        booleanPreferencesKey("photo_listing_ever_complete_${userId}_$volumeId")

    /** Set true once a reconcile pass has run with the cloud listing already complete, so its
     *  content-hash pairing had the full cloud set to match locals against. The bulk upload waits on
     *  this in addition to [photoListingEverCompleteKey]: the moment the listing finishes the
     *  ever-complete flag opens, but unpaired LOCAL_ONLY rows must not drain until a post-completion
     *  reconcile has actually paired them, otherwise photos already on Drive re-upload as duplicates.
     *  A stale value surviving sign-out is harmless: the listing-complete gate is cleared on sign-out,
     *  so the next login still defers the upload until a fresh reconcile re-flips this. */
    fun pairingSettledKey(userId: String) =
        booleanPreferencesKey("pairing_settled_$userId")

    /** When a reconcile pass last completed against a fully-listed cloud library, as epoch millis.
     *  Written at the end of the pass under the same condition as [pairingSettledKey], so a run that
     *  threw, or one that only ever saw a half-walked listing, leaves it alone.
     *
     *  It answers one question for the automatic free-up sweep: how old is the picture of the cloud
     *  that `sync_state` was last checked against. The sweep deletes the device copy of a SYNCED
     *  photo, and the only thing standing between that and deleting a last copy is reconcile having
     *  recently demoted photos whose cloud twin is gone. Backup off cancels the background sync
     *  entirely, so an unopened app can leave that check unrun indefinitely while the hourly sweep
     *  keeps running; this timestamp is what lets the sweep notice and stand down.
     *
     *  What it does NOT prove is that the cloud listing itself was re-fetched in the same pass, only
     *  that it had been fully walked. That is acceptable here because every caller that reconciles
     *  refreshes first, and the case being defended against is nothing running at all. */
    fun cloudVerifiedAtKey(userId: String) =
        longPreferencesKey("cloud_verified_at_$userId")

    /** Drive link ids whose copy holds fewer bytes than the device file it came from
     *  ([eu.akoos.photos.domain.repository.ShortCloudCopyStore]). */
    val SHORT_CLOUD_COPY_IDS = stringSetPreferencesKey("short_cloud_copy_ids")

    /** Drive link ids of photo editor copies whose shortness cannot be told: kept on the device for good. */
    val UNVERIFIABLE_CLOUD_COPY_IDS = stringSetPreferencesKey("unverifiable_cloud_copy_ids")

    /** `linkId|deviceUri` for each short Drive copy whose device file is queued to be backed up again; the
     *  short copy goes to Drive's trash once the whole one is up. */
    val SHORT_CLOUD_COPY_REPLACEMENTS = stringSetPreferencesKey("short_cloud_copy_replacements")

    /** Device uris taken off the pending delete queue because their Drive copy was short; deleted after
     *  their whole backup, as delete-after-backup asked. */
    val DELETE_AFTER_WHOLE_BACKUP_URIS = stringSetPreferencesKey("delete_after_whole_backup_uris")

    /** `linkId|sha1|deviceUri` for each Drive copy a changed device file goes up to replace. */
    val CHANGED_COPY_REPLACES = stringSetPreferencesKey("changed_copy_replaces")

    /** When this account first looked for device files changed in place; only changes after it replace. */
    val CHANGED_COPY_BASELINE_MS = longPreferencesKey("changed_copy_baseline_ms")

    /** Whether the one-time look for the photo editor's short Drive copies ran for this account. Until it
     *  has, free-up checks each such copy itself. */
    fun editorCopiesCheckedKey(userId: String) =
        booleanPreferencesKey("editor_copies_checked_$userId")

    /** When that look first ran for this account, as epoch millis; only copies backed up before it count. */
    fun editorCopiesCheckStartedKey(userId: String) =
        longPreferencesKey("editor_copies_check_started_$userId")

    /** Notification preferences. Producers read these before posting; the Notifications settings
     *  screen toggles them. NOTIFY_ALBUM_DOWNLOAD and NOTIFY_DELETE_REMINDER are opt-OUTS: absent =
     *  true (shown). NOTIFY_BACKUP_STATUS is the opposite, an opt-IN: absent = false (hidden), since
     *  it also controls whether the persistent background-sync service runs at all (it cannot be
     *  foreground without a notification) and backup runs without it either way. */
    val NOTIFY_BACKUP_STATUS = booleanPreferencesKey("notify_backup_status")
    val NOTIFY_ALBUM_DOWNLOAD = booleanPreferencesKey("notify_album_download")
    val NOTIFY_DELETE_REMINDER = booleanPreferencesKey("notify_delete_reminder")

    /** The disguise icons turn off the share sheet entry and the external picker entry while they are
     *  active. An opt-out: absent = on. DISGUISE_SAVED_PICKER holds the picker's own state from before
     *  that, only while the entries are off, so leaving the disguise restores it. */
    val DISGUISE_CUTS_ENTRIES = booleanPreferencesKey("disguise_cuts_entries")
    val DISGUISE_SAVED_PICKER = booleanPreferencesKey("disguise_saved_picker")

    // Metadata stripping — which fields to strip when uploading photos
    val STRIP_GPS = booleanPreferencesKey("strip_gps")
    val STRIP_CAMERA_INFO = booleanPreferencesKey("strip_camera_info")
    val STRIP_TIMESTAMP = booleanPreferencesKey("strip_timestamp")
    val STRIP_SOFTWARE_INFO = booleanPreferencesKey("strip_software_info")
    val STRIP_ON_UPLOAD = booleanPreferencesKey("strip_on_upload")

    // Metadata stripping — which fields to strip from the shared copy when sharing. A separate,
    // independent config from the upload keys above so the two never influence each other; the
    // per-field defaults mirror the upload equivalents (authorship follows software there).
    val STRIP_ON_SHARE = booleanPreferencesKey("strip_on_share")
    val STRIP_SHARE_GPS = booleanPreferencesKey("strip_share_gps")
    val STRIP_SHARE_CAMERA_INFO = booleanPreferencesKey("strip_share_camera_info")
    val STRIP_SHARE_TIMESTAMP = booleanPreferencesKey("strip_share_timestamp")
    val STRIP_SHARE_SOFTWARE_INFO = booleanPreferencesKey("strip_share_software_info")
    val STRIP_SHARE_AUTHORSHIP = booleanPreferencesKey("strip_share_authorship")
    /** When true, the upload pipeline re-encodes each photo to a lighter JPEG before sending it to
     *  Drive, trading some image quality for a smaller cloud footprint. The on-device original is
     *  never touched. Off by default. The [COMPRESS_UPLOAD_TIER] ordinal picks how aggressive the
     *  re-encode is. */
    val COMPRESS_ON_UPLOAD = booleanPreferencesKey("compress_on_upload")
    /** When true, the upload pipeline transcodes each video to a smaller copy before sending it to
     *  Drive, trading some quality for a smaller cloud footprint. Separate opt-in from
     *  [COMPRESS_ON_UPLOAD]; its quality tier is [COMPRESS_UPLOAD_TIER_VIDEO]. The on-device original
     *  is never touched. Off by default. */
    val COMPRESS_VIDEO_ON_UPLOAD = booleanPreferencesKey("compress_video_on_upload")
    /** When true, an Ultra HDR photo is compressed like any other and loses its HDR rendition; when
     *  false it uploads whole so the gain map survives. Only read while [COMPRESS_ON_UPLOAD] is on.
     *  Off by default. */
    val COMPRESS_HDR_PHOTOS = booleanPreferencesKey("compress_hdr_photos")
    /** Ordinal of the PHOTO compression tier, mapping to an [eu.akoos.photos.domain.entity.UploadCompressionTier]
     *  value. Absent = the Balanced default. Consulted by the photo ([COMPRESS_ON_UPLOAD]) path; the
     *  video path reads its own [COMPRESS_UPLOAD_TIER_VIDEO]. */
    val COMPRESS_UPLOAD_TIER = intPreferencesKey("compress_upload_tier")
    /** Ordinal of the VIDEO compression tier, the video-only counterpart of [COMPRESS_UPLOAD_TIER]
     *  (#108). Absent = the Balanced default. Consulted only by the video ([COMPRESS_VIDEO_ON_UPLOAD])
     *  path. */
    val COMPRESS_UPLOAD_TIER_VIDEO = intPreferencesKey("compress_upload_tier_video")
    /** One-shot migration flag for the photo/video tier split (#108). While unset, the migration in
     *  `App.kt` seeds [COMPRESS_UPLOAD_TIER_VIDEO] from the old shared [COMPRESS_UPLOAD_TIER] so an
     *  upgrading install keeps its level on both paths, then flips this true so the seed never
     *  re-runs. */
    val COMPRESS_TIER_SPLIT_MIGRATED = booleanPreferencesKey("compress_tier_split_migrated")
    /** Video compression codec, a [eu.akoos.photos.domain.entity.compression.VideoCodecChoice] key. */
    val COMPRESS_VIDEO_CODEC = stringPreferencesKey("compress_video_codec")
    /** One-shot flag for the video codec migration in `App.kt`. */
    val COMPRESS_CODEC_MIGRATED = booleanPreferencesKey("compress_codec_migrated")
    /** When true, "strip on upload" also wipes the on-device original (with MANAGE_MEDIA), so the
     *  backed-up copy and the local file stay byte-identical and pair by content hash. */
    val MIRROR_STRIP_TO_LOCAL = booleanPreferencesKey("mirror_strip_to_local")
    /** When true, "compress on upload" also replaces the on-device original with the lighter
     *  re-encode (with all-files access), so the backed-up copy and the local file stay identical.
     *  The full-quality original is overwritten. */
    val MIRROR_COMPRESS_TO_LOCAL = booleanPreferencesKey("mirror_compress_to_local")
    /** When true, the upload pipeline derives a new filename from the source's capture
     *  timestamp before sending bytes to Drive — e.g. `IMG_2841.jpg` → `2026-05-29_14-32-08.jpg`.
     *  Cloud-side `displayName` reflects the new name; the on-device file is untouched.
     *  Useful for users who want a consistent, sortable naming scheme on Drive Web
     *  regardless of which camera app captured the file. */
    val RENAME_TO_CAPTURE_DATE = booleanPreferencesKey("rename_to_capture_date")
    /** When true, the upload pipeline deletes the original MediaStore file as soon as
     *  Drive has the upload (SyncState marked SYNCED). Off by default — most users want
     *  the local copy to remain until Auto-free-up reclaims it on the next pass. Users
     *  who treat Drive as the primary store flip this on. Foreign-owned files on
     *  Android 11+ may refuse the delete without RecoverableSecurityException consent;
     *  the local copy then survives until the OS Manage-Media flow grants broader access. */
    val DELETE_LOCAL_AFTER_BACKUP = booleanPreferencesKey("delete_local_after_backup")

    /**
     * MediaStore URIs that the upload worker wanted to delete after a successful backup
     * but could not — typically Android 11+ foreign owned items where the worker has no
     * Activity to drive `MediaStore.createDeleteRequest` consent. The next time the
     * user is in the foreground we drain this set through a batched delete request so
     * the device file actually goes away instead of silently surviving. Capped at
     * [PENDING_DELETE_URIS_MAX] so a queue the user never consents to can't grow without bound.
     */
    val PENDING_DELETE_URIS = stringSetPreferencesKey("pending_delete_uris")

    /** Ceiling on [PENDING_DELETE_URIS] so a consent the user never grants can't grow the set
     *  unbounded. Once reached, the longest-waiting entries are dropped rather than queued on. */
    const val PENDING_DELETE_URIS_MAX = 200

    /**
     * Device copies free-up kept because nothing could tell whether they still hold what was backed up,
     * each as "size|modified|uri" with the stamp its file had then, so the free-up list leaves them out
     * until the file changes. See [eu.akoos.photos.data.preferences.FreeUpUncheckedStoreImpl].
     */
    val FREE_UP_UNCHECKED = stringSetPreferencesKey("free_up_unchecked")

    /**
     * Just-created but uncommitted Drive file nodes whose best-effort cleanup delete failed at the
     * time of a non-retryable upload failure. Each entry is "shareId|linkId" (the two ids the
     * share-scoped delete_multiple endpoint needs; '|' separator since a Drive linkId is base64 and
     * can end in '=' padding). The next upload pass drains this set and retries the delete for each,
     * removing an entry once the server confirms it, so a failed cleanup never leaves an invisible
     * orphan node wasting the user's Drive quota. Capped at [PENDING_ORPHAN_DELETES_MAX] so a
     * persistent failure can't grow it without bound.
     */
    val PENDING_ORPHAN_DELETES = stringSetPreferencesKey("pending_orphan_deletes")

    /** Ceiling on [PENDING_ORPHAN_DELETES] so a persistent delete failure can't grow the set
     *  unbounded. Once reached, further failed cleanups are dropped rather than queued. */
    const val PENDING_ORPHAN_DELETES_MAX = 200

    // Hidden album — stores URIs of photos hidden from main gallery
    val HIDDEN_PHOTO_URIS = stringSetPreferencesKey("hidden_photo_uris")

    /** True once the user dismissed the "densest layout may slow scrolling" heads-up with
     *  "Don't show again". Absent/false = the one-time notice still appears the first time the
     *  timeline is zoomed out to the densest grid in a session. */
    val DENSE_GRID_WARNING_DISMISSED = booleanPreferencesKey("dense_grid_warning_dismissed")

    // App lock — biometric/device credential lock for the entire app
    val APP_LOCK_ENABLED = booleanPreferencesKey("app_lock_enabled")

    val MANAGE_MEDIA_PROMPTED = booleanPreferencesKey("manage_media_prompted")

    /** Set once the post-notifications permission has been auto-requested, so the gallery asks at
     *  most once per install instead of re-firing (and re-showing the "notifications off" snackbar)
     *  on every return to the grid. */
    val NOTIFICATION_PERMISSION_ASKED = booleanPreferencesKey("notification_permission_asked")

    /**
     * Set to true the moment the user finishes the post login onboarding wizard
     * (welcome → backup mode → privacy → notifications → photo access → manage
     * media → done). NavGraph reads this after authentication and routes back
     * to the wizard if it's false so the user can never accidentally land on an
     * empty Gallery without the explanation step. Persists per install — a sign
     * out / sign back in by the same user does NOT replay the wizard.
     */
    val ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")

    /** True once the user chose to use the app without signing in to a Proton account (local-only
     *  mode): the gallery shows the device's own photos and the sign-in step is skipped. Absent
     *  reads as false, so a fresh install still starts on the normal sign-in flow. Persists per
     *  install; signing in later clears it. */
    val CONTINUE_WITHOUT_ACCOUNT = booleanPreferencesKey("continue_without_account")

    /**
     * Highest BuildConfig.VERSION_CODE for which the one-time "What's new" screen has
     * already been shown. Default 0 (absent), so a fresh install or any upgrade whose
     * versionCode is higher than the stored value surfaces the screen once, on the first
     * Gallery entry. Written to the current versionCode on any exit from that screen
     * (the Got-it button, a feature Open button, or back), so it never reappears until
     * the next versioned release raises the code again.
     */
    val WHATS_NEW_SEEN_VERSION = intPreferencesKey("whats_new_seen_version")

    /** True once the one-time 2.5.0 thank-you popup has been shown and dismissed. Absent reads as
     *  false, so the popup surfaces once on the first launch of the 2.5.0 stable build. Device-wide
     *  (not account-scoped): it is never cleared on sign-out. */
    val THANKS_2_5_0_SEEN = booleanPreferencesKey("thanks_2_5_0_seen")

    /** True once the user has added a label for the first time. Until then the details panel's
     *  Labels section says where labels are kept. Device-wide, so a sign-out does not bring it back. */
    val LABELS_NOTE_SEEN = booleanPreferencesKey("labels_note_seen")

    /** Off switch for the news feed. Absent reads as on. When off, the feed is not fetched and the
     *  unread dot never shows, so a user who does not want it pays nothing for it. */
    val NEWS_ENABLED = booleanPreferencesKey("news_enabled")

    /** The [id]s of the news entries the user has already seen. Opening the news screen sets this to
     *  exactly the entries in the current feed, so it stays bounded and only a genuinely new id
     *  counts as unread. Kept by id, not by count, so editing an entry never re-alerts. */
    val NEWS_READ_IDS = stringSetPreferencesKey("news_read_ids")

    /** The last feed fetched, stored raw so the news screen and the unread dot both read from the
     *  same cache the moment the app opens, with no network wait, and still work offline. */
    val NEWS_CACHE_JSON = stringPreferencesKey("news_cache_json")

    /** Privacy opt-in: when true, wipe the full-res blob cache every time the app
     *  process is backgrounded. Off by default — most users prefer the 30-min TTL
     *  + offline grace behaviour. Security-conscious users who want zero on-disk
     *  traces of viewed cloud photos can flip this on. Does NOT touch the encrypted
     *  Drive backups on Proton's side, only the local viewing cache. */
    val CLEAR_CACHE_ON_APP_CLOSE = booleanPreferencesKey("clear_cache_on_app_close")

    /** Opt-in: when true, a foreground watcher shows a quick-action bar over a freshly taken
     *  screenshot (edit, share, upload to Drive, make a link). Off by default; needs the
     *  draw-over-other-apps permission. */
    val SCREENSHOT_OVERLAY_ENABLED = booleanPreferencesKey("screenshot_overlay_enabled")

    /** When true, the Photos timeline hides every cloud photo whose linkId appears
     *  in the album-photo-membership table. The user treats the main feed as an
     *  "unfiled" inbox: once a photo is sorted into an album it disappears from
     *  the timeline. Off by default so existing users see no change. The Albums
     *  and Shared tabs are untouched — only the Photos tab honours this filter. */
    val HIDE_PHOTOS_IN_ALBUMS = booleanPreferencesKey("hide_photos_in_albums")

    /**
     * Bucket display names the user has chosen to keep OUT of the main Photos timeline.
     * Purely a display filter — items in these folders stay on the device, remain
     * browsable, and keep backing up exactly as before; they're just dropped from every
     * timeline tab. Empty set (or key absent) = show everything (the default).
     *
     * Independent of [SYNC_FOLDER_NAMES] / [EXCLUDED_FOLDER_NAMES] / [BACKUP_EVERYTHING],
     * which decide what gets uploaded. Matches MediaStore bucket display names with the
     * same cross-path collision caveat as [EXCLUDED_FOLDER_NAMES].
     */
    val TIMELINE_EXCLUDED_FOLDER_NAMES = stringSetPreferencesKey("timeline_excluded_folder_names")

    /**
     * Bucket display names whose folder the user has hidden, the device-folder counterpart of
     * [HIDDEN_ALBUM_IDS]. The card leaves the Albums grid and the folder is reached from the
     * biometric-gated Hidden Photos area, which is where it is unhidden again.
     *
     * The folder's photos do NOT all survive on the device. A photo that exists only here moves
     * into the app-private vault, and that move deletes its MediaStore original for good: the vault
     * copy is the last one left, and signing out empties the vault. A backed-up photo keeps both
     * its device file and its Drive copy and is only filtered out of the listings this app draws.
     *
     * Deliberately NOT [TIMELINE_EXCLUDED_FOLDER_NAMES], which is the opposite trade: that one
     * drops the folder's photos from the timeline while leaving its card on the grid and touching
     * no file at all. A folder can be in either set, both, or neither.
     *
     * Matches MediaStore bucket display names, the same identity every other per-folder preference
     * here uses, with the same cross-path collision caveat as [EXCLUDED_FOLDER_NAMES].
     */
    val HIDDEN_FOLDER_NAMES = stringSetPreferencesKey("hidden_folder_names")
    /** Cloud album linkIds individually hidden from the timeline (per-album toggle), separate from
     *  the [HIDE_PHOTOS_IN_ALBUMS] master switch which hides photos in ALL albums at once. */
    val TIMELINE_EXCLUDED_ALBUM_IDS = stringSetPreferencesKey("timeline_excluded_album_ids")
    /** Cloud album linkIds hidden as a private album, client-side only (Proton has no custom tags).
     *  Unlike [TIMELINE_EXCLUDED_ALBUM_IDS] this hides the album's photos EVERYWHERE (timeline,
     *  search, map, calendar, memories, folders) and removes the album card from the Albums list;
     *  the album is reachable only through the biometric-gated hidden area. Nothing is deleted or
     *  modified on Drive, so a hidden album stays intact and reappears on unhide. */
    val HIDDEN_ALBUM_IDS = stringSetPreferencesKey("hidden_album_ids")

    /** The duplicate groups the user ignores, one entry per group: its copies' ids sorted and joined by a
     *  bar. Device-wide rather than per account, so a guest keeps them and a sign-out does not lose them. */
    val DUPLICATE_IGNORED_GROUPS = stringSetPreferencesKey("duplicate_ignored_groups")

    /** Cloud photo linkIds individually hidden, client-side only (Proton has no custom tags). Holds
     *  single CloudOnly photos the user hid one by one, the per-photo companion to [HIDDEN_ALBUM_IDS].
     *  Folded into the same hidden-linkId set the gallery choke point drops, so a hidden cloud photo
     *  disappears from timeline, search, map, calendar, memories and folders at once. Nothing is
     *  deleted or modified on Drive, so it reappears on unhide. */
    val HIDDEN_CLOUD_PHOTO_IDS = stringSetPreferencesKey("hidden_cloud_photo_ids")

    /** When each hidden photo was hidden, as `"linkId|millis"`: a cloud-only photo of [HIDDEN_CLOUD_PHOTO_IDS], or the
     *  Drive copy of a photo moved into the vault. The shared backup merges by it, the later change winning. */
    val HIDDEN_PHOTO_HIDE_TIMES = stringSetPreferencesKey("hidden_photo_hide_times")

    /** When each photo was shown again, as `"linkId|millis"`, kept so an unhide reaches the other devices. A photo is
     *  in this set or in [HIDDEN_PHOTO_HIDE_TIMES], never in both. */
    val HIDDEN_PHOTO_SHOW_TIMES = stringSetPreferencesKey("hidden_photo_show_times")

    /** [HIDDEN_PHOTO_HIDE_TIMES] for the albums of [HIDDEN_ALBUM_IDS]. */
    val HIDDEN_ALBUM_HIDE_TIMES = stringSetPreferencesKey("hidden_album_hide_times")

    /** [HIDDEN_PHOTO_SHOW_TIMES] for albums. */
    val HIDDEN_ALBUM_SHOW_TIMES = stringSetPreferencesKey("hidden_album_show_times")

    /** Photos another device hid, as `"linkId|millis"`, waiting for the timeline to run the ordinary hide on each: by its
     *  link id for a cloud-only photo, into the vault behind the system's delete prompt for one this phone also holds as
     *  a device file. The time is the other device's, so the hide is not sent back as a new one. */
    val HIDDEN_REMOTE_HIDE_QUEUE = stringSetPreferencesKey("hidden_remote_hide_queue")

    /** Whether the shared backup on Proton Drive is on: each round reads the other devices' copies of the faces,
     *  the search index, the labels, the hidden items and the settings, merges them, and saves this device's own. Absent = off. */
    val SHARED_BACKUP_ENABLED = booleanPreferencesKey("shared_backup_enabled")

    /** When the last shared-backup round finished, epoch millis, and whether it failed. */
    val SHARED_BACKUP_LAST_AT = longPreferencesKey("shared_backup_last_at")
    val SHARED_BACKUP_LAST_FAILED = booleanPreferencesKey("shared_backup_last_failed")

    /** How many shared-backup rounds in a row failed, so the retries wait longer each time. */
    val SHARED_BACKUP_FAILED_ROUNDS = intPreferencesKey("shared_backup_failed_rounds")

    /** What each kind's own copy on Drive held when this device last wrote it, as `"kind|sha256"` over the copy with
     *  its time left out, so an unchanged copy is not written again. */
    val SHARED_BACKUP_SAVED = stringSetPreferencesKey("shared_backup_saved")

    /** What the last round that went through saw of the backup folders, as `"nodeUid|revisionUid"` per file, so the
     *  check made while the app is open runs a round only when another device wrote a file since. */
    val SHARED_BACKUP_SEEN = stringSetPreferencesKey("shared_backup_seen")

    /** When each synced setting and set member last changed here, as `"id|millis|fingerprint"`, so the shared backup
     *  can put this device's settings together with another's, the later change winning. Wiped at sign-out together
     *  with the account-tied settings, in the same edit. */
    val SETTINGS_SYNC_TIMES = stringSetPreferencesKey("settings_sync_times")

    /** When the data behind the shared backup last changed here, epoch millis, so a round runs a few minutes after. */
    val SHARED_BACKUP_CHANGED_AT = longPreferencesKey("shared_backup_changed_at")

    /** When this device's faces, and its search index, last changed, and when a round last began saving each, so
     *  a round writes a machine-learning copy only when something changed since it was last written. */
    val SHARED_BACKUP_FACES_CHANGED_AT = longPreferencesKey("shared_backup_faces_changed_at")
    val SHARED_BACKUP_SEARCH_CHANGED_AT = longPreferencesKey("shared_backup_search_changed_at")
    val SHARED_BACKUP_FACES_SAVED_AT = longPreferencesKey("shared_backup_faces_saved_at")
    val SHARED_BACKUP_SEARCH_SAVED_AT = longPreferencesKey("shared_backup_search_saved_at")

    /** When the user last changed the faces here (a name, a merge, a cover), epoch millis, so a round writes the
     *  faces copy at once instead of waiting out the hour a scan's changes wait. */
    val SHARED_BACKUP_FACES_USER_CHANGED_AT = longPreferencesKey("shared_backup_faces_user_changed_at")

    /** The accounts that had the automatic Drive backup on, as SHA-256 hex of their user id. Not tied to an account,
     *  so it outlives a sign-out: the same account signing back in finds its backup on again, another does not. */
    val SHARED_BACKUP_ACCOUNTS = stringSetPreferencesKey("shared_backup_accounts")

    /** The names of the devices whose copies on Drive this one has read, as `"deviceId=name"`, for the list of the
     *  backups on Drive: a file's name carries only the install id, the name is inside the copy. */
    val SHARED_BACKUP_DEVICE_NAMES = stringSetPreferencesKey("shared_backup_device_names")

    /** Set once a round took this install's own copies on Drive in, after a fresh install or a sign-out. Until then
     *  a round reads the copies named after this install too: they were written by an earlier install on this phone
     *  (the install id lasts across a reinstall) or before the sign-out wiped the data they hold. */
    val SHARED_BACKUP_OWN_COPY_TAKEN = booleanPreferencesKey("shared_backup_own_copy_taken")

    /** When the account's face data was last deleted on every device, by this one or another one whose copy on
     *  Drive carried it, epoch milliseconds. This device's face copy carries it on, and a copy that carries an
     *  older one holds face data from before the delete, so it is not taken in. */
    val SHARED_BACKUP_FACES_WIPED_AT = longPreferencesKey("shared_backup_faces_wiped_at")

    /** Set by a delete of the face data everywhere made here, until a round has moved the other devices' face
     *  copies on Drive to the trash. */
    val SHARED_BACKUP_FACES_TRASH_PENDING = booleanPreferencesKey("shared_backup_faces_trash_pending")

    /** Set once the older per-kind automatic saves were folded into the automatic Drive backup. */
    val SHARED_BACKUP_AUTOSAVE_FOLDED = booleanPreferencesKey("shared_backup_autosave_folded")

    /** Set once the user answered the question after What's New whether to turn on the backup to Drive; device-wide. */
    val SHARED_BACKUP_PROMPTED = booleanPreferencesKey("shared_backup_prompted")

    /** Set once the note after What's New about Proton's Drive library was shown; device-wide. */
    val SDK_INFO_SHOWN = booleanPreferencesKey("sdk_info_shown")

    // Favorites — stores URIs (local) or linkIds (cloud) of favorited photos
    val FAVORITE_IDS = stringSetPreferencesKey("favorite_ids")

    /** Drive linkIds the user has pinned for offline access. The full-res blob for each
     *  pinned id is kept in app-private storage (filesDir/offline) so it stays viewable
     *  with no network and survives a cache clear. */
    val OFFLINE_PIN_IDS = stringSetPreferencesKey("offline_pin_ids")

    /** Replacements made on another device whose offline pin this phone already moved, one `<ms>|<old link>|<new link>`
     *  each, so a pin follows each replacement once. */
    val REPLACE_FOLLOWED = stringSetPreferencesKey("replace_followed")

    /** The replaces marks seen on Drive photos, one `<ms>|<replaced link>|<marked link>` each, so a replacement is
     *  found by its mark whatever name it went up under. */
    val REPLACE_MARKS = stringSetPreferencesKey("replace_marks")

    /**
     * Drive linkIds of photos uploaded by this client, encoded as `linkId|uploadedAtMs`.
     * Persisted so a process restart between upload and the photo stream catching up cannot
     * cause [DrivePhotoRepositoryImpl.refreshCloudPhotos] to delete a brand-new upload as
     * "stale". Entries older than [RECENT_UPLOAD_TTL_MS] are dropped on read.
     */
    val RECENT_UPLOAD_IDS = stringSetPreferencesKey("recent_upload_ids_v2")

    /** TTL after which a [RECENT_UPLOAD_IDS] entry is considered stale and dropped. */
    const val RECENT_UPLOAD_TTL_MS = 60L * 60L * 1000L

    /**
     * Master opt-in for the app's on-device machine-learning features: Copy text, Hide faces, and the
     * People grouping those build toward. Absent reads as OFF, so a fresh install fetches no model and
     * keeps the AI entry points hidden until the user turns this on in Settings. The per-model consent
     * flags below ([OCR_MODEL_DOWNLOAD_ALLOWED], [FACE_MODEL_DOWNLOAD_ALLOWED]) stay as the second gate
     * on the actual download; this one decides whether those features are reachable at all.
     */
    val AI_FEATURES_ENABLED = booleanPreferencesKey("ai_features_enabled")

    /**
     * Per-feature opt-in for the Copy text reader, nested under [AI_FEATURES_ENABLED]. Absent falls
     * back to whether the detection and recognition models already sit on disk, so a device that has
     * fetched them reads as ON and one that has not reads as OFF. Off keeps the master AI switch on
     * while hiding only the read-the-text gesture.
     */
    val OCR_ENABLED = booleanPreferencesKey("ocr_enabled")

    /**
     * Per-feature opt-in for the face features (Hide faces and the People grouping), nested under
     * [AI_FEATURES_ENABLED]. Absent reads as OFF, so the face pipeline stays idle until the user turns
     * it on. Off keeps the master AI switch on while standing the face work down.
     */
    val FACE_ENABLED = booleanPreferencesKey("face_enabled")

    /**
     * True once the user has agreed to fetch the on-device text-detection model, which the viewer's
     * read-the-text gesture needs and which is several megabytes. Absent means the agreement has not
     * been given yet, and the gesture asks.
     *
     * Only an acceptance is stored. A refusal is not, because the prompt never appears on its own:
     * it only ever follows the user asking to read the text on a photo, so asking again on the next
     * such request is the answer to that request rather than a second attempt at the same one.
     */
    val OCR_MODEL_DOWNLOAD_ALLOWED = booleanPreferencesKey("ocr_model_download_allowed")

    /**
     * True once the user has agreed to fetch the on-device face-detection model, the SCRFD detector
     * that finds where the faces are so the editor can blur them. Several megabytes, so it is fetched
     * only on agreement. Absent means the agreement has not been given yet.
     *
     * Mirrors [OCR_MODEL_DOWNLOAD_ALLOWED]: only an acceptance is stored, never a refusal, because the
     * prompt never appears on its own. It only ever follows the user reaching for the feature, so
     * asking again on the next such request is the answer to that request rather than a repeat of the
     * same one.
     */
    val FACE_MODEL_DOWNLOAD_ALLOWED = booleanPreferencesKey("face_model_download_allowed")

    /**
     * True once the user has agreed to fetch the on-device semantic search models, the CLIP image
     * and text encoders that let a typed phrase find matching photos. Several hundred megabytes together,
     * so they are fetched only on agreement. Absent means the agreement has not been given yet.
     *
     * Mirrors [FACE_MODEL_DOWNLOAD_ALLOWED]: only an acceptance is stored, never a refusal, because the
     * prompt never appears on its own. It only ever follows the user reaching for the feature, so asking
     * again on the next such request is the answer to that request rather than a repeat of the same one.
     */
    val SEMANTIC_MODEL_DOWNLOAD_ALLOWED = booleanPreferencesKey("semantic_model_download_allowed")

    /**
     * Per-feature opt-in for semantic search (find photos by a typed phrase), nested under
     * [AI_FEATURES_ENABLED]. Absent reads as OFF, so the semantic index stays idle until the user turns
     * it on. Off keeps the master AI switch on while standing the semantic indexing walk down. The
     * background indexer reads [AI_FEATURES_ENABLED] && [SEMANTIC_ENABLED]; if either is off it no-ops.
     */
    val SEMANTIC_ENABLED = booleanPreferencesKey("semantic_enabled")

    /**
     * User pause switch for the background face-indexing walk. Absent (the default) reads as NOT
     * paused, so indexing runs whenever the AI features are on. When true the walk stops itself
     * between photos and never auto-restarts, so a user who would rather the phone not spend cycles
     * on it can turn it off from Settings and have it stay off until they turn it back on.
     */
    val FACE_INDEXING_PAUSED = booleanPreferencesKey("face_indexing_paused")

    /** The accounts whose people have had their photo counts recounted once from their faces; see FaceIndexingScheduler. */
    val FACE_COUNTS_RECOUNTED = stringSetPreferencesKey("face_counts_recounted")

    /** The accounts whose unnamed groups holding several faces of one photo were taken apart once; see FaceIndexingScheduler. */
    val FACE_SHARED_PHOTO_GROUPS_SPLIT = stringSetPreferencesKey("face_shared_photo_groups_split")

    /** The accounts whose people differing only in the case of their name were folded into one, once. */
    val SAME_NAMED_PEOPLE_MERGED = stringSetPreferencesKey("same_named_people_merged")

    /**
     * When true, the face and photo-search scans run only while the phone is on external power. Absent
     * (the default) reads as OFF, so the scans run on battery as before, under the usual battery,
     * heat and power-saver limits. Backups and the other background jobs ignore it.
     */
    val ML_ONLY_WHILE_CHARGING = booleanPreferencesKey("ml_only_while_charging")

    /**
     * When true, the face scan automatically merges each named person's closest look-alike cluster (the
     * same matches the manual "this may be the same person" card would offer), instead of surfacing them
     * for confirmation. Off by default, since a merge cannot be cleanly undone.
     */
    val FACE_AUTO_MERGE = booleanPreferencesKey("face_auto_merge")

    /**
     * When true (the default), a substantial initial face-indexing backlog runs under a foreground
     * service with a progress notification, so the walk keeps going after the app is swiped from
     * Recents. When false the walk stays on the in-process coroutine with no notification. A handful
     * of incremental photos never promotes either way; only the large first pass does.
     */
    val FACE_INDEX_BACKGROUND = booleanPreferencesKey("face_index_background")

    /**
     * Recognition-model generation the stored face embeddings were produced by, compared against
     * [eu.akoos.photos.domain.usecase.FACE_MODEL_VERSION] as an indexing walk starts. When it differs
     * or is absent, the indexer clears the face tables once and rebuilds every embedding with the
     * current model, so two incompatible embedding widths are never compared. Written only after the
     * wipe lands, so an interrupted wipe retries on the next walk.
     */
    val FACE_MODEL_VERSION_KEY = intPreferencesKey("face_model_version")

    /**
     * Clustering-parameter generation the stored people were grouped under, compared against
     * [eu.akoos.photos.domain.usecase.FACE_CLUSTER_PARAMS_VERSION] once the library is fully scanned.
     * When it differs the people were grouped by older thresholds, so the indexer regroups the existing
     * embeddings once (no re-detect, no re-embed) and records the new generation. Distinct from
     * [FACE_MODEL_VERSION_KEY], which forces a full re-embed.
     */
    val FACE_CLUSTER_PARAMS_VERSION_KEY = intPreferencesKey("face_cluster_params_version")

    /**
     * This install's machine-learning sync id, a random UUID created the first time it is asked for.
     * It names the install's own snapshot files in the Drive "ML data" folder
     * ([eu.akoos.photos.data.mlsync.MlDriveNaming.fileName]), which is how every install of an account
     * keeps its own pair and how another device tells them apart on restore. It belongs to the install
     * rather than the account, so sign-out leaves it in place: a fresh id would strand the files
     * already written as a second, stale device. Read and created through
     * [eu.akoos.photos.data.mlsync.MlDriveStore.deviceId].
     */
    val ML_SYNC_DEVICE_ID = stringPreferencesKey("ml_sync_device_id")

    /**
     * A random id of this install, created once and kept across restarts and sign-outs, from which each
     * account's Drive SDK client id is derived, so an upload draft the app left behind before a restart
     * is recognised as its own instead of blocking the next attempt as another client's, while two
     * accounts on one install never share an id. Never handed to the SDK as it is. Read and created
     * through [eu.akoos.photos.data.sdk.SdkDriveClientProvider].
     */
    val DRIVE_SDK_CLIENT_UID = stringPreferencesKey("drive_sdk_client_uid")

    /** Send photo tags and favourites through the Drive SDK; on until switched off, read through [eu.akoos.photos.data.sdk.SdkRouting]. */
    val SDK_ROUTE_TAGS = booleanPreferencesKey("sdk_route_tags")

    /** Move photos to the Drive trash and back through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_TRASH = booleanPreferencesKey("sdk_route_trash")

    /** Download photos at full resolution through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_DOWNLOAD = booleanPreferencesKey("sdk_route_download")

    /** Back up and upload photos through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_UPLOAD = booleanPreferencesKey("sdk_route_upload")

    /** Create, change and delete albums and add or remove their photos through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_ALBUMS = booleanPreferencesKey("sdk_route_albums")

    /** Follow the photo volume's change feed through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_EVENTS = booleanPreferencesKey("sdk_route_events")

    /** List, leave and add to albums shared with this user, and download their photos, through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_SHARED = booleanPreferencesKey("sdk_route_shared")

    /** List the photos this user shares by link through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_SHARED_BY_ME = booleanPreferencesKey("sdk_route_shared_by_me")

    /** Save photos of an album shared with this user into the own library through the Drive SDK; off until switched on, see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_SAVE_TO_LIBRARY = booleanPreferencesKey("sdk_route_save_to_library")

    /** List the whole photo timeline through the Drive SDK; off until switched on, see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_TIMELINE = booleanPreferencesKey("sdk_route_timeline")

    /** List this user's own albums through the Drive SDK; off until switched on, see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_ALBUM_LIST = booleanPreferencesKey("sdk_route_album_list")

    /** List an album's photos through the Drive SDK; off until switched on, see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_ALBUM_PHOTOS = booleanPreferencesKey("sdk_route_album_photos")

    /** Fetch grid and HD thumbnails through the Drive SDK; see [SDK_ROUTE_TAGS]. */
    val SDK_ROUTE_THUMBNAILS = booleanPreferencesKey("sdk_route_thumbnails")

    /**
     * DEBUG-only large-library simulator size. N synthetic photo_listing rows are generated
     * (0 = off / not simulating). Only read by the BuildConfig.DEBUG-gated simulator UI +
     * [eu.akoos.photos.data.repository.drive.LargeLibrarySimulator]; the production
     * listing / decrypt / cache paths never consult it.
     */
    val SIM_LARGE_LIBRARY_COUNT = intPreferencesKey("sim_large_library_count")
}

/**
 * Single source of truth for "is auto-backup actually going to upload anything". Auto-sync can be
 * ON yet effectively idle when no folder is selected and back-up-everything is off, and in that
 * state waking the device to find nothing is pure drain, so the background triggers are not armed.
 *
 * This decides ARMING only. It is not the gate that stops an upload: an explicit "back up now", an
 * album-add and an editor save all reach the pipeline without passing here, and a foreground refresh
 * kicks a run of its own. The queue itself is where the switch is enforced, on each row's
 * [eu.akoos.photos.domain.entity.QueueSource], which is what tells a folder-sweep row apart from a
 * photo the user asked for. AUTO_SYNC absent = ON.
 */
suspend fun syncEffectivelyEnabled(context: Context): Boolean {
    val prefs = context.settingsDataStore.data.first()
    val autoSync = prefs[SettingsKeys.AUTO_SYNC] != false
    val backupEverything = prefs[SettingsKeys.BACKUP_EVERYTHING] ?: false
    val folders = prefs[SettingsKeys.SYNC_FOLDER_NAMES]
    return autoSync && (backupEverything || !folders.isNullOrEmpty())
}

/**
 * The metadata-strip config a share should apply to each shared copy, or null when the
 * [SettingsKeys.STRIP_ON_SHARE] master is off — in which case the share goes out as the original,
 * byte-for-byte. Independent of the upload-strip keys; the per-field defaults match the share
 * settings screen (location on, the rest off). One reader for every share call-site so the
 * pref-reading lives in a single place.
 */
suspend fun currentShareStripConfig(context: Context): MetadataStripConfig? {
    val prefs = context.settingsDataStore.data.first()
    if (prefs[SettingsKeys.STRIP_ON_SHARE] != true) return null
    return MetadataStripConfig(
        stripGps = prefs[SettingsKeys.STRIP_SHARE_GPS] ?: true,
        stripCameraInfo = prefs[SettingsKeys.STRIP_SHARE_CAMERA_INFO] ?: false,
        stripTimestamp = prefs[SettingsKeys.STRIP_SHARE_TIMESTAMP] ?: false,
        stripSoftwareInfo = prefs[SettingsKeys.STRIP_SHARE_SOFTWARE_INFO] ?: false,
        stripAuthorship = prefs[SettingsKeys.STRIP_SHARE_AUTHORSHIP] ?: false,
    )
}

/** True when the user chose to use the app without a Proton account (local-only mode). Absent reads
 *  as false, so a fresh install still starts on the normal sign-in flow. */
val Context.continueWithoutAccount: Flow<Boolean>
    get() = settingsDataStore.data.map { it[SettingsKeys.CONTINUE_WITHOUT_ACCOUNT] ?: false }

/** Persists the local-only choice read by [continueWithoutAccount]. */
suspend fun Context.setContinueWithoutAccount(value: Boolean) {
    settingsDataStore.edit { it[SettingsKeys.CONTINUE_WITHOUT_ACCOUNT] = value }
}

/** True once the one-time 2.5.0 thank-you popup has been shown. Absent reads as false so it can
 *  surface once. Device-wide, so it survives a sign-out. */
val Context.thanks250Seen: Flow<Boolean>
    get() = settingsDataStore.data.map { it[SettingsKeys.THANKS_2_5_0_SEEN] ?: false }

/** Persists that the 2.5.0 thank-you popup read by [thanks250Seen] has been dismissed. */
suspend fun Context.setThanks250Seen(value: Boolean) {
    settingsDataStore.edit { it[SettingsKeys.THANKS_2_5_0_SEEN] = value }
}
