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

package eu.akoos.photos.worker

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.datastore.preferences.core.edit
import androidx.hilt.work.HiltWorker
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import android.util.Log
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import me.proton.core.domain.entity.UserId
import me.proton.core.accountmanager.domain.AccountManager
import eu.akoos.photos.R
import eu.akoos.photos.data.notification.NotificationIds
import eu.akoos.photos.data.notification.ensureNotificationChannel
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.preferences.syncEffectivelyEnabled
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.usecase.ReconcileSyncStateUseCase
import eu.akoos.photos.domain.usecase.UploadPendingUseCase
import eu.akoos.photos.domain.usecase.UploadStatus
import eu.akoos.photos.util.NetworkObserver
import java.io.IOException
import java.util.concurrent.TimeUnit

@HiltWorker
class SyncWorker @AssistedInject constructor(
    @Assisted private val context: Context,
    @Assisted params: WorkerParameters,
    private val reconcile: ReconcileSyncStateUseCase,
    private val upload: UploadPendingUseCase,
    private val accountManager: AccountManager,
    private val cloudRepo: DrivePhotoRepository,
    private val networkObserver: NetworkObserver,
) : CoroutineWorker(context, params) {

    /**
     * Live progress numbers used to refresh the foreground notification. Updated by the
     * [UploadPendingUseCase.progress] collector below; read by [buildForegroundInfo] each time
     * we call [setForeground] so the bar reflects the latest done/total.
     */
    @Volatile private var doneCount = 0
    @Volatile private var totalCount = 0
    /** Last (done, total, compress percent) the notification showed, null before the first post. */
    @Volatile private var lastPosted: Triple<Int, Int, Int?>? = null

    override suspend fun doWork(): Result = finalResult(runPass(), triggered = TAG_TRIGGERED in tags)

    private suspend fun runPass(): Result = coroutineScope {
        // Promote to foreground IMMEDIATELY so the run survives the app being swiped from Recents
        // and the OS doesn't kill an upload partway through. The promotion MUST happen in
        // WorkManager's start-of-work grant window: promoting later (only once an upload starts)
        // is denied by the Android 12+ background-foreground-service rules on aggressive OEMs,
        // leaving the worker as a killable background task whose notification vanishes the moment
        // the app is closed. The notification shows "Checking…" until the batch size is known,
        // then upload progress, and is cancelled in `finally` when the run ends — so an idle
        // check only flashes it briefly. The always-on idle "watching" notification is separate
        // (BackgroundSyncService) and stays independently toggleable.
        runCatching {
            setForeground(buildForegroundInfo(doneCount, totalCount))
        }.onFailure { e ->
            Log.w(TAG, "setForeground initial failed: ${e.message}")
            runCatching { NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID) }
        }

        val userId = accountManager.getPrimaryUserId().first()
            ?: return@coroutineScope Result.failure()

        // Collect upload progress in a sibling coroutine. Every event updates the notification
        // counters and re-pushes the ForegroundInfo so the user sees "X uploaded / Y pending"
        // tick forward in near-real-time. Cancelled implicitly when doWork() returns.
        val progressJob: Job = launch {
            upload.progress.collect { evt ->
                if (evt.status == UploadStatus.Idle) {
                    // Idle = batch finished. Mark progress full so the bar reaches 100%, but
                    // don't push a new foreground refresh — doWork is about to exit anyway,
                    // and pushing a stale notification can collide with WorkManager's
                    // auto-dismiss when the worker finishes.
                    doneCount = evt.totalCount
                    totalCount = evt.totalCount
                } else {
                    doneCount = evt.doneIdx
                    totalCount = evt.totalCount
                    // A long transcode would otherwise read as a stuck "3 of 10". Re-posted only when
                    // the shown count or whole percent changes, not on every progress tick.
                    val compressing = if (evt.status == UploadStatus.Compressing) {
                        (evt.compressFraction * 100).toInt().coerceIn(0, 100)
                    } else {
                        null
                    }
                    val shown = Triple(doneCount, totalCount, compressing)
                    if (shown != lastPosted) {
                        runCatching {
                            setForeground(buildForegroundInfo(doneCount, totalCount, compressing))
                            lastPosted = shown
                        }.onFailure { /* swallow: the worker may already be cancelling */ }
                    }
                }
            }
        }

        try {
            // ONE reconcile + upload pass. Multi-stage trailing passes inside one worker run
            // cause 90-second "0 of 0 uploaded" notification loops when there's nothing to do.
            // The OS content-URI trigger fires multiple times during a camera burst, and each fire
            // queues a run through queueTriggeredRun, which coalesces them into one waiting run, so per-worker
            // multi-pass adds complexity without buying anything the OS isn't already giving.
            val pass = runSyncPass(userId, firstPass = true)
            val uploadFailed = pass.failed

            // A batch that failed in a way a retry can fix leaves LAST_SYNC_MS alone, so Settings never shows
            // "synced just now" over a broken backup; files Drive refused stay queued and counted as pending.
            if (syncRunStampsLastSync(uploadFailed, pass.retryWorthwhile)) {
                context.settingsDataStore.edit { it[SettingsKeys.LAST_SYNC_MS] = System.currentTimeMillis() }
            }
            return@coroutineScope when (syncRunVerdict(uploadFailed, pass.retryWorthwhile, runAttemptCount)) {
                SyncRunVerdict.RETRY -> Result.retry()
                SyncRunVerdict.FAILURE -> Result.failure()
                SyncRunVerdict.SUCCESS -> Result.success()
            }
        } catch (e: IOException) {
            Log.w(TAG, "sync IO error — will retry", e)
            return@coroutineScope if (runAttemptCount < 3) Result.retry() else Result.failure()
        } catch (e: Exception) {
            // Cancellation is a normal shutdown path — rethrow so WorkManager records the
            // run as cancelled instead of failed (the latter retries unnecessarily).
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "sync failed", e)
            return@coroutineScope Result.failure()
        } finally {
            progressJob.cancel()
            // WorkManager auto-dismisses the foreground notification when the worker exits,
            // but on some OEMs the sticky ongoing notification lingers — explicitly cancel it
            // so users don't see a stale "X of Y uploaded" after the batch completes.
            runCatching {
                NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID)
            }
            // Make sure a content trigger is armed while backup is effectively on. The trigger
            // worker re-arms itself on every fire, so this only covers a trigger that is missing
            // (or an older build's request that ran this backup) and never replaces a live one.
            runCatching {
                if (syncEffectivelyEnabled(context)) {
                    val wifiOnly = context.settingsDataStore.data.first()[SettingsKeys.SYNC_WIFI_ONLY] != false
                    scheduleContentObserver(context, wifiOnly)
                }
            }
        }
    }

    /**
     * Runs a single reconcile+upload pass. Returns `true` if upload failed (so the caller can
     * track failure across multiple trailing passes), `false` on success or no-op.
     *
     * `firstPass = true` is informational only — both first and trailing calls do the same
     * refresh + reconcile + upload sequence. The trailing passes are still necessary even when
     * the first pass succeeded, because photos taken between pass 1's reconcile and the end
     * of pass 1's upload (or that had IS_PENDING=1 during pass 1's MediaStore query) won't
     * be in the pending list until pass 2 re-queries.
     */
    /** Outcome of a single sync pass. `attempted = 0` means reconcile saw no pending items —
     *  trailing passes can skip in that case to avoid the "0 of 0 uploaded" notification loop. */
    private data class PassResult(val failed: Boolean, val attempted: Int, val retryWorthwhile: Boolean = failed)

    private suspend fun runSyncPass(userId: UserId, firstPass: Boolean): PassResult {
        try {
            // Wi-Fi-only covers the background cloud refresh, not just the upload below. The listing
            // walk (and its short-cooldown full-refresh fallback when the listing is incomplete) is the
            // largest background data cost, so on mobile with Wi-Fi-only on it is skipped, mirroring the
            // upload guard in UploadPendingUseCase. Reconcile still runs (it works off the local DB) and
            // the upload self-skips. The foreground refresh (pull-to-refresh / opening the app) is a
            // separate call and stays unaffected, so a manual open still updates on mobile.
            val wifiOnly = context.settingsDataStore.data.first()[SettingsKeys.SYNC_WIFI_ONLY] != false
            if (!wifiOnly || networkObserver.currentlyOnWifi()) {
                // Refresh cloud state first so deleted-cloud photos are removed from DB before reconcile.
                cloudRepo.refreshCloudPhotosIncremental(userId)
                // Started, never awaited: the map's GPS walk runs on its own scope behind the health gate.
                cloudRepo.startCloudGpsBackfill(userId, respectHealthGate = true)
            }
            reconcile(userId).collect {}
            // Upload errors must NOT silently disappear — swallowing them gives a "success"
            // verdict even when nothing was uploaded, leaving a stale "last sync time" with no
            // indication the backup is broken.
            var uploadFailed = false
            var retryWorthwhile = false
            var attempted = 0
            try {
                val uploadResult = upload(userId)
                attempted = uploadResult.attempted
                // Stale-success guard: UploadPendingUseCase catches per-item exceptions and
                // keeps looping, so an "all N items threw" run reaches us with no exception.
                if (uploadResult.allFailed) {
                    Log.w(TAG, "upload tried ${uploadResult.attempted} items, 0 succeeded")
                    uploadFailed = true
                    retryWorthwhile = uploadResult.retryWorthwhile
                }
            } catch (e: IOException) {
                Log.w(TAG, "upload IO error — will retry", e)
                uploadFailed = true
                retryWorthwhile = true
            } catch (e: Exception) {
                // CancellationException must propagate so structured concurrency cancels the
                // surrounding coroutineScope correctly; downgrading it to "upload failed"
                // would swallow the cancel and keep the worker running past its budget.
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "upload failed — sync verdict downgraded", e)
                uploadFailed = true
                retryWorthwhile = true
            }
            return PassResult(uploadFailed, attempted, retryWorthwhile)
        } catch (e: IOException) {
            // Re-throw on first pass so the outer catch handles retries; on trailing passes,
            // a transient network blip shouldn't abort the whole worker — log and move on.
            if (firstPass) throw e
            Log.w(TAG, "trailing pass IO error — continuing", e)
            return PassResult(failed = true, attempted = 0)
        }
    }

    /**
     * Required override for CoroutineWorker.setForeground / expedited work. WorkManager calls
     * this BEFORE doWork when promoting an expedited request. We forward to [buildForegroundInfo]
     * with zeroes — the real progress numbers get pushed via setForeground inside doWork.
     */
    override suspend fun getForegroundInfo(): ForegroundInfo = buildForegroundInfo(0, 0)

    /**
     * Builds a ForegroundInfo with the photo-backup notification at the current progress.
     * Idempotently registers the channel on Android 8+ via [ensureChannel].
     */
    private fun buildForegroundInfo(done: Int, total: Int, compressPercent: Int? = null): ForegroundInfo {
        ensureChannel(context)

        // Route the notification's "Stop" to a COOPERATIVE stop, not a WorkManager cancel of this
        // worker. WorkManager-cancelling would cancel the upload coroutine mid-encrypt and crash the
        // process on the in-flight native PGP call; the broadcast instead flips the use case's stop
        // flag so the in-transit photo finishes and only the queued items are prevented from starting.
        val stopBroadcast = Intent(context, StopUploadReceiver::class.java).apply {
            action = StopUploadReceiver.ACTION_STOP_UPLOAD
        }
        val cancelIntent = PendingIntent.getBroadcast(
            context,
            0,
            stopBroadcast,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        // total <= 0 means either the batch size isn't known yet (worker just started, reconcile
        // hasn't run) or there is genuinely nothing to upload. Title it "Checking…" rather than
        // "Backing up photos" so a plain cloud-listing refresh with no upload work does not read to
        // the user as an active backup; the "0 of 0" body is dropped for the same reason.
        val checking = total <= 0
        val title = if (checking) {
            context.getString(R.string.sync_worker_notification_checking)
        } else {
            context.getString(R.string.sync_worker_notification_title)
        }
        val content = when {
            checking -> ""
            compressPercent != null -> context.getString(R.string.sync_worker_notification_compressing, compressPercent)
            else -> context.getString(R.string.sync_worker_notification_progress, done, total)
        }
        val cancelLabel = context.getString(R.string.sync_worker_notification_cancel)

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(content)
            // Indeterminate when no batch is in flight yet (total == 0); determinate progress
            // bar once we know the size. coerceAtLeast(1) avoids divide-by-zero in the M3 bar.
            .setProgress(total.coerceAtLeast(1), done.coerceAtMost(total), total <= 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            // DEFAULT (not LOW) matches the channel importance so the heads-up shows once
            // on the first emit, then setOnlyAlertOnce keeps the per-file progress quiet.
            .setPriority(NotificationCompat.PRIORITY_DEFAULT)
            .setCategory(NotificationCompat.CATEGORY_PROGRESS)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                cancelLabel,
                cancelIntent,
            )
            .build()

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(NOTIFICATION_ID, notification)
        }
    }

    companion object {
        const val TAG = "sync_worker"
        const val NAME_ONESHOT = "sync_worker_oneshot"
        const val TAG_ONESHOT = "sync_oneshot"
        const val CHANNEL_ID = "sync_worker"
        const val NOTIFICATION_ID = NotificationIds.SYNC_WORKER

        /** WorkManager's hard floor — periodic work cannot fire faster than this. */
        const val MIN_INTERVAL_MINUTES = 15L

        /**
         * Lazily creates the photo-backup notification channel. Idempotent. Pre-Oreo devices
         * have no channel concept so this returns immediately. Distinct from AlbumDownloadWorker's
         * channel so the user can mute one without affecting the other.
         */
        fun ensureChannel(context: Context) {
            // IMPORTANCE_LOW keeps the upload notification visible in the status bar but
            // suppresses the heads-up popup banner, so background sync stays present-but-quiet
            // instead of interrupting on every automatic upload. A user who wants the louder
            // behaviour can flip it in system Settings → App notifications, the canonical
            // Android pattern.
            ensureNotificationChannel(
                context,
                id = CHANNEL_ID,
                name = context.getString(R.string.sync_worker_channel_name),
                description = context.getString(R.string.sync_worker_channel_desc),
                importance = NotificationManager.IMPORTANCE_LOW,
                silent = true,
            )
        }

        fun schedule(workManager: WorkManager, wifiOnly: Boolean = true, intervalMinutes: Long = MIN_INTERVAL_MINUTES) {
            // CONNECTED regardless of wifiOnly: WorkManager's UNMETERED constraint would block any
            // metered Wi-Fi (hotspots, some routers). The Wi-Fi-vs-mobile decision is enforced in
            // UploadPendingUseCase via NetworkObserver.currentlyOnWifi(), which allows metered Wi-Fi.
            val networkType = NetworkType.CONNECTED
            val safeInterval = intervalMinutes.coerceAtLeast(MIN_INTERVAL_MINUTES)
            val request = PeriodicWorkRequestBuilder<SyncWorker>(safeInterval, TimeUnit.MINUTES)
                // batteryNotLow gates the periodic sync away from running while the
                // device is in the OS's "low battery" state (~15 %). Aligns with the
                // other periodic workers (FreeUpSpace, CachePrune) which already had
                // it. A user can still trigger a manual Sync now from Settings —
                // that uses runNow() below, which deliberately omits this constraint
                // because the user explicitly asked for it.
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(networkType)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .addTag(TAG)
                .build()
            // UPDATE (not KEEP) is essential when the user toggles the Wi-Fi-only setting:
            // with KEEP, WorkManager ignores the new Constraints because the unique-work
            // entry already exists, and the next periodic fire keeps the old network
            // constraint. That meant a Wi-Fi-only OFF→ON toggle could let one more
            // mobile-data upload slip through. UPDATE replaces the constraints + period
            // while preserving the existing work ID and run history.
            workManager.enqueueUniquePeriodicWork(TAG, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        fun cancel(workManager: WorkManager) = workManager.cancelUniqueWork(TAG)

        /**
         * OS-level MediaStore content-URI trigger via WorkManager. The system itself watches
         * the URIs even when our process is dead and wakes [SyncContentTriggerWorker] within
         * seconds of a MediaStore change; that worker only queues a backup run ([queueTriggeredRun]) and
         * arms the next trigger. The backup itself is never the trigger request, so arming the
         * trigger again (on every activity start, settings change or finished run) can never
         * cancel an upload in progress.
         */
        suspend fun scheduleContentObserver(context: Context, wifiOnly: Boolean = true) =
            armContentTrigger(context, selfRearm = false)

        /**
         * Enqueues the content trigger under [NAME_CONTENT_OBSERVER] with the policy
         * [contentTriggerPolicy] picks from what is armed now. [selfRearm] is the trigger worker
         * arming its successor, the one caller allowed to replace a running request (itself).
         */
        internal suspend fun armContentTrigger(context: Context, selfRearm: Boolean) {
            val workManager = WorkManager.getInstance(context)
            val policy = if (selfRearm) {
                ExistingWorkPolicy.REPLACE
            } else {
                // A state that cannot be read keeps whatever is armed: KEEP still enqueues when
                // nothing is, and never stops a running request.
                runCatching {
                    val armed = workManager.getWorkInfosForUniqueWorkFlow(NAME_CONTENT_OBSERVER).first()
                        .map { ArmedTrigger(it.state, TAG_CONTENT_TRIGGER in it.tags) }
                    contentTriggerPolicy(armed)
                }.getOrDefault(ExistingWorkPolicy.KEEP)
            }
            // The system's own delays are 10 s after the last change and at most 2 min after the first, so a
            // device that keeps writing media (a long burst, another app saving files) held a new photo back
            // for up to 2 min. These bound it to a minute; a fire mid-burst only queues a run behind the one going.
            val constraints = Constraints.Builder()
                .addContentUriTrigger(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, true)
                .addContentUriTrigger(android.provider.MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)
                .setTriggerContentUpdateDelay(java.time.Duration.ofMillis(CONTENT_TRIGGER_UPDATE_DELAY_MS))
                .setTriggerContentMaxDelay(java.time.Duration.ofMillis(CONTENT_TRIGGER_MAX_DELAY_MS))
                .build()
            val request = OneTimeWorkRequestBuilder<SyncContentTriggerWorker>()
                .setConstraints(constraints)
                .addTag(TAG_CONTENT_OBSERVER)
                .addTag(TAG_CONTENT_TRIGGER)
                .build()
            workManager.enqueueUniqueWork(NAME_CONTENT_OBSERVER, policy, request)
        }

        /** One request under [NAME_CONTENT_OBSERVER]: its state, and whether it is a [SyncContentTriggerWorker]. */
        internal data class ArmedTrigger(val state: WorkInfo.State, val isTriggerWorker: Boolean)

        /**
         * How to arm the content trigger over what is already under its name.
         *  - A trigger worker that is waiting or running stays (KEEP); a running one arms its own successor.
         *  - A request from an older build ran the whole backup as the trigger. A waiting one is
         *    replaced. A running one is a backup in progress, so the new trigger is queued after it
         *    (APPEND_OR_REPLACE) instead of stopping it.
         *  - Nothing unfinished: a fresh trigger (REPLACE, which only drops finished entries).
         */
        internal fun contentTriggerPolicy(armed: List<ArmedTrigger>): ExistingWorkPolicy {
            val open = armed.filterNot { it.state.isFinished }
            if (open.any { it.isTriggerWorker }) return ExistingWorkPolicy.KEEP
            if (open.any { it.state == WorkInfo.State.RUNNING }) return ExistingWorkPolicy.APPEND_OR_REPLACE
            return ExistingWorkPolicy.REPLACE
        }

        /** How long the content trigger waits for MediaStore to go quiet before it fires. */
        internal const val CONTENT_TRIGGER_UPDATE_DELAY_MS = 5_000L
        /** The longest the content trigger waits after the first change, however busy MediaStore stays. */
        internal const val CONTENT_TRIGGER_MAX_DELAY_MS = 60_000L

        /** The backup runs a new or changed device file asks for, kept apart from [NAME_ONESHOT]. */
        const val NAME_TRIGGERED = "sync_worker_triggered"
        /** Marks a run queued by [queueTriggeredRun]. */
        const val TAG_TRIGGERED = "sync_triggered"
        /** Retry pause of a triggered run, growing by this much per attempt, so a run held in its
         *  backoff (which a new trigger waits for) starts again within half a minute. */
        internal const val TRIGGERED_BACKOFF_SECONDS = 10L

        /**
         * Queues the backup run a new or changed device file asks for: the MediaStore content trigger
         * ([SyncContentTriggerWorker]) and the in-app MediaStore observers. It has no battery condition, so
         * a new capture is backed up promptly, and its own unique name, so it never waits behind a
         * [NAME_ONESHOT] run that is held for a battery that is not low. Two runs going at once never
         * upload the same file: every upload pass holds [UploadPendingUseCase]'s lock and reconcile
         * shares one pass per account.
         */
        suspend fun queueTriggeredRun(context: Context) {
            ensureChannel(context)
            val workManager = WorkManager.getInstance(context)
            // A state that cannot be read takes APPEND_OR_REPLACE, which never stops a running run either.
            val policy = runCatching {
                val queued = workManager.getWorkInfosForUniqueWorkFlow(NAME_TRIGGERED).first().map { it.state }
                triggeredRunPolicy(queued)
            }.getOrDefault(ExistingWorkPolicy.APPEND_OR_REPLACE)
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.LINEAR, TRIGGERED_BACKOFF_SECONDS, TimeUnit.SECONDS)
                .addTag(TAG_TRIGGERED)
                .build()
            // Awaited, so the trigger worker arms its successor (which stops it) only once the run is queued.
            workManager.enqueueUniqueWork(NAME_TRIGGERED, policy, request).await()
        }

        /**
         * How to queue a triggered run over the states under [NAME_TRIGGERED]. Only KEEP and
         * APPEND_OR_REPLACE, so a run that started a moment ago, after the states were read, is never
         * stopped: KEEP leaves the queue alone, and APPEND_OR_REPLACE only drops the queue when its last
         * run failed or was cancelled, and a run behind a running one is never either of those.
         *  - A run waiting to start (behind a running one, for the network, or in its short retry
         *    pause): KEEP. It reads the device afresh when it starts, so it already covers the new file,
         *    and a burst of fires queues no more runs.
         *  - Otherwise: APPEND_OR_REPLACE. A run going gets one queued after it; with nothing open, or
         *    after a failed or cancelled run, the new run starts on its own.
         */
        internal fun triggeredRunPolicy(states: List<WorkInfo.State>): ExistingWorkPolicy {
            val open = states.filterNot { it.isFinished }
            return if (open.any { it != WorkInfo.State.RUNNING }) ExistingWorkPolicy.KEEP
            else ExistingWorkPolicy.APPEND_OR_REPLACE
        }

        /**
         * What a run ends with. A run queued behind a triggered run is failed with it by WorkManager, so a
         * triggered run never ends failed: its failure is still left out of the last-sync time, the
         * retries it had are unchanged, and the periodic run picks the files up again.
         */
        internal fun finalResult(
            result: androidx.work.ListenableWorker.Result,
            triggered: Boolean,
        ): androidx.work.ListenableWorker.Result =
            if (triggered && result == androidx.work.ListenableWorker.Result.failure()) {
                androidx.work.ListenableWorker.Result.success()
            } else {
                result
            }

        const val NAME_CONTENT_OBSERVER = "sync_worker_content_observer"
        const val TAG_CONTENT_OBSERVER = "sync_content_observer"
        /** Marks a content trigger that is a [SyncContentTriggerWorker], not an older build's full backup run. */
        const val TAG_CONTENT_TRIGGER = "sync_content_trigger"

        /**
         * Immediately enqueue a OneTime sync run so the user doesn't have to wait for the next
         * periodic fire (which can be up to 15 min away). The OneTime work uses the same
         * Wi-Fi-only constraint as periodic, then runs as a foreground service so the user
         * sees a notification while it works.
         *
         * Uniqueness ([NAME_ONESHOT]) + [ExistingWorkPolicy.APPEND_OR_REPLACE] means:
         *   - If no worker is running for [NAME_ONESHOT], the request runs immediately.
         *   - If one IS running, this request is APPENDED to run after the current one
         *     finishes. This is the key fix for camera bursts: photo #1 fires the observer,
         *     SyncWorker starts uploading. While it's mid-upload, photos #2, #3, #4 arrive.
         *     With the previous KEEP policy those kicks were silently dropped, and reconcile
         *     never re-queried MediaStore — the unfinished photos would sit until the next
         *     periodic fire OR the next foreground enter. APPEND_OR_REPLACE guarantees a
         *     second pass picks them up.
         *   - APPEND_OR_REPLACE (instead of plain APPEND) means we only ever queue ONE
         *     follow-up — a burst of 20 kicks doesn't queue 20 workers, it queues 1 that
         *     handles whatever pending state the burst left in MediaStore.
         */
        /**
         * Enqueue a one-shot sync run. The default [allowLowBattery] = false matches the
         * periodic schedule: don't drain the device when the OS already flagged battery
         * pressure. Pass `true` ONLY when the user explicitly triggered the run (Settings
         * → Sync now), where deferring to a higher battery state would feel broken.
         */
        fun runNow(context: Context, wifiOnly: Boolean = true, allowLowBattery: Boolean = false) {
            ensureChannel(context)
            // CONNECTED for both modes; the metered-Wi-Fi-aware Wi-Fi-only gate lives in
            // UploadPendingUseCase (see schedule()). wifiOnly stays in the signature for callers.
            val networkType = NetworkType.CONNECTED
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(networkType)
                .apply { if (!allowLowBattery) setRequiresBatteryNotLow(true) }
                .build()
            val request = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .addTag(TAG_ONESHOT)
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(
                NAME_ONESHOT,
                ExistingWorkPolicy.APPEND_OR_REPLACE,
                request,
            )
        }

        /**
         * Single arming/teardown point for ALL background auto-sync triggers. Gates on
         * [syncEffectivelyEnabled] so the periodic worker, the content-URI trigger and the opt-in
         * keep-alive service are armed ONLY when backup will actually upload — auto-sync ON with no
         * folder selected leaves nothing to do, so waking + flashing the "Checking…" notification is
         * pure battery drain. Tearing down the same set when sync goes idle (e.g. the last folder is
         * deselected) means the triggers stop the same session instead of lingering until restart.
         *
         * Does NOT touch the forced-upload path ([NAME_ONESHOT] / inline upload from a queued
         * album-add or an explicit "back up now"): those legitimately bypass the folder gate and are
         * never routed through here.
         */
        suspend fun reconcileBackgroundWork(context: Context) {
            val workManager = WorkManager.getInstance(context)
            val enabled = syncEffectivelyEnabled(context)
            val prefs = context.settingsDataStore.data.first()
            val wifiOnly = prefs[SettingsKeys.SYNC_WIFI_ONLY] != false
            val notifyBackupStatus = prefs[SettingsKeys.NOTIFY_BACKUP_STATUS] == true
            if (enabled) {
                schedule(workManager, wifiOnly, MIN_INTERVAL_MINUTES)
                scheduleContentObserver(context, wifiOnly)
                // The keep-alive foreground service stays opt-in: only start it when its
                // notification has been turned on (it cannot be foreground without one).
                if (notifyBackupStatus) {
                    eu.akoos.photos.service.BackgroundSyncService.start(context)
                }
            } else {
                cancel(workManager)
                workManager.cancelUniqueWork(NAME_CONTENT_OBSERVER)
                eu.akoos.photos.service.BackgroundSyncService.stop(context)
            }
        }
    }
}

/** What a sync run reports to WorkManager, decided by [syncRunVerdict]. */
internal enum class SyncRunVerdict { SUCCESS, RETRY, FAILURE }

/**
 * A run whose upload did not fail succeeds. A failed one is retried, at most three runs in all, only when
 * a retry can help ([retryWorthwhile]): a batch whose every failure was Drive refusing the file meets the
 * same refusal minutes later, so it ends the run instead of feeding WorkManager's backoff loop.
 */
internal fun syncRunVerdict(uploadFailed: Boolean, retryWorthwhile: Boolean, runAttemptCount: Int): SyncRunVerdict =
    when {
        !uploadFailed -> SyncRunVerdict.SUCCESS
        retryWorthwhile && runAttemptCount < 3 -> SyncRunVerdict.RETRY
        else -> SyncRunVerdict.FAILURE
    }

/** Whether a sync run records the last sync time: unless its upload failed in a way a retry can fix. */
internal fun syncRunStampsLastSync(uploadFailed: Boolean, retryWorthwhile: Boolean): Boolean =
    !uploadFailed || !retryWorthwhile
