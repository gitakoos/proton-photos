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

package eu.akoos.photos.data.semantic

import eu.akoos.photos.util.safeFileId
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.datastore.preferences.core.Preferences
import androidx.exifinterface.media.ExifInterface
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.crypto.DecryptPriority
import eu.akoos.photos.crypto.DecryptPriorityContext
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoTextDao
import eu.akoos.photos.data.ml.BACKGROUND_ML_INTRA_OP_THREADS
import eu.akoos.photos.data.ml.backgroundMlThreadFactory
import eu.akoos.photos.data.db.entity.ImageEmbeddingEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.db.entity.PhotoTextEntity
import eu.akoos.photos.data.ocr.InteractiveTextReads
import eu.akoos.photos.data.ocr.OcrModelComponent
import eu.akoos.photos.data.ocr.OcrModelManager
import eu.akoos.photos.data.ocr.OnnxTextRecognizer
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.repository.drive.PhotoDownloadService
import eu.akoos.photos.BuildConfig
import eu.akoos.photos.data.repository.drive.ThumbnailDecryptScheduler
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.presentation.search.SearchFilter
import eu.akoos.photos.service.SemanticIndexingService
import eu.akoos.photos.util.BackgroundJob
import eu.akoos.photos.util.BackgroundWorkDiagnostics
import eu.akoos.photos.util.DeviceHealthPolicy
import eu.akoos.photos.util.GuardedSessionHolder
import eu.akoos.photos.util.MlAbandonCap
import eu.akoos.photos.util.MlRail
import eu.akoos.photos.util.MlWalkState
import eu.akoos.photos.util.MlWalkStateStore
import eu.akoos.photos.util.MlWalkGate
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.SOURCE_RETRIES_PER_PASS
import eu.akoos.photos.util.SemanticDiagnostics
import eu.akoos.photos.util.SessionLease
import eu.akoos.photos.util.SourceMiss
import eu.akoos.photos.util.SourceMissNote
import eu.akoos.photos.util.SourcePassTally
import eu.akoos.photos.util.SourceRetryBook
import eu.akoos.photos.util.WalkRestart
import eu.akoos.photos.util.WalkRetryKick
import eu.akoos.photos.util.boundedDetachedRun
import eu.akoos.photos.util.retryKickDelayMs
import eu.akoos.photos.util.RescanGuard
import eu.akoos.photos.util.settledCloudMiss
import eu.akoos.photos.util.settledLocalMiss
import eu.akoos.photos.util.RetryCause
import eu.akoos.photos.util.retryCauseForFailure
import eu.akoos.photos.util.retryCauseWhenFiled
import eu.akoos.photos.util.sourceMissForDownloadFailure
import eu.akoos.photos.util.sourceMissForUndecodedDownload
import eu.akoos.photos.util.sourceMissForUndecodedLocal
import eu.akoos.photos.data.ml.CloudVideoOriginals
import eu.akoos.photos.data.ml.MlWalkKind
import eu.akoos.photos.data.ml.grabVideoFrame
import eu.akoos.photos.util.SkippedMarker
import eu.akoos.photos.util.SourceSkipReason
import eu.akoos.photos.util.VIDEO_ORIGINAL_FRAME_AT_US
import eu.akoos.photos.util.VIDEO_ORIGINAL_FRAME_TIMEOUT_MS
import eu.akoos.photos.util.VideoFrameGrab
import eu.akoos.photos.util.VideoOriginalPlan
import eu.akoos.photos.util.cloudRevisionOf
import eu.akoos.photos.util.cloudRevisions
import eu.akoos.photos.util.cloudVideoKeys
import eu.akoos.photos.util.settledSkipReason
import eu.akoos.photos.util.skippedPhotosToRetry
import eu.akoos.photos.util.sourceMissForVideoFrame
import eu.akoos.photos.util.videoOriginalDownloadTimeoutMs
import eu.akoos.photos.util.videoOriginalPlan
import eu.akoos.photos.util.videoOriginalOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.localcrypto.LocalFiles
import java.io.BufferedInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.coroutineContext

private const val TAG = "SemanticIndexingSched"

/** Length of the CLIP image embedding each photo is reduced to. */
private const val EMBEDDING_DIM = 512

/**
 * Generation of the embedding model the stored vectors were produced by, kept on every
 * [ImageEmbeddingEntity]. When it is raised the indexer drops the older-generation rows once at the
 * start of a walk and re-embeds them with the current model, so two incompatible vector spaces are
 * never ranked against each other.
 */
const val SEMANTIC_MODEL_VERSION = 2

/** A pending set at least this large hosts the first pass in a foreground service, so a big initial
 *  index survives the app being swiped from Recents. Mirrors the face walk's threshold. */
const val SEMANTIC_INDEX_FOREGROUND_THRESHOLD = 50

/** Where the background semantic-indexing walk currently stands, so a settings card can label it. */
enum class SemanticIndexingState { Idle, WaitingModel, Running, Paused, Done }

/**
 * A snapshot of the indexer's progress. [indexed] out of [total] photos have been embedded in the
 * current pass; both are 0 in the states that do no walk ([SemanticIndexingState.Idle],
 * [SemanticIndexingState.WaitingModel]). [waitingRetry] is how many photos an idle walk left waiting out
 * a retry.
 */
data class SemanticIndexingProgress(
    val state: SemanticIndexingState,
    val indexed: Int,
    val total: Int,
    val waitingRetry: Int = 0,
)

/** How the semantic-search settings card should summarise the walk, kept out of the Compose card so the
 *  state-to-label decision is unit-tested without Android. */
enum class SemanticStatusLabel { WaitingModel, Indexing, Paused, Ready, NotIndexed }

/**
 * The label for the semantic status card. Only a genuine bulk index ([pending] at least
 * [SEMANTIC_INDEX_FOREGROUND_THRESHOLD], the same backlog that also runs the background notification)
 * surfaces as [SemanticStatusLabel.Indexing] or [SemanticStatusLabel.Paused] with a progress bar. A
 * settled walk, or a small residual retrying quietly in the background (a few photos still to download, or
 * newly added ones), reads as [SemanticStatusLabel.Ready] whenever at least one photo is embedded and so
 * searchable; only a truly empty index (fresh, or right after a clear) is [SemanticStatusLabel.NotIndexed].
 * So a large library that settled a few un-downloadable photos short, and every after-the-first index,
 * runs silently and reads as searchable rather than stuck or not indexed. Pure so it is unit-tested
 * without Android.
 */
fun semanticStatusLabel(
    state: SemanticIndexingState,
    indexedCount: Int,
    pending: Int,
): SemanticStatusLabel {
    val bulkIndex = pending >= SEMANTIC_INDEX_FOREGROUND_THRESHOLD
    return when (state) {
        SemanticIndexingState.WaitingModel -> SemanticStatusLabel.WaitingModel
        SemanticIndexingState.Running -> if (bulkIndex) SemanticStatusLabel.Indexing else settledSemanticLabel(indexedCount)
        SemanticIndexingState.Paused -> if (bulkIndex) SemanticStatusLabel.Paused else settledSemanticLabel(indexedCount)
        SemanticIndexingState.Done -> SemanticStatusLabel.Ready
        SemanticIndexingState.Idle -> settledSemanticLabel(indexedCount)
    }
}

private fun settledSemanticLabel(indexedCount: Int): SemanticStatusLabel =
    if (indexedCount > 0) SemanticStatusLabel.Ready else SemanticStatusLabel.NotIndexed

/**
 * Whether a photo whose source failed to load should be recorded embedded (a zero-vector tombstone the
 * search ranks at similarity 0, so a re-run skips it) rather than left pending. It is tombstoned when its
 * load wedged past a decode or decrypt watchdog (a deterministic hang that would re-wedge next pass), or
 * when the load reported a [SourceMiss.PERMANENT] miss: a cloud link, its keys or its revision gone, or
 * an original (cloud or device) the decoder cannot read. Any other [miss] (off Wi-Fi, out of budget, a
 * device file that could not be opened, a transient failure) leaves it pending for a later retry. Pure
 * so it is unit-tested without Android; a copy of the face walk's rule so the semantic rail does not
 * depend on the face file.
 */
internal fun shouldTombstoneOnNullSource(loadTimedOut: Boolean, miss: SourceMiss): Boolean =
    loadTimedOut || miss == SourceMiss.PERMANENT

/**
 * The (device key, cloud key) pairs whose embedding has to follow a photo backed up after it was
 * embedded: every Synced item whose device content URI still holds a row, paired with the linkId the
 * item is keyed by now. A cloud key that already holds a row is not filtered out, unlike the face
 * walk's pairing: [ImageEmbeddingDao.rekeyPhotos] keeps that row and drops the device one, so no
 * device-keyed row is left behind. A guest lists no Synced item, so a guest never pairs anything.
 * Pure so the walk's filter is unit-tested without a database.
 */
internal fun semanticRekeyPairs(
    items: List<GalleryItem>,
    embeddedKeys: Set<String>,
): List<Pair<String, String>> =
    items.asSequence()
        .filterIsInstance<GalleryItem.Synced>()
        .map { it.local.uri to it.cloud.linkId }
        .filter { (oldKey, newKey) -> oldKey != newKey && oldKey in embeddedKeys }
        .toList()

/**
 * Mirrors a landed backup re-key into the walk's skip set: each device key no longer holds a row and
 * each cloud key does (moved there, or kept there), so the Synced photo reads as embedded and is not
 * queued for a second embedding.
 */
internal fun MutableSet<String>.applyRekeyPairs(pairs: List<Pair<String, String>>) {
    for ((oldKey, newKey) in pairs) {
        remove(oldKey)
        add(newKey)
    }
}

/**
 * Walks the whole library once and stores one CLIP image embedding per photo, in the background, only
 * while the AI features and semantic search are both on.
 *
 * The walk mirrors the face-indexing scheduler's bounded shape: a small fixed worker pool drains the
 * not-yet-embedded remainder off the main thread, one photo per turn, so a large library never floods
 * memory or the crypto service. It is idempotent and resumable: the skip set is
 * [ImageEmbeddingDao.scannedKeysForUser], the photo keys already embedded, so a re-run only touches
 * photos it has never looked at. A read error on one photo skips that photo and never aborts the walk.
 *
 * Photo identity is [GalleryItem.stableId] (a cloud linkId or a device content URI), stored on each
 * [ImageEmbeddingEntity.photoKey], so a search hit joins straight back to the timeline. A device photo
 * embedded under its content URI and backed up since keeps its vector: the start of the next walk
 * moves the row to the linkId its Synced item now carries, so the photo is not embedded twice. The row's
 * presence is the scan marker: a successful embed writes the real vector, a decode-unloadable photo or
 * one whose cloud original is permanently unavailable writes a zero-vector tombstone so it is not
 * fetched or re-decoded every pass, and a photo that only failed transiently (a failed or slow download,
 * or an inference wedge) writes nothing and waits out a retry backoff, as a deferred one (off Wi-Fi, out
 * of budget) waits for a later pass.
 *
 * Memory is the hard constraint. Only bounded bitmaps are decoded (long edge ~[SOURCE_MAX_EDGE]), each
 * is recycled at once, the worker pool is tiny, and the single ONNX session is serialised through
 * [mlLock] so at most one inference is ever resident. A device photo is read straight off its local
 * file. A cloud photo is embedded from its full-resolution image: the same download+decrypt the viewer
 * uses fetches it into the `fullres` cache, it is decoded bounded, and the file is deleted right after,
 * so the whole library is never stored. That fetch runs only on Wi-Fi and is rate-limited per pass, one
 * download at a time through [downloadLock]; off Wi-Fi or once the budget is spent the photo is left for
 * a later pass. A cloud video keeps to its still-frame thumbnail, the only bitmap a video container
 * yields.
 */
@Singleton
class SemanticIndexingScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val imageEmbeddingDao: ImageEmbeddingDao,
    private val thumbnailScheduler: ThumbnailDecryptScheduler,
    private val photoDownloadService: PhotoDownloadService,
    private val networkObserver: NetworkObserver,
    private val photoListingDao: PhotoListingDao,
    // A Provider for the same reason the face scheduler needs one: GetGalleryItemsUseCase depends on
    // DrivePhotoRepository, which depends on this scheduler, so a direct injection would be a
    // construction cycle. The Provider defers the use-case's construction to the first walk.
    private val galleryItemsProvider: Provider<GetGalleryItemsUseCase>,
    private val deviceHealth: DeviceHealthPolicy,
    private val mlWalkGate: MlWalkGate,
    // Read only when a walk's tail is about to start another pass, to check the account is still signed in.
    private val accountManager: Provider<AccountManager>,
    private val photoTextDao: PhotoTextDao,
    private val cloudVideoOriginals: CloudVideoOriginals,
) {
    /** Own scope so an unpause kick and the settings watcher outlive the caller that triggered them. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Photos whose last load (or inference) failed transiently, each with its attempts and when it is due
     *  again, so a pass tries never-tried photos first and a failing one waits out its backoff. Saved to
     *  [stateStore] at the end of a pass and taken back by the first pass of a new process; dropped on
     *  [reset], so a rescan or a new account tries everything afresh. */
    private val retryBook = SourceRetryBook()
    private val rescanGuard = RescanGuard()

    /** What the walk keeps between process starts, so a process the system killed does not begin its
     *  backoffs again. */
    private val stateStore by lazy {
        MlWalkStateStore(File(File(context.filesDir, "ml_state"), "semantic_walk.bin"), BuildConfig.VERSION_CODE)
    }

    /** The account whose saved state this process has already taken back, so it is read once. */
    @Volatile private var stateRestoredFor: String? = null

    /** The re-kick a settled walk leaves for its earliest waiting retry. */
    private val retryKick = WalkRetryKick(scope)

    /** Image-model sessions the watchdog has abandoned in this process; once it is reached the walk opens
     *  no more until the next process. */
    private val abandonCap = MlAbandonCap()

    private val semanticModelManager by lazy { SemanticModelManager(context) }

    /** Only ever asked what is on disk: the walk never fetches the text reader's models. */
    private val ocrModelManager by lazy { OcrModelManager(context) }

    /** A zero-vector blob written as a tombstone for a decode-unloadable photo, so it is recorded
     *  embedded (and skipped next pass) without a re-decode. All-zero bytes are 512 little-endian zero
     *  floats; the search ranks it at cosine 0, so it is never a match. */
    private val tombstoneBlob = ByteArray(EMBEDDING_DIM * Float.SIZE_BYTES)

    /** Serialises the ONNX session: it is not safe for concurrent runs, and holding one run at a time
     *  also caps the transient tensor memory an inference allocates. A run the watchdog abandons keeps
     *  its own (immediately replaced) session, so it never shares one with the next run. */
    private val mlLock = Mutex()

    /** A dedicated elastic pool for the native ONNX runs, owned here. A run the per-item watchdog abandons
     *  stays wedged in an uncancellable native call and keeps its thread; keeping those off
     *  [Dispatchers.Default] and [Dispatchers.IO] means a systematic wedge starves neither the UI nor the
     *  loads. Elastic, so a fresh run always gets a thread while an abandoned one lingers. */
    private val mlDispatcher = Executors.newCachedThreadPool(backgroundMlThreadFactory("semantic-ml")).asCoroutineDispatcher()

    /** Caps how many cloud full-res downloads run at once, the same shape the face walk and the photo
     *  download path use, kept separate from [mlLock] so the downloads overlap the serialised inference. */
    private val downloadLock = Semaphore(FULLRES_DOWNLOAD_CONCURRENCY)

    /** One walk at a time: a second trigger while one runs is a no-op instead of stacking a second full
     *  library walk and its item set in memory. */
    private val running = AtomicBoolean(false)

    /** Live mirror of the gate, kept current by [watchSettings] so the per-photo check is a volatile
     *  read rather than a DataStore round trip per item. */
    @Volatile private var aiEnabled = false

    /** In-memory pause, toggled by [setPaused]; there is no persisted semantic pause switch yet, so it
     *  resets to not-paused on a fresh process (turning the feature off is the durable off switch). */
    @Volatile private var paused = false

    /** False once Copy text is switched off, so a pass that set out to read text stops at its next photo.
     *  Whether a pass reads text at all is decided at its start ([textReadingOn]). */
    @Volatile private var textNotSwitchedOff = true

    /** The user's "download full-res on Wi-Fi only" choice (default on). When off, the background walk may
     *  fetch cloud full-res over mobile data too, instead of stalling at the on-device photos off Wi-Fi. */
    @Volatile private var fullresWifiOnly = true

    /** Set by [reset] to stop a running walk promptly on sign-out; cleared at the start of each walk. */
    @Volatile private var stopRequested = false

    /** A resume asked for while a walk was still winding down, which the walk's own tail honours when it
     *  lands so a pause-then-resume never wedges with nothing running, and the last account a walk ran for,
     *  so an unpause can resume without being handed a userId. Both dropped by [reset]. */
    private val restart = WalkRestart()

    private val _progress = MutableStateFlow(SemanticIndexingProgress(SemanticIndexingState.Idle, 0, 0))
    val progress: StateFlow<SemanticIndexingProgress> = _progress.asStateFlow()

    init {
        watchSettings()
        watchNetworkResume()
        // Mirror every progress emit into the copied diagnostics, so an index standing still short of the
        // end is legible there (on a release build, where the logs are stripped) rather than a blind spot.
        scope.launch { progress.collect { SemanticDiagnostics.record(it.state.name, it.indexed, it.total) } }
    }

    /** Keep [aiEnabled] current so a mid-walk toggle is seen on the next per-photo check. */
    private fun watchSettings() {
        scope.launch {
            var textWasOn: Boolean? = null
            context.settingsDataStore.data.collect { prefs ->
                aiEnabled = prefs[SettingsKeys.AI_FEATURES_ENABLED] == true && prefs[SettingsKeys.SEMANTIC_ENABLED] == true
                fullresWifiOnly = prefs[SettingsKeys.FULLRES_WIFI_ONLY] ?: true
                textNotSwitchedOff = prefs[SettingsKeys.OCR_ENABLED] != false
                val textOn = prefs[SettingsKeys.OCR_ENABLED] == true
                // Copy text turned on (by the user, or by its finished model download) after the index
                // settled: a finished walk would not look again until the next trigger, so start the pass
                // that reads the photos' text now.
                if (textWasOn == false && textOn && _progress.value.state == SemanticIndexingState.Done) {
                    scope.launch { restartIfCurrent(restart.lastUserId) }
                }
                textWasOn = textOn
            }
        }
    }

    /** Resume a walk that stalled while off Wi-Fi once the connection becomes unmetered again. An off-Wi-Fi
     *  cloud backlog otherwise sits settled with a residual until a manual trigger or a relaunch, because a
     *  pass that embeds nothing does not re-kick itself. Mirrors the face walk's watcher. Only a signed-in
     *  account has cloud items to defer, so a guest (lastUserId null) never kicks; indexAll collapses an
     *  overlapping call. */
    private fun watchNetworkResume() {
        scope.launch {
            var wasUnmetered = networkObserver.isUnmetered.value
            networkObserver.isUnmetered.collect { nowUnmetered ->
                if (shouldResumeSemanticScanOnUnmetered(wasUnmetered, nowUnmetered)) {
                    restart.lastUserId?.let { uid -> runCatching { indexAll(uid) } }
                }
                wasUnmetered = nowUnmetered
            }
        }
    }

    /**
     * Embed every not-yet-embedded photo for [userId], newest listing first, and while Copy text is on
     * read the text of every photo not read yet from the same decoded frame. A no-op (with the state set
     * accordingly) when the AI features or semantic search are off, when the user has paused indexing, or
     * when the image model is not on the device yet (a later trigger retries once it is). Safe to call
     * repeatedly; overlapping calls collapse to one walk.
     */
    suspend fun indexAll(userId: UserId?) {
        restart.lastUserId = userId
        val prefs = context.settingsDataStore.data.first()
        aiEnabled = prefs[SettingsKeys.AI_FEATURES_ENABLED] == true && prefs[SettingsKeys.SEMANTIC_ENABLED] == true
        fullresWifiOnly = prefs[SettingsKeys.FULLRES_WIFI_ONLY] ?: true
        // Dark when off: no model prep, no enumeration, no walk.
        if (!aiEnabled) { setIdle(); return }
        if (paused) { _progress.value = _progress.value.copy(state = SemanticIndexingState.Paused); return }
        // A walk is already running: ask the active walk to re-kick when it finishes, so a start requested
        // during a winding-down pass is never lost.
        if (!running.compareAndSet(false, true)) { restart.request(); return }
        val walkStartMs = SystemClock.elapsedRealtime()
        // Item time across the parallel workers, all and text-only, so the diagnostics split the walk's wall time.
        val textOnlyMs = AtomicLong(0L)
        val allItemsMs = AtomicLong(0L)
        // This pass supersedes any re-kick an earlier settled pass left for its retries.
        retryKick.cancel()
        stopRequested = false
        // Rows written (real vectors and tombstones) this pass. Each drains one pending item, so a pass
        // that writes any keeps the auto-continue going and a pass that writes none stops cleanly. Zero
        // also means no progress (off Wi-Fi, every attempt failed transiently, or nothing is due).
        val embeddedThisPass = AtomicInteger(0)
        // Text rows written this pass, headway for the auto-continue just as an embedding is.
        val readThisPass = AtomicInteger(0)
        // What this pass's loads came to: files each transient failure for a backoff, and counts the
        // photos left over the download budget.
        val tally = SourcePassTally(retryBook, rescanGuard)
        try {
            val modelFile = semanticModelManager.imageModelFile()
            if (modelFile == null) {
                _progress.value = SemanticIndexingProgress(SemanticIndexingState.WaitingModel, 0, 0)
                return
            }

            val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
            restoreWalkState(account)
            cloudVideoOriginals.pruneFrames()
            cloudVideoOriginals.prunePreviews(account)
            // The model is on the device and a walk is about to run, so this is the choke point to
            // reconcile the stored embeddings' model version: an older-generation row is dropped once
            // here, before anything reads it, and the walk below re-embeds it with the current model.
            runCatching { imageEmbeddingDao.deleteByModelVersionNot(account, SEMANTIC_MODEL_VERSION) }
                .onFailure { Log.w(TAG, "stale-model embedding wipe failed: ${it.message}") }

            val items = runCatching {
                val provider = galleryItemsProvider.get()
                (if (userId == null) provider.invokeLocalOnly() else provider.invoke(userId)).first()
            }.getOrDefault(emptyList())
            val alreadyScanned = runCatching { imageEmbeddingDao.scannedKeysForUser(account).toHashSet() }
                .getOrDefault(HashSet())
            // A device photo backed up to Drive re-appears as Synced under its cloud linkId: its
            // embedding follows it there before the pending set is taken, instead of the walk
            // embedding the photo a second time.
            rekeyBackedUpPhotos(account, items, alreadyScanned)
            rekeyBackedUpText(account, items)
            // A tombstone whose Drive revision changed, or a Drive video's with no reason stored, goes, so
            // the photo is read again.
            runCatching { reopenTombstones(account, items) }
                .onSuccess { alreadyScanned.removeAll(it.toSet()) }
                .onFailure { Log.w(TAG, "tombstone recheck failed: ${it.message}") }
            val readText = textReadingOn(prefs)
            val readKeys = if (!readText) emptySet() else runCatching {
                photoTextDao.readKeysForUser(account, PHOTO_TEXT_MODEL_VERSION).toHashSet()
            }.getOrDefault(HashSet())
            val tombstoneKeys = if (!readText) emptySet() else runCatching {
                imageEmbeddingDao.keysWithEmbedding(account, tombstoneBlob).toHashSet()
            }.getOrDefault(HashSet())
            val pending = semanticWorkItems(items, alreadyScanned, readText, readKeys, tombstoneKeys)
            SemanticDiagnostics.recordTextBacklog(readText, read = readKeys.size, toRead = pending.count { it.read })
            val total = pending.count { it.embed }
            // Progress is cumulative across the auto-continue passes, not per pass: the total is the whole
            // library and the indexed value is how many photos have been embedded so far, so the bar climbs
            // steadily to full instead of resetting each pass.
            val libraryTotal = items.size
            val scannedBefore = libraryTotal - total
            if (pending.isEmpty()) {
                retryBook.clear()
                rescanGuard.clear()
                _progress.value = SemanticIndexingProgress(SemanticIndexingState.Done, libraryTotal, libraryTotal)
                return
            }
            // Never-tried photos go first, then at most SOURCE_RETRIES_PER_PASS of the retries that are due,
            // so photos that keep failing can never take the pass's download budget from ones not yet
            // tried; a retry not yet due sits this pass out.
            val planned = retryBook.planPass(pending, { it.key }, SystemClock.elapsedRealtime(), SOURCE_RETRIES_PER_PASS).queue
            // Once this process has abandoned its cap of sessions, the walk opens no more: the pass embeds
            // nothing and settles until the next process resumes it.
            val halted = abandonCap.reached()
            if (halted) SemanticDiagnostics.recordAbandonedSessions(abandonCap.count(), halted = true)
            val queue = if (halted) emptyList() else planned
            _progress.value = SemanticIndexingProgress(SemanticIndexingState.Running, scannedBefore, libraryTotal)

            // Host a large first pass in a foreground service so it survives the app being swiped from
            // Recents; the service only reports progress and re-triggers, the walk and all gating stay
            // here. A redundant start on the already-running service is a no-op.
            if (queue.count { it.embed } >= SEMANTIC_INDEX_FOREGROUND_THRESHOLD) {
                SemanticIndexingService.start(context, userId)
            }

            // Reassignable holder: a per-item inference timeout abandons the wedged session (leaks it rather
            // than closing it under a live native call) and opens a fresh one for the next item.
            val ml = SemanticMl { ClipImageEncoder(modelFile) }
            // This pass's own reader on the background pool, never the viewer's, so Copy text never waits
            // behind it; its sessions open on the first photo with text and close with the pass.
            val reader = if (readText && queue.any { it.read }) PassReader(OnnxTextRecognizer(context, mlDispatcher, BACKGROUND_ML_INTRA_OP_THREADS)) else null
            val cursor = AtomicInteger(0)
            val processed = AtomicInteger(0)
            val decryptBudget = AtomicInteger(MAX_COLD_DECRYPTS_PER_PASS)
            // Wall clock over the embedding pass, folded into the diagnostics at the end as a photos/min
            // throughput, so a fifty-thousand-photo library's finish time is readable from the snapshot.
            val passStart = SystemClock.elapsedRealtime()
            // Hold the shared model gate for the session-resident window, so a face walk's ONNX sessions
            // and this CLIP session are never both loaded at once (the large-heap OOM risk). Taken after
            // the pending set is computed and released the moment the session is closed. A pass with
            // nothing due (every pending photo waiting out a backoff) loads no model and waits on no gate.
            val gated = queue.isNotEmpty()
            if (gated) mlWalkGate.acquire(MlRail.SEMANTIC)
            try {
                coroutineScope {
                    repeat(WORKER_COUNT) {
                        launch {
                            while (active() && !abandonCap.reached()) {
                                // Gate the walk on the physical/power tier only, not interaction, matching
                                // the face walk: the scan runs serialized on background threads, so viewing
                                // a screen never freezes it; a scroll only holds the next photo until the list
                                // is still. Poll so a pause or sign-out still stops the walk promptly and the
                                // model stays loaded across a short park.
                                var verdict = deviceHealth.mlVerdict()
                                while (active() && !verdict.backgroundWorkAllowed) {
                                    SemanticDiagnostics.recordPark(verdict.reason)
                                    deviceHealth.awaitMlWorkAllowed()
                                    verdict = deviceHealth.mlVerdict()
                                }
                                deviceHealth.awaitScrollQuiet()
                                if (!active()) break
                                val i = cursor.getAndIncrement()
                                if (i >= queue.size) break
                                val work = queue[i]
                                val itemStartMs = SystemClock.elapsedRealtime()
                                try {
                                    indexOne(work, userId, ml, reader, decryptBudget, embeddedThisPass, readThisPass, tally)
                                } catch (e: kotlinx.coroutines.CancellationException) {
                                    throw e
                                } catch (e: Throwable) {
                                    SemanticDiagnostics.recordEmbedFailure()
                                    // A photo whose embed threw waits out a backoff like any transient failure,
                                    // rather than heading the next pass again.
                                    tally.stayed(work.key, SourceMiss.TRANSIENT, SystemClock.elapsedRealtime())
                                    Log.w(TAG, "index ${work.key} failed: ${e.message}")
                                } finally {
                                    val itemMs = SystemClock.elapsedRealtime() - itemStartMs
                                    allItemsMs.addAndGet(itemMs)
                                    if (!work.embed) textOnlyMs.addAndGet(itemMs)
                                }
                                val done = processed.incrementAndGet()
                                if (done % PROGRESS_STRIDE == 0 || done >= queue.size) {
                                    _progress.value = SemanticIndexingProgress(
                                        if (active()) SemanticIndexingState.Running else SemanticIndexingState.Paused,
                                        scannedBefore + embeddedThisPass.get(),
                                        libraryTotal,
                                    )
                                }
                            }
                        }
                    }
                }
            } finally {
                // Retires the live session: closed now when idle, else once the run a cancelled worker left
                // in flight returns. An abandoned one closes itself when its wedged run ends, so no session
                // is freed while a native call still uses it.
                ml.close()
                reader?.recognizer?.close()
                if (gated) mlWalkGate.release(MlRail.SEMANTIC)
            }
            SemanticDiagnostics.recordPass(embeddedThisPass.get(), SystemClock.elapsedRealtime() - passStart)
            SemanticDiagnostics.recordRescanLoops(tally.repeats)
            SemanticDiagnostics.recordSourceBacklog(transientWaiting = retryBook.size(), overBudget = tally.overBudget)

            val indexedNow = scannedBefore + embeddedThisPass.get()
            _progress.value = when {
                !aiEnabled -> SemanticIndexingProgress(SemanticIndexingState.Idle, indexedNow, libraryTotal)
                // Not Done here: a non-drained pass hands off to the next through the tail re-kick, and the
                // drained branch above is the only place that reports Done.
                paused || stopRequested -> SemanticIndexingProgress(SemanticIndexingState.Paused, indexedNow, libraryTotal)
                // A re-kick is coming (this pass wrote a row, or a restart is already queued), so stay
                // Running to match the tail re-kick below and not flap the foreground service.
                embeddedThisPass.get() + readThisPass.get() - tally.repeats > 0 || restart.isRequested() -> SemanticIndexingProgress(SemanticIndexingState.Running, indexedNow, libraryTotal)
                // A full pass that embedded nothing and is not paused means the remainder can't be
                // processed right now (deferred off Wi-Fi, every attempt failed transiently, or every photo
                // left waits out a retry backoff). There is no immediate re-kick in that case, so settle to
                // Idle rather than leave a Running spinner that reads as "scanning forever, stuck at N of M".
                // The pending items stay pending: the tail re-kicks once the earliest retry is due, and any
                // other trigger (Wi-Fi returns, app relaunch, new photos) retries.
                else -> SemanticIndexingProgress(
                    SemanticIndexingState.Idle, indexedNow, libraryTotal, waitingRetry = retryBook.size(),
                )
            }
        } finally {
            val wallMs = SystemClock.elapsedRealtime() - walkStartMs
            val textMs = textShareOfWallMs(wallMs, textOnlyMs.get(), allItemsMs.get())
            BackgroundWorkDiagnostics.record(BackgroundJob.SEARCH_WALK, wallMs - textMs, embeddedThisPass.get())
            if (textMs > 0L || readThisPass.get() > 0) BackgroundWorkDiagnostics.record(BackgroundJob.TEXT_READING, textMs, readThisPass.get())
            if (!stopRequested) saveWalkState(userId?.id ?: PhotoLocationEntity.LOCAL_USER)
            running.set(false)
            // Auto-continue: a full-res walk only downloads a bounded batch per pass, so keep going until
            // the library is drained. A pending resume always re-kicks; otherwise re-kick only while the
            // walk is still permitted and wrote at least one row, which stops cleanly at Done, off Wi-Fi,
            // or on pause. A walk that settles with retries still waiting comes back when the earliest is
            // due. A resume is for the account last asked for, a continuation for this walk's own, and either
            // starts only while that account is still the one signed in ([restartIfCurrent]).
            val resume = restart.take()
            if (resume || (active() && embeddedThisPass.get() + readThisPass.get() - tally.repeats > 0)) {
                val next = if (resume) restart.lastUserId else userId
                scope.launch { restartIfCurrent(next) }
            } else if (active() && !abandonCap.reached()) {
                val now = SystemClock.elapsedRealtime()
                retryKickDelayMs(retryBook.nextDueAfter(now), now)?.let { wait ->
                    retryKick.schedule(wait) { restartIfCurrent(userId) }
                }
            }
        }
    }

    /** Takes back, once per process and account, the photos the last process left waiting out a retry, so a
     *  restart does not begin their backoffs again. What it cannot read counts as nothing saved. */
    private fun restoreWalkState(account: String) {
        if (stateRestoredFor == account) return
        stateRestoredFor = account
        val saved = runCatching { stateStore.read(account) }.getOrNull() ?: return
        retryBook.restore(saved.retries, SystemClock.elapsedRealtime(), System.currentTimeMillis())
    }

    /** Saves what [restoreWalkState] takes back. Best effort: a failed write costs only the backoff. */
    private fun saveWalkState(account: String) {
        if (stateRestoredFor != account) return
        runCatching {
            stateStore.write(
                MlWalkState(account = account, retries = retryBook.export(SystemClock.elapsedRealtime(), System.currentTimeMillis())),
            )
        }.onFailure { Log.w(TAG, "walk state save failed: ${it.message}") }
    }

    /** Starts the pass a walk's tail owes [userId], only while it is still the account last asked for and
     *  still the signed-in one, or the guest while none is ([WalkRestart.mayRestart]). An account read that
     *  fails starts nothing. */
    private suspend fun restartIfCurrent(userId: UserId?) {
        val primary = runCatching { accountManager.get().getPrimaryUserId().first() }.getOrElse { return }
        if (restart.mayRestart(userId, primary)) runCatching { indexAll(userId) }
    }

    /**
     * Persist the pause switch in memory. Pausing lets the running walk stop itself on its next per-photo
     * check; unpausing kicks a fresh walk for the last account.
     */
    fun setPaused(paused: Boolean) {
        this.paused = paused
        if (paused) {
            if (_progress.value.state == SemanticIndexingState.Running) {
                _progress.value = _progress.value.copy(state = SemanticIndexingState.Paused)
            }
        } else {
            stopRequested = false
            restart.lastUserId?.let { uid -> scope.launch { runCatching { indexAll(uid) } } }
        }
    }

    /**
     * Start or resume a walk for [userId] right now, clearing the pause first. Runs on the scheduler's own
     * scope so it outlives the screen, and the one-walk guard collapses a redundant kick into the walk
     * already going.
     */
    fun requestIndex(userId: UserId?) {
        scope.launch {
            paused = false
            stopRequested = false
            // If a walk is still winding down, let its tail re-kick a fresh one rather than no-op here.
            restart.request()
            runCatching { indexAll(userId) }
        }
    }

    /** The photos [userId]'s walk has waiting out a retry, taking back the saved ones first when no pass of
     *  this process has run for the account yet. */
    fun waitingRetryKeys(userId: UserId?): Set<String> = waitingRetryCauses(userId).keys

    /** [waitingRetryKeys] with what each photo's last failure was on. */
    fun waitingRetryCauses(userId: UserId?): Map<String, RetryCause> {
        val account = account(userId)
        restoreWalkState(account)
        return if (stateRestoredFor == account) retryBook.causes() else emptyMap()
    }

    /** The account's photos the walk settled as tombstones, each with why and the revision it read. */
    fun observeSkippedMarkers(userId: UserId?): Flow<List<SkippedMarker>> =
        imageEmbeddingDao.observeMarkersWithEmbedding(account(userId), tombstoneBlob)

    /**
     * Settles [photoKey] for good without reading it, the user's Skip: its retry goes and a tombstone is
     * written unless the photo already holds a row, kept until the photo's Drive [revision] changes.
     */
    suspend fun skipUnreadable(userId: UserId?, photoKey: String, revision: String? = null) {
        val account = account(userId)
        restoreWalkState(account)
        imageEmbeddingDao.insertIfAbsent(
            ImageEmbeddingEntity(
                account, photoKey, tombstoneBlob, SEMANTIC_MODEL_VERSION, System.currentTimeMillis(),
                skipReason = SourceSkipReason.UNREADABLE.code, skipRevision = revision,
            ),
        )
        retryBook.forget(photoKey)
        if (!running.get()) saveWalkState(account)
    }

    /**
     * The user's Try again: the photo's tombstone and waiting retry go, so it counts as never tried and
     * heads the next pass, which starts now unless indexing is off or paused.
     */
    suspend fun retryUnreadable(userId: UserId?, photoKey: String) {
        val account = account(userId)
        restoreWalkState(account)
        imageEmbeddingDao.deleteWithEmbedding(account, photoKey, tombstoneBlob)
        retryBook.forget(photoKey)
        if (!running.get()) saveWalkState(account)
        scope.launch { runCatching { indexAll(userId) } }
    }

    /**
     * Stop any running walk and drop this account's embeddings and the text read off its photos. Called on sign-out just as the other
     * per-account rows are wiped: image embeddings are private derived data, so they leave with the
     * session rather than lingering for the next account. A restart held for the walk's tail goes too, so
     * that tail starts no pass for the account that is leaving.
     */
    suspend fun reset(userId: UserId?) {
        stopRequested = true
        retryKick.cancel()
        retryBook.clear()
        rescanGuard.clear()
        runCatching { stateStore.delete() }
        cloudVideoOriginals.clearFrames()
        stateRestoredFor = null
        restart.reset()
        _progress.value = SemanticIndexingProgress(SemanticIndexingState.Idle, 0, 0)
        SemanticDiagnostics.clear()
        ThemeCacheFiles.deleteAssignments(context, userId?.id ?: PhotoLocationEntity.LOCAL_USER)
        runCatching { imageEmbeddingDao.deleteAllForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER) }
            .onFailure { Log.w(TAG, "embedding wipe on reset failed: ${it.message}") }
        runCatching { photoTextDao.deleteAllForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER) }
            .onFailure { Log.w(TAG, "photo text wipe on reset failed: ${it.message}") }
    }

    /**
     * Does one photo's share of the pass and writes its rows. A source that loaded is embedded under
     * [mlLock] when [SemanticWork.embed] asks and read by [reader] when [SemanticWork.read] does, both from
     * the same bounded bitmap, recycled once the last of the two lets go of it. A source that never loaded
     * is settled only when it will not load next pass either (a corrupt local file, a deterministic
     * decode/decrypt wedge, or a cloud original permanently unavailable): a photo still to embed gets a
     * zero-vector tombstone, a read-only photo an empty text row and never an embedding. A transient miss
     * (a failed or slow download) writes nothing and waits out a backoff, and a defer (off Wi-Fi, out of
     * budget) stays pending. An inference that wedges past the watchdog abandons the session and also
     * waits out a backoff, as does a read that fails short of [PHOTO_TEXT_READ_ATTEMPTS]. [tally] learns
     * one outcome per photo.
     */
    private suspend fun indexOne(
        work: SemanticWork,
        userId: UserId?,
        ml: SemanticMl,
        reader: PassReader?,
        decryptBudget: AtomicInteger,
        embeddedThisPass: AtomicInteger,
        readThisPass: AtomicInteger,
        tally: SourcePassTally,
    ) {
        if (!active()) return
        val item = work.item
        val read = work.read && reader != null && textNotSwitchedOff
        if (!work.embed && !read) return
        // Background semantic indexing yields the process-global crypto gate to interactive decrypts.
        withContext(DecryptPriorityContext(DecryptPriority.BACKGROUND)) {
            val photoKey = work.key
            val account = account(userId)
            val loadTimedOut = AtomicBoolean(false)
            val missNote = SourceMissNote()
            val source = loadSource(item, userId, decryptBudget, loadTimedOut, missNote) ?: run {
                // No source this pass. A device file that opens but will not decode, one whose
                // decode/decrypt wedged past its watchdog, or a cloud item the load reports permanently
                // unavailable, will not load next pass either, so settle it rather than fetch or
                // re-decode it every pass. A transient failure (a device file that could not be opened, a
                // download timeout kept off loadTimedOut) waits out a backoff; a cloud item deferred off
                // Wi-Fi or out of budget stays pending for a later pass.
                val miss = missNote.reason.let {
                    val prior = tally.attempts(photoKey)
                    if (item is GalleryItem.LocalOnly) settledLocalMiss(it, prior) else settledCloudMiss(it, prior)
                }
                if (shouldTombstoneOnNullSource(loadTimedOut.get(), miss)) {
                    val permanent = item !is GalleryItem.LocalOnly && miss == SourceMiss.PERMANENT
                    if (permanent) SemanticDiagnostics.recordPermanentSkip()
                    tally.movedOn(photoKey, permanent)
                    if (work.embed) {
                        writeRow(
                            account, photoKey, tombstoneBlob, embeddedThisPass,
                            skipReason = settledSkipReason(missNote.skip, loadTimedOut.get()),
                            skipRevision = cloudRevisionOf(item),
                        )
                    } else {
                        writeText(account, photoKey, "", readThisPass)
                    }
                } else {
                    if (read) SemanticDiagnostics.recordTextDeferral()
                    tally.stayed(
                    photoKey,
                    miss,
                    SystemClock.elapsedRealtime(),
                    retryCauseWhenFiled(missNote, cloud = item !is GalleryItem.LocalOnly && userId != null, online = networkObserver.isOnline.value),
                )
                }
                return@withContext
            }
            if (read && !work.embed && item is GalleryItem.CloudOnly) SemanticDiagnostics.recordTextCloudLoad()
            val frame = SharedFrame(source, users = (if (work.embed) 1 else 0) + (if (read) 1 else 0))
            // Workers queue for the model holding a loaded photo, so each run waits out a scroll on its own.
            val embedded = if (work.embed) {
                deviceHealth.awaitScrollQuiet()
                embedFrame(frame, ml)
            } else {
                null
            }
            val text = if (read) {
                deviceHealth.awaitScrollQuiet()
                readFrame(frame, requireNotNull(reader))
            } else {
                null
            }

            if (embedded is EmbedResult.Vector) writeRow(account, photoKey, packEmbedding(embedded.values), embeddedThisPass)
            // A reader that has not finished a single read this pass may be what is broken, not the photo, so
            // its failures never settle a photo as holding no text.
            val readSettles = text == TextResult.Failed && reader != null && reader.finished.get() > 0 &&
                photoTextReadSettles(tally.attempts(photoKey))
            when {
                text is TextResult.Found -> writeText(account, photoKey, text.text, readThisPass)
                readSettles -> writeText(account, photoKey, "", readThisPass)
            }
            if (text == TextResult.Failed) SemanticDiagnostics.recordTextFailure()
            if (text == TextResult.Deferred) SemanticDiagnostics.recordTextDeferral()
            when {
                // A photo that waited while the process abandoned its cap of sessions stays pending for the
                // next process, with no backoff.
                embedded == EmbedResult.Halted -> Unit
                // A wedged inference, or a read that failed and may finish next time, is a transient hard
                // failure: the photo waits out a backoff and is retried rather than settled.
                embedded == EmbedResult.Wedged || (text == TextResult.Failed && !readSettles) ->
                    tally.stayed(photoKey, SourceMiss.TRANSIENT, SystemClock.elapsedRealtime())
                !work.embed && text == TextResult.Deferred ->
                    tally.stayed(photoKey, SourceMiss.DEFERRED, SystemClock.elapsedRealtime())
                else -> tally.movedOn(photoKey)
            }
        }
    }

    /**
     * Encodes [frame] under [mlLock]. The native inference is bounded: one wedged ONNX run must not pin
     * the shared lock and freeze every worker. On a timeout control returns here, mlLock releases, the
     * wedged session is ABANDONED (closed only once that native call returns), and the next item opens a
     * fresh one. The detached run lets go of [frame] when it ends, so a leaked run keeps a valid bitmap.
     */
    private suspend fun embedFrame(frame: SharedFrame, ml: SemanticMl): EmbedResult = mlLock.withLock {
        if (abandonCap.reached()) {
            frame.release()
            return@withLock EmbedResult.Halted
        }
        // The lease is released when the detached run ends, so the session is never closed under it, even
        // once the walk is cancelled mid-run.
        val lease = try {
            ml.beginRun()
        } catch (e: Throwable) {
            frame.release()
            throw e
        }
        val encoder = lease.value
        val completed = boundedRun(ML_TIMEOUT_MS, mlDispatcher, onRunEnd = { lease.release(); frame.release() }) {
            encoder.encode(frame.bitmap)
        }
        if (completed == null) {
            SemanticDiagnostics.recordWatchdogTimeout()
            ml.abandon()
            val count = abandonCap.recordAbandon()
            SemanticDiagnostics.recordAbandonedSessions(count, halted = abandonCap.reached())
            if (abandonCap.reached()) Log.w(TAG, "$count sessions abandoned, background index stops until the next start")
            EmbedResult.Wedged
        } else {
            EmbedResult.Vector(completed)
        }
    }

    /**
     * Reads the text on [frame]. The user's own Copy text goes first: no read starts while one is in
     * flight, and one still running after [TEXT_YIELD_MAX_MS] leaves this photo for a later pass. The read
     * runs under [mlLock], so it is never resident beside an embedding, on the background pool, and is
     * terminated after [TEXT_READ_TIMEOUT_MS]. A read that did not run (the reader's models gone from the
     * device) is [TextResult.Deferred], never "no text".
     */
    private suspend fun readFrame(frame: SharedFrame, reader: PassReader): TextResult {
        val clear = withTimeoutOrNull(TEXT_YIELD_MAX_MS) { InteractiveTextReads.awaitIdle() } != null
        if (!clear || !active() || !textNotSwitchedOff) {
            frame.release()
            return TextResult.Deferred
        }
        val timedOut = AtomicBoolean(false)
        val failed = AtomicBoolean(false)
        val blocks = mlLock.withLock {
            boundedRun(TEXT_READ_TIMEOUT_MS, mlDispatcher, timedOut, onRunEnd = frame::release) {
                try {
                    reader.recognizer.recognizeIfReady(frame.bitmap)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "text read failed: ${e.javaClass.simpleName}")
                    failed.set(true)
                    null
                }
            }
        }
        return when {
            timedOut.get() || failed.get() -> TextResult.Failed
            blocks == null -> TextResult.Deferred
            else -> {
                reader.finished.incrementAndGet()
                TextResult.Found(SearchFilter.foldedPhotoText(blocks.map { it.text }))
            }
        }
    }

    /** Upsert one photo's text row (empty when it holds none). [readThisPass] counts only rows stored. */
    private suspend fun writeText(account: String, photoKey: String, text: String, readThisPass: AtomicInteger) {
        val ok = runCatching { photoTextDao.upsert(PhotoTextEntity(account, photoKey, text, PHOTO_TEXT_MODEL_VERSION)) }
            .onFailure { Log.w(TAG, "text upsert $photoKey failed: ${it.message}") }.isSuccess
        if (ok) {
            readThisPass.incrementAndGet()
            SemanticDiagnostics.recordTextRead()
        }
    }

    /**
     * Whether this pass reads the photos' text: the AI features on, Copy text on (an unset choice counts
     * as on when the reader's models are on the device, the rule Settings and the viewer use), and both
     * halves of the reader verified on disk. Only asks what is there; the walk never fetches the models.
     */
    private suspend fun textReadingOn(prefs: Preferences): Boolean {
        textNotSwitchedOff = prefs[SettingsKeys.OCR_ENABLED] != false
        if (prefs[SettingsKeys.AI_FEATURES_ENABLED] != true) return false
        return runCatching {
            (prefs[SettingsKeys.OCR_ENABLED] ?: ocrModelManager.filesPresentQuick()) &&
                ocrModelManager.onDisk(OcrModelComponent.Detection) != null &&
                ocrModelManager.onDisk(OcrModelComponent.Recognition) != null
        }.getOrDefault(false)
    }

    /**
     * Moves each backed-up photo's text from its device content URI to the linkId its Synced item now
     * carries, as [rekeyBackedUpPhotos] does for the embeddings, paired against the rows of every reader
     * generation. A failure is logged and never stops the walk.
     */
    private suspend fun rekeyBackedUpText(account: String, items: List<GalleryItem>) {
        val textKeys = runCatching { photoTextDao.keysForUser(account).toHashSet() }.getOrNull() ?: return
        val pairs = semanticRekeyPairs(items, textKeys)
        if (pairs.isEmpty()) return
        runCatching { photoTextDao.rekeyPhotos(account, pairs) }
            .onFailure { Log.w(TAG, "text rekey on backup failed: ${it.message}") }
    }

    /** Upsert one embedding row (a real vector or a tombstone). The row's presence is the scan marker, so
     *  a successful write drains this pending item; [embeddedThisPass] counts only rows actually stored. */
    private suspend fun writeRow(
        account: String,
        photoKey: String,
        blob: ByteArray,
        embeddedThisPass: AtomicInteger,
        skipReason: SourceSkipReason? = null,
        skipRevision: String? = null,
    ) {
        val ok = runCatching {
            imageEmbeddingDao.upsert(
                ImageEmbeddingEntity(
                    account, photoKey, blob, SEMANTIC_MODEL_VERSION, System.currentTimeMillis(),
                    skipReason = skipReason?.code, skipRevision = skipRevision,
                ),
            )
        }.onFailure { Log.w(TAG, "embedding upsert $photoKey failed: ${it.message}") }.isSuccess
        if (ok) embeddedThisPass.incrementAndGet()
    }

    private fun account(userId: UserId?): String = userId?.id ?: PhotoLocationEntity.LOCAL_USER

    /** Drops the tombstones [skippedPhotosToRetry] picks and returns their keys. */
    private suspend fun reopenTombstones(account: String, items: List<GalleryItem>): List<String> {
        val markers = imageEmbeddingDao.markersWithEmbedding(account, tombstoneBlob)
        if (markers.isEmpty()) return emptyList()
        val reopen = skippedPhotosToRetry(markers, cloudRevisions(items), cloudVideoKeys(items))
        if (reopen.isNotEmpty()) imageEmbeddingDao.deleteByPhotoKeys(account, reopen)
        return reopen
    }

    /**
     * Moves each backed-up photo's embedding from the device content URI it was embedded under to the
     * linkId its Synced item now carries, then mirrors that into [embeddedKeys] so the pending set sees
     * the photo as embedded. When the linkId already holds a row, that row is kept and the URI row is
     * dropped. A zero-vector tombstone moves too, so a device file that would not decode is not fetched
     * again from the cloud every pass once it is backed up. A failure is logged and never stops the
     * walk; the next walk derives the pairs afresh from the table.
     */
    private suspend fun rekeyBackedUpPhotos(
        account: String,
        items: List<GalleryItem>,
        embeddedKeys: MutableSet<String>,
    ) {
        val pairs = semanticRekeyPairs(items, embeddedKeys)
        if (pairs.isEmpty()) return
        runCatching { imageEmbeddingDao.rekeyPhotos(account, pairs) }
            .onSuccess { embeddedKeys.applyRekeyPairs(pairs) }
            .onFailure { Log.w(TAG, "embedding rekey on backup failed: ${it.message}") }
    }

    /**
     * A bounded source bitmap for [item]. A device file (LocalOnly, or the local twin of a Synced pair)
     * is decoded straight off the local original with no crypto. A cloud photo is embedded from its
     * full-resolution image on Wi-Fi (downloaded, decoded bounded, then deleted right away); off Wi-Fi or
     * once the per-pass budget is spent it returns null so the photo is deferred. A cloud video falls back
     * to its still-frame thumbnail, the only bitmap a video container yields. A cloud load that returns
     * null notes why in [miss].
     */
    private suspend fun loadSource(
        item: GalleryItem,
        userId: UserId?,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? = when (item) {
        is GalleryItem.LocalOnly -> loadLocalOnly(item.local.uri, timedOut, miss)
        is GalleryItem.Synced -> decodeLocalBounded(item.local.uri, timedOut)
            ?: decodeLocalVideoFrame(item.local.uri)
            ?: userId?.let { decodeCloud(item.cloud, it, decryptBudget, timedOut, miss) }
        is GalleryItem.CloudOnly -> userId?.let { decodeCloud(item.cloud, it, decryptBudget, timedOut, miss) }
    }

    /**
     * A bounded still frame from a device video, so a video that lives only on the phone is embedded from
     * a frame exactly as a cloud video is from its thumbnail. Tried only after [decodeLocalBounded] returns
     * null. The decode runs detached and the wait is bounded, so a wedged MediaMetadataRetriever frees this
     * worker rather than pinning it.
     */
    private suspend fun decodeLocalVideoFrame(uri: String): Bitmap? {
        val frame = scope.async(Dispatchers.IO) { decodeLocalVideoFrameBlocking(uri) }
        return withTimeoutOrNull(VIDEO_FRAME_TIMEOUT_MS) { frame.await() } ?: run { frame.cancel(); null }
    }

    private fun decodeLocalVideoFrameBlocking(uri: String): Bitmap? = runCatching {
        val readable = eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, Uri.parse(uri))
        (grabVideoFrame(context, readable, 0L, ::sampleSizeFor) as? VideoFrameGrab.Frame)?.bitmap
    }.getOrNull()

    /** Route a cloud item: an image embeds from its full-resolution bytes, a video from its still-frame
     *  thumbnail, or from a frame of its original when Drive holds no thumbnail for it. */
    private suspend fun decodeCloud(
        photo: CloudPhoto,
        userId: UserId,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? =
        if (photo.mimeType.startsWith("video/")) decodeCloudVideo(photo, userId, decryptBudget, timedOut, miss)
        else decodeCloudFullRes(photo, userId, decryptBudget, timedOut, miss)

    /** The face walk's cloud video rule: the thumbnail, else, when Drive holds none, a frame of the
     *  original when it is small enough ([videoOriginalPlan]), and too large otherwise. */
    private suspend fun decodeCloudVideo(
        photo: CloudPhoto,
        userId: UserId,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? {
        // The full frame kept of the original outranks the grid-sized preview made of it.
        cloudVideoOriginals.takeFrame(userId.id, photo, MlWalkKind.SEARCH)?.let { return it }
        decodeCloudBounded(photo.linkId, userId, decryptBudget, timedOut, miss)?.let { return it }
        if (timedOut.get() || miss.reason != SourceMiss.TRANSIENT) return null
        cloudVideoOriginals.lastingSkip(userId.id, photo)?.let { return miss.giveUp(SourceMiss.PERMANENT, it) }
        val probe = cloudVideoOriginals.probe(userId, photo.volumeId, photo.linkId)
        val size = probe.sizeBytes ?: photo.sizeBytes.takeIf { it > 0L }
        val plan = videoOriginalPlan(probe.thumbnail, size)
        val frame = when (plan) {
            VideoOriginalPlan.WAIT -> miss.giveUp(SourceMiss.TRANSIENT, cause = probe.waitCause)
            VideoOriginalPlan.TOO_LARGE -> miss.giveUp(SourceMiss.PERMANENT, SourceSkipReason.TOO_LARGE)
            VideoOriginalPlan.FETCH -> decodeCloudVideoOriginal(photo, userId, requireNotNull(size), decryptBudget, timedOut, miss)
        }
        if (BuildConfig.DEBUG) Log.i(TAG, "video original ${photo.linkId}: ${videoOriginalOutcome(probe.thumbnail, size, plan, frame != null, miss)}")
        return frame
    }

    /** A frame of a cloud video's original, downloaded, read and deleted as the face walk does it, one
     *  video at a time across both walks ([CloudVideoOriginals.originalLock]). */
    private suspend fun decodeCloudVideoOriginal(
        photo: CloudPhoto,
        userId: UserId,
        sizeBytes: Long,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? {
        if (fullresWifiOnly && !networkObserver.currentlyOnWifi()) return miss.giveUp(SourceMiss.DEFERRED)
        return cloudVideoOriginals.withOriginalTurn {
            // While another video had its turn the walk may have stopped, the phone left Wi-Fi, or this video
            // been read.
            if (!active()) return miss.giveUp(SourceMiss.DEFERRED)
            if (fullresWifiOnly && !networkObserver.currentlyOnWifi()) return miss.giveUp(SourceMiss.DEFERRED)
            cloudVideoOriginals.takeFrame(userId.id, photo, MlWalkKind.SEARCH)?.let { return it }
            if (!cloudVideoOriginals.reserveRoomFor(sizeBytes)) return miss.giveUp(SourceMiss.TRANSIENT, cause = RetryCause.OTHER)
            if (!takeBudget(decryptBudget)) return miss.giveUp(SourceMiss.OVER_BUDGET)
            val downloadTimedOut = AtomicBoolean(false)
            val downloadError = AtomicReference<Throwable?>(null)
            val file = downloadLock.withPermit {
                if (!active()) return miss.giveUp(SourceMiss.DEFERRED)
                boundedRun(videoOriginalDownloadTimeoutMs(sizeBytes, DOWNLOAD_TIMEOUT_MS), Dispatchers.IO, downloadTimedOut) {
                    val produced = runCatching { photoDownloadService.downloadFullResPhoto(userId, photo) }
                        .onFailure { downloadError.set(it) }
                        .getOrNull()
                    if (downloadTimedOut.get()) {
                        runCatching { produced?.delete() }
                        runCatching { photoDownloadService.discardPartialDownload(photo.linkId, photo.mimeType) }
                        null
                    } else {
                        produced
                    }
                }
            }
            if (file == null) {
                runCatching { photoDownloadService.discardPartialDownload(photo.linkId, photo.mimeType) }
                return miss.giveUp(
                    sourceMissForDownloadFailure(downloadError.get()),
                    cause = retryCauseForFailure(downloadError.get(), downloadTimedOut.get()),
                )
            }
            try {
                val readable = runCatching { file.open(context).use { it.read() >= 0 } }.getOrDefault(false)
                val grab = if (!readable) {
                    VideoFrameGrab.Unopenable
                } else {
                    boundedRun(VIDEO_ORIGINAL_FRAME_TIMEOUT_MS, Dispatchers.IO, timedOut) {
                        grabVideoFrame(context, file.readableUri(context), VIDEO_ORIGINAL_FRAME_AT_US, ::sampleSizeFor)
                    } ?: return miss.giveUp(SourceMiss.TRANSIENT, SourceSkipReason.UNDECODABLE)
                }
                if (grab is VideoFrameGrab.Frame) {
                    cloudVideoOriginals.keepFrame(userId.id, photo, grab.bitmap, MlWalkKind.SEARCH)
                    return grab.bitmap
                }
                val (reason, skip) = sourceMissForVideoFrame(grab, readable)
                return miss.giveUp(reason, skip)
            } finally {
                runCatching { file.delete() }
                runCatching { photoDownloadService.discardPartialDownload(photo.linkId, photo.mimeType) }
            }
        }
    }

    /**
     * Embed a cloud image from its full-resolution bytes. On Wi-Fi and while the per-pass budget allows,
     * the same download+decrypt the viewer uses writes the file into the `fullres` cache; it is decoded
     * bounded and then deleted right away, so the library is never stored. Off Wi-Fi, out of budget, or on
     * a download failure it returns null and the photo waits for a later pass. The download is serialised
     * through [downloadLock] and spends one unit of the shared per-pass budget. A null return notes why in
     * [miss]: a download the service reports unavailable, or an original the decoder cannot read, is
     * permanent; any other failure is transient.
     */
    private suspend fun decodeCloudFullRes(
        photo: CloudPhoto,
        userId: UserId,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? {
        // Honour the user's "full-res on Wi-Fi only" setting: once it is off, the walk fetches cloud
        // full-res over mobile data too instead of stalling at the on-device photos off Wi-Fi.
        if (fullresWifiOnly && !networkObserver.currentlyOnWifi()) return miss.giveUp(SourceMiss.DEFERRED)
        if (!takeBudget(decryptBudget)) return miss.giveUp(SourceMiss.OVER_BUDGET)
        // A download timeout is transient (a slow or stalled link), unlike a deterministic decode wedge: it
        // gets its own flag, kept off [timedOut], so the item is left pending for a later pass rather than
        // tombstoned. Only the decode below feeds [timedOut].
        val downloadTimedOut = AtomicBoolean(false)
        val downloadError = AtomicReference<Throwable?>(null)
        val file = downloadLock.withPermit {
            if (!active()) return miss.giveUp(SourceMiss.DEFERRED)
            boundedRun(DOWNLOAD_TIMEOUT_MS, Dispatchers.IO, downloadTimedOut) {
                val produced = runCatching { photoDownloadService.downloadFullResPhoto(userId, photo) }
                    .onFailure { downloadError.set(it) }
                    .getOrNull()
                // A download that lands after the watchdog gave up has no consumer, so delete it rather than
                // leave an orphan in the fullres cache.
                if (produced != null && downloadTimedOut.get()) {
                    runCatching { produced.delete() }
                    null
                } else {
                    produced
                }
            }
        } ?: return miss.giveUp(
            sourceMissForDownloadFailure(downloadError.get()),
            cause = retryCauseForFailure(downloadError.get(), downloadTimedOut.get()),
        )
        val unreadable = AtomicBoolean(false)
        return try {
            decodeFileBounded(file.storedFile, timedOut, unreadable)
                ?: miss.giveUp(sourceMissForUndecodedDownload(unreadable.get()), SourceSkipReason.UNDECODABLE.takeIf { unreadable.get() })
        } finally {
            runCatching { file.delete() }
        }
    }

    /** A device-only photo's source: the decoded image, else a video's still frame. When neither comes, the
     *  miss says whether the file is unreadable for good or merely could not be read now. */
    private suspend fun loadLocalOnly(uri: String, timedOut: AtomicBoolean, miss: SourceMissNote): Bitmap? {
        val threw = AtomicBoolean(false)
        decodeLocalBounded(uri, timedOut, threw)?.let { return it }
        decodeLocalVideoFrame(uri)?.let { return it }
        val readable = isLocalReadable(uri)
        return miss.giveUp(
            sourceMissForUndecodedLocal(readable = readable, decodeThrew = threw.get()),
            SourceSkipReason.UNDECODABLE.takeIf { readable },
        )
    }

    private suspend fun isLocalReadable(uri: String): Boolean = withContext(Dispatchers.IO) {
        runCatching { context.contentResolver.openInputStream(eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, Uri.parse(uri)))?.use { true } ?: false }
            .getOrDefault(false)
    }

    /** A bounded decode of a device file, run detached under a watchdog so a decode that wedges frees the
     *  worker and flips [timedOut] rather than pinning it. [threw] flips when the decode threw. */
    private suspend fun decodeLocalBounded(uri: String, timedOut: AtomicBoolean, threw: AtomicBoolean? = null): Bitmap? =
        boundedRun(DECODE_TIMEOUT_MS, Dispatchers.IO, timedOut) { decodeLocalBlocking(uri, threw) }

    private fun decodeLocalBlocking(uri: String, threw: AtomicBoolean? = null): Bitmap? = runCatching {
        val u = Uri.parse(uri)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, u))?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val bmp = context.contentResolver.openInputStream(eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, u))?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return@runCatching null
        val orientation = context.contentResolver.openInputStream(eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, u))?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        orientedBitmap(bmp, orientation)
    }.getOrElse { threw?.set(true); null }

    /** A bounded decode of a cache file, run detached under a watchdog so a decode that wedges frees the
     *  worker and flips [timedOut] rather than pinning it. [unreadable] as for [decodeFileBlocking]. */
    private suspend fun decodeFileBounded(file: File, timedOut: AtomicBoolean, unreadable: AtomicBoolean? = null): Bitmap? =
        boundedRun(DECODE_TIMEOUT_MS, Dispatchers.IO, timedOut) { decodeFileBlocking(file, unreadable) }

    /** Flips [unreadable] when the decoder read the file and could make no image of it (a format it does
     *  not support, or corrupt bytes), as opposed to a decode that threw (out of memory) or a file gone. */
    private fun decodeFileBlocking(file: File, unreadable: AtomicBoolean? = null): Bitmap? = runCatching {
        if (!file.exists() || file.length() <= 0L) return@runCatching null
        // The cache files are encrypted: read through LocalFiles. A file that does not open now is not
        // unreadable (a cache file whose key is gone is deleted there, so it is fetched again).
        // A read that fails part way (a damaged segment) is a miss for now, never "unreadable".
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val sized = LocalFiles.decodeChecked(context, file, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            if (sized.undecodable) unreadable?.set(true)
            return@runCatching null
        }
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight)
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = LocalFiles.decodeChecked(context, file, opts)
        val bmp = decoded.bitmap ?: run {
            if (decoded.undecodable) unreadable?.set(true)
            return@runCatching null
        }
        orientedBitmap(bmp, LocalFiles.exifOrientation(context, file))
    }.getOrNull()

    /**
     * Applies a photo's EXIF orientation to its decoded bitmap, so the encoder sees the image upright and
     * the vector describes what the viewer shows. Returns the input untouched for the no-rotation case.
     */
    private fun orientedBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
        val m = android.graphics.Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> m.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> m.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> m.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> m.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> m.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { m.postRotate(90f); m.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_TRANSVERSE -> { m.postRotate(270f); m.postScale(-1f, 1f) }
            else -> return bitmap
        }
        return runCatching {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
            if (rotated != bitmap) bitmap.recycle()
            rotated
        }.getOrDefault(bitmap)
    }

    /**
     * Decode a cloud video's still-frame thumbnail, preferring the HD (Type 2) thumbnail so the embedding
     * reads more detail than the gallery's Type 1 thumbnail carries. A warm HD file is a plain decode; a
     * cold one is decrypted through the gallery's bounded HD decrypt (same crypto semaphore and libgojni
     * lock), rate-limited per pass. When the budget is spent the item falls back to a warm Type 1 thumbnail
     * or is left for a later pass, and a revision with no Type 2 thumbnail falls back to the Type 1 path. A
     * row still missing its cipher material spends no budget. A null return notes why in [miss].
     */
    private suspend fun decodeCloudBounded(
        linkId: String,
        userId: UserId,
        decryptBudget: AtomicInteger,
        timedOut: AtomicBoolean,
        miss: SourceMissNote,
    ): Bitmap? {
        val hdCached = cloudHdThumbFile(linkId)
        if (hdCached.exists() && hdCached.length() > 0L) {
            decodeWarmThumbnail(hdCached, timedOut)?.let { return it }
            if (timedOut.get()) return null
        }

        // The cipher material comes off the listing row, read before any budget is spent: a row still
        // missing it (a later listing refresh fills it in) has nothing to decrypt, so it costs the pass
        // no budget and waits out a backoff, still embedding off a warm Type 1 thumbnail meanwhile.
        val entity = runCatching { photoListingDao.getByLinkId(linkId) }.getOrNull()
        val contentKeyPacket = entity?.contentKeyPacket
        val encNodeKey = entity?.encNodeKey
        val encNodePass = entity?.encNodePassphrase
        val parentLinkId = entity?.parentLinkId
        if (entity == null || contentKeyPacket == null || encNodeKey == null || encNodePass == null || parentLinkId == null) {
            val warmT1 = cloudThumbFile(linkId)
            return if (warmT1.exists() && warmT1.length() > 0L) decodeWarmThumbnail(warmT1, timedOut) else null
        }

        if (!takeBudget(decryptBudget)) {
            val warmT1 = cloudThumbFile(linkId)
            return if (warmT1.exists() && warmT1.length() > 0L) {
                decodeWarmThumbnail(warmT1, timedOut) ?: miss.giveUp(SourceMiss.OVER_BUDGET)
            } else {
                miss.giveUp(SourceMiss.OVER_BUDGET)
            }
        }

        val hdProduced = boundedRun(DECRYPT_TIMEOUT_MS, Dispatchers.IO, timedOut) {
            runCatching {
                thumbnailScheduler.decryptHdThumbnailToFileBounded(
                    userId = userId,
                    linkId = linkId,
                    volumeId = entity.volumeId,
                    contentKeyPacketBase64 = contentKeyPacket,
                    encNodeKey = encNodeKey,
                    encNodePass = encNodePass,
                    parentLinkId = parentLinkId,
                )
            }.getOrNull()
        }
        if (!hdProduced.isNullOrBlank()) {
            decodeWarmThumbnail(cloudHdThumbFile(linkId), timedOut)?.let { return it }
            if (timedOut.get()) return null
        }

        val warmT1 = cloudThumbFile(linkId)
        if (warmT1.exists() && warmT1.length() > 0L) {
            decodeWarmThumbnail(warmT1, timedOut)?.let { return it }
            if (timedOut.get()) return null
        }
        val serverUrl = entity.serverThumbnailUrl ?: return null
        val produced = boundedRun(DECRYPT_TIMEOUT_MS, Dispatchers.IO, timedOut) {
            runCatching {
                thumbnailScheduler.decryptThumbnailToFileBounded(
                    userId = userId,
                    linkId = linkId,
                    volumeId = entity.volumeId,
                    serverUrl = serverUrl,
                    serverToken = entity.serverThumbnailToken,
                    contentKeyPacketBase64 = contentKeyPacket,
                    encNodeKey = encNodeKey,
                    encNodePass = encNodePass,
                    parentLinkId = parentLinkId,
                )
            }.getOrNull()
        } ?: return null
        return if (produced.isNotBlank()) decodeWarmThumbnail(cloudThumbFile(linkId), timedOut) else null
    }

    /** Decodes a cached thumbnail, deleting it when the decoder read it and could make no image of it, so
     *  the next fetch replaces it instead of answering with it again. */
    private suspend fun decodeWarmThumbnail(file: File, timedOut: AtomicBoolean): Bitmap? {
        val unreadable = AtomicBoolean(false)
        return decodeFileBounded(file, timedOut, unreadable) ?: run {
            if (unreadable.get()) runCatching { file.delete() }
            null
        }
    }

    private fun cloudThumbFile(linkId: String): File =
        File(File(context.cacheDir, "thumbnails"), "thumb_${safeFileId(linkId)}.jpg")

    private fun cloudHdThumbFile(linkId: String): File =
        File(File(context.cacheDir, "thumbnails"), "thumb_hd_${safeFileId(linkId)}.jpg")

    /** Power-of-two downsample that lands the decoded long edge in [SOURCE_MAX_EDGE, 2*SOURCE_MAX_EDGE):
     *  enough detail for the encoder without ever holding a full-resolution bitmap. */
    private fun sampleSizeFor(width: Int, height: Int): Int {
        val longEdge = maxOf(width, height)
        var sample = 1
        while (longEdge / (sample * 2) >= SOURCE_MAX_EDGE) sample *= 2
        return sample
    }

    /** Claim one unit of the per-pass cold-decrypt budget, or false when it is spent. */
    private fun takeBudget(budget: AtomicInteger): Boolean {
        while (true) {
            val current = budget.get()
            if (current <= 0) return false
            if (budget.compareAndSet(current, current - 1)) return true
        }
    }

    /** True while a walk may keep going: not stopping, AI + semantic on, not paused. */
    private fun active(): Boolean = !stopRequested && aiEnabled && !paused

    private fun setIdle() {
        _progress.value = SemanticIndexingProgress(SemanticIndexingState.Idle, 0, 0)
    }

    /**
     * Run [block] detached and wait at most [timeoutMs] for it, so a blocking or wedged call (a native
     * ONNX inference, a bitmap decode, a cloud download, a decrypt) frees this worker instead of pinning
     * it: one pathological item then releases the shared lock and the walk moves on. Returns the block's
     * result, or null when the block returned null. On a true timeout it flips [timedOut], cancels the
     * wait, and returns null; the abandoned work keeps running on its own detached coroutine (a wedged
     * native call cannot be cancelled). [onRunEnd] runs exactly once when the detached run itself is over
     * (see [boundedDetachedRun]), which is how an inference releases its session's lease. The caller's
     * decrypt priority rides into the detached context so a background load stays background at the
     * crypto gate.
     */
    private suspend fun <T> boundedRun(
        timeoutMs: Long,
        dispatcher: CoroutineDispatcher,
        timedOut: AtomicBoolean? = null,
        onRunEnd: (() -> Unit)? = null,
        block: suspend CoroutineScope.() -> T,
    ): T? = boundedDetachedRun(
        scope,
        dispatcher + (coroutineContext[DecryptPriorityContext] ?: EmptyCoroutineContext),
        timeoutMs,
        timedOut,
        onRunEnd,
        block,
    )

    private fun packEmbedding(vector: FloatArray): ByteArray {
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in vector) buffer.putFloat(value)
        return buffer.array()
    }

    /**
     * Holds a walk's image encoder as a reassignable reference, so a per-item inference timeout can abandon
     * the wedged session and open a fresh one. A native run cannot be cancelled and keeps using its ONNX
     * session after its caller has gone (the watchdog gave up, or the walk was cancelled), so a session is
     * never closed under a run (a native use-after-free). Every detached run holds a lease on its encoder
     * ([beginRun]) that its completion releases; [abandon] and [close] both retire the live encoder, which
     * closes at once when idle, else when its last run returns, and the next [beginRun] opens a fresh one.
     */
    /** A loaded source shared by the embedding and the text read, recycled once the last of its [users]
     *  lets go of it, so neither recycles a bitmap the other is still reading. */
    private class SharedFrame(val bitmap: Bitmap, users: Int) {
        private val left = AtomicInteger(users)

        fun release() {
            if (left.decrementAndGet() == 0 && !bitmap.isRecycled) bitmap.recycle()
        }
    }

    /** A pass's own text reader and how many reads it has finished, which tells a photo the reader
     *  cannot finish from a reader that finishes nothing. */
    private class PassReader(val recognizer: OnnxTextRecognizer) {
        val finished = AtomicInteger(0)
    }

    private sealed interface EmbedResult {
        class Vector(val values: FloatArray) : EmbedResult

        /** The inference ran past its watchdog and its session was abandoned. */
        data object Wedged : EmbedResult

        /** The process has abandoned its cap of sessions, so no inference was started. */
        data object Halted : EmbedResult
    }

    private sealed interface TextResult {
        class Found(val text: String) : TextResult

        /** The read ran past its timeout or threw. */
        data object Failed : TextResult

        /** No read ran: Copy text was busy or switched off, or the reader's models are gone. */
        data object Deferred : TextResult
    }

    private class SemanticMl(openEncoder: () -> ClipImageEncoder) : AutoCloseable {
        private val encoders = GuardedSessionHolder(openEncoder)

        /** Opens the live encoder if needed and counts one run on it; the run's end must call the release. */
        fun beginRun(): SessionLease<ClipImageEncoder> = encoders.lease { it }

        /** A run on the live session timed out: retire it (closed when that run ends) so the next run opens
         *  a fresh one. */
        fun abandon() = encoders.retire()

        override fun close() = encoders.retire()
    }

    private companion object {
        /** Worker pool size. Three keeps a few photos moving through the download / decode / ONNX pipeline
         *  at once while the ONNX session itself stays serialised by [mlLock]. */
        const val WORKER_COUNT = 3

        /** How many cloud full-res downloads may run at once, so a cloud scan does not crawl one file at a
         *  time; the ONNX inference each feeds stays serialised. */
        const val FULLRES_DOWNLOAD_CONCURRENCY = 3

        /** Long edge the source bitmap is bounded to: big enough for the encoder's square crop while still
         *  bounding a couple of resident bitmaps to a cheap size. */
        const val SOURCE_MAX_EDGE = 1600

        /** Update the progress flow every this many photos, so a large pass does not churn the flow. */
        const val PROGRESS_STRIDE = 20

        /** Cold cloud thumbnails a single pass will decrypt inline, so the whole-library walk cannot flood
         *  the crypto service; the rest wait for a later pass once their thumbnail has warmed. */
        const val MAX_COLD_DECRYPTS_PER_PASS = 64

        /** Hard ceiling on one device-video still-frame decode, so a malformed file that hangs
         *  MediaMetadataRetriever frees the worker instead of pinning it. */
        const val VIDEO_FRAME_TIMEOUT_MS = 10_000L

        /** Hard ceiling on one photo's native inference. Generous, so a slow but valid run on a large image
         *  is never falsely skipped; only a true multi-second wedge trips it, freeing the shared ML lock and
         *  the worker rather than freezing every worker on one item. */
        const val ML_TIMEOUT_MS = 30_000L

        /** Hard ceiling on one photo's text read, above what a dense page takes on a slow phone; past it the
         *  run is terminated and the photo retried, then stored as holding no text. */
        const val TEXT_READ_TIMEOUT_MS = 60_000L

        /** How long a text read waits for the user's own Copy text to finish before leaving the photo for a
         *  later pass. */
        const val TEXT_YIELD_MAX_MS = 30_000L

        /** Hard ceiling on one bitmap decode (a device file or a cloud cache file), so a decode that wedges
         *  frees the worker instead of pinning it. */
        const val DECODE_TIMEOUT_MS = 20_000L

        /** Hard ceiling on one cloud full-res download. Generous, since a large original over a slow link
         *  can legitimately take a while; a trip leaves the item pending for a later pass. */
        const val DOWNLOAD_TIMEOUT_MS = 120_000L

        /** Hard ceiling on one cloud thumbnail decrypt, so a wedged decrypt frees the worker instead of
         *  pinning it. */
        const val DECRYPT_TIMEOUT_MS = 20_000L
    }
}

/** The part of a walk's [wallMs] its text-only photos took: their share of the item time summed over the workers. */
internal fun textShareOfWallMs(wallMs: Long, textItemsMs: Long, allItemsMs: Long): Long =
    if (allItemsMs <= 0L || textItemsMs <= 0L) 0L else (wallMs * textItemsMs.coerceAtMost(allItemsMs) / allItemsMs).coerceAtLeast(0L)

/** True only on the edge where the network becomes unmetered, so a walk deferred while off Wi-Fi resumes
 *  on reconnect rather than staying settled, without kicking on the initial replayed state. Mirrors the
 *  face walk's predicate. */
internal fun shouldResumeSemanticScanOnUnmetered(wasUnmetered: Boolean, nowUnmetered: Boolean): Boolean =
    !wasUnmetered && nowUnmetered
