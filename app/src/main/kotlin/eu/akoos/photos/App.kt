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

package eu.akoos.photos

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.util.Log
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import androidx.datastore.preferences.core.edit
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import androidx.work.DelegatingWorkerFactory
import androidx.work.WorkManager
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import coil.imageLoader
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.util.DebugLogger
import dagger.hilt.android.HiltAndroidApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import eu.akoos.photos.data.image.HeapReliefValve
import eu.akoos.photos.data.image.MediaStoreThumbnailFetcher
import eu.akoos.photos.data.image.UltraHdrDecoder
import eu.akoos.photos.data.image.shedHalf
import eu.akoos.photos.data.preferences.CompressionPreferences
import eu.akoos.photos.data.preferences.LanguagePrefsBoot
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.ThemePrefsBoot
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.preferences.settleThemeDefault
import eu.akoos.photos.data.preferences.syncEffectivelyEnabled
import eu.akoos.photos.worker.AlbumDownloadWorker
import eu.akoos.photos.worker.CachePruneWorker
import eu.akoos.photos.worker.SyncWorker
import eu.akoos.photos.worker.UpdateCheckWorker
import javax.inject.Inject

@HiltAndroidApp
class App : Application(), Configuration.Provider, ImageLoaderFactory {

    // Every injected dependency is a dagger.Lazy: super.onCreate() injects the fields in every process, and
    // the :crypto process returns before using any of them, so none is built there. A plain field would
    // build its whole graph in that process too (a second settings DataStore on the same file among it).
    @Inject
    lateinit var workerFactoryLazy: dagger.Lazy<HiltWorkerFactory>
    private val workerFactory: HiltWorkerFactory get() = workerFactoryLazy.get()

    @Inject
    lateinit var networkObserverLazy: dagger.Lazy<eu.akoos.photos.util.NetworkObserver>
    private val networkObserver: eu.akoos.photos.util.NetworkObserver get() = networkObserverLazy.get()

    @Inject
    lateinit var cloudCompressQueueLazy: dagger.Lazy<eu.akoos.photos.domain.usecase.CloudCompressQueue>
    private val cloudCompressQueue: eu.akoos.photos.domain.usecase.CloudCompressQueue get() = cloudCompressQueueLazy.get()

    @Inject
    lateinit var photoListingDaoLazy: dagger.Lazy<eu.akoos.photos.data.db.dao.PhotoListingDao>
    private val photoListingDao: eu.akoos.photos.data.db.dao.PhotoListingDao get() = photoListingDaoLazy.get()

    @Inject
    lateinit var thumbnailUrlStoreLazy: dagger.Lazy<eu.akoos.photos.data.repository.drive.ThumbnailUrlStore>
    private val thumbnailUrlStore: eu.akoos.photos.data.repository.drive.ThumbnailUrlStore get() = thumbnailUrlStoreLazy.get()

    @Inject
    lateinit var pendingAlbumAddsImporterLazy: dagger.Lazy<eu.akoos.photos.data.upload.PendingAlbumAddsImporter>
    private val pendingAlbumAddsImporter: eu.akoos.photos.data.upload.PendingAlbumAddsImporter get() = pendingAlbumAddsImporterLazy.get()

    @Inject
    lateinit var ownDeviceWriteRecorderLazy: dagger.Lazy<eu.akoos.photos.data.upload.OwnDeviceWriteRecorder>

    @Inject
    lateinit var autoSaveCoordinatorLazy: dagger.Lazy<eu.akoos.photos.data.autosave.AutoSaveCoordinator>
    private val autoSaveCoordinator: eu.akoos.photos.data.autosave.AutoSaveCoordinator get() = autoSaveCoordinatorLazy.get()

    @Inject
    lateinit var sharedBackupSchedulerLazy: dagger.Lazy<eu.akoos.photos.data.sharedbackup.SharedBackupScheduler>
    private val sharedBackupScheduler: eu.akoos.photos.data.sharedbackup.SharedBackupScheduler get() = sharedBackupSchedulerLazy.get()

    @Inject
    lateinit var accountChoiceRestoreLazy: dagger.Lazy<eu.akoos.photos.data.preferences.AccountChoiceRestore>

    @Inject
    lateinit var startupWorkGateLazy: dagger.Lazy<eu.akoos.photos.util.StartupWorkGate>

    @Inject
    lateinit var localEncryptionLazy: dagger.Lazy<eu.akoos.photos.data.localcrypto.LocalEncryptionCoordinator>
    private val localEncryption: eu.akoos.photos.data.localcrypto.LocalEncryptionCoordinator get() = localEncryptionLazy.get()

    // Set up in constructor so getWorkManagerConfiguration() works before Hilt injects workerFactory.
    private val delegatingFactory = DelegatingWorkerFactory()

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(delegatingFactory)
            .build()

    override fun attachBaseContext(base: Context) {
        super.attachBaseContext(base)
        // Disable Go's SIGURG goroutine preemption before libgojni loads: its signals collide
        // with the platform's userfaultfd GC and SIGABRT the process when two JNI threads enter
        // the Go runtime at once. Must be an OS env var (Go reads getenv at init, not JVM props)
        // set in the earliest app hook before any crypto class loads; guarded as setenv can throw.
        runCatching { android.system.Os.setenv("GODEBUG", "asyncpreemptoff=1", true) }
    }

    override fun onCreate() {
        // Taken before anything in this process can start writing ML sync scratch files.
        val processStartMs = System.currentTimeMillis()
        super.onCreate() // Hilt injects the lazy fields here; nothing is built until one is read
        installCrashLogHandler()
        // The :crypto process shares this Application but must skip the main-process init below
        // (WorkManager schedules, lifecycle observer, receivers, Coil) to avoid duplicate workers.
        if (!isMainProcess()) return
        // Before any screen reads the settings: whether they are held back, so the lock and the cover fail closed.
        eu.akoos.photos.data.localcrypto.SettingsLock.attach(this)
        // A settings change that could not be saved encrypted is not saved at all; the user is told so.
        eu.akoos.photos.data.localcrypto.SettingsWriteRefusals.show = {
            android.os.Handler(mainLooper).post {
                android.widget.Toast.makeText(this, R.string.settings_change_not_saved, android.widget.Toast.LENGTH_LONG).show()
            }
        }
        // First: clears scratch plaintext of an earlier process, then encrypts what an earlier version left plain.
        localEncryption.start()
        // Its wait for the first timeline frame times out from here, the start of the process.
        startupWorkGateLazy.get()
        // A metadata write this app makes to a backed-up device photo records the bytes it left on the
        // photo's backup row, so free-up does not take that write for an edit to back up again. One queue
        // records them in the order they landed, so a second write chains on the first.
        val ownDeviceWrites = kotlinx.coroutines.channels.Channel<eu.akoos.photos.data.upload.OwnDeviceWrite>(
            kotlinx.coroutines.channels.Channel.UNLIMITED,
        )
        val ownWriteJournal = eu.akoos.photos.data.upload.OwnWriteJournal(this)
        appScope.launch {
            for (write in ownDeviceWrites) {
                ownDeviceWriteRecorderLazy.get().record(write)
                ownWriteJournal.done(write.uri, write.journaledAt)
            }
        }
        eu.akoos.photos.data.upload.OwnDeviceWrites.install { ownDeviceWrites.trySend(it) }
        delegatingFactory.addFactory(workerFactory)
        sweepMlSyncScratch(processStartMs)
        appScope.launch { runCatching { eu.akoos.photos.presentation.viewer.sweepVideoSubtitleCopies(this@App, before = processStartMs) } }
        // Watches the data behind the automatic Drive saves and plans their next check, which a force stop drops.
        autoSaveCoordinator.start()
        // Watches the data the shared backup keeps on Drive and runs a round at start while it is on.
        sharedBackupScheduler.start()
        // An account signing back in gets the folder, album and view choices its sign-out set aside.
        accountChoiceRestoreLazy.get().start()
        // Drop crash records left over from a version this build replaced, so a diagnostics bundle copied
        // after an update carries only this build's crashes rather than a prior version's history. Keeps
        // this version's own blocks, so a real crash from an earlier session on this build survives.
        appScope.launch {
            runCatching { eu.akoos.photos.util.CrashLogStore.pruneToVersion(filesDir, BuildConfig.VERSION_CODE) }
        }
        // Photos still queued for compression on Drive go on after a run the system stopped or a reboot.
        cloudCompressQueue.resumeIfPending()
        if (BuildConfig.DEBUG) {
            android.os.StrictMode.setVmPolicy(
                android.os.StrictMode.VmPolicy.Builder()
                    .detectCleartextNetwork()
                    .detectLeakedClosableObjects()
                    .detectLeakedSqlLiteObjects()
                    .penaltyLog()
                    .build()
            )
        }
        // osmdroid requires a unique user-agent for the OSM tile-server fair-use policy; the
        // default "osmdroid" string is rate-limited. Set once here before any MapView mounts.
        org.osmdroid.config.Configuration.getInstance().apply {
            userAgentValue = BuildConfig.APPLICATION_ID
            // Cap the on-disk tile cache (default ~600MB) and keep cached tiles valid for 30 days so
            // pre-cached photo regions stay usable offline rather than expiring after the default day.
            tileFileSystemCacheMaxBytes = 200L * 1024 * 1024
            tileFileSystemCacheTrimBytes = 180L * 1024 * 1024
            expirationOverrideDuration = 1000L * 60 * 60 * 24 * 30
        }
        // Apply theme/locale to AppCompatDelegate so externally-launched ProtonCore login/payment
        // Activities (XML-based, outside our Compose tree) honour them too.
        applyStoredThemeMode()
        applyStoredLanguage()
        // Register channels eagerly so the first foreground-promoted Worker doesn't race channel
        // creation (Android 8+). Idempotent.
        AlbumDownloadWorker.ensureChannel(this)
        registerUserPresentReceiver()
        scheduleFullResCachePrune()
        // Periodic sweeper for the "process killed for days, cache still on disk" gap the cold-start
        // prune above can't reach.
        CachePruneWorker.schedule(WorkManager.getInstance(this))
        // Daily maintenance that reaps face rows whose photo has left the library for good, so the
        // biometric tables cannot grow without bound; trust-gated and trash-aware so restorable
        // photos keep their faces.
        eu.akoos.photos.worker.FaceReapWorker.schedule(WorkManager.getInstance(this))
        scheduleUpdateCheck()
        seedAlbumOptInFromBucketMap()
        migrateOcrConsentToAiFeatures()
        migrateCompressTierSplit()
        migrateVideoCodec()
        importPendingAlbumAdds()
        recoverMirrorOverwrites()
        registerCacheCleanupOnBackground()
        registerForegroundHeapSampler()
    }

    // OS memory-pressure moments: record a perf sample so a tester's diagnostics capture how close
    // the heap ran to the cap when the system asked the app to trim. Numbers only (see PerfDiagnostics).
    // Both Coil loaders trim their own memory caches on these signals, so only the deep-zoom tiles are dropped here.
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        eu.akoos.photos.util.PerfDiagnostics.sample("trim:$level")
        @Suppress("DEPRECATION")
        val shedFrom = android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW
        if (level >= shedFrom) {
            eu.akoos.photos.presentation.viewer.trimDeepZoomMemory()
        }
    }

    override fun onLowMemory() {
        super.onLowMemory()
        eu.akoos.photos.util.PerfDiagnostics.sample("lowMemory")
    }

    /** Append every uncaught exception to a small diagnostics file, then hand off to the platform's
     *  default handler so the process still dies normally. Release builds strip logcat, so this file
     *  is the only record of a crash; it is surfaced (with the sync log) by the Settings "Copy
     *  diagnostics" action. Installed before the main-process guard so the :crypto process is covered
     *  too. */
    private fun installCrashLogHandler() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching { writeCrashLog(throwable) }
            previous?.uncaughtException(thread, throwable)
        }
    }

    /** Privacy-safe crash record: the exception TYPES and code stack frames only. Never the exception
     *  message (bar a cursor window's own numbers-only text, [eu.akoos.photos.util.dbTearMessage]) and
     *  never a full framework dump, so a URI, file path, display name, or email can't leak into a shared
     *  log (mirrors the SyncDiagnostics rule). No device/app header here; the Settings copy adds the model
     *  and version. */
    private fun writeCrashLog(throwable: Throwable) {
        val file = eu.akoos.photos.util.CrashLogStore.file(filesDir).apply { parentFile?.mkdirs() }
        if (file.length() > 128L * 1024) file.writeText("")
        val text = buildString {
            append(eu.akoos.photos.util.CrashLogStore.blockHeader(BuildConfig.VERSION_CODE))
            var t: Throwable? = throwable
            var depth = 0
            while (t != null && depth < 8) {
                if (depth > 0) append("caused by ")
                append(t.javaClass.name)
                eu.akoos.photos.util.dbTearMessage(t)?.let { append(": ").append(it) }
                append('\n')
                for (frame in t.stackTrace.take(12)) append("    at ").append(frame.toString()).append('\n')
                t = t.cause
                depth++
            }
            // Preserve how high memory got so an OOM crash's diagnostics keep the peak. Numbers only,
            // read from the in-memory perf buffer; never a name / id / path (mirrors the rule above).
            runCatching {
                val rt = Runtime.getRuntime()
                val usedMb = (rt.totalMemory() - rt.freeMemory()) / (1024L * 1024L)
                val maxMb = rt.maxMemory() / (1024L * 1024L)
                val nativeMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
                append("perf peakHeap=").append(eu.akoos.photos.util.PerfDiagnostics.peakHeapUsedMb)
                    .append("MB atCrash=").append(usedMb).append('/').append(maxMb)
                    .append("MB nativeMB=").append(nativeMb)
                    .append(" libraryPhotos=").append(eu.akoos.photos.util.PerfDiagnostics.libraryPhotoCount)
                    .append('\n')
            }
            // The last phase markers (numbers only), so an OOM record shows which phase was growing the
            // heap: the in-memory marker ring dies with the process, this copy does not.
            runCatching {
                val phases = eu.akoos.photos.util.PerfDiagnostics.phaseTail()
                if (phases.isNotBlank()) append(phases).append('\n')
            }
            append('\n')
        }
        file.appendText(text)
    }

    /** True only in the main app process (the :crypto process runs as "$packageName:crypto"). */
    private fun isMainProcess(): Boolean {
        val procName = if (Build.VERSION.SDK_INT >= 28) {
            getProcessName()
        } else {
            (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager)
                .runningAppProcesses
                ?.firstOrNull { it.pid == android.os.Process.myPid() }
                ?.processName
        }
        return procName == packageName
    }

    /**
     * Arms (or cancels) the periodic release check against its setting. Reads DataStore, so it runs
     * off the startup path; the schedule is unique work, so re-running it every launch keeps one
     * registration rather than stacking them.
     */
    private fun scheduleUpdateCheck() {
        appScope.launch {
            runCatching { UpdateCheckWorker.reconcile(this@App) }
        }
    }

    /**
     * One-shot seed for [SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES]: copies existing
     * [SettingsKeys.ALBUM_BUCKET_MAP] bucket names into the opt-in set so installs already
     * mirroring folders keep doing so once the toggle becomes user-visible. Gated on
     * [SettingsKeys.ALBUM_OPT_IN_MIGRATED].
     */
    private fun seedAlbumOptInFromBucketMap() {
        appScope.launch {
            runCatching {
                val prefs = settingsDataStore.data.first()
                if (prefs[SettingsKeys.ALBUM_OPT_IN_MIGRATED] == true) return@runCatching
                val mapEntries = prefs[SettingsKeys.ALBUM_BUCKET_MAP].orEmpty()
                val existingBucketNames = mapEntries
                    .mapNotNull { it.substringBefore('=', missingDelimiterValue = "").takeIf { name -> name.isNotEmpty() } }
                    .toSet()
                settingsDataStore.edit { p ->
                    p[SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES] = existingBucketNames
                    p[SettingsKeys.ALBUM_OPT_IN_MIGRATED] = true
                }
                Log.d("AlbumOptInMigration", "Seeded album opt-in list with ${existingBucketNames.size} folders from ALBUM_BUCKET_MAP")
            }
        }
    }

    /**
     * One-shot migration onto the new master AI-features gate ([SettingsKeys.AI_FEATURES_ENABLED]): a
     * user who already accepted the text-detection model keeps Copy text working, so their consent
     * pre-enables the gate. Only runs while the gate has never been set, which is its own idempotency:
     * once it (or the user) writes the key the check is skipped, and a later turn-off is never undone.
     * New installs have no OCR consent, so the gate stays absent (OFF).
     */
    private fun migrateOcrConsentToAiFeatures() {
        appScope.launch {
            runCatching {
                val prefs = settingsDataStore.data.first()
                if (prefs[SettingsKeys.AI_FEATURES_ENABLED] != null) return@runCatching
                if (prefs[SettingsKeys.OCR_MODEL_DOWNLOAD_ALLOWED] == true) {
                    settingsDataStore.edit { it[SettingsKeys.AI_FEATURES_ENABLED] = true }
                }
            }
        }
    }

    /**
     * One-shot seed for the photo/video compression tier split (#108): copies the old shared
     * [SettingsKeys.COMPRESS_UPLOAD_TIER] into the new video-only [SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO]
     * so an upgrading install keeps the exact level it had on both paths. Gated on
     * [SettingsKeys.COMPRESS_TIER_SPLIT_MIGRATED], which flips true once so the seed never re-runs. An
     * absent shared value is left absent (both paths already default to Balanced). Never touches the
     * on/off toggles.
     */
    private fun migrateCompressTierSplit() {
        appScope.launch {
            runCatching {
                val prefs = settingsDataStore.data.first()
                if (prefs[SettingsKeys.COMPRESS_TIER_SPLIT_MIGRATED] == true) return@runCatching
                val sharedTier = prefs[SettingsKeys.COMPRESS_UPLOAD_TIER]
                settingsDataStore.edit { p ->
                    if (sharedTier != null) p[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] = sharedTier
                    p[SettingsKeys.COMPRESS_TIER_SPLIT_MIGRATED] = true
                }
            }
        }
    }

    /** One-shot: pins the video codec for an install that predates the codec choice (see [CompressionPreferences]). */
    private fun migrateVideoCodec() {
        appScope.launch { runCatching { settingsDataStore.edit { CompressionPreferences.migrate(it) } } }
    }

    /**
     * One-shot DataStore → DB import of the legacy PENDING_ALBUM_ADDS side-queue into the explicit
     * upload queue. Idempotent and self-guarding (see [eu.akoos.photos.data.upload.PendingAlbumAddsImporter]),
     * so it is safe to launch every start; it no-ops once already migrated.
     */
    private fun importPendingAlbumAdds() {
        appScope.launch {
            pendingAlbumAddsImporter.runOnce()
        }
    }

    /**
     * Replays any mirror overwrite an earlier process was killed in the middle of. A mirror-strip or
     * mirror-compress rewrites the user's original on-device file in place; a kill mid-write throws no
     * exception, so the in-place rollback never fires and the file is left truncated. The original
     * bytes are staged to a durable journal before that write (see
     * [eu.akoos.photos.data.upload.MirrorOverwriteJournal]); here they are copied back onto the
     * device, once per launch and off the main thread. Wrapped so a failure can never block startup.
     */
    private fun recoverMirrorOverwrites() {
        // appScope runs on Dispatchers.Default; the restore is a blocking file copy, so move it to IO
        // rather than parking a CPU worker on disk latency.
        appScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                val journal = eu.akoos.photos.data.upload.MirrorOverwriteJournal(
                    java.io.File(filesDir, eu.akoos.photos.data.upload.MirrorOverwriteJournal.DIR_NAME),
                )
                val restored = journal.recover { targetUri, backup ->
                    contentResolver.openOutputStream(android.net.Uri.parse(targetUri), "wt")?.use { out ->
                        backup.inputStream().use { it.copyTo(out) }
                    } != null
                }
                if (restored > 0) {
                    Log.d("App", "Restored $restored original(s) after an interrupted mirror overwrite")
                }
            }
        }
    }

    /**
     * Deletes the face and search data an ML sync import or export left in the clear under the cache
     * when its process was killed part way. Only files older than [processStartMs] go, so a run this
     * process has already started keeps its own.
     */
    private fun sweepMlSyncScratch(processStartMs: Long) {
        appScope.launch {
            runCatching { eu.akoos.photos.data.mlsync.MlSyncScratch.sweep(cacheDir, before = processStartMs) }
        }
    }

    /**
     * One-shot TTL prune for the full-res cache, deferred ~5 s so cold-start IO goes to the
     * gallery first. No-op when offline so cached photos stay viewable until the network returns.
     */
    private fun scheduleFullResCachePrune() {
        appScope.launch {
            delay(5_000L)
            runCatching {
                eu.akoos.photos.data.repository.drive.PhotoDownloadService.pruneStaleFullResCache(
                    context = this@App,
                    networkAvailable = networkObserver.isOnline.value,
                )
            }
        }
    }

    /**
     * Process-lifetime [Intent.ACTION_USER_PRESENT] receiver — kicks a sync on unlock so
     * lock-screen captures (which the gallery's per-Activity observer misses while closed) back
     * up without reopening the app. Must be a runtime registration: manifest receivers can't
     * observe ACTION_USER_PRESENT on Android 8+.
     */
    private fun registerUserPresentReceiver() {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != Intent.ACTION_USER_PRESENT) return
                appScope.launch {
                    val prefs = runCatching { settingsDataStore.data.first() }.getOrNull() ?: return@launch
                    // Only kick when backup is effectively on — auto-sync ON with no folder selected
                    // would just wake + flash the "Checking…" notification with nothing to upload.
                    if (!syncEffectivelyEnabled(this@App)) return@launch
                    val wifiOnly = prefs[SettingsKeys.SYNC_WIFI_ONLY] != false
                    Log.d("App", "ACTION_USER_PRESENT — kicking SyncWorker.runNow")
                    SyncWorker.runNow(this@App, wifiOnly)
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_USER_PRESENT)
        // Must be exported: ACTION_USER_PRESENT comes from systemui (a different UID), and
        // RECEIVER_NOT_EXPORTED silently drops it so the receiver looks armed but never fires.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            registerReceiver(receiver, filter)
        }
    }

    /**
     * Reads the cached theme key from a SharedPreferences mirror (< 1 ms, no IO hop) and applies it
     * to AppCompatDelegate, avoiding a main-thread `runBlocking { DataStore.data.first() }` that
     * could stall for tens to hundreds of ms on cold cache. DataStore (`SettingsKeys.THEME_MODE`)
     * is canonical; the mirror is written on every theme write and refreshed below for drift.
     */
    private fun applyStoredThemeMode() {
        val cached = ThemePrefsBoot.read(this)
        // AppCompatDelegate night mode governs ProtonCore's login screens (they read uiMode via
        // isSystemInDarkTheme). Force NIGHT_YES except an explicit "light" pick — the palette is
        // dark-built and a "system" default made login appear light on light-system OEM phones.
        // MainHostActivity overrides its own local night mode to FOLLOW_SYSTEM (see its onCreate), so the
        // in-app Compose ProtonPhotosTheme honours the full system/dark/light choice; this default is
        // only the fallback for the XML-based ProtonCore login activities.
        AppCompatDelegate.setDefaultNightMode(
            when (cached) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                else    -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
        // Read before anything below can write the mirror.
        val mirrorWritten = ThemePrefsBoot.isWritten(this)
        // Background drift-sync of the mirror from DataStore (e.g. first boot before any theme write).
        appScope.launch {
            runCatching {
                val installUpdated = packageManager.getPackageInfo(packageName, 0)
                    .let { it.lastUpdateTime > it.firstInstallTime }
                var keptDark = false
                settingsDataStore.edit { keptDark = settleThemeDefault(it, mirrorWritten, installUpdated) }
                if (keptDark) ThemePrefsBoot.write(this@App, "dark")
            }
            val fromDataStore = runCatching {
                settingsDataStore.data.map { prefs ->
                    prefs[SettingsKeys.THEME_MODE] ?: when (prefs[SettingsKeys.DARK_MODE]) {
                        true  -> "dark"
                        false -> "light"
                        null  -> "system"
                    }
                }.first()
            }.getOrNull() ?: return@launch
            if (fromDataStore != cached) {
                ThemePrefsBoot.write(this@App, fromDataStore)
                // Don't re-apply live (would flash an activity recreate); corrected value lands next cold start.
            }
        }
    }

    /**
     * Applies the cached language tag (SharedPreferences mirror of DataStore `SettingsKeys.LANGUAGE`)
     * to AppCompatDelegate once at startup. One-shot because `setApplicationLocales` after startup
     * forces an Activity recreate that loses nav state; runtime switches go through `LocaleOverride`
     * in Compose, so this only covers the XML-based ProtonCore login Activities.
     */
    private fun applyStoredLanguage() {
        val cached = LanguagePrefsBoot.read(this)
        val desired = if (cached == "system" || cached.isEmpty()) {
            LocaleListCompat.getEmptyLocaleList()
        } else {
            LocaleListCompat.forLanguageTags(cached)
        }
        // Skip the call if the framework already has the right locale — setApplicationLocales
        // triggers an Activity recreate and persists across process death, so this is the steady state.
        val current = AppCompatDelegate.getApplicationLocales()
        if (current.toLanguageTags() != desired.toLanguageTags()) {
            AppCompatDelegate.setApplicationLocales(desired)
        }
        // Background drift-sync of the mirror from DataStore (same as applyStoredThemeMode).
        appScope.launch {
            val fromDataStore = runCatching {
                settingsDataStore.data.map { prefs ->
                    prefs[SettingsKeys.LANGUAGE] ?: "system"
                }.first()
            }.getOrNull() ?: return@launch
            if (fromDataStore != cached) {
                LanguagePrefsBoot.write(this@App, fromDataStore)
                // Don't re-apply live — would force the Activity recreate this avoids; lands next cold start.
            }
        }
    }

    /**
     * Whole-process background hook: writes the decrypted-thumbnail URLs still queued for the database,
     * and with the privacy opt-in ([SettingsKeys.CLEAR_CACHE_ON_APP_CLOSE]) wipes disk caches. Process-level
     * ON_STOP is the right hook: it fires only when all
     * Activities leave the started state, not on rotation / picker round-trips. Wipes fullres,
     * thumbnails, coil_cache, and import_thumbs; deliberately leaves in-flight upload block dirs and
     * DataStore alone.
     */
    private fun registerCacheCleanupOnBackground() {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : androidx.lifecycle.DefaultLifecycleObserver {
                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                    appScope.launch {
                        // Persist the decrypted-thumbnail URLs still queued, so the next cold start
                        // finds them in the database. Before the wipe below, which nulls them again.
                        runCatching { thumbnailUrlStore.flushPending() }
                        val enabled = runCatching {
                            settingsDataStore.data.first()[SettingsKeys.CLEAR_CACHE_ON_APP_CLOSE] == true
                        }.getOrDefault(false)
                        if (!enabled) return@launch
                        runCatching {
                            listOf(
                                "fullres", "thumbnails", "coil_cache", "import_thumbs",
                            ).forEach { sub ->
                                java.io.File(cacheDir, sub).deleteRecursively()
                            }
                            // Null the DB thumbnail paths too, else the scheduler skips the now-missing
                            // files as "done" instead of re-requesting a decrypt next launch. Clear the
                            // in-memory store as well so it stops handing out the just-deleted paths.
                            photoListingDao.clearCachedThumbnailUrls()
                            thumbnailUrlStore.clear()
                        }
                    }
                }
            }
        )
    }

    /** Every 4 s in the foreground (release builds too) records the heap and sheds image caches near the cap. */
    private fun registerForegroundHeapSampler() {
        androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : androidx.lifecycle.DefaultLifecycleObserver {
                private var samplerJob: kotlinx.coroutines.Job? = null

                override fun onStart(owner: androidx.lifecycle.LifecycleOwner) {
                    eu.akoos.photos.util.BackgroundWorkDiagnostics.foreground = true
                    if (samplerJob?.isActive == true) return
                    samplerJob = appScope.launch {
                        val valve = HeapReliefValve(high = HEAP_RELIEF_HIGH_RATIO, low = HEAP_RELIEF_LOW_RATIO)
                        while (isActive) {
                            eu.akoos.photos.util.PerfDiagnostics.sample("periodic")
                            val ratio = eu.akoos.photos.util.PerfDiagnostics.heapUsedRatio()
                            when (valve.onSample(ratio)) {
                                HeapReliefValve.Step.HALVE -> {
                                    imageLoader.memoryCache?.shedHalf()
                                    eu.akoos.photos.presentation.viewer.trimDeepZoomMemory()
                                    staticImageLoader.memoryCache?.shedHalf()
                                    eu.akoos.photos.util.PerfDiagnostics.recordHeapRelief()
                                }
                                HeapReliefValve.Step.CLEAR -> {
                                    imageLoader.memoryCache?.clear()
                                    staticImageLoader.memoryCache?.clear()
                                    eu.akoos.photos.util.PerfDiagnostics.recordHeapRelief()
                                }
                                HeapReliefValve.Step.NONE -> Unit
                            }
                            delay(HEAP_SAMPLE_INTERVAL_MS)
                        }
                    }
                }

                override fun onStop(owner: androidx.lifecycle.LifecycleOwner) {
                    eu.akoos.photos.util.BackgroundWorkDiagnostics.foreground = false
                    samplerJob?.cancel()
                    samplerJob = null
                }
            }
        )
    }

    // Coil ImageLoader. VideoFrameDecoder for video posters; the animated decoder plays GIFs and
    // widens HEIF/AVIF coverage (ImageDecoderDecoder on API 28+, GifDecoder below). Memory cache is
    // capped well under the largeHeap 25% default, which balloons past 400 MB and made scrolling laggy.
    override fun newImageLoader(): ImageLoader = buildImageLoader(animated = true)

    // Sibling loader with the animated decoders left out, so a GIF resolves to its still first frame
    // with no playback. Reached from Compose via LocalStaticImageLoader by grids and covers that opt
    // out of GIF autoplay; identical to the main loader in every other respect, and its own memory
    // cache keeps still frames from colliding with the animated loader's entries under the same key.
    val staticImageLoader: ImageLoader by lazy { buildImageLoader(animated = false) }

    private fun buildImageLoader(animated: Boolean): ImageLoader = ImageLoader.Builder(this)
        .components {
            // Encrypted hidden photos decode from a decrypting stream; everything else is untouched.
            add(eu.akoos.photos.data.localcrypto.VaultImageFetcher.Factory())
            add(MediaStoreThumbnailFetcher.Factory())
            // First in line from the API that can attach a gain map at all, and even there it claims
            // a load only when that load opted in and the bytes actually carry one. Every other load
            // falls straight through to the decoders below and decodes identically.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                add(UltraHdrDecoder.Factory())
            }
            // JPEG XL, and RAW files Android cannot read itself; each claims a source only by its own bytes.
            add(eu.akoos.photos.data.image.JxlStillDecoder.Factory())
            add(eu.akoos.photos.data.image.RawPreviewDecoder.Factory())
            add(VideoFrameDecoder.Factory())
            if (animated) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    add(coil.decode.ImageDecoderDecoder.Factory())
                } else {
                    add(coil.decode.GifDecoder.Factory())
                }
            }
        }
        .crossfade(true)
        .apply { if (BuildConfig.DEBUG) logger(DebugLogger()) }
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.18)
                .build()
        }
        // No Coil disk cache. Cloud thumbnails and full-res previews are decrypted plaintext, and
        // the app already keeps its own managed on-disk caches for them (with TTL pruning). A second
        // Coil-owned copy would persist decrypted previews on disk with no lifecycle, only cleared
        // on full sign-out, so keep Coil's disk layer off and let the memory cache serve warm reads.
        .memoryCachePolicy(CachePolicy.ENABLED)
        .diskCachePolicy(CachePolicy.DISABLED)
        .build()

    private companion object {
        // Foreground heap sampler cadence: short so a video-decode spike is caught before the cap.
        private const val HEAP_SAMPLE_INTERVAL_MS = 4_000L
        // Shed the image cache once used heap reaches this fraction of the cap (near the OOM point).
        private const val HEAP_RELIEF_HIGH_RATIO = 0.85
        // Re-arm the valve only after the heap first falls back below this (low/high hysteresis).
        private const val HEAP_RELIEF_LOW_RATIO = 0.70
    }
}
