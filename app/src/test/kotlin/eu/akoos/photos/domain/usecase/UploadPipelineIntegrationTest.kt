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

package eu.akoos.photos.domain.usecase

import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoPairingRow
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.dao.UploadAlbumTargetDao
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.repository.SyncStateRepositoryImpl
import eu.akoos.photos.data.repository.drive.CloudTrashOutcome
import eu.akoos.photos.data.repository.drive.UploadPhase
import eu.akoos.photos.data.repository.drive.UploadXAttrMetadata
import eu.akoos.photos.data.transfer.TransferCenter
import eu.akoos.photos.data.upload.UploadCompressionStep
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.AlbumChild
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.CloudTrashItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.PendingInvitation
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.ShareInvitation
import eu.akoos.photos.domain.entity.ShareMember
import eu.akoos.photos.domain.entity.SharedPhoto
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DeviceMediaScan
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.util.AlbumListEventBus
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.WorkManagerTestSetup
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * End-to-end state-machine test for the upload pipeline. It runs the REAL upload use-cases
 * ([UploadPendingUseCase], [ReconcileSyncStateUseCase], [ForceUploadLocalUrisUseCase]) against a
 * REAL in-memory [AppDatabase] (so [SyncStateDao] + [UploadAlbumTargetDao] behave exactly as in
 * production) plus in-memory FAKE cloud + local repos. No device, no network, no Proton account.
 *
 * The scenarios pin the sync_state transitions that were recently buggy: a cancelled or
 * cloud-deleted upload must NOT loop back and re-upload, an album-add must not lose its membership
 * on a transient failure, and an out-of-scope AUTO_FOLDER row is de-queued while an explicit MANUAL
 * row survives. Each test asserts BOTH the persisted DB rows and the fake-cloud contents.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class UploadPipelineIntegrationTest {

    private lateinit var db: AppDatabase
    private lateinit var syncDao: SyncStateDao
    private lateinit var targetDao: UploadAlbumTargetDao
    private lateinit var syncRepo: SyncStateRepositoryImpl
    private lateinit var cloud: FakeDrivePhotoRepository
    private lateinit var local: FakeLocalMediaRepository
    private lateinit var networkObserver: NetworkObserver
    private lateinit var albumEvents: AlbumListEventBus
    private lateinit var context: Context

    private lateinit var uploadUseCase: UploadPendingUseCase
    private lateinit var staleClaims: StaleUploadClaims
    private lateinit var reconcileUseCase: ReconcileSyncStateUseCase
    private lateinit var forceUploadUseCase: ForceUploadLocalUrisUseCase

    private val userId = UserId("test-user")
    private val volumeId = "vol1"

    // A real, unconfined app-scope for the use-cases' @AppScope launches (requestStop's de-queue,
    // the NonCancellable SYNCED write). Unconfined so those launches run inline under runTest.
    private val appScope = CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> })

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // The force-upload path hands the run to the sync job, so WorkManager has to be there.
        eu.akoos.photos.util.WorkManagerTestSetup.initialize(context)

        // WorkManager is initialised so ForceUploadLocalUrisUseCase.run()'s trailing
        // SyncWorker.runNow(context) can enqueue without throwing. A synchronous executor keeps it
        // deterministic; the enqueued worker carries a CONNECTED network constraint that is never
        // satisfied in this JVM, so its body never runs and cannot perturb the DB we assert on.
        WorkManagerTestSetup.initialize(context)

        // Start each test from an empty settings DataStore so gate keys never leak in from a
        // prior test (the delegate caches one instance per file name across the JVM).
        runCatching {
            kotlinx.coroutines.runBlocking { context.settingsDataStore.edit { it.clear() } }
        }

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        syncDao = db.syncStateDao()
        targetDao = db.uploadAlbumTargetDao()
        syncRepo = SyncStateRepositoryImpl(syncDao)
        staleClaims = StaleUploadClaims(syncRepo)

        cloud = FakeDrivePhotoRepository()
        local = FakeLocalMediaRepository()

        networkObserver = mockk(relaxed = true)
        coEvery { networkObserver.currentlyOnWifi() } returns true
        // Relaxed so the album-changed signal a join sends can be counted with verify.
        albumEvents = mockk(relaxed = true)

        uploadUseCase = UploadPendingUseCase(
            syncStateRepo = syncRepo,
            localRepo = local,
            cloudRepo = cloud,
            pendingDeleteNotif = mockk(relaxed = true),
            networkObserver = networkObserver,
            transferCenter = mockk<TransferCenter>(relaxed = true),
            uploadAlbumTargetDao = targetDao,
            pendingMetadataEditDao = db.pendingMetadataEditDao(),
            photoLocationDao = db.photoLocationDao(),
            structuralStripper = UploadStructuralStripper(context),
            compressionStep = UploadCompressionStep(context, UploadStructuralStripper(context), mockk(relaxed = true)),
            context = context,
            appScope = appScope,
            albumListEvents = albumEvents,
            staleClaims = staleClaims,
        )
        reconcileUseCase = ReconcileSyncStateUseCase(
            local, cloud, syncRepo, fakeCloudListing(), context, appScope, staleClaims = staleClaims,
        )
        forceUploadUseCase = ForceUploadLocalUrisUseCase(context, syncRepo, cloud, targetDao)
    }

    @After
    fun tearDown() {
        // Cancel the app-scope BEFORE closing the DB so a still-running @AppScope launch (e.g.
        // requestStop's de-queue) cannot resume against a closed database and throw an uncaught
        // exception that the runner then attributes to the next test.
        appScope.cancel()
        db.close()
        // Wipe the per-app DataStore so seeded gate keys never leak between tests (the
        // `by preferencesDataStore` instance is a process-wide singleton keyed by name).
        runCatching {
            kotlinx.coroutines.runBlocking { context.settingsDataStore.edit { it.clear() } }
        }
    }

    // ── DataStore gate seeding ──────────────────────────────────────────────────────
    //
    // The bulk (AUTO_FOLDER) upload path is guarded by several DataStore keys. Seed them so a
    // folder-selected backup is allowed to drain. MANUAL / ALBUM_ADD rows bypass these gates via the
    // explicit-action path, so those scenarios need far less seeding.
    private suspend fun seedBulkUploadGates(folder: String = "Camera") {
        context.settingsDataStore.edit { p ->
            p[SettingsKeys.SYNC_WIFI_ONLY] = false
            p[SettingsKeys.BACKUP_EVERYTHING] = false
            p[SettingsKeys.SYNC_FOLDER_NAMES] = setOf(folder)
            // Listing walked end-to-end at least once + a post-completion reconcile has paired,
            // so the anti-duplicate defer opens for the bulk drain.
            p[SettingsKeys.photoListingEverCompleteKey(userId.id, volumeId)] = true
            p[SettingsKeys.pairingSettledKey(userId.id)] = true
        }
    }

    private fun localItem(
        uri: String,
        bucket: String? = "Camera",
        dateTakenMs: Long = 1_700_000_000_000L,
    ): LocalMediaItem {
        // Give the real content resolver readable bytes for this URI so the upload path's computeSha1
        // resolves a real, non-null content hash and the file uploads. Without registered content,
        // openInputStream returns null, which now (correctly) marks the source unreadable and skips
        // the upload as a hard failure, so the pipeline scenarios need a stream behind each URI.
        registerContent(uri)
        return LocalMediaItem(
            uri = uri,
            dateTaken = dateTakenMs,
            displayName = uri.substringAfterLast('/') + ".jpg",
            mimeType = "image/jpeg",
            sizeBytes = 1024L,
            bucketName = bucket,
            width = 100,
            height = 100,
        )
    }

    /** Register a small readable byte stream for [uri] on the (real Robolectric) content resolver so
     *  the upload path can hash its content. Each URI is hashed once per scenario. */
    private fun registerContent(uri: String) {
        val resolver = org.robolectric.Shadows.shadowOf(context.contentResolver)
        resolver.registerInputStream(
            android.net.Uri.parse(uri),
            java.io.ByteArrayInputStream(uri.toByteArray()),
        )
    }

    private suspend fun row(uri: String): SyncState? = syncRepo.getByUri(uri)

    /** The cloud listing reconcile reads, answering from the fake cloud the way the listing table
     *  would: every photo it holds at that moment, newest first. */
    private fun fakeCloudListing(): PhotoListingDao = mockk {
        coEvery { getOwnStreamPairingRows(userId.id) } answers {
            cloud.photos.value.sortedByDescending { it.captureTime }.map {
                PhotoPairingRow(it.linkId, it.contentHash, it.captureTime, it.displayName, it.sizeBytes)
            }
        }
    }

    // ── Delete after backup: the device file is checked again right before it goes ───────────────

    private val unreadable = object : java.io.InputStream() {
        override fun read(): Int = throw java.io.IOException("unreadable")
    }

    /** Serves [uri]'s bytes from [bytes] on every read, so a test can change the file between reads. */
    private fun serveContent(uri: String, bytes: () -> java.io.InputStream) {
        org.robolectric.Shadows.shadowOf(context.contentResolver)
            .registerInputStreamSupplier(android.net.Uri.parse(uri)) { bytes() }
    }

    private fun sha1Of(bytes: ByteArray): String =
        eu.akoos.photos.data.localcrypto.PlainContent.sha1Hex(java.io.ByteArrayInputStream(bytes))

    private fun trashRequestsFor(uri: String) =
        org.robolectric.Shadows.shadowOf(context.contentResolver).updateStatements.count { it.uri.toString() == uri }

    private suspend fun uploadWithDeleteAfterBackup(uri: String, afterUpload: () -> java.io.InputStream) {
        context.settingsDataStore.edit { it[SettingsKeys.DELETE_LOCAL_AFTER_BACKUP] = true }
        local.add(localItem(uri))
        val original = "original bytes".toByteArray()
        // The file reads as it did for the upload until the Drive copy exists, then as [afterUpload] says.
        serveContent(uri) {
            if (cloud.photos.value.isEmpty()) java.io.ByteArrayInputStream(original) else afterUpload()
        }
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)
        assertEquals("the upload itself lands", 1, cloud.photos.value.size)
    }

    // ── A photo already on Drive under its own name and bytes is linked, not sent again ───────────

    /** A Drive photo another app's backup left for [item], found by its exact name and SHA-1. */
    private fun putOnDriveAlready(item: LocalMediaItem, linkId: String) {
        cloud.add(
            eu.akoos.photos.domain.entity.CloudPhoto(
                linkId = linkId, shareId = "share", volumeId = volumeId, captureTime = item.dateTaken / 1000L,
                displayName = item.displayName, mimeType = item.mimeType, sizeBytes = item.sizeBytes,
                thumbnailUrl = null, revisionId = "rev-$linkId", contentHash = "drive-$linkId",
            ),
        )
        cloud.alreadyOnDrive[item.displayName to sha1Of(item.uri.toByteArray())] = linkId
    }

    @Test
    fun `a photo another app already backed up is linked to its Drive copy instead of uploaded`() = runTest {
        val uri = "content://media/60"
        val item = localItem(uri)
        local.add(item)
        putOnDriveAlready(item, "official-1")

        forceUploadUseCase.forceUpload(userId, listOf(uri))
        val result = uploadUseCase(userId)

        assertTrue("nothing is sent", "UPLOAD" !in cloud.callLog)
        assertEquals("no second Drive copy", 1, cloud.photos.value.size)
        assertEquals("counted like a finished upload", 1, result.successCount)
        assertEquals("the heart and labels follow it", listOf(uri to "official-1"), cloud.carriedToExisting)
        row(uri)!!.let {
            assertEquals(SyncStatus.SYNCED, it.status)
            assertEquals("official-1", it.cloudFileId)
            assertEquals(eu.akoos.photos.domain.entity.LinkBasis.PROVEN, it.linkBasis)
            assertEquals(sha1Of(uri.toByteArray()), it.localHash)
            assertEquals(sha1Of(uri.toByteArray()), it.originalHash)
            assertNotNull(it.backedUpAtMs)
            assertTrue("off the queue", !it.queued)
        }
    }

    @Test
    fun `a same-named Drive photo with other bytes does not stop the upload`() = runTest {
        val uri = "content://media/61"
        val item = localItem(uri)
        local.add(item)
        cloud.alreadyOnDrive[item.displayName to sha1Of("other bytes".toByteArray())] = "other-1"

        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        assertEquals(listOf("UPLOAD"), cloud.callLog)
        assertEquals(cloud.uploadedLinkIds.single(), row(uri)!!.cloudFileId)
    }

    @Test
    fun `a failed already-on-Drive lookup uploads as before`() = runTest {
        val uri = "content://media/62"
        local.add(localItem(uri))
        cloud.findUploadedError = IllegalStateException("lookup failed")

        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        assertEquals(listOf("UPLOAD"), cloud.callLog)
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
    }

    @Test
    fun `a Drive copy another device file is already linked to is not taken`() = runTest {
        val uri = "content://media/63"
        val item = localItem(uri)
        local.add(item)
        putOnDriveAlready(item, "taken-1")
        syncRepo.upsert(
            SyncState(
                localUri = "content://media/elsewhere", cloudFileId = "taken-1", localHash = "", cloudHash = null,
                status = SyncStatus.SYNCED, lastSyncAttemptMs = 0L, lastSyncSuccessMs = 0L, backedUpAtMs = 0L, sizeBytes = 1024L,
            ),
            userId,
        )

        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        assertEquals(listOf("UPLOAD"), cloud.callLog)
        assertEquals(cloud.uploadedLinkIds.single(), row(uri)!!.cloudFileId)
    }

    @Test
    fun `delete after backup removes a device file that still holds the bytes the upload read`() = runTest {
        val uri = "content://media/40"
        uploadWithDeleteAfterBackup(uri) { java.io.ByteArrayInputStream("original bytes".toByteArray()) }

        assertEquals("the device file is sent to the trash", 1, trashRequestsFor(uri))
        // The test resolver has no media provider, so the trash comes back refused and the file waits in the
        // consent queue, exactly as a refused trash on a device does; the row keeps its pairing either way.
        val pending = context.settingsDataStore.data.first()[SettingsKeys.PENDING_DELETE_URIS].orEmpty()
        row(uri)!!.let {
            assertTrue(it.status == SyncStatus.CLOUD_ONLY || uri in pending)
            assertNotNull("not queued to be backed up again", it.cloudFileId)
            assertNotNull(it.backedUpAtMs)
        }
    }

    @Test
    fun `delete after backup keeps a device file edited after the upload read it and queues it again`() = runTest {
        val uri = "content://media/41"
        val edited = "edited bytes".toByteArray()
        uploadWithDeleteAfterBackup(uri) { java.io.ByteArrayInputStream(edited) }

        assertEquals("the edited file is never trashed", 0, trashRequestsFor(uri))
        row(uri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertNull("the pairing to the Drive copy of the old bytes is taken off", it.cloudFileId)
            assertNull(it.backedUpAtMs)
            assertEquals(sha1Of(edited), it.localHash)
            assertNull(it.originalHash)
            assertTrue("queued to be backed up again", it.queued)
            assertEquals(QueueSource.MANUAL, it.queueSource)
        }
        assertEquals("the Drive copy stays", 1, cloud.photos.value.size)
        val pending = context.settingsDataStore.data.first()[SettingsKeys.PENDING_DELETE_URIS].orEmpty()
        assertTrue("not left for the consent dialog either", uri !in pending)
    }

    @Test
    fun `delete after backup keeps a device file it cannot read again with its backup as it is`() = runTest {
        val uri = "content://media/42"
        uploadWithDeleteAfterBackup(uri) { unreadable }

        assertEquals("never trashed", 0, trashRequestsFor(uri))
        row(uri)!!.let {
            assertEquals("still backed up", SyncStatus.SYNCED, it.status)
            assertEquals("the pairing stays", cloud.photos.value.single().linkId, it.cloudFileId)
            assertNotNull("the backup stamp stays", it.backedUpAtMs)
            assertEquals(sha1Of("original bytes".toByteArray()), it.localHash)
            assertEquals("the recorded original stays for free-up", sha1Of("original bytes".toByteArray()), it.originalHash)
            assertEquals("not queued, so no second Drive copy", false, it.queued)
        }
        val pending = context.settingsDataStore.data.first()[SettingsKeys.PENDING_DELETE_URIS].orEmpty()
        assertTrue("not left for the consent dialog either", uri !in pending)
        assertEquals(1, cloud.photos.value.size)
    }

    @Test
    fun `an upload records the device file's own hash and reconcile keeps it`() = runTest {
        val uri = "content://media/43"
        local.add(localItem(uri))
        val bytes = "device bytes".toByteArray()
        serveContent(uri) { java.io.ByteArrayInputStream(bytes) }
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        assertEquals(sha1Of(bytes), row(uri)!!.originalHash)

        reconcileUseCase(userId).collectToEnd()

        row(uri)!!.let {
            assertEquals(SyncStatus.SYNCED, it.status)
            assertEquals("a reconcile pass that keeps the pairing keeps the hash", sha1Of(bytes), it.originalHash)
        }
    }

    // ── Scenario 1: manual upload ───────────────────────────────────────────────────

    @Test
    fun `manual upload backs the file up and marks the row SYNCED with its queue cleared`() = runTest {
        val uri = "content://media/1"
        local.add(localItem(uri))
        // MANUAL bypasses the folder/listing gates, so no bulk seeding is required here.
        forceUploadUseCase.forceUpload(userId, listOf(uri))

        // Queued MANUAL, still LOCAL_ONLY, no cloud copy yet.
        row(uri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertTrue("row should be queued after forceUpload", it.queued)
            assertEquals(QueueSource.MANUAL, it.queueSource)
        }

        uploadUseCase(userId)

        // The fake cloud now holds it, and the row is SYNCED with the returned cloudFileId.
        assertEquals(1, cloud.photos.value.size)
        val cloudId = cloud.photos.value.single().linkId
        row(uri)!!.let {
            assertEquals(SyncStatus.SYNCED, it.status)
            assertEquals(cloudId, it.cloudFileId)
            // RULE 1: a SYNCED row's queue intent is fully cleared.
            assertEquals(false, it.queued)
            assertNull(it.queueSource)
        }
    }

    // ── Scenario 2: the re-upload loop (key regression) ─────────────────────────────

    @Test
    fun `a cloud-deleted photo demotes to LOCAL_ONLY and is NOT re-uploaded`() = runTest {
        // Open the bulk-upload gates but select a DIFFERENT folder than the file lives in. That way
        // the ONLY thing that can stop the final pass from re-uploading is the row's un-queued state,
        // not a wifi / listing / no-folders early-return — so this really pins the re-upload loop.
        seedBulkUploadGates(folder = "OtherFolder")
        val uri = "content://media/2"
        local.add(localItem(uri, bucket = "Camera"))
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        val cloudId = cloud.photos.value.single().linkId
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)

        // Simulate the cloud copy being deleted elsewhere: drop it from the listing and age the
        // row's success stamp past the 15-min absence grace so reconcile treats the absence as real.
        cloud.removeByLinkId(cloudId)
        val aged = row(uri)!!.copy(
            lastSyncSuccessMs = System.currentTimeMillis() - (16 * 60 * 1000L),
        )
        syncRepo.upsert(aged, userId)

        // Reconcile must demote the orphaned SYNCED row to LOCAL_ONLY and clear its spent intent.
        // The file's folder is not selected, so reconcile does not re-stamp it AUTO_FOLDER.
        reconcileUseCase(userId).collectToEnd()
        row(uri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertNull(it.cloudFileId)
            assertEquals("a demoted deletion must not stay queued", false, it.queued)
            assertEquals(eu.akoos.photos.domain.entity.QueueSource.REMOVED_FROM_DRIVE, it.queueSource)
        }

        // The next upload pass must NOT resurrect it: the row is LOCAL_ONLY but un-queued, and the
        // gates are open, so the un-queued state is the sole reason it stays off the cloud.
        uploadUseCase(userId)
        assertTrue("a deleted-from-cloud photo must not re-upload", cloud.photos.value.isEmpty())
        row(uri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertEquals(false, it.queued)
        }
    }

    @Test
    fun `a photo whose Drive copy went elsewhere is not uploaded again from a folder in the backup`() = runTest {
        // The folder IS selected this time: the folder backup itself would queue the photo again in the
        // same pass that finds its Drive copy gone, unless that pass leaves a photo it marked removed out.
        seedBulkUploadGates(folder = "Camera")
        val uri = "content://media/folder-removed"
        local.add(localItem(uri, bucket = "Camera"))
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        uploadUseCase(userId)

        val cloudId = cloud.photos.value.single().linkId
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)

        cloud.removeByLinkId(cloudId)
        syncRepo.upsert(row(uri)!!.copy(lastSyncSuccessMs = System.currentTimeMillis() - (16 * 60 * 1000L)), userId)

        reconcileUseCase(userId).collectToEnd()
        row(uri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertEquals("a photo removed from Drive must not be queued again", false, it.queued)
            assertEquals(eu.akoos.photos.domain.entity.QueueSource.REMOVED_FROM_DRIVE, it.queueSource)
        }

        // A later pass leaves it alone too: its folder is still selected, the mark is what keeps it off.
        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)
        assertTrue("a photo removed from Drive must not upload again", cloud.photos.value.isEmpty())
        assertEquals(false, row(uri)!!.queued)
    }

    // ── Scenario 3: cancel ──────────────────────────────────────────────────────────

    @Test
    fun `requestStop de-queues not-yet-started manual uploads so they do not run`() = runTest {
        // Gates open so the following pass is not blocked by wifi / listing / no-folders — the only
        // reason the cancelled items stay off the cloud is that requestStop de-queued them.
        seedBulkUploadGates(folder = "Camera")
        val uris = listOf("content://media/c1", "content://media/c2", "content://media/c3")
        uris.forEach { local.add(localItem(it, bucket = "Camera")) }
        forceUploadUseCase.forceUpload(userId, uris)
        uris.forEach { assertEquals(QueueSource.MANUAL, row(it)!!.queueSource) }

        // User taps cancel before the batch runs. requestStop clears the MANUAL queue intent on the
        // app-scope; the clear is a suspend Room query that does NOT complete inline even under
        // Unconfined, so wait for the launched work to land before asserting the de-queued state.
        uploadUseCase.requestStop()
        appScope.coroutineContext.job.children.toList().joinAll()

        uris.forEach {
            row(it)!!.let { r ->
                assertEquals(SyncStatus.LOCAL_ONLY, r.status)
                assertEquals("cancelled manual upload must be de-queued", false, r.queued)
                assertNull(r.queueSource)
            }
        }

        // A following pass finds nothing queued, so nothing uploads.
        uploadUseCase(userId)
        assertTrue("cancelled manual uploads must not reach the cloud", cloud.photos.value.isEmpty())
    }

    // ── Scenario 4: album-add ───────────────────────────────────────────────────────

    @Test
    fun `an album-add uploads the photo, joins the album, and clears the target row`() = runTest {
        val uri = "content://media/a1"
        val albumLinkId = "album-xyz"
        local.add(localItem(uri))

        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        // The target row and the ALBUM_ADD intent are recorded.
        assertEquals(listOf(albumLinkId), targetDao.getTargetsFor(uri))
        assertEquals(QueueSource.ALBUM_ADD, row(uri)!!.queueSource)

        uploadUseCase(userId)

        val cloudId = cloud.photos.value.single().linkId
        // The album now contains the freshly uploaded photo.
        assertEquals(listOf(cloudId), cloud.albumMembers(albumLinkId))
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        // The target row is removed once the add succeeds.
        assertTrue("target must be cleared after a successful add", targetDao.getTargetsFor(uri).isEmpty())
        // The join tells an open album and the album grid to reload.
        verify(exactly = 1) { albumEvents.notifyChanged() }
    }

    // ── Scenario 5: album-add, add fails then retries ───────────────────────────────

    @Test
    fun `a failed album-add keeps the target row so membership is retried and eventually lands`() = runTest {
        val uri = "content://media/a2"
        val albumLinkId = "album-flaky"
        local.add(localItem(uri))

        // The first addPhotosToAlbum call throws; the upload itself still succeeds.
        cloud.failAddPhotosOnce = true
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        uploadUseCase(userId)

        // Photo uploaded + SYNCED, but the album membership did NOT land, so the target survives.
        assertEquals(1, cloud.photos.value.size)
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertTrue("membership must not be lost on a transient add failure", cloud.albumMembers(albumLinkId).isEmpty())
        assertEquals(
            "a failed add must leave the target queued for the next drain",
            listOf(albumLinkId),
            targetDao.getTargetsFor(uri),
        )

        // The fake now succeeds; the next pass drains the surviving target and joins the album.
        uploadUseCase(userId)
        val cloudId = cloud.photos.value.single().linkId
        assertEquals(listOf(cloudId), cloud.albumMembers(albumLinkId))
        assertTrue("target must be cleared after the retry lands", targetDao.getTargetsFor(uri).isEmpty())
    }

    // ── Scenario 5b: album-add, the add returns without the photo ──────────────────

    @Test
    fun `an album-add that comes back without the photo keeps the target row and lands on the next pass`() = runTest {
        val uri = "content://media/a3"
        val albumLinkId = "album-refused"
        local.add(localItem(uri))

        // The add returns instead of throwing but lists the photo as failed, which is how a request
        // that never reached the server comes back. That is not a join.
        cloud.rejectAddPhotosOnce = true
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        uploadUseCase(userId)

        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertTrue("a refused add must not read as joined", cloud.albumMembers(albumLinkId).isEmpty())
        assertEquals(
            "a refused add must leave the target queued for the next drain",
            listOf(albumLinkId),
            targetDao.getTargetsFor(uri),
        )
        verify(exactly = 0) { albumEvents.notifyChanged() }

        // The next pass's drain joins the album, drops the pair and signals the album screens.
        uploadUseCase(userId)
        val cloudId = cloud.photos.value.single().linkId
        assertEquals(listOf(cloudId), cloud.albumMembers(albumLinkId))
        assertTrue("target must be cleared once the photo joins", targetDao.getTargetsFor(uri).isEmpty())
        verify(exactly = 1) { albumEvents.notifyChanged() }
    }

    // ── Scenario 5c: album-add that landed but lost its reply ──────────────────────

    @Test
    fun `an album-add that landed without its reply is found in the album and not sent again`() = runTest {
        val uri = "content://media/a4"
        val albumLinkId = "album-lost-reply"
        local.add(localItem(uri))

        // The server took the add but the reply reports the photo as failed.
        cloud.loseAddReplyOnce = true
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        uploadUseCase(userId)

        val cloudId = cloud.photos.value.single().linkId
        assertEquals(listOf(cloudId), cloud.albumMembers(albumLinkId))
        assertTrue("an add the album already holds must clear its target", targetDao.getTargetsFor(uri).isEmpty())
        verify(exactly = 1) { albumEvents.notifyChanged() }

        // Nothing is left to drain, so a later pass never sends the add again.
        uploadUseCase(userId)
        assertEquals(1, cloud.callLog.count { it == "ADD:$albumLinkId" })
    }

    // ── Scenario 5d: album-add for a photo mid-upload ───────────────────────────────

    @Test
    fun `an album-add for a photo mid-upload joins once that upload lands and uploads it once`() = runTest {
        val uri = "content://media/a5"
        val albumLinkId = "album-mid-upload"
        local.add(localItem(uri))
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        // The user adds the photo to an album while its backup is in flight.
        var statusMidUpload: SyncStatus? = null
        cloud.onUploadStarted = {
            cloud.onUploadStarted = null
            statusMidUpload = row(uri)?.status
            forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        }

        uploadUseCase(userId)

        assertEquals(SyncStatus.UPLOADING, statusMidUpload)
        val cloudId = cloud.photos.value.single().linkId
        assertEquals(listOf(cloudId), cloud.albumMembers(albumLinkId))
        assertTrue("the upload in flight must join the target", targetDao.getTargetsFor(uri).isEmpty())
        row(uri)!!.let {
            assertEquals(SyncStatus.SYNCED, it.status)
            assertEquals("a backed-up row carries no intent", false, it.queued)
        }

        // Nothing is left to upload or join, so a later pass sends neither again.
        uploadUseCase(userId)
        assertEquals(1, cloud.callLog.count { it == "UPLOAD" })
        assertEquals(1, cloud.callLog.count { it == "ADD:$albumLinkId" })
    }

    @Test
    fun `a folder album turned on while the folder backs up takes in the photos of that pass`() = runTest {
        val uris = listOf("content://media/fa1", "content://media/fa2")
        uris.forEach { local.add(localItem(it, bucket = "PfpTest")) }
        forceUploadUseCase.forceUpload(userId, uris)
        // The album is ticked once the pass is already uploading, while this photo's upload is in flight.
        var inFlight: String? = null
        cloud.onUploadStarted = { item ->
            cloud.onUploadStarted = null
            inFlight = item.displayName
            context.settingsDataStore.edit { it[SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES] = setOf("PfpTest") }
        }

        uploadUseCase(userId)

        // A photo that finishes after the tick joins the folder's album, made for it on the spot.
        val landedAfterTick = cloud.photos.value.single { it.displayName == inFlight }.linkId
        assertTrue(cloud.callLog.toString(), landedAfterTick in cloud.albumMembers("album-PfpTest"))
    }

    @Test
    fun `an album-add for a photo another save is uploading never uploads it again and joins once it lands`() = runTest {
        val uri = "content://media/a6"
        val albumLinkId = "album-held-upload"
        local.add(localItem(uri))
        // A first pass spends the once-per-process stale-claim reset, long over by the time a save runs.
        uploadUseCase(userId)
        // A save outside the backup pass, such as the editor's replacement upload, holds the row.
        syncRepo.upsert(localOnlyRow(uri).copy(status = SyncStatus.UPLOADING), userId)
        syncRepo.markQueued(uri, QueueSource.EDITOR, System.currentTimeMillis())

        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        assertEquals(listOf(albumLinkId), targetDao.getTargetsFor(uri))
        assertEquals("the held row must not be seeded again", SyncStatus.UPLOADING, row(uri)!!.status)

        // A pass while that upload runs leaves the row to it.
        uploadUseCase(userId)
        assertTrue("a photo mid-upload must not upload a second time", cloud.callLog.none { it == "UPLOAD" })
        assertEquals(SyncStatus.UPLOADING, row(uri)!!.status)

        // The save lands, and the next pass's drain joins the album.
        syncRepo.upsert(row(uri)!!.copy(cloudFileId = "cloud-saved", status = SyncStatus.SYNCED), userId)
        syncRepo.clearQueuedForSynced(uri)
        uploadUseCase(userId)

        assertEquals(listOf("cloud-saved"), cloud.albumMembers(albumLinkId))
        assertTrue("target must be cleared once the photo joins", targetDao.getTargetsFor(uri).isEmpty())
        assertTrue(cloud.callLog.none { it == "UPLOAD" })
    }

    @Test
    fun `an editor claim made before the first pass of the process is not reset and not uploaded again`() = runTest {
        val uri = "content://media/e1"
        local.add(localItem(uri))
        // The editor seeds the row of the copy it uploads itself, before any pass has run since the start.
        eu.akoos.photos.presentation.editor.EditUploadClaim(syncRepo, staleClaims, userId, queueForRetry = true)
            .claim(uri)

        uploadUseCase(userId)

        assertEquals(SyncStatus.UPLOADING, row(uri)!!.status)
        assertTrue("the editor's copy must not upload a second time", cloud.callLog.none { it == "UPLOAD" })
    }

    /** Backup off (no folder selected) with the cloud listing settled, as on a device that never backs up. */
    private suspend fun seedBackupOff() {
        context.settingsDataStore.edit { p ->
            p[SettingsKeys.SYNC_WIFI_ONLY] = false
            p[SettingsKeys.SYNC_FOLDER_NAMES] = emptySet()
            p[SettingsKeys.photoListingEverCompleteKey(userId.id, volumeId)] = true
            p[SettingsKeys.pairingSettledKey(userId.id)] = true
        }
    }

    /** The row an editor upload leaves when the process dies mid-upload: still claimed, with the editor's intent. */
    private suspend fun interruptedEditorUpload(uri: String) {
        syncRepo.upsert(localOnlyRow(uri).copy(status = SyncStatus.UPLOADING), userId)
        syncRepo.markQueued(uri, QueueSource.EDITOR, System.currentTimeMillis() - 60_000L)
    }

    @Test
    fun `an editor upload a process death interrupted goes to Drive once on the next start with backup off`() = runTest {
        seedBackupOff()
        val uri = "content://media/edit-interrupted"
        local.add(localItem(uri))
        interruptedEditorUpload(uri)

        // The next start: the gallery's reconcile, which wakes the upload run only for a queued row.
        reconcileUseCase(userId).collectToEnd()
        val afterReconcile = row(uri)!!
        assertEquals(SyncStatus.LOCAL_ONLY, afterReconcile.status)
        assertEquals(QueueSource.EDITOR, afterReconcile.queueSource)
        assertTrue(afterReconcile.queued)
        assertEquals(1, syncRepo.countPendingUploads(userId).first())
        uploadUseCase(userId)

        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertEquals(1, cloud.callLog.count { it == "UPLOAD" })
    }

    @Test
    fun `an editor upload a process death interrupted goes to Drive once on the next start with its folder backed up`() = runTest {
        seedBulkUploadGates()
        val uri = "content://media/edit-interrupted-backup-on"
        local.add(localItem(uri))
        interruptedEditorUpload(uri)

        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)
        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)

        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertEquals(1, cloud.callLog.count { it == "UPLOAD" })
    }

    @Test
    fun `a backed-up editor copy is not uploaded again by later passes with backup off`() = runTest {
        seedBackupOff()
        val uri = "content://media/edit-once"
        local.add(localItem(uri))
        interruptedEditorUpload(uri)
        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)

        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)

        assertEquals(1, cloud.callLog.count { it == "UPLOAD" })
    }

    @Test
    fun `an editor upload that reached Drive before the process died is linked, not uploaded again`() = runTest {
        seedBackupOff()
        val uri = "content://media/edit-landed"
        val item = localItem(uri)
        local.add(item)
        interruptedEditorUpload(uri)
        // The editor names its Drive copy like the device copy and gives it the same capture second; its
        // bytes are encoded apart, so the hashes differ.
        cloud.add(
            eu.akoos.photos.domain.entity.CloudPhoto(
                linkId = "edit-cloud", shareId = "share", volumeId = volumeId, captureTime = item.dateTaken / 1000L,
                displayName = item.displayName, mimeType = item.mimeType, sizeBytes = 2048L,
                thumbnailUrl = null, revisionId = "rev-edit-cloud", contentHash = "drive-edit-cloud",
            ),
        )

        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)

        assertEquals("edit-cloud", row(uri)!!.cloudFileId)
        assertEquals(0, cloud.callLog.count { it == "UPLOAD" })
    }

    @Test
    fun `an album-add whose upload lands before its intent is stamped leaves no intent on the backed-up row`() = runTest {
        val uri = "content://media/a7"
        val albumLinkId = "album-late-stamp"
        local.add(localItem(uri))
        syncRepo.upsert(localOnlyRow(uri).copy(cloudFileId = "cloud-landed", status = SyncStatus.SYNCED), userId)
        // The add read the row mid-upload, and the upload landed before the add wrote anything.
        val readMidUpload = object : SyncStateRepository by syncRepo {
            private var first = true
            override suspend fun getByUri(localUri: String): SyncState? {
                val current = syncRepo.getByUri(localUri)
                if (!first) return current
                first = false
                return current?.copy(cloudFileId = null, status = SyncStatus.UPLOADING)
            }

            override suspend fun getByUris(localUris: List<String>): List<SyncState> {
                val current = syncRepo.getByUris(localUris)
                if (!first) return current
                first = false
                return current.map { it.copy(cloudFileId = null, status = SyncStatus.UPLOADING) }
            }
        }
        ForceUploadLocalUrisUseCase(context, readMidUpload, cloud, targetDao)
            .queueForAlbum(userId, albumLinkId, listOf(uri))

        row(uri)!!.let {
            assertEquals(SyncStatus.SYNCED, it.status)
            assertEquals("a backed-up row carries no intent", false, it.queued)
            assertNull(it.queueSource)
        }
        uploadUseCase(userId)
        assertEquals(listOf("cloud-landed"), cloud.albumMembers(albumLinkId))
        assertTrue(targetDao.getTargetsFor(uri).isEmpty())
        assertTrue(cloud.callLog.none { it == "UPLOAD" })
    }

    // ── Scenario 5e: album-add to an album that no longer exists ───────────────────

    @Test
    fun `a queued album-add whose album is gone is dropped instead of retried on every pass`() = runTest {
        val uri = "content://media/a8"
        val albumLinkId = "album-deleted"
        local.add(localItem(uri))
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))
        // The album is deleted on Drive before the photo finishes uploading.
        cloud.goneAlbums += albumLinkId

        uploadUseCase(userId)

        // The photo still backs up; only the add to the missing album is let go.
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertTrue("a gone album's pair must be dropped", targetDao.getTargetsFor(uri).isEmpty())
        verify(exactly = 0) { albumEvents.notifyChanged() }

        // Nothing is left to retry, so a later pass never sends the add again.
        uploadUseCase(userId)
        assertEquals(1, cloud.callLog.count { it == "ADD:$albumLinkId" })
    }

    // ── Scenario 5f: album-add to an album shared with this user ───────────────────

    private fun sharedAlbum(linkId: String) = Album(
        linkId = linkId, name = "Shared", photoCount = 0, coverLinkId = null, lastActivityTimeMs = null,
    )

    private suspend fun sharedAlbumMisses(): Set<String> =
        context.settingsDataStore.data.first()[SettingsKeys.FOREIGN_ALBUM_JOIN_MISSES] ?: emptySet()

    @Test
    fun `a queued add to a shared album settles once its copy lands, after earlier misses`() = runTest {
        val uri = "content://media/a10"
        val albumLinkId = "album-shared"
        local.add(localItem(uri))
        cloud.sharedAddableAlbums += sharedAlbum(albumLinkId)
        cloud.refusingAlbums += albumLinkId
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))

        // Two passes miss: the pair stays, and each miss is counted.
        uploadUseCase(userId)
        uploadUseCase(userId)
        assertEquals(listOf(albumLinkId), targetDao.getTargetsFor(uri))
        assertEquals(1, sharedAlbumMisses().size)
        assertTrue(sharedAlbumMisses().single().startsWith("2|"))

        // The album takes the copy on the next pass: the pair and its count are gone.
        cloud.refusingAlbums -= albumLinkId
        uploadUseCase(userId)
        assertTrue(targetDao.getTargetsFor(uri).isEmpty())
        assertTrue(sharedAlbumMisses().isEmpty())
        verify(exactly = 1) { albumEvents.notifyChanged() }
    }

    @Test
    fun `a queued add a shared album keeps refusing is dropped after the bounded passes`() = runTest {
        val uri = "content://media/a11"
        val albumLinkId = "album-shared-refusing"
        local.add(localItem(uri))
        cloud.sharedAddableAlbums += sharedAlbum(albumLinkId)
        cloud.refusingAlbums += albumLinkId
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))

        repeat(FOREIGN_ALBUM_JOIN_ATTEMPTS - 1) { uploadUseCase(userId) }
        assertEquals("the pair is retried until the bound", listOf(albumLinkId), targetDao.getTargetsFor(uri))

        uploadUseCase(userId)
        assertEquals(SyncStatus.SYNCED, row(uri)!!.status)
        assertTrue("the pair is let go at the bound", targetDao.getTargetsFor(uri).isEmpty())
        assertTrue(sharedAlbumMisses().isEmpty())
        verify(exactly = 0) { albumEvents.notifyChanged() }

        // Nothing is left to retry, so a later pass never sends the add again.
        uploadUseCase(userId)
        assertEquals(FOREIGN_ALBUM_JOIN_ATTEMPTS, cloud.callLog.count { it == "ADD:$albumLinkId" })
    }

    @Test
    fun `an owned album that refuses keeps its pair past the shared-album bound`() = runTest {
        val uri = "content://media/a12"
        val albumLinkId = "album-owned-refusing"
        local.add(localItem(uri))
        cloud.refusingAlbums += albumLinkId
        forceUploadUseCase.queueForAlbum(userId, albumLinkId, listOf(uri))

        repeat(FOREIGN_ALBUM_JOIN_ATTEMPTS + 1) { uploadUseCase(userId) }

        assertEquals(listOf(albumLinkId), targetDao.getTargetsFor(uri))
        assertTrue(sharedAlbumMisses().isEmpty())
    }

    @Test
    fun `a pair another signed-in account queued stays queued when its album is missing from this account`() = runTest {
        val uri = "content://media/a9"
        val albumLinkId = "album-other-account"
        local.add(localItem(uri))
        // Another signed-in account backed this photo up and queued it for one of its own albums.
        syncRepo.upsert(
            localOnlyRow(uri).copy(cloudFileId = "cloud-other", status = SyncStatus.SYNCED),
            UserId("other-user"),
        )
        targetDao.insertIgnore(uri, albumLinkId)
        // Asked for from this account, that album is not there.
        cloud.goneAlbums += albumLinkId

        uploadUseCase(userId)

        assertEquals(listOf(albumLinkId), targetDao.getTargetsFor(uri))
    }

    // ── Scenario 6: out-of-scope de-queue vs explicit ───────────────────────────────

    @Test
    fun `reconcile de-queues an out-of-scope AUTO_FOLDER row but leaves a MANUAL row queued`() = runTest {
        // Only "Camera" is selected for backup. The AUTO_FOLDER row lives in an unselected folder,
        // the MANUAL row is an explicit user action out of scope.
        seedBulkUploadGates(folder = "Camera")
        val autoUri = "content://media/auto"
        val manualUri = "content://media/manual"
        // Neither file is in a selected folder, so reconcile will not re-add them to the in-scope set.
        local.add(localItem(autoUri, bucket = "Downloads"))
        local.add(localItem(manualUri, bucket = "Downloads"))

        // Seed both as queued LOCAL_ONLY rows with their respective sources.
        syncRepo.upsert(localOnlyRow(autoUri), userId)
        syncRepo.markQueued(autoUri, QueueSource.AUTO_FOLDER, System.currentTimeMillis())
        syncRepo.upsert(localOnlyRow(manualUri), userId)
        syncRepo.markQueued(manualUri, QueueSource.MANUAL, System.currentTimeMillis())

        reconcileUseCase(userId).collectToEnd()

        // The AUTO_FOLDER row's folder is not selected, so its queued intent is cleared.
        row(autoUri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertEquals("out-of-scope AUTO_FOLDER must be de-queued", false, it.queued)
        }
        // The explicit MANUAL intent survives scope cleanup so the user's action still runs.
        row(manualUri)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertTrue("an explicit MANUAL upload must stay queued", it.queued)
            assertEquals(QueueSource.MANUAL, it.queueSource)
        }
    }

    // ── Scenario 5: a queued photo deleted before it uploads ────────────────────────

    @Test
    fun `a queued photo deleted before upload is dropped and the rest still upload`() = runTest {
        val keep = "content://media/keep"
        val gone = "content://media/gone"
        local.add(localItem(keep))
        local.add(localItem(gone))
        // Queue both as explicit MANUAL uploads (bypasses the bulk gates).
        forceUploadUseCase.forceUpload(userId, listOf(keep, gone))
        // The user deletes one from the device before the batch runs.
        local.remove(gone)

        val result = uploadUseCase(userId)

        // The surviving photo backed up; the deleted one did not.
        assertEquals(1, cloud.photos.value.size)
        assertEquals(SyncStatus.SYNCED, row(keep)!!.status)
        // The deleted photo's orphaned LOCAL_ONLY row was dropped, so it is neither re-processed nor
        // left behind as a phantom "Queued" tile.
        assertNull("a deleted queued photo's row must be dropped", row(gone))
        // The whole batch was attempted (so the "N of M" count can still complete), but only the
        // surviving photo counts as a success, and the deleted one must not read as a failure either.
        assertEquals(2, result.attempted)
        assertEquals(1, result.successCount)
    }

    @Test
    fun `reconcile drops a queued MANUAL row whose file was deleted and never re-queues it`() = runTest {
        seedBulkUploadGates(folder = "Camera")
        val gone = "content://media/gone-manual"
        // Another photo stays on the device: a scan that finds nothing proves no file gone.
        local.add(localItem("content://media/stays", bucket = "Camera"))
        local.add(localItem(gone, bucket = "Camera"))
        syncRepo.upsert(localOnlyRow(gone), userId)
        // Queued before the pass begins; a row queued after its scan began is left for the next pass.
        syncRepo.markQueued(gone, QueueSource.MANUAL, System.currentTimeMillis() - 60_000L)
        // The user deletes the file from the device.
        local.remove(gone)

        reconcileUseCase(userId).collectToEnd()

        // The orphaned row is dropped, not left queued and not re-queued under its MANUAL source.
        assertNull("a deleted MANUAL-queued photo's row must be dropped", row(gone))

        // A second reconcile must not resurrect or re-queue it.
        reconcileUseCase(userId).collectToEnd()
        assertNull("reconcile must not re-create a deleted photo's row", row(gone))
    }

    // ── Scenario 6: cancelling one upload from its Activity row ─────────────────────

    @Test
    fun `cancelling one running upload stops only it, the rest back up and it is not retried`() = runTest {
        val uris = listOf("content://media/one1", "content://media/one2", "content://media/one3")
        uris.forEach { local.add(localItem(it)) }
        forceUploadUseCase.forceUpload(userId, uris)
        val target = uris[1]
        val events = mutableListOf<UploadProgress>()
        backgroundScope.launch(kotlinx.coroutines.test.UnconfinedTestDispatcher(testScheduler)) {
            uploadUseCase.progress.collect { events += it }
        }
        // The user taps the row's X while this photo is on the wire.
        cloud.onUploadStarted = { item ->
            if (item.uri == target) {
                uploadUseCase.cancelItem(target)
                kotlinx.coroutines.awaitCancellation()
            }
        }

        val result = uploadUseCase(userId)

        // The other two backed up; nothing of the cancelled one reached Drive.
        assertEquals(2, cloud.photos.value.size)
        assertTrue(cloud.uploadedItems.none { it.uri == target })
        uris.filter { it != target }.forEach { assertEquals(SyncStatus.SYNCED, row(it)!!.status) }
        // Its claim went back and it is neither backed up nor queued: a manual pick waits for the user.
        row(target)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertNull(it.cloudFileId)
            assertEquals(false, it.queued)
            assertEquals(QueueSource.CANCELLED, it.queueSource)
        }
        // Not counted as attempted, so the run never reads as failed and is never retried for it.
        assertEquals(2, result.attempted)
        assertEquals(2, result.successCount)
        assertTrue(events.any { it.uri == target && it.status == UploadStatus.Cancelled })
        assertTrue(target in uploadUseCase.cancelledItems.value)

        // A later pass does not pick it up again.
        cloud.onUploadStarted = null
        uploadUseCase(userId)
        assertEquals(2, cloud.photos.value.size)
    }

    @Test
    fun `a queued auto-backup photo cancelled before its turn never starts and the next run takes it up`() = runTest {
        seedBulkUploadGates(folder = "Camera")
        val uris = (1..5).map { "content://media/auto$it" }
        uris.forEach {
            local.add(localItem(it, bucket = "Camera"))
            syncRepo.upsert(localOnlyRow(it), userId)
            syncRepo.markQueued(it, QueueSource.AUTO_FOLDER, System.currentTimeMillis() - 60_000L)
        }
        val target = uris.last()
        // Three run at once, so the last photo is still waiting when the first one starts.
        cloud.onUploadStarted = { if (it.uri != target) uploadUseCase.cancelItem(target) }

        val result = uploadUseCase(userId)

        assertEquals(4, cloud.photos.value.size)
        assertTrue("a cancelled queued photo is never started", cloud.uploadedItems.none { it.uri == target })
        assertEquals(4, result.attempted)
        // Like the batch stop, an automatic backup keeps its queued intent for the next run.
        row(target)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertTrue(it.queued)
            assertEquals(QueueSource.AUTO_FOLDER, it.queueSource)
        }

        cloud.onUploadStarted = null
        uploadUseCase(userId)
        assertEquals(SyncStatus.SYNCED, row(target)!!.status)
        assertEquals(5, cloud.photos.value.size)
    }

    @Test
    fun `a queued manual upload cancelled before its turn is de-queued and stays off Drive`() = runTest {
        val uris = (1..5).map { "content://media/man$it" }
        uris.forEach { local.add(localItem(it)) }
        forceUploadUseCase.forceUpload(userId, uris)
        val target = uris.last()
        cloud.onUploadStarted = { if (it.uri != target) uploadUseCase.cancelItem(target) }

        uploadUseCase(userId)
        cloud.onUploadStarted = null
        uploadUseCase(userId)

        assertEquals(4, cloud.photos.value.size)
        assertTrue(cloud.uploadedItems.none { it.uri == target })
        row(target)!!.let {
            assertEquals(SyncStatus.LOCAL_ONLY, it.status)
            assertEquals(false, it.queued)
        }
    }

    @Test
    fun `a cancelled manual upload a process death stranded stays off the queue through reconcile`() = runTest {
        seedBulkUploadGates(folder = "Camera")
        // One out of the backup folders (only the stranded-intent recovery could queue it) and one inside.
        val outside = "content://media/cancel-out"
        val inside = "content://media/cancel-in"
        local.add(localItem(outside, bucket = "Downloads"))
        local.add(localItem(inside, bucket = "Camera"))
        for (uri in listOf(outside, inside)) {
            syncRepo.upsert(localOnlyRow(uri), userId)
            syncRepo.markQueued(uri, QueueSource.MANUAL, System.currentTimeMillis() - 60_000L)
            assertEquals(1, syncRepo.claimForUpload(uri))
            // The user taps the row's X while it is claimed, and the process dies before the release.
            syncRepo.clearManualQueueFor(uri)
        }

        // The next start recovers the stranded claims, then reconcile runs, twice.
        syncRepo.resetStaleUploadingClaims()
        reconcileUseCase(userId).collectToEnd()
        reconcileUseCase(userId).collectToEnd()
        uploadUseCase(userId)

        for (uri in listOf(outside, inside)) {
            row(uri)!!.let {
                assertEquals(SyncStatus.LOCAL_ONLY, it.status)
                assertEquals("a cancelled photo is not queued again: $uri", false, it.queued)
                assertEquals(QueueSource.CANCELLED, it.queueSource)
            }
        }
        assertTrue(cloud.uploadedItems.isEmpty())

        // Asking again replaces the mark and backs it up.
        forceUploadUseCase.forceUpload(userId, listOf(outside))
        uploadUseCase(userId)
        assertEquals(SyncStatus.SYNCED, row(outside)!!.status)
    }

    @Test
    fun `cancelling the only upload ends the batch without counting a failure`() = runTest {
        val uri = "content://media/only"
        local.add(localItem(uri))
        forceUploadUseCase.forceUpload(userId, listOf(uri))
        cloud.onUploadStarted = {
            uploadUseCase.cancelItem(uri)
            kotlinx.coroutines.awaitCancellation()
        }

        val result = uploadUseCase(userId)

        assertTrue(cloud.photos.value.isEmpty())
        assertEquals(0, result.attempted)
        assertEquals(false, result.allFailed)
        assertEquals(SyncStatus.LOCAL_ONLY, row(uri)!!.status)
        assertEquals(UploadStatus.Idle, uploadUseCase.progress.replayCache.last().status)
    }

    private fun localOnlyRow(uri: String) = SyncState(
        localUri = uri,
        cloudFileId = null,
        localHash = "",
        cloudHash = null,
        status = SyncStatus.LOCAL_ONLY,
        lastSyncAttemptMs = 0L,
        lastSyncSuccessMs = null,
        backedUpAtMs = null,
        sizeBytes = 1024L,
    )
}

/** Drain a SyncProgress flow to completion so the reconcile body runs fully. */
private suspend fun Flow<*>.collectToEnd() {
    last()
}

// ── Fakes ───────────────────────────────────────────────────────────────────────────

/**
 * In-memory [LocalMediaRepository]. [observeLocalMedia] + [queryByUri] are real over the [items]
 * list (the upload pipeline reads bucket names + the per-URI item through these); every other
 * member is a no-op.
 */
private class FakeLocalMediaRepository : LocalMediaRepository {
    private val items = MutableStateFlow<List<LocalMediaItem>>(emptyList())

    fun add(item: LocalMediaItem) {
        items.value = items.value + item
    }

    /** Simulate the user deleting the file from the device: it leaves the library and its
     *  content-URI stops resolving, exactly as a MediaStore delete does. */
    fun remove(uri: String) {
        items.value = items.value.filterNot { it.uri == uri }
    }

    override fun observeLocalMedia(): Flow<List<LocalMediaItem>> = items.asStateFlow()

    /** Every file the fake holds, as a scan that saw the whole device, which the repository reports
     *  only for a scan that found something. */
    override suspend fun freshScan(): DeviceMediaScan =
        items.value.let { DeviceMediaScan(it, complete = it.isNotEmpty()) }

    override suspend fun queryByUri(uri: String): LocalMediaItem? = items.value.firstOrNull { it.uri == uri }
    override suspend fun queryByBucket(bucketName: String): List<LocalMediaItem> =
        items.value.filter { it.bucketName == bucketName }
    override suspend fun sha1(uri: String): String? = null

    override fun observeTrashedMedia(): Flow<List<LocalMediaItem>> = MutableStateFlow(emptyList())
    override fun hasMediaPermission(): Flow<Boolean> = MutableStateFlow(true)
    override suspend fun confirmedGone(uris: Collection<String>): Set<String> =
        uris.filterTo(HashSet()) { uri -> items.value.none { it.uri == uri } }
    override fun notifyMediaChanged() {}
}
