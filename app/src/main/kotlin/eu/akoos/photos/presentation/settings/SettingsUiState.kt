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

package eu.akoos.photos.presentation.settings

import androidx.annotation.StringRes
import eu.akoos.photos.domain.entity.UploadCompressionTier
import eu.akoos.photos.domain.entity.compression.EncoderCapabilities
import eu.akoos.photos.domain.entity.compression.VideoCodecChoice

data class SettingsUiState(
    val autoSync: Boolean = true,
    val syncWifiOnly: Boolean = true,
    /** When true (default), the viewer holds off auto full-res downloads while the
     *  device is on a metered network. Thumbnails always load. Independent from
     *  [syncWifiOnly] which governs upload. */
    val fullresWifiOnly: Boolean = true,
    val autoBackupNewFolders: Boolean = false,
    /** Backup-everything mode: when true, every MediaStore image/video is auto-uploaded,
     *  regardless of which folders the user picked. Folder picker becomes informational
     *  only. Toggle lives next to the existing folder-mode toggles in Settings. */
    val backupEverything: Boolean = false,
    /** Names of MediaStore buckets the user carved out of [backupEverything]. Only
     *  surfaced in the UI / consulted by reconcile while [backupEverything] is ON.
     *  Empty = no exclusions, back up everything. */
    val excludedFolderNames: Set<String> = emptySet(),
    val lastSyncMs: Long? = null,
    val isSyncing: Boolean = false,
    val syncError: String? = null,
    val autoFreeUp: Boolean = false,
    val freeUpInterval: FreeUpInterval = FreeUpInterval.OneMonth,
    val deviceStorageBytes: Long = 0L,
    // ── Local storage scopes (visibility-only, no quota write-backs) ──────────
    /** Total bytes on the device data partition (StatFs.totalBytes). */
    val deviceTotalBytes: Long = 0L,
    /** Available bytes on the device data partition (StatFs.availableBytes). */
    val deviceFreeBytes: Long = 0L,
    /** Sum of all files under context.cacheDir (computed off-thread, refreshed on entry). */
    val appCacheBytes: Long = 0L,
    /** Sum of all offline-pinned full-res blobs under filesDir/offline (computed off-thread,
     *  refreshed on entry). App-private — kept out of the device gallery and outside cacheDir. */
    val offlineBytes: Long = 0L,
    val backedUpBytes: Long = 0L,
    val syncedCount: Int = 0,
    val notSyncedCount: Int = 0,
    /** Backed-up split — Settings sync card uses these to render "X photos, Y videos". */
    val syncedPhotoCount: Int = 0,
    val syncedVideoCount: Int = 0,
    val themeMode: ThemeMode = ThemeMode.System,
    val palette: ThemePalette = ThemePalette.Default,
    /** When true, dark mode forces base surfaces to true black for OLED panels. Off by default;
     *  has no effect in light mode. */
    val amoledBlack: Boolean = false,
    /** Frosted pills over the gallery and the viewer. Off by default. */
    val liquidGlass: Boolean = false,
    val seasonalLogo: Boolean = true,
    /** Tint the green "backed up" cloud badges with the palette accent instead of green. Off by default. */
    val tintCloudWithAccent: Boolean = false,
    /** Animate GIFs in the timeline, album, and device-folder grids. Off shows a still first frame. */
    val gifAutoplayGrid: Boolean = false,
    /** Animate a GIF album cover, including cloud albums. Off shows a still first frame. */
    val gifAutoplayCovers: Boolean = false,
    /** Master opt-in for on-device AI/ML features (Copy text, Hide faces, and the People grouping to
     *  come). Off by default: when off no model is downloaded and the AI entry points stay hidden. */
    val aiFeaturesEnabled: Boolean = false,
    /** Per-feature opt-in for the Copy text reader, nested under [aiFeaturesEnabled]. When the stored
     *  value is absent this defaults to whether the reader's models already sit on disk, so a device
     *  that has them reads as ON. */
    val ocrEnabled: Boolean = false,
    /** Which Copy text model drawer the AI panel is showing: [OcrModelPrompt.Download] when the feature
     *  was switched on with no model on disk, [OcrModelPrompt.Remove] when it was switched off, or
     *  [OcrModelPrompt.None] for neither. */
    val ocrModelPrompt: OcrModelPrompt = OcrModelPrompt.None,
    /** True while an accepted Copy text model download runs, so the toggle row reads as busy and holds
     *  its switch until both model halves land. */
    val ocrModelDownloading: Boolean = false,
    /** True when the last Copy text model download did not produce usable models, so the row can say so
     *  and the feature stays off. */
    val ocrModelDownloadFailed: Boolean = false,
    /** Per-feature opt-in for the face features (Hide faces and People), nested under
     *  [aiFeaturesEnabled]. Off by default. */
    val faceEnabled: Boolean = false,
    /** Opt-in "automatically merge likely-same people" switch on the face sub-page. Off by default. */
    val faceAutoMerge: Boolean = false,
    /** Which face model drawer the AI panel is showing: [FaceModelPrompt.Download] when the feature was
     *  switched on with no model on disk, [FaceModelPrompt.Remove] when it was switched off, offering to
     *  delete the model and data it leaves behind, or [FaceModelPrompt.None] for no drawer. */
    val faceModelPrompt: FaceModelPrompt = FaceModelPrompt.None,
    /** True while an accepted face model download runs, so the toggle row reads as busy and holds its
     *  switch until both the detector and the embedder land. */
    val faceModelDownloading: Boolean = false,
    /** True when the last face model download did not produce usable models, so the row can say so and
     *  the feature stays off. */
    val faceModelDownloadFailed: Boolean = false,
    /** Running byte count of the face model download in flight, measured against
     *  [eu.akoos.photos.data.face.FaceModelAssets.TOTAL_DOWNLOAD_BYTES], so the row shows a real bar
     *  rather than an open-ended spinner. Reset to 0 whenever a download starts or ends. */
    val faceModelDownloadedBytes: Long = 0L,
    /** Whether Wi-Fi was connected when the face model download drawer was raised. Off means the
     *  drawer states the download will use mobile data, so a large fetch is never pulled silently over
     *  a metered link. */
    val faceModelOnWifi: Boolean = true,
    /** Whether both face models (the detector and the embedder) are already on disk. It no longer gates
     *  the toggle, which stays usable so a missing model can be fetched or the feature switched off;
     *  it only lets the row read as available. Resolved at load and after a download, network-free. */
    val faceRecognitionAvailable: Boolean = false,
    /** Per-feature opt-in for semantic search (find photos by a typed phrase), nested under
     *  [aiFeaturesEnabled]. Off by default. */
    val semanticEnabled: Boolean = false,
    /** Which semantic-search model drawer the AI panel is showing: [SemanticModelPrompt.Download] when the
     *  feature was switched on with no models on disk, [SemanticModelPrompt.Remove] when it was switched
     *  off, offering to delete the models and the embeddings they produced, or [SemanticModelPrompt.None]
     *  for no drawer. */
    val semanticModelPrompt: SemanticModelPrompt = SemanticModelPrompt.None,
    /** True while an accepted semantic-search model download runs, so the toggle row reads as busy and
     *  holds its switch until both the image and text encoders land. */
    val semanticModelDownloading: Boolean = false,
    /** True when the last semantic-search model download did not produce usable models, so the row can
     *  say so and the feature stays off. */
    val semanticModelDownloadFailed: Boolean = false,
    /** Running byte count of the semantic-search model download in flight, measured against
     *  [semanticModelDownloadBytes], so the row shows a real bar rather than an open-ended spinner. Reset
     *  to 0 whenever a download starts or ends. */
    val semanticModelDownloadProgress: Long = 0L,
    /** What the semantic-search model download has to fetch: only the models not yet on the device, so
     *  the drawer and the bar leave out a text model that content search already brought. */
    val semanticModelDownloadBytes: Long = eu.akoos.photos.data.semantic.SemanticModelAssets.TOTAL_DOWNLOAD_BYTES,
    /** Whether Wi-Fi was connected when the semantic-search model download drawer was raised. Off means
     *  the drawer states the download will use mobile data, so a large fetch is never pulled silently over
     *  a metered link. */
    val semanticModelOnWifi: Boolean = true,
    /** Which top-level tab the gallery opens on at app start. Default Photos. */
    val landingTab: LandingTab = LandingTab.Photos,
    /** Grid-layout settings (Appearance → Grid layout). [gridRememberLast] on = the timeline
     *  remembers the last pinched zoom; off = it opens at [gridDefaultColumns], which also sets
     *  the album / device-folder / hidden grids. 3 = the default columns-per-row baseline. */
    val gridRememberLast: Boolean = false,
    val gridDefaultColumns: Int = 3,
    /** When on, switching bottom tabs keeps each tab's scroll position; only re-tapping the
     *  active tab returns it to the top. Off by default. */
    val keepScrollOnTabSwitch: Boolean = false,
    val userDisplayName: String = "",
    val userEmail: String = "",
    val cloudUsedBytes: Long = 0L,
    val cloudMaxBytes: Long = 0L,
    /** True until the account user Flow first emits — gates a shimmer over the avatar /
     *  name / email so a cold start shows a skeleton instead of a bare "?" placeholder. */
    val accountLoading: Boolean = true,
    /** Whether a Proton account is signed in. False in the no-account local-only session, where the
     *  Settings root offers a sign-in row and hides the account and backup surfaces. Defaults true so
     *  a signed-in session renders unchanged. */
    val isSignedIn: Boolean = true,
    /** True until the backed-up / pending counts first compute — gates a shimmer over the
     *  count values so a cold start shows a skeleton instead of "None" / 0. */
    val countsLoading: Boolean = true,
    /** Photos the hidden vault holds files for. Sign-out empties the vault, so the confirmation has
     *  to name the number. */
    val vaultedPhotoCount: Int = 0,
    /** How many of [vaultedPhotoCount] still have a Proton Drive copy, which is the difference
     *  between a photo that can be downloaded again after signing back in and one whose only bytes
     *  the sign-out destroys. The confirmation names both, so the user knows which is which before
     *  agreeing to it. */
    val vaultedCloudBackedCount: Int = 0,
    /** False until [vaultedPhotoCount] has been measured against the vault directory. The sign-out
     *  confirmation waits on it, so the number it names is the settled one rather than a zero that
     *  changes a moment after the user has read it. */
    val vaultedCountSettled: Boolean = false,
    /** Whether the automatic Drive backup is on, so a sign-out says the faces come back rather than that they are gone. */
    val sharedBackupOn: Boolean = false,
    /** Numbers-only picture of the vault for the shared diagnostics: index, blobs on disk, the two
     *  directions those can disagree in, pairings, pending hides, folders and size. Refreshed when the
     *  diagnostics chooser opens, since the vault classes are injected singletons the screen itself
     *  cannot reach. Blank until then, which leaves the section out of the bundle. */
    val vaultDiagnostics: String = "",
    /** The signed-in account's cloud photo and map place counts for the shared diagnostics, refreshed with
     *  [vaultDiagnostics]. Blank for a guest or before the chooser opens, which leaves the section out. */
    val mapDiagnostics: String = "",
    val language: String = "system",
    // Metadata stripping. Defaults match the engine readers (which use `?: false`) so the toggles
    // never render ON for a frame while the upload pipeline actually treats them as OFF.
    val stripOnUpload: Boolean = false,
    /** When true, photos are re-encoded to a lighter JPEG per [compressTier] before reaching Drive.
     *  The on-device original is never modified. Off by default. */
    val compressOnUpload: Boolean = false,
    /** When true, videos are transcoded to a smaller copy per [compressTierVideo] before reaching
     *  Drive. Separate opt-in from [compressOnUpload]. The on-device original is never modified. Off
     *  by default. */
    val compressVideosOnUpload: Boolean = false,
    /** When true, Ultra HDR photos are compressed too, which drops their HDR. See [compressOnUpload]. */
    val compressHdrPhotos: Boolean = false,
    /** Which quality tier the PHOTO upload compression uses when [compressOnUpload] is on. */
    val compressTier: UploadCompressionTier = UploadCompressionTier.BALANCED,
    /** Which quality tier the VIDEO upload compression uses when [compressVideosOnUpload] is on, the
     *  video-only counterpart of [compressTier]. Reuses the same [labelRes] / [descRes] mapping. */
    val compressTierVideo: UploadCompressionTier = UploadCompressionTier.BALANCED,
    val videoCodec: VideoCodecChoice = VideoCodecChoice.AVC,
    /** This device's video encoders, for the codec chips; null until the one-off scan finishes. */
    val encoderCapabilities: EncoderCapabilities? = null,
    val mirrorStripToLocal: Boolean = false,
    /** When true, the lighter re-encode also overwrites the on-device original (all-files access
     *  required), so the local file matches the compressed upload. Persisted only for now. */
    val mirrorCompressToLocal: Boolean = false,
    val renameToCaptureDate: Boolean = false,
    /** When true, the upload pipeline removes the local MediaStore copy once Drive has
     *  the upload. Off by default — opting in delegates "long-term storage" to Proton Drive. */
    val deleteLocalAfterBackup: Boolean = false,
    val stripGps: Boolean = false,
    val stripCameraInfo: Boolean = false,
    val stripTimestamp: Boolean = false,
    val stripSoftwareInfo: Boolean = false,
    // Metadata stripping on share. Independent from the upload-strip fields above; the shared copy is
    // processed while the on-device original is left untouched. Defaults mirror the upload equivalents.
    val stripOnShare: Boolean = false,
    val stripShareGps: Boolean = true,
    val stripShareCameraInfo: Boolean = false,
    val stripShareTimestamp: Boolean = false,
    val stripShareSoftwareInfo: Boolean = false,
    val stripShareAuthorship: Boolean = false,
    // App lock
    val appLockEnabled: Boolean = false,
    /** Whether the optional vault password is set. */
    val vaultPasswordSet: Boolean = false,
    /** Lock-on-return timeout in seconds. 0 = immediate; common picks: 5 / 10 / 30 / 60 / 300. */
    val appLockTimeoutSeconds: Int = 0,
    /** Privacy opt-in: wipe `cacheDir/fullres/` on every process backgrounding. Off by
     *  default — the 30-min TTL + offline-grace sweeper is the regular behaviour. */
    val clearCacheOnAppClose: Boolean = false,
    /** Server-side ProtonCore telemetry preference, mirrored read-only in the Privacy screen.
     *  `null` = not resolved yet. An unresolved value renders a neutral placeholder and never
     *  "Off": IsTelemetryEnabled falls back to enabled whenever it cannot read the account
     *  setting, so showing "Off" here would be a false assurance. */
    val telemetryEnabled: Boolean? = null,
    /** Opt-in: when true, a foreground watcher shows a quick-action bar over a freshly
     *  taken screenshot. Off by default; requires the draw-over-other-apps permission. */
    val screenshotOverlayEnabled: Boolean = false,
    /** When true, the Photos timeline shows a floating month/year label while scrolling.
     *  Off by default. */
    val showScrollDate: Boolean = false,
    /** When true, the Photos timeline runs oldest-first (newest at the bottom). Off by default. */
    val reverseTimelineOrder: Boolean = false,
    /** When true, the Photos timeline uses a staggered (masonry) grid that keeps each photo's
     *  aspect ratio. Off by default — the fixed square grid stays the baseline. */
    val mosaicGrid: Boolean = false,
    /** When true, the Photos timeline is edge-to-edge: no side padding, square corners, a hair-thin
     *  gap. Off by default: the padded, rounded tiles stay the baseline. */
    val seamlessGrid: Boolean = false,
    // Trash
    val trashedCount: Int = 0,
    /** Drive (cloud) trash count. `null` = unknown — UI then falls back to the
     *  device-only subtitle. A successful fetch populates an Int; transient failures
     *  preserve the prior value so a brief offline blip doesn't flicker the row
     *  back to device-only. */
    val cloudTrashCount: Int? = null,
    /** Epoch ms of the last successful Drive trash fetch — the TTL gate inside
     *  [SettingsViewModel.loadCloudTrashCount] compares against this. 0 means "never
     *  fetched (or just signed out)". */
    val lastCloudTrashFetchMs: Long = 0L,
    // Free-up space: non-null when system delete dialog should be launched
    // ── Per-file upload progress (Sync card progress bar + expandable list) ────
    /** 1-based count of completed (or attempted) uploads in the current batch. */
    val uploadDoneCount: Int = 0,
    /** Total files in the current batch (0 when idle). */
    val uploadTotalCount: Int = 0,
    /** Files of the current batch that failed. They count toward [uploadDoneCount] too. */
    val uploadFailedCount: Int = 0,
    /** The batch's done share over every phase of every file, weighted by size; null when no batch reported one. */
    val uploadBatchFraction: Float? = null,
    /** Per-file status feed for the expandable list. Most recent activity last. */
    val uploadEvents: List<UploadEvent> = emptyList(),
    /** Running bytes-per-second for the current batch. Null when no batch is active
     *  or the first file hasn't completed yet. Computed as cumulative-done-bytes /
     *  elapsed-since-batch-start so it's stable across parallel uploads. */
    val uploadBytesPerSecond: Long? = null,
    /** String-res id explaining why the auto-sync drain is deferred (waiting for Wi-Fi /
     *  preparing the first backup). Null when not deferred. Surfaced as a one-line note in
     *  the Sync card so a queued-but-idle state reads as "waiting", not "broken". */
    val uploadDeferReason: Int? = null,
)

/**
 * Tiny UI-side view of the per-file events that [UploadPendingUseCase] emits. Decoupled from
 * the domain type so we can drop / coalesce duplicate `Uploading` frames without leaking
 * domain logic into the composable.
 */
data class UploadEvent(
    val uri: String,
    val displayName: String,
    val status: UploadEventStatus,
    /** Plaintext file size of the item this event is about — surfaced in the per-file
     *  row so the user can tell a 4 GB video from a 4 MB photo at a glance, and gets
     *  *some* feedback while a video upload sits in the row for minutes. */
    val sizeBytes: Long = 0L,
    /** Live plaintext bytes processed for THIS file's current phase (encrypt or upload); 0
     *  outside those phases. Drives the per-photo progress bar in the Activity monitor. */
    val doneBytes: Long = 0L,
    /** [UploadEventStatus.Compressing] only: see [eu.akoos.photos.domain.usecase.UploadProgress]. */
    val compressFraction: Float = 0f,
    val compressCodecMime: String? = null,
    val compressSpeedX: Float? = null,
)

enum class UploadEventStatus {
    Uploading, Queued, Compressing, Encrypting, Done, Failed;

    /** Being compressed, encrypted or uploaded right now. */
    val inFlight: Boolean get() = this == Uploading || this == Compressing || this == Encrypting
}

/** The bar's share: the batch's own weighted share while it runs, else the finished files. */
internal fun uploadBatchFraction(done: Int, total: Int, batchFraction: Float?): Float {
    if (total <= 0) return 0f
    if (done >= total) return 1f
    return (batchFraction ?: (done.toFloat() / total)).coerceIn(0f, 1f)
}

/**
 * Which Copy text model drawer the AI settings panel is showing, if any. [Download] asks to fetch the
 * model when the feature is switched on without it on disk; [Remove] asks whether to delete it when the
 * feature is switched off.
 */
enum class OcrModelPrompt { None, Download, Remove }

/**
 * Which face model drawer the AI settings panel is showing, if any. The removal takes two stages so an
 * accidental tap cannot delete: [Remove] asks whether to delete the face model and every detected face
 * and name when the feature is switched off, and [ConfirmRemove] is the final are-you-sure before
 * anything is wiped; [None] shows no drawer.
 */
enum class FaceModelPrompt { None, Download, Remove, ConfirmRemove }

/**
 * Which semantic-search model drawer the AI settings panel is showing, if any. [Download] asks to fetch
 * the image and text encoders when the feature is switched on without them on disk; [Remove] asks whether
 * to delete them, and the embeddings they produced, when the feature is switched off.
 */
enum class SemanticModelPrompt { None, Download, Remove }

enum class ThemeMode(val storageKey: String, val labelRes: Int) {
    System("system", eu.akoos.photos.R.string.theme_mode_system),
    Light ("light",  eu.akoos.photos.R.string.theme_mode_light),
    Dark  ("dark",   eu.akoos.photos.R.string.theme_mode_dark);

    companion object {
        fun fromKey(key: String?): ThemeMode = entries.firstOrNull { it.storageKey == key } ?: System
    }
}

/**
 * Accent-color palette. Orthogonal to [ThemeMode] — picking Forest doesn't switch
 * between light and dark, only the accent/accent2 tokens shift. [Default] is the
 * original Proton purple kept around for backward compatibility (no visual change
 * for users who never open the new picker).
 */
enum class ThemePalette(val storageKey: String, val labelRes: Int) {
    Default("default", eu.akoos.photos.R.string.palette_default),
    Forest ("forest",  eu.akoos.photos.R.string.palette_forest),
    Sunset ("sunset",  eu.akoos.photos.R.string.palette_sunset),
    Sea    ("sea",     eu.akoos.photos.R.string.palette_sea),
    Sepia  ("sepia",   eu.akoos.photos.R.string.palette_sepia),
    Mono   ("mono",    eu.akoos.photos.R.string.palette_mono),
    Lavender("lavender", eu.akoos.photos.R.string.palette_lavender),
    Rose   ("rose",    eu.akoos.photos.R.string.palette_rose),
    Mint   ("mint",    eu.akoos.photos.R.string.palette_mint),
    Gold   ("gold",    eu.akoos.photos.R.string.palette_gold),
    Ruby   ("ruby",    eu.akoos.photos.R.string.palette_ruby);

    companion object {
        fun fromKey(key: String?): ThemePalette = entries.firstOrNull { it.storageKey == key } ?: Default
    }
}

/**
 * Top-level gallery tab the app opens on at start. [index] matches the pager page
 * (0 = Photos, 1 = Albums) so it maps straight to the saved [SettingsKeys.LANDING_TAB]
 * int and the [androidx.compose.foundation.pager.PagerState] without a lookup table. Labels reuse
 * the existing gallery tab strings.
 */
enum class LandingTab(val index: Int, val labelRes: Int) {
    Photos(0, eu.akoos.photos.R.string.gallery_tab_photos),
    Albums(1, eu.akoos.photos.R.string.gallery_tab_albums);

    companion object {
        fun fromIndex(index: Int?): LandingTab = entries.firstOrNull { it.index == index } ?: Photos
    }
}

/** Picker label for an [UploadCompressionTier]. The tier itself is a domain value, so its
 *  presentation strings live here rather than on the enum. */
@get:StringRes
val UploadCompressionTier.labelRes: Int
    get() = when (this) {
        UploadCompressionTier.LIGHT -> eu.akoos.photos.R.string.compression_preset_high
        UploadCompressionTier.BALANCED -> eu.akoos.photos.R.string.compression_preset_balanced
        UploadCompressionTier.SPACE_SAVER -> eu.akoos.photos.R.string.compression_preset_small
    }

/** One-line tradeoff description shown under an [UploadCompressionTier]'s picker label. */
@get:StringRes
val UploadCompressionTier.descRes: Int
    get() = when (this) {
        UploadCompressionTier.LIGHT -> eu.akoos.photos.R.string.settings_compress_tier_light_desc
        UploadCompressionTier.BALANCED -> eu.akoos.photos.R.string.settings_compress_tier_balanced_desc
        UploadCompressionTier.SPACE_SAVER -> eu.akoos.photos.R.string.settings_compress_tier_space_saver_desc
    }

/** The video counterpart of [descRes], which also names the resolution and frame-rate caps. */
@get:StringRes
val UploadCompressionTier.videoDescRes: Int
    get() = when (this) {
        UploadCompressionTier.LIGHT -> eu.akoos.photos.R.string.compression_preset_high_desc
        UploadCompressionTier.BALANCED -> eu.akoos.photos.R.string.compression_preset_balanced_desc
        UploadCompressionTier.SPACE_SAVER -> eu.akoos.photos.R.string.compression_preset_small_desc
    }

/**
 * How long a photo must have been backed up before the automatic free-up job may reclaim its
 * device copy. Persisted by NAME (not ordinal) in [SettingsKeys.FREE_UP_INTERVAL], so entries
 * reorder freely, while renaming one repoints a saved setting to [fromKey]'s fallback.
 */
enum class FreeUpInterval(val labelRes: Int, val ms: Long) {
    TenMinutes(eu.akoos.photos.R.string.settings_free_up_interval_10_minutes, 600_000L),
    OneDay(eu.akoos.photos.R.string.settings_free_up_interval_1_day, 86_400_000L),
    OneWeek(eu.akoos.photos.R.string.settings_free_up_interval_1_week, 604_800_000L),
    OneMonth(eu.akoos.photos.R.string.settings_free_up_interval_1_month, 2_592_000_000L);

    companion object {
        fun fromKey(key: String?): FreeUpInterval = entries.firstOrNull { it.name == key } ?: OneMonth
    }
}
