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

package eu.akoos.photos.data.sharedbackup

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.albumorder.AlbumOrderRepository
import eu.akoos.photos.data.autosave.AutoSaveCoordinator
import eu.akoos.photos.data.autosave.AutoSaveKind
import eu.akoos.photos.data.autosave.AutoSaveStore
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.face.FaceEditCounter
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.mlsync.MlDriveStore
import eu.akoos.photos.data.mlsync.MlSyncOperation
import eu.akoos.photos.data.mlsync.MlSyncSignOut
import eu.akoos.photos.data.mlsync.MlSyncWorkData
import eu.akoos.photos.data.mlsync.RoundMode
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.sdk.SdkGate
import eu.akoos.photos.data.settingssync.SettingsSyncRegistry
import eu.akoos.photos.data.settingssync.SettingsSyncStore
import eu.akoos.photos.di.AppScope
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.SyncDiagnostics
import eu.akoos.photos.worker.MlSyncWorker
import eu.akoos.photos.worker.SharedBackupTriggerWorker
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

/**
 * When the shared backup's round runs: when the switch is turned on and at every app start, [SAVE_AFTER_MS] after the
 * last change the user made here (each such change moves the wait, up to [SAVE_AT_MOST_AFTER_MS] after the first one
 * still waiting), every [ROUND_EVERY_MS] for what the other devices saved and what a scan changed, and from the Sync
 * now row. The round itself is the ML sync job, one at a time; the automatic ones keep to an unmetered connection
 * when backups do, the Sync now row and the switch take any connection. The planned checks are WorkManager jobs, so
 * they survive the app being left or killed.
 *
 * While the app is in the foreground the round comes sooner: a change still waiting goes out at once as the app is
 * left, and the backup folders are listed on coming back to the app and, while it stays open, [CHECK_EVERY_MS] after
 * the last look or round (at most once per [CHECK_AT_MOST_EVERY_MS]), a round running only when another device's
 * file there is new since the last round that went through saw the folders. Nothing of this runs in the background,
 * for a guest, while signed out or signing out, offline, or with the backup off. A pull to refresh does the same at
 * once ([refresh]).
 */
/** How long a round after a change the user made waits: [SharedBackupScheduler.SAVE_AFTER_MS], or less once the
 *  first change still waiting came [SharedBackupScheduler.SAVE_AT_MOST_AFTER_MS] ago. */
internal fun soonRoundDelay(nowMs: Long, firstWaitingMs: Long): Long =
    minOf(SharedBackupScheduler.SAVE_AFTER_MS, maxOf(0L, firstWaitingMs + SharedBackupScheduler.SAVE_AT_MOST_AFTER_MS - nowMs))

/** When the next round comes after [failedRounds] failed rounds in a row: doubling from [SharedBackupScheduler.SAVE_AFTER_MS], at most the half hour. */
internal fun nextRoundAfterMs(failedRounds: Int): Long =
    if (failedRounds <= 0) SharedBackupScheduler.ROUND_EVERY_MS
    else minOf(SharedBackupScheduler.SAVE_AFTER_MS shl (failedRounds - 1).coerceAtMost(10), SharedBackupScheduler.ROUND_EVERY_MS)

/** Tables whose writes are a change of [kinds]; one is the user's only when [userEdits] moved since the last write seen. */
private class WatchedTables(val kinds: List<SharedBackupKind>, val userEdits: UserEditWatch?, vararg val tables: String)

/** Tells the user's writes from a scan's or an import's by a count only user edits move ([FaceEditCounter] and the like). */
internal class UserEditWatch(private val userEdits: () -> Long) {
    private var seen = userEdits()

    /** Whether the user edited since the last call, so the write just seen counts as the user's. */
    @Synchronized
    fun changedByUser(): Boolean {
        val now = userEdits()
        return (now != seen).also { seen = now }
    }
}

@Singleton
class SharedBackupScheduler @Inject constructor(
    @ApplicationContext private val context: Context,
    private val store: SharedBackupStore,
    private val accountManager: AccountManager,
    private val database: AppDatabase,
    private val autoSave: AutoSaveCoordinator,
    private val autoSaveStore: AutoSaveStore,
    private val settingsSync: SettingsSyncStore,
    private val network: NetworkObserver,
    private val sdkGate: dagger.Lazy<SdkGate>,
    private val signOut: dagger.Lazy<MlSyncSignOut>,
    private val runner: dagger.Lazy<SharedBackupRunner>,
    private val driveStore: dagger.Lazy<MlDriveStore>,
    private val startupWorkGate: eu.akoos.photos.util.StartupWorkGate,
    @AppScope private val appScope: CoroutineScope,
    private val faceEdits: FaceEditCounter,
    private val labels: dagger.Lazy<PhotoLabelRepository>,
    private val albumOrder: dagger.Lazy<AlbumOrderRepository>,
) {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    /** When the first change the user made that no round has picked up yet came, or 0. */
    @Volatile
    private var firstWaitingChangeMs = 0L

    /** When the backup folders were last listed for another device's newer file, or a round was asked for or ended,
     *  or 0. */
    @Volatile
    private var lastCheckMs = 0L

    private val foregroundLoop = ForegroundCheckLoop(
        appScope,
        untilNextMs = { nextCheckInMs(System.currentTimeMillis(), lastCheckMs) },
    ) { checkForNewer() }

    /** Watches the data the shared backup keeps and runs a round now when it is on. Called once, from the main process. */
    fun start() {
        for (watch in watchedTables()) {
            appScope.launch {
                try {
                    database.invalidationTracker.createFlow(*watch.tables, emitInitialState = false)
                        .conflate()
                        .collect {
                            changed(watch.kinds, byUser = watch.userEdits?.changedByUser() == true)
                            // A scan writes in bursts; noting a change every half minute is enough.
                            delay(CHANGE_SAMPLE_MS)
                        }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "change watch stopped: ${e.javaClass.simpleName}")
                }
            }
        }
        appScope.launch {
            try {
                context.settingsDataStore.data
                    .map { prefs -> HIDDEN_KEYS.map { prefs[it] } }
                    .distinctUntilChanged()
                    .drop(1)
                    .collect { changed(listOf(SharedBackupKind.HIDDEN), byUser = true) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "hidden watch stopped: ${e.javaClass.simpleName}")
            }
        }
        appScope.launch {
            try {
                // Only while an account is signed in: a guest has no backup, so nothing is stamped for one. The
                // first pass also stamps the settings already chosen, and one after a sign-out wipe finds none.
                accountManager.getPrimaryUserId().distinctUntilChanged().collectLatest { userId ->
                    if (userId == null) return@collectLatest
                    context.settingsDataStore.data
                        .map { prefs -> SettingsSyncRegistry.watchedKeys.map { prefs[it] } }
                        .distinctUntilChanged()
                        .collect { if (settingsSync.stampChanges()) changed(listOf(SharedBackupKind.SETTINGS), byUser = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "settings watch stopped: ${e.javaClass.simpleName}")
            }
        }
        // The round at start reads the folders, so the app coming to the foreground right after lists nothing more.
        lastCheckMs = System.currentTimeMillis()
        appScope.launch {
            startupWorkGate.awaitRelease()
            runCatching { syncNow() }
        }
        watchForeground()
        // The same account signing back in finds its automatic backup on again; the sign-out wiped the switch, as it
        // wipes every account-tied setting, so another account on this device never inherits it.
        appScope.launch {
            try {
                // Distinct before the nulls go, so the same account signing back in after a sign-out counts again.
                accountManager.getPrimaryUserId().distinctUntilChanged().filterNotNull().collect { userId ->
                    foldOlderAutoSaves()
                    val remembered = store.rememberedOn(userId.id)
                    val on = store.isEnabled()
                    SyncDiagnostics.log("shared backup: account signed in, on=$on remembered=$remembered")
                    if (!on && remembered) setEnabled(true)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "account watch stopped: ${e.javaClass.simpleName}")
            }
        }
    }

    /**
     * Folds the older per-kind automatic saves (face and search data, labels) into the automatic backup, once: one
     * on turns the automatic backup on, and both go off, so two automatic saves never run side by side.
     */
    private suspend fun foldOlderAutoSaves() {
        if (context.settingsDataStore.data.first()[SettingsKeys.SHARED_BACKUP_AUTOSAVE_FOLDED] == true) return
        val anyOn = AutoSaveKind.entries.any { autoSaveStore.read(it).enabled }
        val now = System.currentTimeMillis()
        for (kind in AutoSaveKind.entries) autoSaveStore.setEnabled(kind, false, now)
        context.settingsDataStore.edit { it[SettingsKeys.SHARED_BACKUP_AUTOSAVE_FOLDED] = true }
        if (anyOn && !store.isEnabled()) setEnabled(true)
    }

    /**
     * Turns the shared backup on, with a round at once, or off, dropping the planned checks and handing the Drive
     * copies back to the automatic saves the user had switched on.
     */
    suspend fun setEnabled(enabled: Boolean) {
        store.setEnabled(enabled, System.currentTimeMillis())
        accountManager.getPrimaryUserId().first()?.let { store.remember(it.id, enabled) }
        if (enabled) {
            syncNow(userAsked = true)
        } else {
            cancel()
            for (kind in AutoSaveKind.entries) runCatching { autoSave.reschedule(kind) }
        }
    }

    /**
     * Runs a round as soon as a connection allows, while the shared backup is on and an account is signed in. One the
     * user asked for ([userAsked]) takes any connection and the place of an automatic round still waiting for an
     * unmetered one; an automatic round keeps to an unmetered connection when backups do.
     */
    suspend fun syncNow(userAsked: Boolean = false) {
        if (!store.isEnabled()) return
        val userId = accountManager.getPrimaryUserId().first() ?: return
        enqueueRound(userId, userAsked, expedited = false)
    }

    private suspend fun enqueueRound(userId: UserId, userAsked: Boolean, expedited: Boolean) {
        val anyNetwork = userAsked || anyNetworkAllowed()
        val replaceWaiting = userAsked && withContext(Dispatchers.IO) { automaticRoundWaiting() }
        val running = withContext(Dispatchers.IO) { mlSyncJob(WorkInfo.State.RUNNING) }
        MlSyncWorker.enqueueRound(context, userId, anyNetwork, replaceWaiting, expedited = expedited)
        roundAsked(running)
    }

    /**
     * What every round asked for resets, whichever trigger asked: the next look at the backup folders waits from now,
     * and the change still waiting and its planned check after the change go, since the round queued takes it in. Not
     * while a round already runs ([running]): it may have read before the change, so the change keeps its check.
     */
    private fun roundAsked(running: Boolean) {
        lastCheckMs = System.currentTimeMillis()
        if (running) return
        firstWaitingChangeMs = 0L
        workManager.cancelUniqueWork(SOON_WORK)
    }

    /** Whether an automatic round may take any connection, not only an unmetered one. */
    private suspend fun anyNetworkAllowed(): Boolean =
        context.settingsDataStore.data.first()[SettingsKeys.SYNC_WIFI_ONLY] == false

    /** Lists the backup folders on coming back to the app and every [CHECK_EVERY_MS] while it stays in the foreground,
     *  and sends a change still waiting as it is left. Registered on the main thread, from [start]. */
    private fun watchForeground() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    foregroundLoop.foreground()
                }

                override fun onStop(owner: LifecycleOwner) {
                    foregroundLoop.background()
                    appScope.launch { appLeft() }
                }
            },
        )
    }

    /**
     * As the app leaves the foreground: a change the user made that still waits for its round goes out now, as
     * expedited work, instead of after the rest of its [SAVE_AFTER_MS]. Not while a failed round's wait runs.
     */
    internal suspend fun appLeft() {
        try {
            flushIfWaiting("app left")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "waiting change not sent: ${e.javaClass.simpleName}")
        }
    }

    /**
     * The user's pull to refresh, in the background so the list's own refresh never waits for it: a change still
     * waiting goes out now as on leaving the app, otherwise the backup folders are listed as on coming back to it.
     * When that listing finds nothing new, the next round and the next look are planned as after a round ending now.
     * The throttles and the one-round-at-a-time rule of the foreground check hold, so repeated pulls start nothing
     * more while a round is queued or running. Nothing for a guest or with the backup off.
     */
    fun refresh() {
        appScope.launch { refreshNow() }
    }

    internal suspend fun refreshNow() {
        try {
            if (flushIfWaiting("refresh")) return
            if (checkForNewer() != CheckOutcome.NOTHING_NEW) return
            scheduleNext()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "refresh failed: ${e.javaClass.simpleName}")
        }
    }

    /** Sends a change the user made that still waits for its round, as expedited work; whether it did. */
    private suspend fun flushIfWaiting(reason: String): Boolean {
        val status = store.status.first()
        if (!status.enabled) return false
        if (!flushOnBackground(firstWaitingChangeMs, status.lastFailed, status.lastAtMs, System.currentTimeMillis())) return false
        val userId = accountManager.getPrimaryUserId().first() ?: return false
        if (signOut.get().isSigningOut(userId)) return false
        enqueueRound(userId, userAsked = false, expedited = true)
        Log.i(TAG, "$reason with a change waiting: round now")
        SyncDiagnostics.log("shared backup: $reason with a change waiting, round now")
        return true
    }

    /**
     * Lists the backup folders, one listing per folder and no download, and runs a round when another device's file
     * there is new since the last round that went through saw them ([newerFiles]). At most once per
     * [CHECK_AT_MOST_EVERY_MS]; nothing when the backup is off, for a guest, while signed out or signing out, offline
     * or on a connection the round may not use, after a failed round (its next one is planned already), or while
     * another Drive job runs.
     */
    internal suspend fun checkForNewer(): CheckOutcome {
        val now = System.currentTimeMillis()
        if (checkTooSoon(now, lastCheckMs)) return CheckOutcome.SKIPPED
        val userId = accountManager.getPrimaryUserId().first()
        val status = store.status.first()
        val conditions = CheckConditions(
            enabled = status.enabled,
            signedIn = userId != null,
            signingOut = userId != null && signOut.get().isSigningOut(userId),
            online = network.isOnline.value,
            networkAllowed = network.isUnmetered.value || anyNetworkAllowed(),
            lastFailed = status.lastFailed,
        )
        if (userId == null || !checkAllowed(conditions) || !sdkGate.get().isCapable) return CheckOutcome.SKIPPED
        val roundQueued = withContext(Dispatchers.IO) { mlSyncJob(WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING) }
        if (roundQueued) return CheckOutcome.SKIPPED
        if (!DriveJobLock.mutex.tryLock()) return CheckOutcome.SKIPPED
        lastCheckMs = now
        val newer = try {
            val listing = runner.get().list(userId) ?: return CheckOutcome.SKIPPED
            newerFiles(listing, driveStore.get().deviceId(), store.ownCopyTaken(), store.seen())
        } finally {
            DriveJobLock.mutex.unlock()
        }
        if (newer.isEmpty()) {
            Log.i(TAG, "check: nothing new")
            return CheckOutcome.NOTHING_NEW
        }
        val where = newer.keys.joinToString(",") { it.name.lowercase() }
        Log.i(TAG, "check: another device wrote $where, round now")
        SyncDiagnostics.log("shared backup check: another device wrote $where, round now")
        // Asked for in full: the round takes in only the copies newer than the ones taken in last and writes only
        // what changed here, so the kinds with nothing new cost a listing each.
        if (!store.isEnabled()) return CheckOutcome.SKIPPED
        enqueueRound(userId, userAsked = false, expedited = false)
        return CheckOutcome.ROUND
    }

    /** Whether an ML sync job is in one of [states]. */
    private fun mlSyncJob(vararg states: WorkInfo.State): Boolean = runCatching {
        workManager.getWorkInfosForUniqueWork(MlSyncWorker.UNIQUE_WORK_NAME).get().any { it.state in states }
    }.getOrDefault(false)

    /** The user's "Back up now": reads what the other devices saved, then writes every copy of this device's. */
    suspend fun saveNow() = manualRound(RoundMode.SAVE_NOW)

    /** The user's "Load from Drive": takes in every other device's newest copies again, and writes nothing. */
    suspend fun loadNow() = manualRound(RoundMode.LOAD_NOW)

    /** A round the user asked for from the card, on any connection, whether the automatic backup is on or not. */
    private suspend fun manualRound(mode: RoundMode) {
        val userId = accountManager.getPrimaryUserId().first() ?: return
        val replaceWaiting = withContext(Dispatchers.IO) { automaticRoundWaiting() }
        val running = withContext(Dispatchers.IO) { mlSyncJob(WorkInfo.State.RUNNING) }
        MlSyncWorker.enqueueRound(context, userId, anyNetwork = true, replaceWaiting = replaceWaiting, mode = mode)
        roundAsked(running)
    }

    private fun automaticRoundWaiting(): Boolean = runCatching {
        workManager.getWorkInfosForUniqueWork(MlSyncWorker.UNIQUE_WORK_NAME).get().any {
            it.state == WorkInfo.State.ENQUEUED && MlSyncWorkData.operationTag(MlSyncOperation.ROUND) in it.tags
        }
    }.getOrDefault(false)

    /** The tables behind each kind's copy; a write to one is a change of that kind, the user's or a scan's. */
    private fun watchedTables(): List<WatchedTables> = listOf(
        WatchedTables(listOf(SharedBackupKind.FACES), null, "face", "face_scan"),
        WatchedTables(
            listOf(SharedBackupKind.FACES), UserEditWatch(faceEdits::userMark),
            "person", "not_person", "person_cover", "person_manual_photo",
        ),
        WatchedTables(listOf(SharedBackupKind.SEARCH), null, "image_embedding"),
        WatchedTables(
            listOf(SharedBackupKind.LABELS), UserEditWatch { labels.get().userEdits() },
            "photo_label", "photo_label_name", "photo_label_state", "photo_label_deleted",
        ),
        WatchedTables(
            listOf(SharedBackupKind.ALBUM_ORDER), UserEditWatch { albumOrder.get().userEdits() },
            "album_order_state", "album_photo_order",
        ),
    )

    /** Plans the next round ([nextRoundAfterMs]) and the next folder look ([CHECK_EVERY_MS]), as a round ends. */
    suspend fun scheduleNext() {
        lastCheckMs = System.currentTimeMillis()
        if (!store.isEnabled()) return
        enqueueCheck(NEXT_WORK, nextRoundAfterMs(store.status.first().failedRounds))
    }

    /** Drops every planned check, for a switch turned off or a sign-out. */
    fun cancel() {
        workManager.cancelUniqueWork(SOON_WORK)
        workManager.cancelUniqueWork(NEXT_WORK)
    }

    /**
     * Notes a change of [kinds]. One the user made plans a round [SAVE_AFTER_MS] later; a scan's waits for the
     * half-hourly round, so a scan writing for hours neither keeps moving the user's change nor runs a round of its own.
     */
    internal suspend fun changed(kinds: Collection<SharedBackupKind>, byUser: Boolean) {
        val now = System.currentTimeMillis()
        store.markChanged(kinds, now, byUser)
        if (!byUser || !store.isEnabled()) return
        if (firstWaitingChangeMs == 0L) firstWaitingChangeMs = now
        enqueueCheck(SOON_WORK, soonRoundDelay(now, firstWaitingChangeMs))
    }

    private fun enqueueCheck(name: String, delayMs: Long) {
        val request = OneTimeWorkRequestBuilder<SharedBackupTriggerWorker>()
            .setInitialDelay(delayMs, TimeUnit.MILLISECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniqueWork(name, ExistingWorkPolicy.REPLACE, request)
    }

    companion object {
        private const val TAG = "SharedBackup"

        /** A change waits this long, so a run of edits goes out in one round. */
        const val SAVE_AFTER_MS = 3L * 60_000L

        /** A round runs this often anyway, for what the other devices saved. */
        const val ROUND_EVERY_MS = 30L * 60_000L

        private const val CHANGE_SAMPLE_MS = 30_000L
        /** The planned checks' unique work names: the one after a change, and the next half-hourly one. */
        const val SOON_WORK = "shared_backup_soon"
        const val NEXT_WORK = "shared_backup_next"

        /** A change waits at most this long after the first one no round has picked up, however many follow it. */
        const val SAVE_AT_MOST_AFTER_MS = 10L * 60_000L


        /** The settings behind the hidden list. */
        private val HIDDEN_KEYS = listOf(
            SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS,
            SettingsKeys.HIDDEN_ALBUM_IDS,
            SettingsKeys.HIDDEN_URI_CLOUD_ID_MAP,
            SettingsKeys.HIDDEN_PHOTO_HIDE_TIMES,
            SettingsKeys.HIDDEN_PHOTO_SHOW_TIMES,
            SettingsKeys.HIDDEN_ALBUM_HIDE_TIMES,
            SettingsKeys.HIDDEN_ALBUM_SHOW_TIMES,
        )
    }
}
