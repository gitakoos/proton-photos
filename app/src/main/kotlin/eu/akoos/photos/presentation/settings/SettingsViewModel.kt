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

import android.content.Context
import android.os.Environment
import android.os.StatFs
import androidx.appcompat.app.AppCompatDelegate
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkManager
import coil.imageLoader
import eu.akoos.photos.data.sharedbackup.FaceDataDelete
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.launch
import eu.akoos.photos.util.SignOutCleanup
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.telemetry.domain.usecase.IsTelemetryEnabled
import me.proton.core.user.domain.usecase.GetUser
import me.proton.core.user.domain.usecase.ObserveUser
import eu.akoos.photos.R
import eu.akoos.photos.data.db.dao.FaceDao
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import eu.akoos.photos.data.db.dao.FaceScanDao
import eu.akoos.photos.data.db.dao.PersonDao
import eu.akoos.photos.data.db.dao.NotPersonDao
import eu.akoos.photos.data.db.dao.PersonCoverDao
import eu.akoos.photos.data.db.dao.PersonManualPhotoDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.face.FaceEmbeddingModelManager
import eu.akoos.photos.data.face.FaceModelAssets
import eu.akoos.photos.data.face.FaceReattachSnapshot
import eu.akoos.photos.data.face.FaceIndexingProgress
import eu.akoos.photos.data.face.FaceIndexingScheduler
import eu.akoos.photos.data.face.FaceIndexingState
import eu.akoos.photos.data.face.FACE_INDEX_FOREGROUND_THRESHOLD
import eu.akoos.photos.data.face.FaceModelManager
import eu.akoos.photos.data.face.FaceModelPreparation
import eu.akoos.photos.data.mlsync.MlDriveFileKind
import eu.akoos.photos.data.mlsync.MlSyncFacePause
import eu.akoos.photos.data.mlsync.MlSyncSignOut
import eu.akoos.photos.data.ocr.OcrModelComponent
import eu.akoos.photos.data.ocr.OcrModelManager
import eu.akoos.photos.data.ocr.OcrModelOutcome
import eu.akoos.photos.data.semantic.SemanticIndexingProgress
import eu.akoos.photos.data.semantic.SemanticIndexingState
import eu.akoos.photos.data.semantic.SEMANTIC_INDEX_FOREGROUND_THRESHOLD
import eu.akoos.photos.data.semantic.SemanticIndexingScheduler
import eu.akoos.photos.data.semantic.SemanticModelAssets
import eu.akoos.photos.data.semantic.SemanticModelManager
import eu.akoos.photos.data.semantic.SemanticModelPreparation
import eu.akoos.photos.service.ModelDownloadService
import eu.akoos.photos.util.MlRail
import eu.akoos.photos.util.MlWalkGate
import eu.akoos.photos.util.ModelDownloadKind
import eu.akoos.photos.util.ModelDownloadPhase
import eu.akoos.photos.util.ModelDownloadState
import eu.akoos.photos.data.hidden.HiddenVaultJournal
import eu.akoos.photos.data.hidden.HiddenVaultLeftovers
import eu.akoos.photos.data.offline.OfflineStorageManager
import eu.akoos.photos.data.preferences.AccountScopedPreferences
import eu.akoos.photos.data.preferences.CompressionPreferences
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.preferences.syncEffectivelyEnabled
import eu.akoos.photos.data.upload.compression.VideoEncoderCapabilities
import eu.akoos.photos.presentation.lock.AppLockManager
import eu.akoos.photos.presentation.lock.AppLockSettings
import eu.akoos.photos.presentation.lock.appLockChangeNeedsAuth
import eu.akoos.photos.service.ScreenshotOverlayService
import eu.akoos.photos.domain.entity.UploadCompressionTier
import eu.akoos.photos.domain.entity.compression.VideoCodecChoice
import kotlinx.coroutines.flow.combine
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.NewsRepository
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.domain.model.PersonSummary
import eu.akoos.photos.domain.usecase.FreeUpSpaceUseCase
import eu.akoos.photos.domain.usecase.GetGalleryItemsUseCase
import eu.akoos.photos.domain.usecase.ObservePeopleUseCase
import eu.akoos.photos.domain.usecase.isNameableCluster
import eu.akoos.photos.domain.usecase.ReconcileSyncStateUseCase
import eu.akoos.photos.domain.usecase.UploadPendingUseCase
import eu.akoos.photos.domain.usecase.UploadStatus
import eu.akoos.photos.presentation.gallery.FaceBox
import eu.akoos.photos.presentation.gallery.PersonUi
import eu.akoos.photos.util.DeviceHealthPolicy
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.HealthBlockReason
import eu.akoos.photos.util.heavyMlBlockReason
import eu.akoos.photos.util.retryOnDbTear
import eu.akoos.photos.widget.PhotoWidgetUpdateWorker
import eu.akoos.photos.worker.FreeUpSpaceWorker
import eu.akoos.photos.worker.SyncWorker
import eu.akoos.photos.util.FaceDiagnostics
import javax.inject.Inject

/** The people streams' label in the logs and the copied diagnostics. */
private const val PEOPLE_TEAR_TAG = "SettingsPeople"

/**
 * The face card's state after folding [FaceIndexingProgress] together with the live device health.
 * [blockReason] names why heavy indexing is parked, which the scheduler alone cannot tell the card: it
 * keeps reporting [FaceIndexingState.Running] while it stands down for health. [actionEnabled] is false
 * while a persistent block holds, so the card greys out a pause / resume that would not lift it.
 */
data class FaceIndexingUi(
    val state: FaceIndexingState,
    val indexed: Int,
    val total: Int,
    val blockReason: HealthBlockReason,
    val actionEnabled: Boolean,
    /** The count is faces being placed into groups, not photos scanned. */
    val grouping: Boolean = false,
    /** The walk stopped because its remaining photos are only in Drive and wait for Wi-Fi. */
    val waitingForWifi: Boolean = false,
    /** How many photos the idle walk left waiting out a retry. */
    val waitingRetry: Int = 0,
)

/**
 * Whether the face card says the scan stopped short with photos waiting for another try: an idle walk, or
 * one running over a remainder too small for its own progress line, with any photo waiting out a retry. The
 * card then keeps the bar, the counts and Pause, so a scan that stopped short never reads as finished.
 */
internal fun faceScanWaitsForRetry(ui: FaceIndexingUi): Boolean =
    ui.waitingRetry > 0 && ui.total > 0 && when (ui.state) {
        FaceIndexingState.Idle -> true
        FaceIndexingState.Running ->
            !ui.grouping && (ui.total - ui.indexed).coerceAtLeast(0) < FACE_INDEX_FOREGROUND_THRESHOLD
        else -> false
    }

/**
 * Whether the search card says the index stopped short with photos waiting for another try: an idle walk, or
 * one running over a remainder too small for its own progress bar, with any photo waiting out a retry.
 */
internal fun semanticScanWaitsForRetry(progress: SemanticIndexingProgress, waitingRetry: Int): Boolean =
    waitingRetry > 0 && progress.total > 0 && when (progress.state) {
        SemanticIndexingState.Idle -> true
        SemanticIndexingState.Running ->
            (progress.total - progress.indexed).coerceAtLeast(0) < SEMANTIC_INDEX_FOREGROUND_THRESHOLD
        else -> false
    }

/**
 * Whether face scanning reads as paused, with the Resume action on the face card and "Paused" on the
 * machine-learning page's face row: whenever the pause switch is on ([pauseSwitchOn]), whoever turned it on
 * (the Pause button, the notification's Stop, or a restore from Drive), and whenever the scheduler reports its
 * walk paused ([state]), however few photos are left. A walk that stopped at the switch reports 0 of 0 photos,
 * which the bulk-scan controls alone never show, so a paused scan always has its way back here.
 */
internal fun faceScanPausedRow(pauseSwitchOn: Boolean, state: FaceIndexingState): Boolean =
    pauseSwitchOn || state == FaceIndexingState.Paused

@HiltViewModel
class SettingsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workManager: WorkManager,
    private val freeUpSpace: FreeUpSpaceUseCase,
    private val accountManager: AccountManager,
    private val reconcile: ReconcileSyncStateUseCase,
    private val upload: UploadPendingUseCase,
    private val observeUser: ObserveUser,
    private val getUser: GetUser,
    private val isTelemetryEnabled: IsTelemetryEnabled,
    private val syncStateRepo: SyncStateRepository,
    private val appLockManager: AppLockManager,
    private val localMediaRepo: LocalMediaRepository,
    private val cloudRepo: DrivePhotoRepository,
    private val photoListingDao: PhotoListingDao,
    private val cloudTrashService: eu.akoos.photos.data.repository.drive.CloudTrashService,
    private val offlineStore: OfflineStorageManager,
    private val hiddenStorage: eu.akoos.photos.data.hidden.HiddenStorageManager,
    private val hiddenVaultJournal: HiddenVaultJournal,
    private val hiddenVaultRestorer: eu.akoos.photos.data.hidden.HiddenVaultRestorer,
    private val vaultRescueNotifier: eu.akoos.photos.data.hidden.VaultRescueNotifier,
    private val faceIndexingScheduler: FaceIndexingScheduler,
    private val deviceHealth: DeviceHealthPolicy,
    private val personDao: PersonDao,
    private val faceDao: FaceDao,
    private val imageEmbeddingDao: ImageEmbeddingDao,
    private val faceScanDao: FaceScanDao,
    private val personManualPhotoDao: PersonManualPhotoDao,
    private val notPersonDao: NotPersonDao,
    private val personCoverDao: PersonCoverDao,
    private val observePeopleUseCase: ObservePeopleUseCase,
    private val peopleListCache: eu.akoos.photos.domain.usecase.PeopleListCache,
    private val getGalleryItems: GetGalleryItemsUseCase,
    private val newsRepository: NewsRepository,
    private val networkObserver: NetworkObserver,
    private val semanticIndexingScheduler: SemanticIndexingScheduler,
    private val modelDownloadState: ModelDownloadState,
    private val mlWalkGate: MlWalkGate,
    private val mlSyncSignOut: MlSyncSignOut,
    private val videoEncoderCapabilities: VideoEncoderCapabilities,
    private val faceDataDelete: FaceDataDelete,
    private val firstScanGate: eu.akoos.photos.data.sharedbackup.FirstScanDriveGate,
    @eu.akoos.photos.di.AppScope private val appScope: kotlinx.coroutines.CoroutineScope,
    private val vaultDriveCopies: eu.akoos.photos.data.hidden.HiddenVaultDriveCopies,
) : ViewModel() {

    private val _uiState = MutableStateFlow(SettingsUiState())
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    /** True while there is unread news, for the banner above the Settings page's News row. Mirrors the
     *  settings-icon dot (0 while news is off), so reading the news clears both. */
    val newsUnread: StateFlow<Boolean> = newsRepository.observeUnreadCount()
        .map { it > 0 }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    /** Model-presence checks for the per-feature AI gates. Built from [context] rather than injected,
     *  matching the editor and the indexing scheduler, since they carry no state worth sharing and are
     *  only ever asked whether their files are on disk. */
    private val ocrModelManager by lazy { OcrModelManager(context) }
    private val faceModelManager by lazy { FaceModelManager(context) }
    private val faceEmbeddingModelManager by lazy { FaceEmbeddingModelManager(context) }
    private val semanticModelManager by lazy { SemanticModelManager(context) }

    /** Where the background face indexer stands, surfaced verbatim from the scheduler so the AI
     *  settings panel can label its state and offer pause / resume. */
    val faceIndexingProgress: StateFlow<FaceIndexingProgress> = faceIndexingScheduler.progress

    /** Where the background semantic indexer stands, surfaced verbatim from the scheduler so the
     *  semantic-search sub-page can label its state and offer pause / resume. Mirrors
     *  [faceIndexingProgress]. */
    val semanticIndexingProgress: StateFlow<SemanticIndexingProgress> = semanticIndexingScheduler.progress

    /** How many photos the search walk has waiting out a retry, read from the same place as the list of files
     *  that could not be read, again whenever the walk's progress moves. */
    val semanticWaitingRetry: StateFlow<Int> = waitingRetryCount(
        semanticIndexingScheduler.progress.map { listOf(it.state, it.indexed, it.total, it.waitingRetry) },
    ) { userId -> semanticIndexingScheduler.waitingRetryKeys(userId).size }

    /** How many photos are embedded for the active account, or the guest's local partition. Lets the
     *  status card tell a searchable library from an empty index even before a walk reports progress, so a
     *  settled index that stopped a few un-downloadable photos short still reads as ready, not "not
     *  indexed". Re-resolves on an account switch. */
    val semanticIndexedCount: StateFlow<Int> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId -> imageEmbeddingDao.observeCountForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    /** Which background ML walk holds the shared model gate right now (or null when free). The face and
     *  semantic walks share one gate so their ONNX sessions are never both resident, so whichever asked
     *  second waits; its card reads this to say it is standing by for the other task rather than looking
     *  frozen. */
    val mlActiveRail: StateFlow<MlRail?> = mlWalkGate.activeRail

    /** [count] for the signed-in account, or the guest, run again each time the walk's [progress] moves; 0 when it fails. */
    private fun waitingRetryCount(progress: Flow<*>, count: suspend (me.proton.core.domain.entity.UserId?) -> Int): StateFlow<Int> =
        accountManager.getPrimaryUserId()
            .distinctUntilChanged()
            .flatMapLatest { userId ->
                progress.distinctUntilChanged().mapLatest { runCatching { count(userId) }.getOrDefault(0) }
            }
            .distinctUntilChanged()
            .flowOn(Dispatchers.Default)
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    /** The face card's view, folding the scheduler's progress together with the live device health so
     *  the card can name a health pause the walk itself never reports (it keeps emitting
     *  [FaceIndexingState.Running] while parked for health) and grey out a control that pressing would
     *  not help. A persistent block (low battery, warm, power saver) disables the action; a transient
     *  interaction pause or a clear device leaves it enabled. */
    val faceIndexingUi: StateFlow<FaceIndexingUi> =
        combine(
            faceIndexingScheduler.progress,
            deviceHealth.snapshot,
            deviceHealth.mlChargingOnly,
            waitingRetryCount(
                faceIndexingScheduler.progress.map { listOf(it.state, it.indexed, it.total, it.waitingRetry) },
            ) { userId -> faceIndexingScheduler.waitingRetryKeys(userId).size },
        ) { p, snap, chargingOnly, waitingRetry ->
            val blockReason = heavyMlBlockReason(snap, chargingOnly = chargingOnly)
            FaceIndexingUi(
                state = p.state,
                indexed = p.indexed,
                total = p.total,
                blockReason = blockReason,
                actionEnabled = !blockReason.isPersistent,
                grouping = p.grouping,
                waitingForWifi = p.waitingForWifi,
                waitingRetry = waitingRetry,
            )
        }.stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000L),
            FaceIndexingUi(FaceIndexingState.Idle, 0, 0, HealthBlockReason.NONE, actionEnabled = true),
        )

    /** Whether the face scan's pause switch is on, read from the store itself: the scheduler reports Paused
     *  only once a walk in this process has stopped at the switch ([faceScanPausedRow]). */
    val faceIndexingPaused: StateFlow<Boolean> = context.settingsDataStore.data
        .map { it[SettingsKeys.FACE_INDEXING_PAUSED] == true }
        .catch { emit(false) }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    /** How many people the face clustering has grouped for the active account, or for the guest's
     *  local partition when signed out. Re-resolves on an account switch so the panel never carries
     *  the previous account's count. */
    val peopleCount: StateFlow<Int> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            // Count exactly the named people the tiles beside this figure show, so the header and the
            // row agree: unnamed clusters have no tile, and the Unsorted bucket is not a person. A guest
            // counts under the local partition, so the header matches the tiles it sits over.
            personDao.observeNamedPeopleForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER)
                .retryOnDbTear(PEOPLE_TEAR_TAG, onRetry = { FaceDiagnostics.recordDbTear(PEOPLE_TEAR_TAG, it) })
                .map { namedPeopleCount(it) }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    /** The clustered people resolved to face-crop tiles for the AI panel. Feeds the gallery's own
     *  [ObservePeopleUseCase] against the shared library, so the panel shows the same faces the People
     *  rail does, and re-resolves on an account switch. Runs on-device, so a guest's local partition
     *  is grouped here too. */
    val people: StateFlow<List<PersonUi>> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            observePeopleUseCase(
                userId,
                if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId),
                namedOnly = true,
            )
                .map { list -> list.mapNotNull { it.toPersonUi() }.filter { !it.displayName.isNullOrBlank() } }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    /** Every real face group for the account, named and not-yet-named alike (excluding the Unsorted
     *  bucket and clusters too small to name), resolved to tiles. The scan status shows these so a group
     *  appears as soon as it forms, not only once it is named; a guest's local partition groups here too.
     *  Live, so the row grows as a walk runs. */
    val faceGroups: StateFlow<List<PersonUi>> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            peopleListCache.remembered(
                userId,
                observePeopleUseCase(userId, if (userId == null) getGalleryItems.invokeLocalOnly() else getGalleryItems.invoke(userId)),
            )
                .map { list ->
                    list.filter { (!it.displayName.isNullOrBlank() && !it.isOther) || isNameableCluster(it.displayName, it.isOther, it.faceCount) }
                        .mapNotNull { it.toPersonUi() }
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), emptyList())

    /** How many real groups the clustering has formed for the account (named + not-yet-named), counted
     *  straight from the person rows so the AI-menu row subtitle needs no cover resolution. */
    val faceGroupCount: StateFlow<Int> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId ->
            personDao.observePeopleForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER)
                .retryOnDbTear(PEOPLE_TEAR_TAG, onRetry = { FaceDiagnostics.recordDbTear(PEOPLE_TEAR_TAG, it) })
                .map { people ->
                    people.count { (!it.displayName.isNullOrBlank() && !it.isOther) || isNameableCluster(it.displayName, it.isOther, it.faceCount) }
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    /** Total faces the scan has detected for the account, a live figure for the status headline. */
    val faceCount: StateFlow<Int> = accountManager.getPrimaryUserId()
        .flatMapLatest { userId -> faceDao.observeFaceCountForUser(userId?.id ?: PhotoLocationEntity.LOCAL_USER) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), 0)

    private val faceNamesCheck = MutableStateFlow(0)

    /** Whether the shared backup brought names this phone cannot put on faces yet: the scan is off while
     *  the shared backup is on and names wait in the reattach file. A snapshot from a device with another
     *  face model stages only its names there, and they land once this phone scans. Re-read on every
     *  entry to the face page ([resumeFaceIndexingIfNeeded]). */
    val faceNamesNeedScan: StateFlow<Boolean> = combine(
        context.settingsDataStore.data
            .map { it[SettingsKeys.AI_FEATURES_ENABLED] == true && it[SettingsKeys.FACE_ENABLED] == true }
            .distinctUntilChanged(),
        context.settingsDataStore.data.map { it[SettingsKeys.SHARED_BACKUP_ENABLED] == true }.distinctUntilChanged(),
        faceNamesCheck,
    ) { scanning, backupOn, _ -> !scanning && backupOn }
        .map { possible ->
            possible && withContext(Dispatchers.IO) {
                FaceReattachSnapshot.stamp(FaceReattachSnapshot.file(File(context.filesDir, FaceModelAssets.DIRECTORY))) != null
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), false)

    /** The vault files behind [SettingsUiState.vaultedPhotoCount], the count the sign-out confirmation
     *  names: a sign-out the user confirms with "delete" destroys these and never a file added after. */
    @Volatile
    private var countedVaultUris: Set<String> = emptySet()

    /** Whether the face and photo-search scans are limited to when the phone is charging. */
    val mlOnlyWhileCharging: StateFlow<Boolean> = deviceHealth.mlChargingOnly

    /** The condition standing the on-device scans down right now, so the photo-search rows can name it
     *  the way the face card does instead of reading as a plain "scanning". */
    val mlBlockReason: StateFlow<HealthBlockReason> =
        combine(deviceHealth.snapshot, deviceHealth.mlChargingOnly) { snap, chargingOnly ->
            heavyMlBlockReason(snap, chargingOnly = chargingOnly)
        }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000L), HealthBlockReason.NONE)

    init {
        // The codec chips need this device's encoders: a one-off scan, cached for the process.
        viewModelScope.launch(Dispatchers.Default) {
            val caps = runCatching { videoEncoderCapabilities.snapshot() }.getOrNull()
            _uiState.update { it.copy(encoderCapabilities = caps) }
        }
        // The per-feature enable toggles mirror their durable prefs, so a download that finished on
        // ModelDownloadService (which sets the pref) flips the row on live on whichever settings page is
        // open, and because the pref is the source of truth a stale finished-state can never re-enable a
        // feature the user has since turned off. OCR keeps its "on when the models are already present"
        // default when its pref was never written (matching the load path and the viewer's own gate), so
        // the disk check runs off the main thread.
        viewModelScope.launch {
            context.settingsDataStore.data
                .map {
                    Triple(
                        it[SettingsKeys.FACE_ENABLED] == true,
                        it[SettingsKeys.OCR_ENABLED] ?: ocrModelManager.filesPresentQuick(),
                        it[SettingsKeys.SEMANTIC_ENABLED] == true,
                    ) to (it[SettingsKeys.SHARED_BACKUP_ENABLED] == true)
                }
                .distinctUntilChanged()
                .flowOn(Dispatchers.IO)
                .collect { (switches, backupOn) ->
                    val (face, ocr, semantic) = switches
                    _uiState.update {
                        it.copy(faceEnabled = face, ocrEnabled = ocr, semanticEnabled = semantic, sharedBackupOn = backupOn)
                    }
                }
        }
        // Reflect the shared model-download progress into the per-feature rows, derived fresh from the
        // whole snapshot on each emit rather than accumulated: a cleared or absent entry reads as
        // not-downloading (so a stopped or torn-down download can never leave a row wedged at a frozen
        // bar), and a terminal state lingering in the process-lived map is harmless. The enable itself
        // rides the prefs above; only the transient spinner, byte count and failure flag come from here.
        viewModelScope.launch {
            modelDownloadState.status.collect { s ->
                val face = s[ModelDownloadKind.FACE]
                val ocr = s[ModelDownloadKind.OCR]
                val semantic = s[ModelDownloadKind.SEMANTIC]
                _uiState.update {
                    it.copy(
                        faceModelDownloading = face?.phase == ModelDownloadPhase.DOWNLOADING,
                        faceModelDownloadFailed = face?.phase == ModelDownloadPhase.FAILED,
                        faceModelDownloadedBytes = if (face?.phase == ModelDownloadPhase.DOWNLOADING) (face?.downloadedBytes ?: 0L) else 0L,
                        faceRecognitionAvailable = if (face?.phase == ModelDownloadPhase.DONE) true else it.faceRecognitionAvailable,
                        ocrModelDownloading = ocr?.phase == ModelDownloadPhase.DOWNLOADING,
                        ocrModelDownloadFailed = ocr?.phase == ModelDownloadPhase.FAILED,
                        semanticModelDownloading = semantic?.phase == ModelDownloadPhase.DOWNLOADING,
                        semanticModelDownloadFailed = semantic?.phase == ModelDownloadPhase.FAILED,
                        semanticModelDownloadProgress = if (semantic?.phase == ModelDownloadPhase.DOWNLOADING) (semantic?.downloadedBytes ?: 0L) else 0L,
                    )
                }
            }
        }
    }

    /** Adapt a domain [PersonSummary] to the gallery's [PersonUi]; a person with no resolvable cover is
     *  dropped, matching how the People rail maps them. */
    private fun PersonSummary.toPersonUi(): PersonUi? {
        val cover = coverPhotoKey ?: return null
        return PersonUi(
            personId = personId,
            displayName = displayName,
            coverPhotoKey = cover,
            faceBox = faceBox?.let { FaceBox(it.left, it.top, it.right, it.bottom) },
            faceCount = faceCount,
        )
    }

    init {
        loadPrefs()
        resolveFaceRecognitionAvailability()
        observeCurrentUser()
        observeTelemetryEnabled()
        observeBackedUpBytes()
        observeTrashedCount()
        observeCloudTrashOnSession()
        observeCloudTrashChanges()
        observeUploadProgress()
        observeExcludedFolders()
        observeVaultedCount()
        refreshLocalStorage()
        loadCloudTrashCount()
    }

    /**
     * Keep [SettingsUiState.excludedFolderNames] in lockstep with DataStore so changes
     * made inside [ExcludedFoldersScreen] (its own ViewModel) propagate back to the
     * SyncSettings card the moment the user pops the back stack. Without this, the
     * "N folders excluded" subtitle would stale-cache until process restart.
     */
    private fun observeExcludedFolders() {
        viewModelScope.launch {
            context.settingsDataStore.data
                .map { it[SettingsKeys.EXCLUDED_FOLDER_NAMES] ?: emptySet() }
                .distinctUntilChanged()
                .collectLatest { excluded ->
                    _uiState.update { it.copy(excludedFolderNames = excluded) }
                }
        }
    }

    /**
     * Count what a sign-out takes with it: the photos the vault holds FILES for.
     *
     * Only a vault entry counts. An entry hiding a photo that is still on the device or on Drive is a
     * filter, and sign-out only drops the filter - nothing of the photo is lost, so warning about it
     * would be a warning the user cannot act on.
     *
     * Three things together keep the figure from ever sitting below what the wipe destroys.
     * Reconciliation is awaited first, so a hide interrupted between removing its original and
     * recording its entry is already settled - published as a vault entry, or dropped because its
     * original is proven to still be on the device - before any number reaches the screen. The count
     * itself then comes from the files on disk as well as the index, because the wipe takes the vault
     * directory whole whether or not anything refers to a file in it. And
     * [SettingsUiState.vaultedCountSettled] holds the confirmation back until the first real figure
     * lands, so the dialog cannot open on a number the user then watches change.
     *
     * Both the reconciliation and the directory listing run off the main thread, and the listing is
     * repeated only when the index itself changes.
     */

    private fun observeVaultedCount() {
        viewModelScope.launch {
            hiddenVaultJournal.reconcile()
            combine(context.settingsDataStore.data, vaultDriveCopies.observeConfirmedUris()) { prefs, confirmed ->
                    // A file changed since its hide is not recoverable from Drive as it is now.
                    (prefs[SettingsKeys.HIDDEN_PHOTO_URIS] ?: emptySet()) to
                        eu.akoos.photos.data.hidden.HiddenVaultDecisions.driveBackedUris(
                            confirmed,
                            edited = prefs[SettingsKeys.HIDDEN_URI_EDITED] ?: emptySet(),
                        )
                }
                .distinctUntilChanged()
                // An unreadable preference store leaves the count at zero, but the confirmation is
                // still better shown than withheld: a user who cannot sign out has no way forward.
                .catch { _uiState.update { state -> state.copy(vaultedCountSettled = true) } }
                .collectLatest { (indexed, paired) ->
                    val recorded = indexed.filterTo(HashSet()) { hiddenStorage.isHiddenUri(it) }
                    val everything = try {
                        withContext(Dispatchers.IO) {
                            HiddenVaultLeftovers.vaultedUris(
                                blobUris = hiddenStorage.vaultBlobUris(),
                                recordedVaultUris = recorded,
                            )
                        }
                    } catch (e: Exception) {
                        if (e is CancellationException) throw e
                        android.util.Log.w("SettingsViewModel", "vault count: directory unreadable", e)
                        recorded
                    }
                    countedVaultUris = everything
                    _uiState.update {
                        it.copy(
                            vaultedPhotoCount = everything.size,
                            // A vault file no record names cannot name a Drive copy either, so the
                            // intersection is exactly the photos a sign-out leaves recoverable.
                            vaultedCloudBackedCount = everything.count { uri -> uri in paired },
                            vaultedCountSettled = true,
                        )
                    }
                }
        }
    }

    /**
     * Pull a fresh vault snapshot into [SettingsUiState.vaultDiagnostics] for the shared diagnostics
     * bundle, which the screen assembles from state alone.
     *
     * Read on demand rather than observed: it walks the vault directory, so a screen that kept it live
     * would re-walk it on every preference change to answer a question nobody has asked yet. The
     * diagnostics chooser opening is exactly when the answer is wanted. The map's cloud place counts
     * ([SettingsUiState.mapDiagnostics]) are read at the same moment.
     */
    fun refreshVaultDiagnostics() {
        viewModelScope.launch {
            val snapshot = hiddenVaultJournal.vaultSnapshot()
            _uiState.update { it.copy(vaultDiagnostics = snapshot) }
        }
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first() ?: return@launch
            val counts = runCatching { photoListingDao.cloudPlaceCounts(userId.id) }.getOrNull() ?: return@launch
            _uiState.update { it.copy(mapDiagnostics = counts.report()) }
        }
    }

    /**
     * Recomputes device free/total bytes (StatFs on /data) and walks context.cacheDir to size up
     * the on-disk app cache. Called once at init and again from [refresh] / after [clearAppCache].
     *
     * StatFs is cheap (a single statvfs syscall), but the cache walk can touch hundreds of files
     * - keep it off the main thread via Dispatchers.IO.
     */
    fun refreshLocalStorage() {
        viewModelScope.launch {
            val measured = withContext(Dispatchers.IO) {
                // /data partition - same partition where cacheDir lives, so it's the relevant
                // "free space" number for users worrying about the app filling their device.
                val statFs = StatFs(Environment.getDataDirectory().absolutePath)
                val total = statFs.totalBytes
                val free  = statFs.availableBytes
                val cacheBytes = computeCacheBytes(context.cacheDir)
                val offlineBytes = offlineStore.computeSizeBytes()
                LocalStorage(total, free, cacheBytes, offlineBytes)
            }
            _uiState.update {
                it.copy(
                    deviceTotalBytes = measured.total,
                    deviceFreeBytes  = measured.free,
                    appCacheBytes    = measured.cacheBytes,
                    offlineBytes     = measured.offlineBytes,
                )
            }
        }
    }

    /**
     * Walks [dir] and sums file lengths. Defensive against deletions racing with the walk -
     * dead File handles return length() == 0. Skips symlinks implicitly because File.length()
     * follows links and returns the target size (we never create symlinks in cacheDir).
     */
    private fun computeCacheBytes(dir: File): Long {
        if (!dir.exists()) return 0L
        return dir.walk()
            .filter { it.isFile }
            .map { runCatching { it.length() }.getOrDefault(0L) }
            .sum()
    }

    /**
     * Wipes the three subdirs we manage under cacheDir:
     * - `thumbnails/` - decrypted photo thumbnails
     * - `fullres/`    - full-res photo + streamed video downloads
     * - `upload_<id>/` - temp encrypted block dirs from in-flight uploads
     *
     * Everything else under cacheDir (including OkHttp's HTTP cache and Android's `code_cache/`)
     * is left alone - those are managed by their owners and silently rebuilt, but blindly nuking
     * them risks interfering with concurrent IO. After delete we recompute `appCacheBytes` so
     * the UI reflects the new value.
     */
    fun clearAppCache() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                val cache = context.cacheDir
                // editor + motion hold transient editor / motion-photo scratch that only exists
                // while their screen is open, so they are safe to clear on demand here; video_editor
                // is deliberately left to the periodic age sweep so this button cannot delete a
                // background export still being written.
                listOf("thumbnails", "fullres", "fullres-session", "editor", "motion").forEach { name ->
                    val sub = File(cache, name)
                    if (sub.exists()) sub.deleteRecursively()
                }
                // upload_<fileId> dirs are siblings - enumerate.
                cache.listFiles()?.forEach { f ->
                    if (f.isDirectory && f.name.startsWith("upload_")) {
                        f.deleteRecursively()
                    }
                }
                // The decrypted thumbnail files are gone but the DB still points at them;
                // null those paths so visible cells re-request a decrypt off the persisted
                // crypto material instead of staying blank until a full library refresh.
                cloudRepo.clearCachedThumbnailUrls()
            }
            refreshLocalStorage()
        }
    }

    /**
     * Wipes the offline-pinned full-res blobs ([OfflineStorageManager.clearAll]) AND drops the
     * pin set ([SettingsKeys.OFFLINE_PIN_IDS]) so the two stay consistent - deleting blobs while
     * leaving the set would leave "pinned" photos with no blob backing them. Recomputes
     * `offlineBytes` afterwards so the row reflects the cleared figure.
     */
    fun clearOfflineStorage() {
        viewModelScope.launch {
            withContext(Dispatchers.IO) {
                offlineStore.clearAll()
                context.settingsDataStore.edit { it.remove(SettingsKeys.OFFLINE_PIN_IDS) }
            }
            refreshLocalStorage()
        }
    }

    /**
     * Manual refresh hook - currently invoked by the storage-card refresh affordance.
     * Also re-pulls cloud usage from the Drive API so the Proton bar reflects fresh usage.
     */
    fun refresh() {
        refreshLocalStorage()
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().firstOrNull() ?: return@launch
            try {
                getUser(userId, refresh = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "refresh: getUser failed", e)
            }
        }
    }

    /**
     * Mirror the use-case's per-file upload events into UiState so the Sync card can render
     * a progress bar + expandable list without the composable having to subscribe to the
     * SharedFlow directly. We keep the last ~30 events to bound memory while still showing a
     * meaningful trail when the user expands the list.
     */
    private fun observeUploadProgress() {
        viewModelScope.launch {
            // Local batch-window state - only the observer touches it, so plain
            // vals are fine. Reset on Idle, accumulated as files progress.
            var batchStartMs = 0L
            // Live per-URI byte counter - Stage 3 plumbed `evt.doneBytes` via the
            // per-block onProgress callback. Tracking each file's *current* upload
            // bytes (not just file-completion totals) means the MB/s read-out
            // tracks the real network throughput LIVE during one large upload
            // instead of bumping in jumps at each Done event. A small photo batch
            // no longer reads as "150 KB/s" just because the per-file overhead
            // dominates the cumulative average.
            val uploadedBytesByUri = mutableMapOf<String, Long>()
            // Use `collect` (NOT `collectLatest`) - with parallel uploads two or
            // three events can arrive in the same millisecond, and `collectLatest`
            // would cancel the in-flight `_uiState.update` block before its copy()
            // returned, leaving the Sync card stuck on a stale row.
            upload.progress.collect { evt ->
                _uiState.update { current ->
                    when (evt.status) {
                        UploadStatus.Idle -> {
                            // End-of-batch: consume the closing frame's done/total (both = the batch
                            // total) so the card reads complete. Without this it kept the last per-file
                            // count, which stuck on "2 of 4" when queued photos were deleted before
                            // they uploaded (a gone photo advances neither counter mid-batch). It also
                            // re-arms new-batch detection below, which needs done >= total. KEEP the
                            // events list visible so the user can still see what was just uploaded;
                            // clear only the live counters (bytes/sec, in-flight tally).
                            batchStartMs = 0L
                            uploadedBytesByUri.clear()
                            val (done, total) = closedUploadCounts(current.uploadTotalCount, evt.doneIdx, evt.totalCount)
                            current.copy(
                                uploadDoneCount = done,
                                uploadTotalCount = total,
                                uploadBatchFraction = null,
                                uploadBytesPerSecond = null,
                                uploadDeferReason = null,
                            )
                        }
                        // A photo the user stopped on its own leaves the list; its bytes stop counting.
                        UploadStatus.Cancelled -> {
                            uploadedBytesByUri.remove(evt.uri)
                            current.copy(
                                uploadDoneCount = evt.doneIdx,
                                uploadTotalCount = evt.totalCount,
                                uploadBatchFraction = evt.batchFraction ?: current.uploadBatchFraction,
                                uploadEvents = current.uploadEvents.filter { it.uri != evt.uri },
                            )
                        }
                        UploadStatus.WaitingForWifi,
                        UploadStatus.PreparingBackup,
                        UploadStatus.StorageFull -> {
                            // Deferral frame - no per-file payload. Surface the reason as a
                            // one-line note in the Sync card without touching the events list
                            // or byte counters. StorageFull also ends the batch, so it clears the
                            // live counters the way Idle does; the reason itself has to survive,
                            // because nothing will resolve it until the user frees space.
                            val reason = when (evt.status) {
                                UploadStatus.WaitingForWifi -> R.string.sync_deferred_waiting_wifi
                                UploadStatus.StorageFull -> R.string.sync_deferred_storage_full
                                else -> R.string.sync_deferred_preparing
                            }
                            if (evt.status == UploadStatus.StorageFull) {
                                batchStartMs = 0L
                                uploadedBytesByUri.clear()
                                current.copy(uploadBytesPerSecond = null, uploadDeferReason = reason)
                            } else {
                                current.copy(uploadDeferReason = reason)
                            }
                        }
                        else -> {
                            val uiStatus = when (evt.status) {
                                UploadStatus.Uploading -> UploadEventStatus.Uploading
                                UploadStatus.Compressing -> UploadEventStatus.Compressing
                                UploadStatus.Encrypting -> UploadEventStatus.Encrypting
                                UploadStatus.Done -> UploadEventStatus.Done
                                UploadStatus.Failed -> UploadEventStatus.Failed
                                UploadStatus.Queued -> UploadEventStatus.Queued
                                UploadStatus.Idle,
                                UploadStatus.WaitingForWifi,
                                UploadStatus.PreparingBackup,
                                UploadStatus.StorageFull,
                                UploadStatus.Cancelled -> UploadEventStatus.Done // unreachable
                            }
                            // New-batch detection: a fresh Uploading/Encrypting event that
                            // arrives when the previous batch fully completed (done == total > 0)
                            // signals the start of a new run. Wipe the stale events + bytes map
                            // so the panel doesn't merge two batches into one row list.
                            val firstPerFileStatus = evt.status == UploadStatus.Uploading ||
                                evt.status == UploadStatus.Encrypting ||
                                evt.status == UploadStatus.Compressing
                            val isNewBatch = firstPerFileStatus &&
                                current.uploadTotalCount > 0 &&
                                current.uploadDoneCount >= current.uploadTotalCount
                            val carryEvents = if (isNewBatch) emptyList() else current.uploadEvents
                            if (isNewBatch) uploadedBytesByUri.clear()

                            // Replace the prior entry for this URI (so an "Uploading" row
                            // becomes "Done" instead of accumulating dupes), then trim head.
                            val withoutPrev = carryEvents.filter { it.uri != evt.uri }
                            val nextEvents = (withoutPrev + UploadEvent(
                                uri = evt.uri,
                                displayName = evt.displayName,
                                status = uiStatus,
                                sizeBytes = evt.sizeBytes,
                                doneBytes = evt.doneBytes,
                                compressFraction = evt.compressFraction,
                                compressCodecMime = evt.compressCodecMime,
                                compressSpeedX = evt.compressSpeedX,
                            )).takeLast(30)

                            // Start the batch timer on the FIRST per-file signal of the run
                            // - Encrypting fires before Uploading so a CPU-bound first phase
                            // doesn't get hidden from the bytes/sec window.
                            if (batchStartMs == 0L && firstPerFileStatus) {
                                batchStartMs = System.currentTimeMillis()
                            }

                            // Live byte counter - only Uploading + Done contribute to the
                            // NETWORK byte count. Encrypting is CPU-only work; counting its
                            // doneBytes would inflate the speed during the pre-network phase.
                            // Done overrides the live counter with the full file size so a
                            // file's contribution is exact at completion.
                            when (evt.status) {
                                UploadStatus.Uploading -> {
                                    val live = evt.doneBytes.coerceAtLeast(0L)
                                    // Don't go backwards if a late throttled tick reports an
                                    // older value than the previous one.
                                    val prev = uploadedBytesByUri[evt.uri] ?: 0L
                                    uploadedBytesByUri[evt.uri] = maxOf(prev, live)
                                }
                                UploadStatus.Done -> {
                                    uploadedBytesByUri[evt.uri] = evt.sizeBytes.coerceAtLeast(0L)
                                }
                                UploadStatus.Failed -> {
                                    // Leave the partial count - bytes that already left the
                                    // wire still count toward the realised speed.
                                }
                                else -> Unit
                            }

                            val totalLiveBytes = uploadedBytesByUri.values.sum()
                            val bps: Long? = if (batchStartMs > 0L && totalLiveBytes > 0L) {
                                val elapsedMs = (System.currentTimeMillis() - batchStartMs).coerceAtLeast(1L)
                                (totalLiveBytes * 1000L / elapsedMs)
                            } else null

                            val failedCount = (if (isNewBatch) 0 else current.uploadFailedCount) +
                                if (evt.status == UploadStatus.Failed) 1 else 0

                            current.copy(
                                uploadDoneCount = evt.doneIdx,
                                uploadTotalCount = evt.totalCount,
                                uploadFailedCount = failedCount,
                                uploadBatchFraction = evt.batchFraction
                                    ?: current.uploadBatchFraction.takeUnless { isNewBatch },
                                uploadEvents = nextEvents,
                                uploadBytesPerSecond = bps,
                                uploadDeferReason = null,
                            )
                        }
                    }
                }
            }
        }
    }

    private fun observeCurrentUser() {
        viewModelScope.launch {
            accountManager.getPrimaryUserId()
                .flatMapLatest { userId ->
                    val userFlow = if (userId != null) observeUser(userId) else flowOf(null)
                    userFlow.map { user -> userId to user }
                }
                .collectLatest { (userId, user) ->
                    _uiState.update {
                        it.copy(
                            isSignedIn = userId != null,
                            userDisplayName = user?.displayName?.takeIf { n -> n.isNotBlank() }
                                ?: user?.name?.takeIf { n -> n.isNotBlank() }
                                ?: "",
                            userEmail = user?.email ?: "",
                            cloudUsedBytes = user?.usedDriveSpace ?: user?.usedSpace ?: 0L,
                            cloudMaxBytes = user?.maxDriveSpace ?: user?.maxSpace ?: 0L,
                            // First emission resolves the account skeleton, even if the value
                            // is empty (genuinely signed-out / nameless), so the shimmer ends.
                            accountLoading = false,
                        )
                    }
                }
        }
        // One-shot refresh on entry so the Storage card reflects current Drive usage rather
        // than the cached value from app cold-start. ObserveUser auto-emits once GetUser
        // updates the local cache, so we don't need to feed the result back manually.
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().firstOrNull() ?: return@launch
            try {
                getUser(userId, refresh = true)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "observeCurrentUser: getUser failed (offline ok)", e)
            }
        }
    }

    /**
     * Mirrors the ProtonCore telemetry preference into [SettingsUiState.telemetryEnabled] for the
     * read-only Privacy row. [IsTelemetryEnabled] suspends on the account settings (network / DB),
     * so it resolves off the render path and the row shows a neutral placeholder until it lands.
     * The value re-resolves per primary user, and an account switch drops back to the placeholder
     * rather than carrying the previous account's answer over.
     *
     * A failure keeps `null` (placeholder), never `false`: [IsTelemetryEnabled] itself falls back
     * to enabled when it cannot read the setting, so rendering "Off" would assure the user of a
     * privacy state they do not actually have. A null primary user is different: with no session
     * nothing is emitted at all, so it renders a definite "Off" rather than the placeholder.
     */
    private fun observeTelemetryEnabled() {
        viewModelScope.launch {
            accountManager.getPrimaryUserId()
                .distinctUntilChanged()
                .collectLatest { userId ->
                    // No signed-in user means no session and nothing emitted, so "Off" is accurate
                    // rather than a false assurance. (IsTelemetryEnabled short-circuits a null user to
                    // enabled=true, which surfaced as a misleading "On" in local-only mode.)
                    if (userId == null) {
                        _uiState.update { it.copy(telemetryEnabled = false) }
                        return@collectLatest
                    }
                    _uiState.update { it.copy(telemetryEnabled = null) }
                    val enabled = try {
                        isTelemetryEnabled(userId)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        android.util.Log.w("SettingsViewModel", "observeTelemetryEnabled: resolve failed", e)
                        null
                    }
                    _uiState.update { it.copy(telemetryEnabled = enabled) }
                }
        }
    }

    /**
     * Observes counts shown in the Sync card, each read as a number in SQL, never as the rows.
     *
     * - **Backed up** = the photos and videos of the user's own stream on Proton Drive and their
     *   total size, over exactly the rows the timeline lists. Cloud-only photos count, the figures
     *   follow an upload or a cloud delete, and device-side cleanup (Free up space) leaves them be.
     *
     * - **Pending** = on-device photos that are LOCAL_ONLY AND carry a queued upload intent in
     *   SyncState (i.e. genuinely waiting to upload), the same set the upload processor selects.
     */
    private fun observeBackedUpBytes() {
        viewModelScope.launch {
            accountManager.getPrimaryUserId().collectLatest { userId ->
                if (userId == null) return@collectLatest
                combine(
                    // Each read of the totals passes over the whole listing, and thumbnail, upload and
                    // backfill writes can land on the table several times a second, so it is paced.
                    photoListingDao.observeOwnStreamTotals(userId.id).pacedBy(BACKUP_TOTALS_MIN_INTERVAL_MS),
                    syncStateRepo.countPendingUploads(userId),
                ) { totals, pendingCount ->
                    BackedUpSnapshot(totals.photos, totals.videos, totals.bytes, pendingCount)
                }
                    .retryOnDbTear("SettingsBackedUp")
                    .collectLatest { snap ->
                    _uiState.update {
                        it.copy(
                            backedUpBytes     = snap.bytes,
                            syncedCount       = snap.photos + snap.videos,
                            syncedPhotoCount  = snap.photos,
                            syncedVideoCount  = snap.videos,
                            notSyncedCount    = snap.pending,
                            // First snapshot resolves the counts skeleton, even when all
                            // counts are 0 (genuinely empty), so the shimmer ends.
                            countsLoading     = false,
                        )
                    }
                }
            }
        }
    }

    private fun observeTrashedCount() {
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            viewModelScope.launch {
                localMediaRepo.countTrashedMedia().collectLatest { count ->
                    _uiState.update { it.copy(trashedCount = count) }
                }
            }
        }
    }

    /**
     * Reset the cached Drive trash count whenever the active account changes (sign-out
     * emits null, sign-in or account switch emits a new UserId). Keeping the previous
     * account's count around after a sign-out would surface a stale "N on Drive" subtitle
     * for the next account that pairs the app. The companion [loadCloudTrashCount] is
     * invoked for non-null transitions so the new account's count populates without
     * waiting for the next manual entry into Sync settings.
     */
    private fun observeCloudTrashOnSession() {
        viewModelScope.launch {
            accountManager.getPrimaryUserId()
                .distinctUntilChanged()
                .collectLatest { userId ->
                    _uiState.update {
                        it.copy(cloudTrashCount = null, lastCloudTrashFetchMs = 0L)
                    }
                    if (userId != null) loadCloudTrashCount()
                }
        }
    }

    /** Moves the cached Drive trash count by every trash, restore or permanent delete as it finishes. */
    private fun observeCloudTrashChanges() {
        viewModelScope.launch {
            cloudTrashService.trashCountChanges.collect { delta ->
                _uiState.update { it.copy(cloudTrashCount = shiftedTrashCount(it.cloudTrashCount, delta)) }
            }
        }
    }

    /**
     * Pull the Drive trash list and surface its size in UiState. There's no count-only
     * endpoint, so we fetch the full list and read `.size` - same approach the Trash
     * screen takes. Failures (offline, network error) leave `cloudTrashCount` at its
     * prior value or null; the UI then falls back to the device-only subtitle.
     *
     * Cached in memory with a 5-minute TTL via [SettingsUiState.lastCloudTrashFetchMs]
     * so re-entering the Settings screen doesn't fire a Drive call on every navigation.
     */
    private fun loadCloudTrashCount() {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val last = _uiState.value.lastCloudTrashFetchMs
            if (last > 0L && (now - last) < CLOUD_TRASH_TTL_MS) return@launch
            val userId = accountManager.getPrimaryUserId().first() ?: return@launch
            val result = runCatching { cloudTrashService.getCloudTrash(userId) }
            _uiState.update {
                it.copy(
                    cloudTrashCount = result.getOrNull()?.size ?: it.cloudTrashCount,
                    lastCloudTrashFetchMs = if (result.isSuccess) now else it.lastCloudTrashFetchMs,
                )
            }
        }
    }

    private fun loadPrefs() {
        viewModelScope.launch {
            // One-shot migration: if THEME_MODE is absent but the legacy DARK_MODE bool is set,
            // copy the value into the new key and drop the bool so the migration only fires once.
            val prefs = context.settingsDataStore.data.first()
            val needsThemeMigration = prefs[SettingsKeys.THEME_MODE] == null &&
                prefs[SettingsKeys.DARK_MODE] != null
            val migratedPrefs = if (needsThemeMigration) {
                val migrated = if (prefs[SettingsKeys.DARK_MODE] == true) "dark" else "light"
                val written = context.settingsDataStore.edit { mut ->
                    mut[SettingsKeys.THEME_MODE] = migrated
                    mut.remove(SettingsKeys.DARK_MODE)
                }
                // Seed the boot mirror so the next cold start applies the migrated value
                // without falling back to "system".
                eu.akoos.photos.data.preferences.ThemePrefsBoot.write(context, migrated)
                written
            } else prefs
            _uiState.update {
                it.copy(
                    autoSync = migratedPrefs[SettingsKeys.AUTO_SYNC] ?: true,
                    syncWifiOnly = migratedPrefs[SettingsKeys.SYNC_WIFI_ONLY] ?: true,
                    fullresWifiOnly = migratedPrefs[SettingsKeys.FULLRES_WIFI_ONLY] ?: true,
                    backupEverything = migratedPrefs[SettingsKeys.BACKUP_EVERYTHING] ?: false,
                    excludedFolderNames = migratedPrefs[SettingsKeys.EXCLUDED_FOLDER_NAMES] ?: emptySet(),
                    autoFreeUp = migratedPrefs[SettingsKeys.AUTO_FREE_UP] ?: false,
                    freeUpInterval = FreeUpInterval.fromKey(migratedPrefs[SettingsKeys.FREE_UP_INTERVAL]),
                    themeMode = ThemeMode.fromKey(migratedPrefs[SettingsKeys.THEME_MODE]),
                    palette = ThemePalette.fromKey(migratedPrefs[SettingsKeys.THEME_PALETTE]),
                    amoledBlack = migratedPrefs[SettingsKeys.AMOLED_BLACK] ?: false,
                    liquidGlass = migratedPrefs[SettingsKeys.LIQUID_GLASS] ?: false,
                    seasonalLogo = migratedPrefs[SettingsKeys.SEASONAL_LOGO] ?: true,
                    tintCloudWithAccent = migratedPrefs[SettingsKeys.TINT_CLOUD_WITH_ACCENT] ?: false,
                    gifAutoplayGrid = migratedPrefs[SettingsKeys.GIF_AUTOPLAY_GRID] ?: false,
                    gifAutoplayCovers = migratedPrefs[SettingsKeys.GIF_AUTOPLAY_COVERS] ?: false,
                    aiFeaturesEnabled = migratedPrefs[SettingsKeys.AI_FEATURES_ENABLED] ?: false,
                    // Absent OCR opt-in defaults to whether the reader's models are already on disk, so
                    // a device that has fetched them opens with Copy text on rather than off.
                    ocrEnabled = migratedPrefs[SettingsKeys.OCR_ENABLED] ?: ocrModelManager.filesPresentQuick(),
                    faceEnabled = migratedPrefs[SettingsKeys.FACE_ENABLED] ?: false,
                    faceAutoMerge = migratedPrefs[SettingsKeys.FACE_AUTO_MERGE] ?: false,
                    semanticEnabled = migratedPrefs[SettingsKeys.SEMANTIC_ENABLED] ?: false,
                    landingTab = LandingTab.fromIndex(migratedPrefs[SettingsKeys.LANDING_TAB]),
                    lastSyncMs = migratedPrefs[SettingsKeys.LAST_SYNC_MS],
                    language = migratedPrefs[SettingsKeys.LANGUAGE] ?: "system",
                    stripOnUpload = migratedPrefs[SettingsKeys.STRIP_ON_UPLOAD] ?: false,
                    compressOnUpload = migratedPrefs[SettingsKeys.COMPRESS_ON_UPLOAD] ?: false,
                    compressVideosOnUpload = migratedPrefs[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] ?: false,
                    compressHdrPhotos = migratedPrefs[SettingsKeys.COMPRESS_HDR_PHOTOS] ?: false,
                    compressTier = UploadCompressionTier.fromOrdinalOrDefault(
                        migratedPrefs[SettingsKeys.COMPRESS_UPLOAD_TIER] ?: UploadCompressionTier.BALANCED.ordinal
                    ),
                    compressTierVideo = UploadCompressionTier.fromOrdinalOrDefault(
                        migratedPrefs[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] ?: UploadCompressionTier.BALANCED.ordinal
                    ),
                    videoCodec = CompressionPreferences.videoCodec(migratedPrefs),
                    mirrorStripToLocal = migratedPrefs[SettingsKeys.MIRROR_STRIP_TO_LOCAL] ?: false,
                    mirrorCompressToLocal = migratedPrefs[SettingsKeys.MIRROR_COMPRESS_TO_LOCAL] ?: false,
                    renameToCaptureDate = migratedPrefs[SettingsKeys.RENAME_TO_CAPTURE_DATE] ?: false,
                    deleteLocalAfterBackup = migratedPrefs[SettingsKeys.DELETE_LOCAL_AFTER_BACKUP] ?: false,
                    stripGps = migratedPrefs[SettingsKeys.STRIP_GPS] ?: false,
                    stripCameraInfo = migratedPrefs[SettingsKeys.STRIP_CAMERA_INFO] ?: false,
                    stripTimestamp = migratedPrefs[SettingsKeys.STRIP_TIMESTAMP] ?: false,
                    stripSoftwareInfo = migratedPrefs[SettingsKeys.STRIP_SOFTWARE_INFO] ?: false,
                    stripOnShare = migratedPrefs[SettingsKeys.STRIP_ON_SHARE] ?: false,
                    stripShareGps = migratedPrefs[SettingsKeys.STRIP_SHARE_GPS] ?: true,
                    stripShareCameraInfo = migratedPrefs[SettingsKeys.STRIP_SHARE_CAMERA_INFO] ?: false,
                    stripShareTimestamp = migratedPrefs[SettingsKeys.STRIP_SHARE_TIMESTAMP] ?: false,
                    stripShareSoftwareInfo = migratedPrefs[SettingsKeys.STRIP_SHARE_SOFTWARE_INFO] ?: false,
                    stripShareAuthorship = migratedPrefs[SettingsKeys.STRIP_SHARE_AUTHORSHIP] ?: false,
                    appLockEnabled = migratedPrefs[SettingsKeys.APP_LOCK_ENABLED] ?: false,
                    vaultPasswordSet = migratedPrefs[SettingsKeys.VAULT_PASSWORD_BLOB] != null,
                    appLockTimeoutSeconds = migratedPrefs[SettingsKeys.APP_LOCK_TIMEOUT_SECONDS]
                        ?: migratedPrefs[SettingsKeys.APP_LOCK_TIMEOUT_MINUTES]?.let { it * 60 } ?: 0,
                    clearCacheOnAppClose = migratedPrefs[SettingsKeys.CLEAR_CACHE_ON_APP_CLOSE] ?: false,
                    screenshotOverlayEnabled = migratedPrefs[SettingsKeys.SCREENSHOT_OVERLAY_ENABLED] ?: false,
                    showScrollDate = migratedPrefs[SettingsKeys.SHOW_SCROLL_DATE] ?: false,
                    reverseTimelineOrder = migratedPrefs[SettingsKeys.REVERSE_TIMELINE_ORDER] ?: false,
                    mosaicGrid = migratedPrefs[SettingsKeys.MOSAIC_GRID] ?: false,
                    seamlessGrid = migratedPrefs[SettingsKeys.SEAMLESS_GRID] ?: false,
                    gridRememberLast = migratedPrefs[SettingsKeys.GRID_REMEMBER_LAST] ?: false,
                    gridDefaultColumns = migratedPrefs[SettingsKeys.GRID_DEFAULT_COLUMNS] ?: 3,
                    keepScrollOnTabSwitch = migratedPrefs[SettingsKeys.KEEP_SCROLL_ON_TAB_SWITCH] == true,
                )
            }
        }
    }

    /**
     * Resolve whether both face models (the SCRFD detector and the embedder) are already on disk, so
     * the settings panel can show the face toggle as usable rather than offering a switch with no model
     * behind it. Network-free: both [FaceModelManager.onDisk] and [FaceEmbeddingModelManager.onDisk]
     * verify a local copy without fetching.
     */
    private fun resolveFaceRecognitionAvailability() {
        viewModelScope.launch {
            val available =
                faceModelManager.onDisk() != null && faceEmbeddingModelManager.onDisk() != null
            _uiState.update { it.copy(faceRecognitionAvailable = available) }
        }
    }

    fun setAutoSync(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.AUTO_SYNC] = enabled }
            _uiState.update { it.copy(autoSync = enabled) }
            // One place arms or tears down ALL background triggers (periodic worker, content
            // observer, opt-in keep-alive service) from the just-written prefs. On disable it also
            // cancels the content observer - leaving it armed would keep firing SyncWorker on every
            // photo write and burn wake-ups even though nothing uploads.
            SyncWorker.reconcileBackgroundWork(context)
        }
    }

    /** Flip the global "back up every MediaStore image/video" mode. When ON, the
     *  reconcile + upload pipeline ignores the folder selection - handy for users who
     *  don't want to micromanage which buckets sync. Off keeps the existing per-folder
     *  picker behaviour. */
    fun setBackupEverything(enabled: Boolean) {
        eu.akoos.photos.data.preferences.BackupScopeChanges.markChanged()
        viewModelScope.launch {
            context.settingsDataStore.edit {
                it[SettingsKeys.BACKUP_EVERYTHING] = enabled
                // Backing up everything also makes every folder a Drive album, a folder made later included; the
                // folders the user switches off stay off.
                if (enabled) it[SettingsKeys.ALBUM_ALL_BY_DEFAULT] = true
            }
            _uiState.update { it.copy(backupEverything = enabled) }
            // Turning this on can make backup effectively-on with no folders selected (arm the
            // triggers); turning it off with no folders selected makes it effectively-off (tear
            // them down). reconcile covers both.
            SyncWorker.reconcileBackgroundWork(context)
            // Kick a sync run so the new mode takes effect immediately instead of waiting
            // for the next periodic SyncWorker tick.
            if (syncEffectivelyEnabled(context)) SyncWorker.runNow(context, _uiState.value.syncWifiOnly)
        }
    }

    fun setSyncWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SYNC_WIFI_ONLY] = wifiOnly }
            _uiState.update { it.copy(syncWifiOnly = wifiOnly) }
            if (_uiState.value.autoSync) {
                SyncWorker.schedule(workManager, wifiOnly, SyncWorker.MIN_INTERVAL_MINUTES)
            }
        }
    }

    /** Persist the Wi-Fi-only-for-fullres preference. Affects only the viewer's auto
     *  download - explicit user actions (Save to device, Edit) ignore this setting. */
    fun setFullresWifiOnly(wifiOnly: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.FULLRES_WIFI_ONLY] = wifiOnly }
            _uiState.update { it.copy(fullresWifiOnly = wifiOnly) }
        }
    }

    /** Persist the opt-in "automatically merge likely-same people" switch. When on, a drained face pass
     *  folds each named person's closest look-alike cluster in without a per-suggestion confirmation. */
    fun setFaceAutoMerge(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.FACE_AUTO_MERGE] = enabled }
            _uiState.update { it.copy(faceAutoMerge = enabled) }
        }
    }

    fun syncNow() {
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first() ?: return@launch
            _uiState.update { it.copy(isSyncing = true, syncError = null) }
            eu.akoos.photos.util.SyncDiagnostics.log("sync now: manual refresh requested")
            // Names which step is running so a thrown failure reports the phase that broke
            // ("Couldn't reconcile" vs "Couldn't upload") instead of one generic "Sync failed".
            var failedPhaseRes = R.string.settings_sync_failed
            try {
                // 0. Fresh cloud photo listing - pulls the current Photos stream and DELETES
                //    `photo_listing` rows for items no longer on Drive. Without this step the
                //    subsequent reconcile would see stale SYNCED entries (cloud-deleted items
                //    still mapped from a previous refresh) and keep them green in the UI.
                //    Best-effort: a network failure here shouldn't abort the rest of sync.
                try {
                    cloudRepo.refreshCloudPhotos(userId, force = true)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("SettingsViewModel", "syncNow: refreshCloudPhotos failed (best-effort)", e)
                }
                // 1. Reconcile: refresh cloud DB + mark unsynced local photos as LOCAL_ONLY,
                //    demote SYNCED → CLOUD_ONLY for cloud-deleted items.
                failedPhaseRes = R.string.settings_sync_failed_reconcile
                reconcile(userId).collect {}
                // 2. Upload: hand the LOCAL_ONLY photos to the SyncWorker rather than uploading
                //    inline here. The worker is the sole upload owner so the in-app cancel can stop
                //    the batch; an inline upload in this viewModelScope would be uncancellable. The
                //    live per-file progress still renders via observeUploadProgress (it reads the
                //    shared use-case progress flow regardless of who triggered the run), and the
                //    worker writes LAST_SYNC_MS itself. allowLowBattery = true: the user asked.
                failedPhaseRes = R.string.settings_sync_failed_upload
                // Mark the run as asked-for before handing it over, so it still uploads with
                // auto-backup switched off. This row is a one-tap action, not a setting: gating it
                // on the switch would leave a button that reconciles and then quietly does nothing.
                upload.requestManualRun()
                SyncWorker.runNow(context, _uiState.value.syncWifiOnly, allowLowBattery = true)
                val now = System.currentTimeMillis()
                context.settingsDataStore.edit { it[SettingsKeys.LAST_SYNC_MS] = now }
                _uiState.update { it.copy(lastSyncMs = now) }
                // 3. Force-refresh user data so storage bar reflects the new usage.
                //    ObserveUser emits automatically once GetUser updates the local cache.
                try {
                    getUser(userId, refresh = true)
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    android.util.Log.w("SettingsViewModel", "syncNow: post-sync getUser failed", e)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                _uiState.update { it.copy(syncError = context.getString(failedPhaseRes)) }
            } finally {
                _uiState.update { it.copy(isSyncing = false) }
            }
        }
    }

    fun clearSyncError() = _uiState.update { it.copy(syncError = null) }

    /**
     * Applies the free-up settings now in state to the periodic sweep: it stays enqueued only while
     * [SettingsUiState.autoFreeUp] is on, and always carries the interval the UI shows. Callers run
     * it after their own state update, so the value it reads is the new one.
     */
    private fun applyFreeUpSchedule() {
        val state = _uiState.value
        if (state.autoFreeUp) {
            FreeUpSpaceWorker.schedule(
                workManager,
                state.freeUpInterval.ms,
            )
        } else {
            FreeUpSpaceWorker.cancel(workManager)
        }
    }

    fun setAutoFreeUp(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.AUTO_FREE_UP] = enabled }
            _uiState.update { it.copy(autoFreeUp = enabled) }
            applyFreeUpSchedule()
        }
    }

    fun setFreeUpInterval(interval: FreeUpInterval) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.FREE_UP_INTERVAL] = interval.name }
            _uiState.update { it.copy(freeUpInterval = interval) }
            applyFreeUpSchedule()
        }
    }


    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch {
            context.settingsDataStore.edit {
                it[SettingsKeys.THEME_MODE] = mode.storageKey
                it.remove(SettingsKeys.DARK_MODE)
            }
            // Mirror the value to the boot SharedPreferences cache so the next cold start
            // can apply the theme without blocking on DataStore. See ThemePrefsBoot for
            // why we keep two stores in lockstep instead of relying on DataStore alone.
            eu.akoos.photos.data.preferences.ThemePrefsBoot.write(context, mode.storageKey)
            // We DELIBERATELY skip AppCompatDelegate.setDefaultNightMode here. That call
            // forces an Activity recreate (visible as a scale-from-center animation) any
            // time the new mode differs from the currently-applied one. The Compose tree
            // re-themes via the DataStore flow MainHostActivity collects, so the in-app
            // surfaces flip instantly without a recreate. ProtonCore login Activities
            // pick up the right theme at the next cold start through
            // App.applyStoredThemeMode - they don't re-launch within the same session.
            _uiState.update { it.copy(themeMode = mode) }
        }
    }

    /**
     * Persist the chosen accent palette and update the in-memory state so the active
     * `ProtonPhotosTheme` re-collects the new key. Note: NOT mirrored to ThemePrefsBoot
     * and does NOT touch AppCompatDelegate - palette is purely an in-Compose accent
     * swap and doesn't affect light/dark, system-bar styling, or cold-start theming.
     */
    fun setThemePalette(palette: ThemePalette) {
        viewModelScope.launch {
            context.settingsDataStore.edit {
                it[SettingsKeys.THEME_PALETTE] = palette.storageKey
            }
            _uiState.update { it.copy(palette = palette) }
        }
    }

    /**
     * Persist the AMOLED pure-black switch. Like the palette, this is a pure in-Compose surface
     * swap: MainHostActivity re-collects the key and re-themes live, so no boot mirror and no
     * AppCompatDelegate recreate are needed.
     */
    fun setLiquidGlass(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.LIQUID_GLASS] = enabled }
            _uiState.update { it.copy(liquidGlass = enabled) }
        }
    }

    fun setSeasonalLogo(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SEASONAL_LOGO] = enabled }
            _uiState.update { it.copy(seasonalLogo = enabled) }
        }
    }

    fun setAmoledBlack(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.AMOLED_BLACK] = enabled }
            _uiState.update { it.copy(amoledBlack = enabled) }
        }
    }

    /** Persist the "tint the backed-up cloud badges with the palette accent" preference. Applies live via
     *  the theme, which provides it to the badges through a composition local. */
    fun setTintCloudWithAccent(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.TINT_CLOUD_WITH_ACCENT] = enabled }
            _uiState.update { it.copy(tintCloudWithAccent = enabled) }
        }
    }

    /** Persist the "animate GIFs in grids" preference. Grid cells read it through a composition local
     *  and pick the animated or static image loader accordingly. */
    fun setGifAutoplayGrid(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.GIF_AUTOPLAY_GRID] = enabled }
            _uiState.update { it.copy(gifAutoplayGrid = enabled) }
        }
    }

    /** Persist the "animate GIF album covers" preference. Cover composables read it through a composition
     *  local and pick the animated or static image loader accordingly. */
    fun setGifAutoplayCovers(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.GIF_AUTOPLAY_COVERS] = enabled }
            _uiState.update { it.copy(gifAutoplayCovers = enabled) }
        }
    }


    /**
     * Persist the master AI-features opt-in. Off keeps every on-device model unfetched and hides the
     * Copy text and Hide faces entry points; the People grouping added later reads the same gate. The
     * editor and viewer observe [SettingsKeys.AI_FEATURES_ENABLED] directly, so flipping it takes
     * effect the next time either surface is opened.
     */

    fun setMlOnlyWhileCharging(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.ML_ONLY_WHILE_CHARGING] = enabled }
        }
    }

    fun setAiFeaturesEnabled(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.AI_FEATURES_ENABLED] = enabled }
            _uiState.update { it.copy(aiFeaturesEnabled = enabled) }
            if (enabled) {
                // Opt-in begins indexing straight away, so there is no separate manual start step: new
                // photos are then picked up automatically by the library's own indexing trigger.
                startFirstFaceScan()
            } else {
                // Turning AI off stands any running scan down promptly rather than waiting for its next
                // per-photo check to notice the flag.
                faceIndexingScheduler.reset()
            }
        }
    }

    /**
     * Handle the Copy text per-feature switch. Independent of the master AI switch: it gates only the
     * read-the-text gesture, leaving the other AI features running. Turning it on manages the model
     * rather than just flipping a flag: with the model already on disk it enables at once, and without
     * it, it raises the download-consent drawer instead of enabling against a model that is not there.
     * Turning it off disables at once and then asks whether to remove the downloaded model.
     */
    fun setOcrEnabled(enabled: Boolean) {
        if (enabled) enableOcr() else disableOcr()
    }

    /** Model on disk already: flip Copy text on. Otherwise hold it off and ask to fetch the model first. */
    private fun enableOcr() {
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) { ocrModelManager.filesPresentQuick() }
            if (present) {
                context.settingsDataStore.edit { it[SettingsKeys.OCR_ENABLED] = true }
                _uiState.update { it.copy(ocrEnabled = true, ocrModelDownloadFailed = false) }
            } else {
                _uiState.update {
                    it.copy(ocrModelPrompt = OcrModelPrompt.Download, ocrModelDownloadFailed = false)
                }
            }
        }
    }

    /** Flipping Copy text off opens the drawer while the feature stays on, so a tap outside leaves
     *  everything as it was. Keep or Remove in the drawer are what actually switch it off. */
    private fun disableOcr() {
        _uiState.update {
            it.copy(ocrModelPrompt = OcrModelPrompt.Remove, ocrModelDownloadFailed = false)
        }
    }

    /** The drawer's Keep action: switch Copy text off but leave the downloaded model in place. */
    fun disableOcrKeepingModel() {
        _uiState.update { it.copy(ocrModelPrompt = OcrModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.OCR_ENABLED] = false }
            _uiState.update { it.copy(ocrEnabled = false) }
        }
    }

    /**
     * Accept the Copy text model download. Records the consent the reader itself also checks, fetches
     * both model halves off the main thread while the panel shows progress, and turns the feature on
     * only once both verify. A failed fetch leaves it off and surfaces the failure on the row.
     */
    fun confirmOcrModelDownload() {
        _uiState.update {
            it.copy(
                ocrModelPrompt = OcrModelPrompt.None,
                ocrModelDownloadFailed = false,
            )
        }
        // Fetched on ModelDownloadService so it survives leaving this screen and shows a notification;
        // the row's state comes back through modelDownloadState (observed in init). On a verified
        // download the service turns Copy text on.
        ModelDownloadService.start(context, ModelDownloadKind.OCR)
    }

    /**
     * The drawer's Remove action: switch Copy text off AND delete the downloaded model from the device.
     * Deleting the files also resets the download consent so a later re-enable asks again.
     */
    fun confirmOcrModelRemoval() {
        _uiState.update { it.copy(ocrModelPrompt = OcrModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.OCR_ENABLED] = false }
            ocrModelManager.deleteAll()
            context.settingsDataStore.edit { it[SettingsKeys.OCR_MODEL_DOWNLOAD_ALLOWED] = false }
            _uiState.update { it.copy(ocrEnabled = false, ocrModelDownloadFailed = false) }
        }
    }

    /** Close either OCR drawer with no change: a tap outside leaves the switch and the model exactly as
     *  they were, so an accidental toggle undoes itself rather than turning the feature off unasked. */
    fun dismissOcrModelPrompt() {
        _uiState.update { it.copy(ocrModelPrompt = OcrModelPrompt.None) }
    }

    /**
     * The face-features per-feature opt-in, managing the models rather than just flipping a flag.
     * Turning it on with the models on disk enables at once and starts a scan; without them it raises
     * the download-consent drawer instead of switching on against models that are not there. Turning it
     * off with the models on disk opens the Keep-or-Remove drawer; with no models on disk there is
     * nothing to remove, so it just switches off. Independent of the master switch, so it gates the face
     * pipeline on its own.
     */
    fun setFaceEnabled(enabled: Boolean) {
        if (enabled) enableFace() else disableFace()
    }

    /** Starts the face scan once the faces other devices saved on Drive are in, so they are not scanned again. */
    private suspend fun startFirstFaceScan() {
        val userId = accountManager.getPrimaryUserId().first()
        val scheduler = faceIndexingScheduler
        firstScanGate.startFirstScan(MlDriveFileKind.FACES, userId) { scheduler.requestIndex(userId) }
    }

    /** Both models on disk already: flip face recognition on and start a scan. Otherwise hold it off and
     *  ask to fetch the models first, so the switch never turns on against models that are not there. */
    private fun enableFace() {
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) {
                faceModelManager.onDisk() != null && faceEmbeddingModelManager.onDisk() != null
            }
            if (present) {
                context.settingsDataStore.edit { it[SettingsKeys.FACE_ENABLED] = true }
                _uiState.update {
                    it.copy(
                        faceEnabled = true,
                        faceRecognitionAvailable = true,
                        faceModelPrompt = FaceModelPrompt.None,
                        faceModelDownloadFailed = false,
                    )
                }
                startFirstFaceScan()
            } else {
                // Note the connection now so the drawer can say the fetch will use mobile data when
                // Wi-Fi is not there, the same gate sync applies before it moves large data.
                val onWifi = networkObserver.currentlyOnWifi()
                _uiState.update {
                    it.copy(
                        faceModelPrompt = FaceModelPrompt.Download,
                        faceModelDownloadFailed = false,
                        faceModelOnWifi = onWifi,
                    )
                }
            }
        }
    }

    /** Flipping face recognition off with the models on disk opens the Keep-or-Remove drawer while the
     *  feature stays on, so a tap outside leaves everything as it was. With no models on disk there is
     *  nothing to remove, so it switches off at once, which is also the way out of a stranded on state
     *  left by a model that is no longer there. */
    private fun disableFace() {
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) {
                faceModelManager.onDisk() != null && faceEmbeddingModelManager.onDisk() != null
            }
            if (present) {
                _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.Remove) }
            } else {
                context.settingsDataStore.edit { it[SettingsKeys.FACE_ENABLED] = false }
                faceIndexingScheduler.reset()
                _uiState.update {
                    it.copy(
                        faceEnabled = false,
                        faceRecognitionAvailable = false,
                        faceModelPrompt = FaceModelPrompt.None,
                    )
                }
            }
        }
    }

    /**
     * Accept the face model download. Records the consent the scanner itself also checks, fetches both
     * the detector and the embedder off the main thread while the row shows progress, and turns the
     * feature on only once both verify. The small detector comes first, so the larger embedder is not
     * fetched when the detector cannot be. A failed fetch leaves it off and surfaces the failure on the row.
     */
    fun confirmFaceModelDownload() {
        _uiState.update {
            it.copy(
                faceModelPrompt = FaceModelPrompt.None,
                faceModelDownloadFailed = false,
                faceModelDownloadedBytes = 0L,
            )
        }
        // Fetched on ModelDownloadService so it survives leaving this screen and shows a progress
        // notification; the row's progress and the eventual enable come back through modelDownloadState
        // (observed in init). On a verified download the service turns the feature on and kicks the walk.
        ModelDownloadService.start(context, ModelDownloadKind.FACE)
    }

    /** The drawer's Keep action: switch face recognition off but leave the model and the face data. */
    fun disableFaceKeepingData() {
        _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.FACE_ENABLED] = false }
            _uiState.update { it.copy(faceEnabled = false) }
            faceIndexingScheduler.reset()
        }
    }

    /**
     * The drawer's Remove action: switch face recognition off AND delete the model and the account's
     * face data from this device. It stands any running walk down, clears every face and person table in
     * the sign-out order, deletes both model files, and marks face recognition unavailable so the toggle
     * has nothing to switch on until a model is side-loaded again.
     */
    fun confirmFaceModelRemoval() {
        _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.FACE_ENABLED] = false }
            faceIndexingScheduler.wipeFaceData(accountManager.getPrimaryUserId().first(), thenIndex = false)
            faceModelManager.deleteAll()
            faceEmbeddingModelManager.deleteAll()
            _uiState.update { it.copy(faceEnabled = false, faceRecognitionAvailable = false) }
        }
    }

    /** The first drawer's Remove asks for a final confirmation before anything is deleted, so an
     *  accidental tap cannot wipe the model and face data. */
    fun requestFaceModelRemoval() {
        _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.ConfirmRemove) }
    }

    /** The final confirmation's Cancel steps back to the Keep-or-Remove drawer rather than committing,
     *  so the earlier choice is not lost. */
    fun backToFaceRemovePrompt() {
        _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.Remove) }
    }

    /** Close the face drawer with no change: a tap outside leaves the switch on and the model and data in
     *  place, so an accidental toggle undoes itself rather than switching the feature off unasked. */
    fun dismissFaceModelPrompt() {
        _uiState.update { it.copy(faceModelPrompt = FaceModelPrompt.None) }
    }

    /**
     * The semantic-search per-feature opt-in, managing the models rather than just flipping a flag.
     * Turning it on with the models on disk enables at once and starts indexing; without them it raises
     * the download-consent drawer instead of switching on against models that are not there. Turning it
     * off with the models on disk opens the Keep-or-Remove drawer; with no models on disk there is
     * nothing to remove, so it just switches off. Independent of the master switch, so it gates the
     * semantic index on its own. Guest-safe: a null userId indexes the local partition.
     */
    fun setSemanticEnabled(on: Boolean) {
        if (on) enableSemantic() else disableSemantic()
    }

    /** Models on disk already: flip semantic search on and start indexing. Otherwise hold it off and ask
     *  to fetch the models first, so the switch never turns on against models that are not there. */
    private fun enableSemantic() {
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) { semanticModelManager.areModelsPresent() }
            if (present) {
                context.settingsDataStore.edit { it[SettingsKeys.SEMANTIC_ENABLED] = true }
                _uiState.update {
                    it.copy(
                        semanticEnabled = true,
                        semanticModelPrompt = SemanticModelPrompt.None,
                        semanticModelDownloadFailed = false,
                    )
                }
                val userId = accountManager.getPrimaryUserId().first()
                val repo = cloudRepo
                firstScanGate.startFirstScan(MlDriveFileKind.SEARCH, userId) { repo.backfillSemantic(userId) }
            } else {
                // Note the connection now so the drawer can say the fetch will use mobile data when
                // Wi-Fi is not there, the same gate sync applies before it moves large data.
                val onWifi = networkObserver.currentlyOnWifi()
                val missing = withContext(Dispatchers.IO) { semanticModelManager.missingDownloadBytes() }
                _uiState.update {
                    it.copy(
                        semanticModelPrompt = SemanticModelPrompt.Download,
                        semanticModelDownloadFailed = false,
                        semanticModelOnWifi = onWifi,
                        semanticModelDownloadBytes = missing,
                    )
                }
            }
        }
    }

    /** Flipping semantic search off with the models on disk opens the Keep-or-Remove drawer while the
     *  feature stays on, so a tap outside leaves everything as it was. With no models on disk there is
     *  nothing to remove, so it switches off at once; persisting the flag stands any running walk down on
     *  its own next per-photo check, leaving the embeddings in place. */
    private fun disableSemantic() {
        viewModelScope.launch {
            val present = withContext(Dispatchers.IO) { semanticModelManager.areModelsPresent() }
            if (present) {
                _uiState.update { it.copy(semanticModelPrompt = SemanticModelPrompt.Remove) }
            } else {
                context.settingsDataStore.edit { it[SettingsKeys.SEMANTIC_ENABLED] = false }
                _uiState.update {
                    it.copy(semanticEnabled = false, semanticModelPrompt = SemanticModelPrompt.None)
                }
            }
        }
    }

    /**
     * Accept the semantic-search model download. Records the consent the indexer itself also checks,
     * fetches the image and text encoders off the main thread while the row shows progress, and turns the
     * feature on only once both verify. A failed fetch leaves it off and surfaces the failure on the row.
     * Mirrors [confirmFaceModelDownload] in shape.
     */
    fun confirmSemanticModelDownload() {
        _uiState.update {
            it.copy(
                semanticModelPrompt = SemanticModelPrompt.None,
                semanticModelDownloadFailed = false,
                semanticModelDownloadProgress = 0L,
            )
        }
        // The fetch runs on ModelDownloadService (a foreground service) so it survives leaving this
        // screen and shows a progress notification; the row's progress and the eventual enable come back
        // through modelDownloadState (observed in init). On a verified download the service turns the
        // feature on and kicks the indexer itself.
        ModelDownloadService.start(context, ModelDownloadKind.SEMANTIC)
    }

    /** The drawer's Keep action: switch semantic search off but leave the models and the embeddings in
     *  place. Persisting the flag stands any running walk down on its own next per-photo check. */
    fun disableSemanticKeepingModel() {
        _uiState.update { it.copy(semanticModelPrompt = SemanticModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SEMANTIC_ENABLED] = false }
            _uiState.update { it.copy(semanticEnabled = false) }
        }
    }

    /**
     * The drawer's Remove action: switch semantic search off AND delete the models and the account's
     * image embeddings from this device. [SemanticIndexingScheduler.reset] stands the running walk down
     * and clears the embeddings, [SemanticModelManager.deleteAll] removes the model files, and the
     * download consent is reset so a later re-enable asks again.
     */
    fun confirmSemanticModelRemoval() {
        _uiState.update { it.copy(semanticModelPrompt = SemanticModelPrompt.None) }
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SEMANTIC_ENABLED] = false }
            semanticIndexingScheduler.reset(accountManager.getPrimaryUserId().first())
            semanticModelManager.deleteAll()
            context.settingsDataStore.edit { it[SettingsKeys.SEMANTIC_MODEL_DOWNLOAD_ALLOWED] = false }
            _uiState.update { it.copy(semanticEnabled = false, semanticModelDownloadFailed = false) }
        }
    }

    /** Close the semantic drawer with no change: a tap outside leaves the switch and the models exactly
     *  as they were, so an accidental toggle undoes itself rather than switching the feature off unasked. */
    fun dismissSemanticModelPrompt() {
        _uiState.update { it.copy(semanticModelPrompt = SemanticModelPrompt.None) }
    }

    /**
     * Persist the face-indexing pause switch. Pausing lets the running walk stop itself on its next
     * per-photo check; resuming kicks a fresh pass for the last account. It never auto-restarts while
     * paused, so only an explicit resume here re-arms it.
     */
    fun setFaceIndexingPaused(paused: Boolean) {
        viewModelScope.launch { faceIndexingScheduler.setPaused(paused) }
    }

    /**
     * Resume the face scan from the face card's paused row, whoever paused it. Lifts the switch together with
     * any hold a restore from Drive kept on it, then starts a walk for the signed-in account (the guest's local
     * partition when signed out), even in a process where no walk has run yet that an unpause could restart.
     */
    fun resumeFaceIndexing() {
        viewModelScope.launch {
            MlSyncFacePause.lift(context)
            faceIndexingScheduler.requestIndex(accountManager.getPrimaryUserId().first())
        }
    }

    /**
     * Resume the face scan when the recognition screen opens, so a walk the OS killed (app swiped from
     * Recents) continues without waiting for a pull-to-refresh. Routes through the paused-respecting
     * [DrivePhotoRepository.backfillFaces] -> indexAll, which bails while the user's pause is set, so it
     * never re-arms an explicit pause; idempotent, since a walk already running collapses this to a
     * no-op. Guest-safe: a null userId scans the local partition, exactly like the gallery's guest kick.
     */
    fun resumeFaceIndexingIfNeeded() {
        faceNamesCheck.update { it + 1 }
        viewModelScope.launch {
            try {
                val prefs = context.settingsDataStore.data.first()
                if (prefs[SettingsKeys.AI_FEATURES_ENABLED] != true ||
                    prefs[SettingsKeys.FACE_ENABLED] != true
                ) return@launch
                cloudRepo.backfillFaces(accountManager.getPrimaryUserId().first())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "resume face indexing failed", e)
            }
        }
    }

    /**
     * Wipe every detected face and clustered person for the account. Stands the running walk down
     * first, mirroring the sign-out order, then clears the face and person tables; the next indexing
     * run detects faces again from scratch. The photos themselves are untouched. With the Drive backup
     * on, the user picked where: [everywhere] also deletes it on Drive and the other devices
     * ([FaceDataDelete.everywhere]), otherwise the copies on Drive are read back ([FaceDataDelete.onlyHere]).
     */
    fun clearFaceIndex(everywhere: Boolean = false) {
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first()
            when {
                userId != null && _uiState.value.sharedBackupOn && everywhere -> faceDataDelete.everywhere(userId)
                userId != null && _uiState.value.sharedBackupOn -> faceDataDelete.onlyHere(userId)
                // Face recognition stays on, and indexing is automatic, so a fresh walk starts right after
                // the wipe rather than leaving a bare "0 people" until the gallery is next opened.
                else -> faceIndexingScheduler.wipeFaceData(userId)
            }
        }
    }

    /**
     * Re-detect every photo from scratch at the current detector resolution, KEEPING the user's named
     * people, manual attachments and "not this person" feedback. The scan snapshots the names and
     * exclusions by face-box geometry before it wipes the faces and reattaches them once the library has
     * re-detected (the same path a recognition-model change takes), so a re-detect refreshes the groups
     * without discarding the naming work. Guest-safe: a null userId scans the local partition.
     */
    fun rescanFaces() {
        viewModelScope.launch {
            faceIndexingScheduler.rescan(accountManager.getPrimaryUserId().first())
        }
    }

    /**
     * Persist the semantic-indexing pause switch. Pausing lets the running walk stop itself on its next
     * per-photo check; resuming kicks a fresh pass for the last account. The pause is held in memory,
     * matching the scheduler, so it never re-arms on its own; only an explicit resume here restarts it.
     */
    fun setSemanticIndexingPaused(paused: Boolean) {
        viewModelScope.launch { semanticIndexingScheduler.setPaused(paused) }
    }

    /**
     * Resume the semantic scan when the search sub-page opens, so a walk the OS killed continues without
     * waiting for a fresh trigger. Routes through the paused-respecting
     * [DrivePhotoRepository.backfillSemantic] -> indexAll, which bails while the user's pause is set, so it
     * never re-arms an explicit pause; idempotent, since a walk already running collapses this to a no-op.
     * Guest-safe: a null userId indexes the local partition.
     */
    fun resumeSemanticIndexingIfNeeded() {
        viewModelScope.launch {
            try {
                val prefs = context.settingsDataStore.data.first()
                if (prefs[SettingsKeys.AI_FEATURES_ENABLED] != true ||
                    prefs[SettingsKeys.SEMANTIC_ENABLED] != true
                ) return@launch
                cloudRepo.backfillSemantic(accountManager.getPrimaryUserId().first())
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("SettingsViewModel", "resume semantic indexing failed", e)
            }
        }
    }

    /**
     * Re-embed the whole library from scratch at the user's request. An embedding row is the scan marker,
     * so a plain re-kick would only fill gaps; this drops every stored vector first, then kicks a fresh
     * pass, so every photo is indexed again. Mirrors the face rescan's clear-then-reindex order.
     * Guest-safe: a null userId indexes the local partition.
     */
    fun rescanSemantic() {
        viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first()
            semanticIndexingScheduler.reset(userId)
            semanticIndexingScheduler.requestIndex(userId)
        }
    }

    /**
     * Wipe every image embedding for the account. Stands the running walk down first, mirroring the
     * sign-out order, then drops the stored vectors; the photos themselves are untouched. A later Rescan
     * rebuilds the index from scratch.
     */
    fun clearSemantic() {
        viewModelScope.launch {
            semanticIndexingScheduler.reset(accountManager.getPrimaryUserId().first())
        }
    }

    /** Persist which top-level tab the gallery opens on at app start. The gallery reads the key
     *  once on first composition; this setter is for immediate UI feedback in Settings. */
    fun setLandingTab(tab: LandingTab) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.LANDING_TAB] = tab.index }
            _uiState.update { it.copy(landingTab = tab) }
        }
    }

    fun setGridRememberLast(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.GRID_REMEMBER_LAST] = enabled }
            _uiState.update { it.copy(gridRememberLast = enabled) }
        }
    }

    fun setGridDefaultColumns(columns: Int) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.GRID_DEFAULT_COLUMNS] = columns }
            _uiState.update { it.copy(gridDefaultColumns = columns) }
        }
    }

    fun setKeepScrollOnTabSwitch(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.KEEP_SCROLL_ON_TAB_SWITCH] = enabled }
            _uiState.update { it.copy(keepScrollOnTabSwitch = enabled) }
        }
    }

    /**
     * Language switch - canonical DataStore write plus boot-mirror update so the
     * next cold start hands the right locale to ProtonCore login Activities.
     * Does NOT call `AppCompatDelegate.setApplicationLocales`: that triggers an
     * Activity recreate which loses navigation state, bounces the user back to
     * Gallery, and plays a reload animation. The in-app Compose tree re-resolves
     * strings via `LocaleOverride` in `MainHostActivity` - DataStore change → flow
     * re-emits → override key changes → recomposition picks up the new locale.
     */
    fun setLanguage(lang: String) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.LANGUAGE] = lang }
            eu.akoos.photos.data.preferences.LanguagePrefsBoot.write(context, lang)
            _uiState.update { it.copy(language = lang) }
        }
    }

    fun setStripOnUpload(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_ON_UPLOAD] = enabled }
            _uiState.update { it.copy(stripOnUpload = enabled) }
        }
    }

    fun setCompressOnUpload(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_ON_UPLOAD] = enabled }
            _uiState.update { it.copy(compressOnUpload = enabled) }
        }
    }

    fun setCompressHdrPhotos(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_HDR_PHOTOS] = enabled }
            _uiState.update { it.copy(compressHdrPhotos = enabled) }
        }
    }

    fun setCompressVideosOnUpload(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] = enabled }
            _uiState.update { it.copy(compressVideosOnUpload = enabled) }
        }
    }

    fun setCompressTier(tier: UploadCompressionTier) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_UPLOAD_TIER] = tier.ordinal }
            _uiState.update { it.copy(compressTier = tier) }
        }
    }

    fun setCompressTierVideo(tier: UploadCompressionTier) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] = tier.ordinal }
            _uiState.update { it.copy(compressTierVideo = tier) }
        }
    }

    fun setVideoCodec(choice: VideoCodecChoice) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.COMPRESS_VIDEO_CODEC] = choice.key }
            _uiState.update { it.copy(videoCodec = choice) }
        }
    }

    fun setMirrorStripToLocal(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.MIRROR_STRIP_TO_LOCAL] = enabled }
            _uiState.update { it.copy(mirrorStripToLocal = enabled) }
        }
    }

    fun setMirrorCompressToLocal(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.MIRROR_COMPRESS_TO_LOCAL] = enabled }
            _uiState.update { it.copy(mirrorCompressToLocal = enabled) }
        }
    }

    fun setRenameToCaptureDate(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.RENAME_TO_CAPTURE_DATE] = enabled }
            _uiState.update { it.copy(renameToCaptureDate = enabled) }
        }
    }

    fun setDeleteLocalAfterBackup(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.DELETE_LOCAL_AFTER_BACKUP] = enabled }
            _uiState.update { it.copy(deleteLocalAfterBackup = enabled) }
            // Kick off an immediate sync run when the user just turned the toggle on,
            // so the post upload sweep evicts every already SYNCED file without
            // waiting for the next periodic tick. Mirrors how Save reacts to a
            // user request: the user expects "Delete after backup" to take visible
            // effect the moment they enable it.
            if (enabled) {
                val wifiOnly = context.settingsDataStore.data.first()[SettingsKeys.SYNC_WIFI_ONLY] != false
                SyncWorker.runNow(context, wifiOnly)
            }
        }
    }

    fun setStripGps(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_GPS] = enabled }
            _uiState.update { it.copy(stripGps = enabled) }
        }
    }

    fun setStripCameraInfo(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_CAMERA_INFO] = enabled }
            _uiState.update { it.copy(stripCameraInfo = enabled) }
        }
    }

    fun setStripTimestamp(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_TIMESTAMP] = enabled }
            _uiState.update { it.copy(stripTimestamp = enabled) }
        }
    }

    fun setStripSoftwareInfo(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SOFTWARE_INFO] = enabled }
            _uiState.update { it.copy(stripSoftwareInfo = enabled) }
        }
    }

    fun setStripOnShare(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_ON_SHARE] = enabled }
            _uiState.update { it.copy(stripOnShare = enabled) }
        }
    }

    fun setStripShareGps(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SHARE_GPS] = enabled }
            _uiState.update { it.copy(stripShareGps = enabled) }
        }
    }

    fun setStripShareCameraInfo(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SHARE_CAMERA_INFO] = enabled }
            _uiState.update { it.copy(stripShareCameraInfo = enabled) }
        }
    }

    fun setStripShareTimestamp(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SHARE_TIMESTAMP] = enabled }
            _uiState.update { it.copy(stripShareTimestamp = enabled) }
        }
    }

    fun setStripShareSoftwareInfo(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SHARE_SOFTWARE_INFO] = enabled }
            _uiState.update { it.copy(stripShareSoftwareInfo = enabled) }
        }
    }

    fun setStripShareAuthorship(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.STRIP_SHARE_AUTHORSHIP] = enabled }
            _uiState.update { it.copy(stripShareAuthorship = enabled) }
        }
    }

    /**
     * Turns the app lock on or off. Turning it off weakens the lock, so the change waits for
     * [reauthenticate] to report a successful authentication and is dropped without one.
     */
    fun setAppLockEnabled(enabled: Boolean, reauthenticate: (onAuthenticated: () -> Unit) -> Unit) {
        changeAppLock(reauthenticate, change = { it.copy(enabled = enabled) }) {
            appLockManager.setLockEnabled(enabled)
            _uiState.update { it.copy(appLockEnabled = enabled) }
        }
    }

    /** Sets the app lock timeout. A longer one weakens the lock and waits for [reauthenticate] the same way. */
    fun setAppLockTimeoutSeconds(seconds: Int, reauthenticate: (onAuthenticated: () -> Unit) -> Unit) {
        changeAppLock(reauthenticate, change = { it.copy(timeoutMs = seconds.coerceAtLeast(0) * 1000L) }) {
            appLockManager.setLockTimeoutSeconds(seconds)
            _uiState.update { it.copy(appLockTimeoutSeconds = seconds) }
        }
    }

    /**
     * Writes an app lock change, first through [reauthenticate] when [appLockChangeNeedsAuth] finds that it
     * weakens the lock. The decision reads the stored settings rather than this screen's copy of them.
     */
    private fun changeAppLock(
        reauthenticate: (onAuthenticated: () -> Unit) -> Unit,
        change: (AppLockSettings) -> AppLockSettings,
        write: suspend () -> Unit,
    ) {
        viewModelScope.launch {
            val current = appLockManager.settings.first()
            if (appLockChangeNeedsAuth(current, change(current))) {
                reauthenticate { viewModelScope.launch { write() } }
            } else {
                write()
            }
        }
    }

    /** Persist the "clear full-res cache on app close" privacy switch. The actual
     *  wipe is performed by the ProcessLifecycleOwner observer registered in App.kt,
     *  which reads this flag at ON_STOP. */
    fun setClearCacheOnAppClose(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.CLEAR_CACHE_ON_APP_CLOSE] = enabled }
            _uiState.update { it.copy(clearCacheOnAppClose = enabled) }
        }
    }

    /** Persist the screenshot quick-action overlay opt-in and start or stop the watcher
     *  service to match. The overlay permission is checked by the caller before enabling;
     *  [ScreenshotOverlayService.start] also self-guards it. */
    fun setScreenshotOverlayEnabled(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SCREENSHOT_OVERLAY_ENABLED] = enabled }
            _uiState.update { it.copy(screenshotOverlayEnabled = enabled) }
            if (enabled) {
                ScreenshotOverlayService.start(context)
            } else {
                ScreenshotOverlayService.stop(context)
            }
        }
    }

    /** Persist the "show a floating date while scrolling the timeline" toggle. The Photos grid
     *  observes the key directly; this setter is for immediate UI feedback in Settings. */
    fun setShowScrollDate(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SHOW_SCROLL_DATE] = enabled }
            _uiState.update { it.copy(showScrollDate = enabled) }
        }
    }

    /** Persist the "reverse timeline order" toggle. The Photos grid observes the key directly;
     *  this setter is for immediate UI feedback in Settings. */
    fun setReverseTimelineOrder(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.REVERSE_TIMELINE_ORDER] = enabled }
            _uiState.update { it.copy(reverseTimelineOrder = enabled) }
        }
    }

    /** Persist the "mosaic (staggered) grid" toggle. The Photos grid observes the key directly;
     *  this setter is for immediate UI feedback in Settings. */
    fun setMosaicGrid(enabled: Boolean) {
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.MOSAIC_GRID] = enabled }
            _uiState.update { it.copy(mosaicGrid = enabled) }
        }
    }

    /** Persist the "edge to edge (seamless) grid" toggle. The Photos grid observes the key directly;
     *  this setter is for immediate UI feedback in Settings. */
    fun setSeamlessGrid(enabled: Boolean) {
        // Mirror to the synchronous boot cache immediately so a grid opened right after the toggle
        // renders the new layout on the first frame, before the DataStore write propagates.
        eu.akoos.photos.data.preferences.SeamlessGridPrefsBoot.write(context, enabled)
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SEAMLESS_GRID] = enabled }
            _uiState.update { it.copy(seamlessGrid = enabled) }
        }
    }

    /**
     * Signs the current account out, dealing with the vault as [vault] says. Runs on the app scope, so leaving
     * Settings never stops it half way, and keeps a marker from its first step to its last, so a process that
     * dies part way has the next launch finish the sign-out rather than leave the account signed in with its
     * vault and caches already partly emptied (see [SignOutCleanup.userSignOutReplayPlan]). A marker that cannot
     * be saved starts nothing: the account, the vault and the caches stay as they are, and a short message asks
     * the user to try again.
     */
    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    fun signOut(vault: eu.akoos.photos.data.hidden.SignOutVaultChoice = eu.akoos.photos.data.hidden.SignOutVaultChoice.DELETE) {
        // Read now: the count the confirmation named is the one the user agreed to.
        val confirmedVault = countedVaultUris
        appScope.launch {
            val userId = accountManager.getPrimaryUserId().firstOrNull() ?: return@launch
            SignOutCleanup.startUserSignOut(context, userId.id, onNotStarted = ::showSignOutNotStarted) {
                runUserSignOut(userId, vault, confirmedVault)
            }
        }
    }

    /** Posted to the main thread, since the sign-out runs on the app scope and Settings may be gone by then. */
    private fun showSignOutNotStarted() {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, R.string.sign_out_not_started, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Posted to the main thread, as [showSignOutNotStarted] is. */
    private fun showSignOutFailed() {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            android.widget.Toast.makeText(context, R.string.sign_out_failed, android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** One step of the sign-out that may fail on its own without stopping the rest; a cancellation still stops it. */
    private inline fun <T> attempt(block: () -> T): T? = try {
        block()
    } catch (e: Exception) {
        if (e is CancellationException) throw e
        null
    }

    @OptIn(coil.annotation.ExperimentalCoilApi::class)
    private suspend fun runUserSignOut(
        userId: me.proton.core.domain.entity.UserId,
        vault: eu.akoos.photos.data.hidden.SignOutVaultChoice,
        confirmedVault: Set<String>,
    ) {
        // 0. Before anything else, and awaited: stop an ML sync save or restore. It calls into
        //    this account's Drive client and writes its face data, and the account stays the
        //    signed-in one until the very end below, so the run would not stop on its own before
        //    the client is freed and the faces are wiped. Then cancel the widget updates, so none
        //    draws this account's photo onto the home screen while the account is leaving; the
        //    widgets get them back once the account is gone (PhotoWidgetSignOut).
        attempt { mlSyncSignOut.stopFor(userId) }
        attempt { PhotoWidgetUpdateWorker.cancelAll(context) }
        // 1. Stop anything that could re-decrypt content back into the caches we are about
        //    to wipe, and stop the persistent process-keeper service.
        SignOutCleanup.stopBackgroundWork(context, workManager)
        // 2. Wipe plaintext key material + this user's cached cloud rows BEFORE the account
        //    token disappears (heap can't recover keys; the re-login starts from a clean
        //    fetch instead of replaying stale rows that showed up with black thumbnails).
        // The photos the user chose to keep go to the gallery before the vault is emptied; the
        // wipe then destroys only what is safe elsewhere or what the confirmation counted. No hide
        // is admitted until the account is gone, and the ones already admitted are spared.
        val busy = hiddenVaultJournal.beginSignOut()
        try {
            val vaultFiles = attempt { hiddenStorage.vaultBlobUris().size } ?: 0
            var vaultNote = "vault deleted ($vaultFiles files)"
            val vaultWipe = when (vault) {
                eu.akoos.photos.data.hidden.SignOutVaultChoice.DELETE -> {
                    val plan = attempt { hiddenVaultRestorer.userDeletePlan(confirmedVault, userId, busy) }
                    if (plan == null) {
                        vaultNote = "vault delete not planned, vault left alone"
                        eu.akoos.photos.domain.repository.VaultWipe.None
                    } else {
                        vaultNote = "vault deleted ${plan.delete.size}, ${plan.unconfirmedInDrive.size} kept, not confirmed in Drive"
                        if (plan.unconfirmedInDrive.isNotEmpty()) {
                            attempt {
                                vaultRescueNotifier.notify(
                                    eu.akoos.photos.data.hidden.RescueNotice.KeptUnconfirmedInDrive,
                                    afterUserSignOut = true,
                                )
                            }
                        }
                        eu.akoos.photos.domain.repository.VaultWipe.Only(plan.delete)
                    }
                }
                eu.akoos.photos.data.hidden.SignOutVaultChoice.MOVE_OUT -> {
                    val rescued = attempt {
                        hiddenVaultRestorer.rescueDeviceOnly(
                            eu.akoos.photos.data.hidden.HiddenRescue.SIGN_OUT_FOLDER,
                            userId = userId,
                            busy = busy,
                        )
                    }
                    vaultNote = eu.akoos.photos.data.hidden.VaultSignOutPolicy.vaultNote(rescued)
                    eu.akoos.photos.data.hidden.VaultSignOutPolicy.userSignOutNotice(rescued, vaultFiles)?.let { notice ->
                        attempt { vaultRescueNotifier.notify(notice, afterUserSignOut = true) }
                    }
                    if (!rescued?.keptForDrive.isNullOrEmpty()) {
                        attempt {
                            vaultRescueNotifier.notify(
                                eu.akoos.photos.data.hidden.RescueNotice.KeptUnconfirmedInDrive,
                                afterUserSignOut = true,
                            )
                        }
                    }
                    eu.akoos.photos.data.hidden.VaultSignOutPolicy.wipeAfterRescue(rescued, busy)
                }
            }
            attempt { cloudRepo.clearCacheForSignOut(userId, vaultWipe) }
            // 3. Delete the decrypted on-disk caches + Coil's caches so no decrypted photo or
            //    thumbnail of the signed-out user stays readable, and drop the diagnostics
            //    buffers, which are process-lifetime and would otherwise carry into a sign-in as
            //    a different user. The offline blobs, the hidden vault, the widgets' bitmaps and
            //    the key material are wiped inside clearCacheForSignOut above so EVERY sign-out
            //    route (including a server-side force-logout) covers them; MediaStore originals
            //    and the encrypted in-flight upload spill are left alone.
            attempt {
                withContext(Dispatchers.IO) {
                    SignOutCleanup.clearDecryptedCaches(context)
                    SignOutCleanup.clearDiagnostics(context)
                }
            }
            // 4. Clear account-tied DataStore state so a sign-in as a different user can't
            //    inherit the previous account's sync state, folder selection, recent upload
            //    ids, or favourite list. We keep UI preferences (theme, palette, language) and
            //    machine-level flags (onboarding-complete, app-lock, update throttle).
            // The vault files still on disk keep their records, so the Hidden screen still reaches them.
            attempt {
                val kept = if (vaultWipe is eu.akoos.photos.domain.repository.VaultWipe.None) null
                else withContext(Dispatchers.IO) { hiddenStorage.vaultBlobUris() }
                AccountScopedPreferences.clear(context, userId, keptVaultUris = kept)
            }
            val left = SignOutCleanup.closeUserSignOut(
                steps = listOf(
                    // The line goes in after the buffers were emptied above, so it opens the next session's log.
                    { eu.akoos.photos.util.SyncDiagnostics.log("sign-out: by user, $vaultNote") },
                    // The handler every sign-out reaches must know this one was asked for.
                    { eu.akoos.photos.data.hidden.UserSignOut.mark(userId.id) },
                    // End the app lock's post-unlock grace in AppLockSession, which holds the lock
                    // timestamps, BEFORE disableAccount triggers the route change, so the stop and
                    // start of the sign-in flow is judged by the lock timeout alone.
                    { appLockManager.notifyResetLockTimestamps() },
                ),
                letGo = { accountManager.disableAccount(userId) },
            )
            if (!left) {
                // Still signed in: the work stopped above starts again, and the user is told to try again.
                attempt { eu.akoos.photos.data.hidden.UserSignOut.consume(userId.id) }
                attempt { eu.akoos.photos.util.SyncDiagnostics.log("sign-out: by user, account not let go, still signed in") }
                attempt { SignOutCleanup.restartBackgroundWork(context) }
                showSignOutFailed()
            }
        } finally {
            hiddenVaultJournal.endSignOut()
        }
    }
}

/**
 * Internal aggregate used inside [SettingsViewModel.observeBackedUpBytes] so the combine block
 * can return one strongly-typed value instead of a 4-element Tuple - keeps the upsert site
 * readable when there are more than 3 derived counters.
 */
private data class BackedUpSnapshot(
    val photos: Int,
    val videos: Int,
    val bytes: Long,
    val pending: Int,
)

/**
 * Off-thread measurement bundle for [SettingsViewModel.refreshLocalStorage] - folds the four
 * storage figures into one strongly-typed value instead of a Tuple.
 */
private data class LocalStorage(
    val total: Long,
    val free: Long,
    val cacheBytes: Long,
    val offlineBytes: Long,
)

private const val CLOUD_TRASH_TTL_MS = 5L * 60L * 1000L

/** A cached trash count moved by [delta]; an unknown count stays unknown until its fetch. */
internal fun shiftedTrashCount(count: Int?, delta: Int): Int? = count?.let { (it + delta).coerceAtLeast(0) }

/**
 * The done / total the Sync card shows once an upload pass closes. A batch closes on its own total
 * (every file accounted for), but a later pass that found nothing to upload closes on 0 / 0, which
 * would turn a finished "80 / 80" into "0 % 0 / 0" under the list of files it just uploaded. That
 * empty close keeps the last batch's total, shown complete.
 */
internal fun closedUploadCounts(currentTotal: Int, closingDone: Int, closingTotal: Int): Pair<Int, Int> = when {
    closingTotal > 0 -> closingDone to closingTotal
    currentTotal > 0 -> currentTotal to currentTotal
    else -> 0 to 0
}

/** Shortest pause between two reads of the backup totals, each a pass over the user's whole listing. */
private const val BACKUP_TOTALS_MIN_INTERVAL_MS = 1_000L

/**
 * Passes each value on at once, then waits [pauseMs] before asking upstream for the next. Room folds
 * the writes to a query's tables into one pending re-run and runs it only when the next value is
 * asked for, so a Room query flow paced this way re-runs at most once per pause, however fast its
 * table is written.
 */
internal fun <T> Flow<T>.pacedBy(pauseMs: Long): Flow<T> = transform { value ->
    emit(value)
    delay(pauseMs)
}
