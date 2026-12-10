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
import android.content.ContentResolver
import android.net.Uri
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.repository.PendingChangedCopy
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.verify
import io.mockk.verifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.dao.UploadAlbumTargetDao
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.upload.UploadCompressionStep
import eu.akoos.photos.data.upload.UploadImageCompressor
import eu.akoos.photos.data.upload.VideoUploadCompressor
import eu.akoos.photos.data.upload.compression.VideoUploadCompression
import eu.akoos.photos.domain.entity.compression.CompressionOutcome
import eu.akoos.photos.domain.entity.compression.CompressionSkipReason
import eu.akoos.photos.domain.entity.compression.HdrHandling
import eu.akoos.photos.domain.entity.compression.VideoCodec
import eu.akoos.photos.domain.entity.compression.VideoCodecChoice
import eu.akoos.photos.domain.entity.compression.VideoCompressionPlan
import eu.akoos.photos.domain.entity.compression.VideoCompressionProfile
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.UploadCompressionTier
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.StorageFullException
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.util.ExifHelper
import eu.akoos.photos.util.MetadataStripConfig
import eu.akoos.photos.util.NetworkObserver
import eu.akoos.photos.util.PerfDiagnostics
import eu.akoos.photos.util.StripResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UploadPendingUseCaseTest {

    private lateinit var syncStateRepo: SyncStateRepository
    private lateinit var localRepo: LocalMediaRepository
    private lateinit var cloudRepo: DrivePhotoRepository
    private lateinit var networkObserver: NetworkObserver
    private lateinit var uploadAlbumTargetDao: UploadAlbumTargetDao
    private lateinit var context: Context
    private lateinit var useCase: UploadPendingUseCase
    private lateinit var videoCompression: VideoUploadCompression
    // Hoisted so individual tests can flip a single pref (e.g. the strip-timestamp flags) after setUp.
    private lateinit var mockPrefsRef: Preferences
    private val userId = UserId("test-user")

    @Before
    fun setUp() {
        syncStateRepo = mockk(relaxed = true)
        // The upload claim succeeds by default so the base fixture uploads as before. uploadOne
        // atomically claims each LOCAL_ONLY row (flip to UPLOADING) before hashing/uploading and
        // skips on a 0 (another pass got it first); the relaxed mock would otherwise return 0 and
        // skip every item. A test modelling a lost claim can override this per URI.
        coEvery { syncStateRepo.claimForUpload(any()) } returns 1
        // The pass reads only its candidate rows; answered from each test's observeAll fixture with the
        // repository contract (queued, or owed to an album), so every fixture keeps meaning the whole table.
        coEvery { syncStateRepo.getQueuedOrIn(any(), any()) } coAnswers {
            syncStateRepo.observeAll(firstArg()).first().filter { it.queued || it.localUri in secondArg<Set<String>>() }
        }
        localRepo = mockk()
        cloudRepo = mockk(relaxed = true)
        networkObserver = mockk(relaxed = true)
        // No queued album targets in the base fixture: the drain and the per-upload album-add loop
        // both read from this DAO, so an empty result keeps those steps as no-ops. A test exercising
        // an album-add would stub getAll / getTargetsFor per URI.
        uploadAlbumTargetDao = mockk(relaxed = true)
        coEvery { uploadAlbumTargetDao.getAll() } returns emptyList()
        coEvery { uploadAlbumTargetDao.getTargetsFor(any()) } returns emptyList()
        context = mockk()

        // Upload-time folder filter maps pending URIs to bucket names through a fresh device scan.
        // An empty scan leaves every pending URI with a null bucket, which the allow-list filter
        // treats as backup-able while any folder is selected, so all LOCAL_ONLY items still upload.
        coEvery { localRepo.freshMedia() } returns emptyList()

        val contentResolver = mockk<ContentResolver>()
        every { context.contentResolver } returns contentResolver
        // Hand back a readable stream so computeSha1 produces a real, non-null content hash and the
        // upload proceeds. A fresh stream per call because a single upload pass can hash more than one
        // item (and computeSha1 consumes the stream). A test that specifically models an unreadable
        // source can override this to return null per URI.
        every { contentResolver.openInputStream(any()) } answers {
            java.io.ByteArrayInputStream(byteArrayOf(1, 2, 3, 4))
        }

        // Mock DataStore extension so settingsDataStore.data.first() and .edit{} work.
        val mockPrefs = mockk<Preferences>()
        mockPrefsRef = mockPrefs
        val mockDataStore = mockk<DataStore<Preferences>>(relaxed = true)
        mockkStatic("eu.akoos.photos.data.preferences.SettingsDataStoreKt")
        every { context.settingsDataStore } returns mockDataStore
        every { mockDataStore.data } returns flowOf(mockPrefs)
        // Auto-backup absent = ON, so the base fixture behaves as a normal running backup. The
        // tests that turn it off stub this key themselves.
        every { mockPrefs[SettingsKeys.AUTO_SYNC] } returns null
        // Non-empty folder set so the upload loop is not skipped.
        every { mockPrefs[SettingsKeys.SYNC_FOLDER_NAMES] } returns setOf("Camera")
        every { mockPrefs[SettingsKeys.BACKUP_EVERYTHING] } returns false
        every { mockPrefs[SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES] } returns emptySet()
        every { mockPrefs[SettingsKeys.ALBUM_OPT_OUT_FOLDER_NAMES] } returns emptySet()
        every { mockPrefs[SettingsKeys.ALBUM_ALL_BY_DEFAULT] } returns false
        every { mockPrefs[SettingsKeys.STRIP_ON_UPLOAD] } returns false
        every { mockPrefs[SettingsKeys.RENAME_TO_CAPTURE_DATE] } returns false
        every { mockPrefs[SettingsKeys.DELETE_LOCAL_AFTER_BACKUP] } returns false
        every { mockPrefs[SettingsKeys.STRIP_GPS] } returns false
        every { mockPrefs[SettingsKeys.EXCLUDED_FOLDER_NAMES] } returns emptySet()
        every { mockPrefs[SettingsKeys.STRIP_ON_UPLOAD] } returns false
        every { mockPrefs[SettingsKeys.STRIP_GPS] } returns false
        every { mockPrefs[SettingsKeys.STRIP_CAMERA_INFO] } returns false
        every { mockPrefs[SettingsKeys.STRIP_TIMESTAMP] } returns false
        every { mockPrefs[SettingsKeys.STRIP_SOFTWARE_INFO] } returns false
        every { mockPrefs[SettingsKeys.ALBUM_BUCKET_MAP] } returns emptySet()
        every { mockPrefs[SettingsKeys.MIRROR_STRIP_TO_LOCAL] } returns false
        // Upload compression off by default in the base fixture; the compress path is exercised
        // on-device by UploadImageCompressorTest.
        every { mockPrefs[SettingsKeys.COMPRESS_ON_UPLOAD] } returns false
        every { mockPrefs[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns false
        every { mockPrefs[SettingsKeys.COMPRESS_HDR_PHOTOS] } returns false
        every { mockPrefs[SettingsKeys.COMPRESS_UPLOAD_TIER] } returns null
        every { mockPrefs[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] } returns null
        every { mockPrefs[SettingsKeys.MIRROR_COMPRESS_TO_LOCAL] } returns false
        every { mockPrefs[SettingsKeys.COMPRESS_VIDEO_CODEC] } returns null
        every { mockPrefs[SettingsKeys.COMPRESS_CODEC_MIGRATED] } returns null
        every { mockPrefs[SettingsKeys.PENDING_ALBUM_ADDS] } returns emptySet()
        every { mockPrefs[SettingsKeys.PENDING_DELETE_URIS] } returns emptySet()
        // Wi-Fi-only off so the network guard never short-circuits the upload loop.
        every { mockPrefs[SettingsKeys.SYNC_WIFI_ONLY] } returns false
        // Cloud listing settled: one ever-complete flag present + pairing settled, so the
        // post-reinstall duplicate-avoidance guard lets the bulk upload proceed.
        every { mockPrefs.asMap() } returns mapOf<Preferences.Key<*>, Any>(
            Pair(SettingsKeys.photoListingEverCompleteKey(userId.id, "vol1"), true),
        )
        every { mockPrefs[SettingsKeys.pairingSettledKey(userId.id)] } returns true

        videoCompression = mockk(relaxed = true)
        useCase = UploadPendingUseCase(
            syncStateRepo, localRepo, cloudRepo, mockk(relaxed = true), networkObserver,
            mockk(relaxed = true), uploadAlbumTargetDao, mockk(relaxed = true), mockk(relaxed = true),
            UploadStructuralStripper(context), UploadCompressionStep(context, UploadStructuralStripper(context), videoCompression), context,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }),
            eu.akoos.photos.util.AlbumListEventBus(),
        )
    }

    // Default a LOCAL_ONLY fixture row to queued=AUTO_FOLDER so it survives the queue-gated selector
    // (status==LOCAL_ONLY && queued). AUTO_FOLDER, not an explicit source, so these rows still respect
    // the Wi-Fi / folder guards; the base fixture just disables those guards via prefs. A test that
    // needs an explicit-action bypass overrides queueSource per row.
    private fun syncState(
        uri: String,
        status: SyncStatus,
        queued: Boolean = true,
        queueSource: String? = eu.akoos.photos.domain.entity.QueueSource.AUTO_FOLDER,
    ) = SyncState(
        localUri = uri,
        cloudFileId = null,
        localHash = "",
        cloudHash = null,
        status = status,
        lastSyncAttemptMs = 0L,
        lastSyncSuccessMs = null,
        backedUpAtMs = null,
        sizeBytes = 1024L,
        queued = queued,
        queueSource = queueSource,
    )

    private fun localItem(uri: String) = LocalMediaItem(
        uri = uri,
        dateTaken = 1000L,
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        bucketName = "Camera",
    )

    private fun localItemAt(uri: String, dateTakenMs: Long) = LocalMediaItem(
        uri = uri,
        dateTaken = dateTakenMs,
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        bucketName = "Camera",
    )

    @Test
    fun `auto-backup off holds the rows the folder sweep queued`() = runTest {
        // The switch says off while the folder selection stays exactly as it was, which is what makes
        // this reachable at all: several triggers kick a run without consulting the switch, and the
        // folder filter alone cannot tell "off" from "Camera is selected".
        every { mockPrefsRef[SettingsKeys.AUTO_SYNC] } returns false
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.LOCAL_ONLY),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri(any()) } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 0) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `auto-backup off still uploads what the user asked for by hand`() = runTest {
        // A manual "back up now", an album-add and an editor save are each an instruction about one
        // photo. The switch is a statement about the folder sweep, so it must not silently cancel
        // them: the user would press the button and watch nothing happen, with no error to explain it.
        every { mockPrefsRef[SettingsKeys.AUTO_SYNC] } returns false
        val states = listOf(
            syncState("uri://swept", SyncStatus.LOCAL_ONLY),
            syncState("uri://manual", SyncStatus.LOCAL_ONLY, queueSource = QueueSource.MANUAL),
            syncState("uri://album", SyncStatus.LOCAL_ONLY, queueSource = QueueSource.ALBUM_ADD),
            syncState("uri://edit", SyncStatus.LOCAL_ONLY, queueSource = QueueSource.EDITOR),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 3) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { localRepo.queryByUri("uri://swept") }
    }

    @Test
    fun `Sync now uploads once even with auto-backup off, and only once`() = runTest {
        // Sync now is a one-tap action, not a setting, so it has to work while the switch is off.
        // The flag is consumed by the batch it was set for: a later automatic trigger must go back to
        // holding the sweep, or one tap would quietly re-enable backup for the rest of the session.
        every { mockPrefsRef[SettingsKeys.AUTO_SYNC] } returns false
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri(any()) } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase.requestManualRun()
        useCase(userId)
        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }

        // Second pass, nothing asked for: back to held.
        useCase(userId)
        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `Sync now uploads on mobile data with Wi-Fi only on, and the next automatic run waits again`() = runTest {
        // A tap on Sync now is asked for by hand, like a photo backed up by hand, so the Wi-Fi-only
        // switch does not hold it. The tap covers that one run: an automatic trigger after it waits for
        // Wi-Fi as before.
        every { mockPrefsRef[SettingsKeys.SYNC_WIFI_ONLY] } returns true
        coEvery { networkObserver.currentlyOnWifi() } returns false
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri(any()) } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)
        coVerify(exactly = 0) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }

        useCase.requestManualRun()
        useCase(userId)
        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }

        every { syncStateRepo.observeAll(userId) } returns
            flowOf(listOf(syncState("uri://2", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri(any()) } returns localItem("uri://2")
        useCase(userId)
        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `photos from one opted-in folder create its album once and remember it`() = runTest {
        // Three uploads from the same new folder run in parallel; the album is created by the first and
        // reused by the others, and the folder-to-album link is stored for the next batch.
        every { mockPrefsRef[SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES] } returns setOf("Camera")
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.LOCAL_ONLY),
            syncState("uri://3", SyncStatus.LOCAL_ONLY),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } answers {
            "cloud-" + secondArg<LocalMediaItem>().uri
        }
        coEvery { cloudRepo.loadAlbums(userId) } returns emptyList()
        coEvery { cloudRepo.createDriveAlbum(userId, "Camera") } returns
            Album(linkId = "album-camera", name = "Camera", photoCount = 0, coverLinkId = null, lastActivityTimeMs = null)
        val transforms = mutableListOf<suspend (Preferences) -> Preferences>()
        val dataStore = context.settingsDataStore
        coEvery { dataStore.updateData(capture(transforms)) } returns emptyPreferences()

        useCase(userId)

        coVerify(exactly = 1) { cloudRepo.createDriveAlbum(userId, "Camera") }
        for (n in 1..3) {
            coVerify(exactly = 1) { cloudRepo.addPhotosToAlbum(userId, "album-camera", listOf("cloud-uri://$n")) }
        }
        val stored = transforms.map { it(emptyPreferences())[SettingsKeys.ALBUM_BUCKET_MAP] }
        assertTrue(stored.contains(setOf("Camera=album-camera")))
    }

    @Test
    fun `an opted-in folder whose album already exists joins it without creating another`() = runTest {
        every { mockPrefsRef[SettingsKeys.ALBUM_OPT_IN_FOLDER_NAMES] } returns setOf("Camera")
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-1"
        coEvery { cloudRepo.loadAlbums(userId) } returns
            listOf(Album(linkId = "existing", name = "camera", photoCount = 4, coverLinkId = null, lastActivityTimeMs = null))
        val transforms = mutableListOf<suspend (Preferences) -> Preferences>()
        val dataStore = context.settingsDataStore
        coEvery { dataStore.updateData(capture(transforms)) } returns emptyPreferences()

        useCase(userId)

        coVerify(exactly = 0) { cloudRepo.createDriveAlbum(any(), any()) }
        coVerify(exactly = 1) { cloudRepo.addPhotosToAlbum(userId, "existing", listOf("cloud-1")) }
        val stored = transforms.map { it(emptyPreferences())[SettingsKeys.ALBUM_BUCKET_MAP] }
        assertTrue(stored.contains(setOf("Camera=existing")))
    }

    @Test
    fun `only LOCAL_ONLY items are uploaded`() = runTest {
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.SYNCED),
            syncState("uri://3", SyncStatus.LOCAL_ONLY),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { localRepo.queryByUri("uri://3") } returns localItem("uri://3")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 2) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { localRepo.queryByUri("uri://2") }
    }

    @Test
    fun `a LOCAL_ONLY row that is not queued is not uploaded`() = runTest {
        // The queue switch: only LOCAL_ONLY rows carrying an explicit queued intent are selected.
        // uri://2 is LOCAL_ONLY but queued=false, so it must be skipped even though it is local-only.
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.LOCAL_ONLY, queued = false, queueSource = null),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
        coVerify(exactly = 0) { localRepo.queryByUri("uri://2") }
    }

    @Test
    fun `an explicit MANUAL row uploads even with no backup folders selected`() = runTest {
        // A manual "back up now" row (queued=MANUAL) must bypass the no-folders early-return: the user
        // asked for this one regardless of folder selection. With no folders configured, a plain
        // AUTO_FOLDER row would be skipped, but the MANUAL row still uploads.
        every { mockPrefsRef[SettingsKeys.SYNC_FOLDER_NAMES] } returns emptySet()
        val state = syncState(
            "uri://manual",
            SyncStatus.LOCAL_ONLY,
            queueSource = eu.akoos.photos.domain.entity.QueueSource.MANUAL,
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://manual") } returns localItem("uri://manual")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `with nothing selected for backup the run ends idle instead of waiting`() = runTest {
        // Onboarding's "Nothing for now": no folders and nothing queued by hand. The run must not
        // report that it waits for Wi-Fi or the cloud listing, since there is no backup to wait for.
        every { mockPrefsRef[SettingsKeys.SYNC_FOLDER_NAMES] } returns emptySet()
        every { mockPrefsRef[SettingsKeys.pairingSettledKey(userId.id)] } returns false
        every { mockPrefsRef[SettingsKeys.SYNC_WIFI_ONLY] } returns true
        coEvery { networkObserver.currentlyOnWifi() } returns false
        every { syncStateRepo.observeAll(userId) } returns flowOf(emptyList())

        useCase(userId)

        assertEquals(UploadStatus.Idle, useCase.progress.replayCache.last().status)
    }

    @Test
    fun `successful upload transitions status to SYNCED`() = runTest {
        val state = syncState("uri://1", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "new-cloud-id"

        useCase(userId)

        coVerify {
            syncStateRepo.upsert(
                match { it.status == SyncStatus.SYNCED && it.cloudFileId == "new-cloud-id" },
                userId,
            )
        }
    }

    @Test
    fun `the SYNCED row records the size the device reported when the upload read the file`() = runTest {
        // The row's stored size came from an earlier scan; the file grew before this upload read it. The
        // backed-up row must carry the size of the bytes that went up, or the next reconcile would take
        // the difference for an edit by another app and keep the photo from ever being freed.
        val state = syncState("uri://1", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1").copy(sizeBytes = 2048L)
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "new-cloud-id"

        useCase(userId)

        coVerify {
            syncStateRepo.upsert(
                match { it.status == SyncStatus.SYNCED && it.cloudFileId == "new-cloud-id" && it.sizeBytes == 2048L },
                userId,
            )
        }
    }

    @Test
    fun `StorageFullException stops the upload loop immediately`() = runTest {
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.LOCAL_ONLY),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { localRepo.queryByUri("uri://2") } returns localItem("uri://2")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } throws StorageFullException()

        useCase(userId)

        // After StorageFullException, the second item must NOT be attempted
        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `generic exception on one item does not stop remaining uploads`() = runTest {
        val states = listOf(
            syncState("uri://1", SyncStatus.LOCAL_ONLY),
            syncState("uri://2", SyncStatus.LOCAL_ONLY),
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(states)
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { localRepo.queryByUri("uri://2") } returns localItem("uri://2")
        coEvery { cloudRepo.uploadFile(userId, match { it.uri == "uri://1" }, any(), any(), any(), any()) } throws RuntimeException("network error")
        coEvery { cloudRepo.uploadFile(userId, match { it.uri == "uri://2" }, any(), any(), any(), any()) } returns "cloud-id-2"

        useCase(userId)

        // Both items were attempted; second one succeeded
        coVerify(exactly = 2) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
        coVerify {
            syncStateRepo.upsert(
                match { it.localUri == "uri://2" && it.status == SyncStatus.SYNCED },
                userId,
            )
        }
    }

    @Test
    fun `an empty file leaves the queue and the batch does not count it as attempted`() = runTest {
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://empty", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://empty") } returns localItem("uri://empty")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } throws
            eu.akoos.photos.data.repository.drive.EmptySourceFileException()

        val result = useCase(userId)

        coVerify(exactly = 1) { syncStateRepo.markUnuploadable("uri://empty", any()) }
        assertEquals(0, result.attempted)
        assertFalse(result.allFailed)
    }

    @Test
    fun `a file Drive refuses in three batches where another photo uploads leaves the queue`() = runTest {
        every { syncStateRepo.observeAll(userId) } returns flowOf(
            listOf(syncState("uri://bad", SyncStatus.LOCAL_ONLY), syncState("uri://good", SyncStatus.LOCAL_ONLY)),
        )
        coEvery { localRepo.queryByUri("uri://bad") } returns localItem("uri://bad")
        coEvery { localRepo.queryByUri("uri://good") } returns localItem("uri://good")
        coEvery { cloudRepo.uploadFile(userId, match { it.uri == "uri://bad" }, any(), any(), any(), any()) } throws
            perFileRefusal()
        coEvery { cloudRepo.uploadFile(userId, match { it.uri == "uri://good" }, any(), any(), any(), any()) } returns "cloud-good"

        useCase(userId)
        useCase(userId)
        coVerify(exactly = 0) { syncStateRepo.markUnuploadable("uri://bad", any()) }
        useCase(userId)

        coVerify(exactly = 1) { syncStateRepo.markUnuploadable("uri://bad", any()) }
    }

    @Test
    fun `a refusal no photo of the batch gets past never takes a file off the queue`() = runTest {
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://bad", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://bad") } returns localItem("uri://bad")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } throws perFileRefusal()

        repeat(4) { useCase(userId) }
        val result = useCase(userId)

        coVerify(exactly = 0) { syncStateRepo.markUnuploadable(any(), any()) }
        assertTrue(result.allFailed)
        assertFalse(result.retryWorthwhile)
    }

    @Test
    fun `a batch that failed for any other reason is worth retrying`() = runTest {
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } throws RuntimeException("network error")

        val result = useCase(userId)

        coVerify(exactly = 0) { syncStateRepo.markUnuploadable(any(), any()) }
        assertTrue(result.retryWorthwhile)
    }

    private fun perFileRefusal() = me.proton.core.network.domain.ApiException(
        me.proton.core.network.domain.ApiResult.Error.Http(
            httpCode = 422,
            message = "http 422",
            proton = me.proton.core.network.domain.ApiResult.Error.ProtonData(code = 2001, error = "refused"),
        ),
    )

    @Test
    fun `item with no local file is silently skipped`() = runTest {
        val state = syncState("uri://missing", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://missing") } returns null

        useCase(userId)

        coVerify(exactly = 0) { cloudRepo.uploadFile(any(), any(), any(), any(), any(), any()) }
    }

    // ─── upload workers (#123) ────────────────────────────────────────────────

    @Test
    fun `a batch longer than the upload parallelism uploads every row once, in queue order`() = runTest {
        // A fixed pool of workers walks the queue, so a queue far longer than the pool still reaches
        // every row exactly once, in the order it was queued.
        val uris = (1..8).map { "uri://$it" }
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(uris.map { syncState(it, SyncStatus.LOCAL_ONLY) })
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        val uploaded = mutableListOf<String>()
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } answers {
            uploaded += secondArg<LocalMediaItem>().uri
            "cloud-id"
        }

        val result = useCase(userId)

        assertEquals(uris, uploaded)
        assertEquals(UploadPendingUseCase.Result(attempted = 8, successCount = 8), result)
    }

    @Test
    fun `a stop requested mid-batch lets the running upload finish and starts no more rows`() = runTest {
        val uris = (1..5).map { "uri://$it" }
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(uris.map { syncState(it, SyncStatus.LOCAL_ONLY) })
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        val uploaded = mutableListOf<String>()
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } answers {
            val uri = secondArg<LocalMediaItem>().uri
            uploaded += uri
            // The user taps stop while the second photo is on its way up.
            if (uri == "uri://2") useCase.requestStop()
            "cloud-id"
        }

        val result = useCase(userId)

        assertEquals(listOf("uri://1", "uri://2"), uploaded)
        // The upload in flight when the stop landed still commits, and no later row is even claimed.
        coVerify {
            syncStateRepo.upsert(match { it.localUri == "uri://2" && it.status == SyncStatus.SYNCED }, userId)
        }
        coVerify(exactly = 0) { syncStateRepo.claimForUpload("uri://3") }
        assertEquals(UploadPendingUseCase.Result(attempted = 5, successCount = 2), result)
    }

    @Test
    fun `the upload-time folder filter judges each row by a fresh device scan`() = runTest {
        // Where a queued photo lives now decides whether it still backs up, so the filter reads a scan
        // taken for this pass rather than the shared device list.
        every { syncStateRepo.observeAll(userId) } returns flowOf(
            listOf(syncState("uri://moved", SyncStatus.LOCAL_ONLY), syncState("uri://camera", SyncStatus.LOCAL_ONLY)),
        )
        coEvery { localRepo.freshMedia() } returns listOf(
            localItem("uri://moved").copy(bucketName = "Downloads"),
            localItem("uri://camera"),
        )
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        useCase(userId)

        coVerify(exactly = 1) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
        coVerify(exactly = 1) {
            cloudRepo.uploadFile(userId, match { it.uri == "uri://camera" }, any(), any(), any(), any())
        }
        coVerify(exactly = 0) { localRepo.queryByUri("uri://moved") }
        verify(exactly = 0) { localRepo.observeLocalMedia() }
    }

    @Test
    fun `every exit of a pass closes the upload phase it opened`() = runTest {
        // One pass defers for Wi-Fi before selecting anything; the next, back on Wi-Fi, uploads its two
        // rows. Each opens the phase on entry and closes it with the count it attempted.
        every { mockPrefsRef[SettingsKeys.SYNC_WIFI_ONLY] } returns true
        coEvery { networkObserver.currentlyOnWifi() } returns false
        every { syncStateRepo.observeAll(userId) } returns flowOf(
            listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY), syncState("uri://2", SyncStatus.LOCAL_ONLY)),
        )
        coEvery { localRepo.queryByUri(any()) } answers { localItem(firstArg()) }
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        mockkObject(PerfDiagnostics) {
            every { PerfDiagnostics.mark(any(), any()) } just Runs
            useCase(userId)
            coEvery { networkObserver.currentlyOnWifi() } returns true
            useCase(userId)

            verifyOrder {
                PerfDiagnostics.mark("upload:start", 0)
                PerfDiagnostics.mark("upload:end", 0)
                PerfDiagnostics.mark("upload:start", 0)
                PerfDiagnostics.mark("upload:end", 2)
            }
            verify(exactly = 2) { PerfDiagnostics.mark("upload:start", any()) }
            verify(exactly = 2) { PerfDiagnostics.mark("upload:end", any()) }
        }
    }

    // ─── capture-time handling ────────────────────────────────────────────────

    @Test
    fun `the original capture time flows to the uploaded item and converts to whole seconds`() = runTest {
        // dateTaken stays in ms through the use-case; PhotoUploadService later sends
        // captureTime = dateTaken / 1000L (Proton wire format is seconds). Capture the
        // LocalMediaItem handed to uploadFile and assert that seconds conversion.
        val dateTakenMs = 1_700_000_123_000L // a clean second boundary
        val state = syncState("uri://1", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://1") } returns localItemAt("uri://1", dateTakenMs)
        val itemSlot = slot<LocalMediaItem>()
        coEvery {
            cloudRepo.uploadFile(userId, capture(itemSlot), any(), any(), any(), any())
        } returns "cloud-id"

        useCase(userId)

        assertEquals(dateTakenMs, itemSlot.captured.dateTaken)
        // The exact value PhotoUploadService puts on the wire.
        assertEquals(1_700_000_123L, itemSlot.captured.dateTaken / 1000L)
    }

    @Test
    fun `strip-timestamp floors the uploaded capture time to upload time, discarding the original`() = runTest {
        // STRIP_ON_UPLOAD + STRIP_TIMESTAMP rewrites the photo's capture time to "now" so the cloud
        // metadata can't reconstruct when the shot was taken. Assert the dateTaken handed to uploadFile
        // is the upload moment (≈ now), NOT the original 2019 timestamp.
        every { mockPrefsRef[SettingsKeys.STRIP_ON_UPLOAD] } returns true
        every { mockPrefsRef[SettingsKeys.STRIP_TIMESTAMP] } returns true

        val originalMs = 1_550_000_000_000L // 2019-02-12, clearly not "now"
        val state = syncState("uri://1", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://1") } returns localItemAt("uri://1", originalMs)
        val itemSlot = slot<LocalMediaItem>()
        coEvery {
            cloudRepo.uploadFile(userId, capture(itemSlot), any(), any(), any(), any())
        } returns "cloud-id"

        val before = System.currentTimeMillis()
        // Neutralise the strip helpers (real Android file I/O this JVM fixture can't run) only for the
        // duration of this call; the block unmocks synchronously on exit so no object mock leaks to
        // another test. A null strip result routes the upload to the original bytes, which computeSha1
        // still hashes, so the capture-time flooring under test is exercised end-to-end.
        withStrippingNeutralised { useCase(userId) }
        val after = System.currentTimeMillis()

        val sent = itemSlot.captured.dateTaken
        assertNotEquals("strip-timestamp must discard the original capture time", originalMs, sent)
        // Floored to the upload moment — inside the [before, after] window the call spanned.
        assertTrue("sent=$sent should be >= $before", sent >= before)
        assertTrue("sent=$sent should be <= $after", sent <= after)
    }

    @Test
    fun `capture time is preserved when only GPS is stripped (strip-timestamp off)`() = runTest {
        // Stripping GPS but NOT timestamp must leave the capture time intact — the floor only applies
        // when STRIP_TIMESTAMP is on. Guards against an over-broad "any strip floors the date" bug.
        every { mockPrefsRef[SettingsKeys.STRIP_ON_UPLOAD] } returns true
        every { mockPrefsRef[SettingsKeys.STRIP_GPS] } returns true
        every { mockPrefsRef[SettingsKeys.STRIP_TIMESTAMP] } returns false

        val originalMs = 1_550_000_000_000L
        val state = syncState("uri://1", SyncStatus.LOCAL_ONLY)
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(state))
        coEvery { localRepo.queryByUri("uri://1") } returns localItemAt("uri://1", originalMs)
        val itemSlot = slot<LocalMediaItem>()
        coEvery {
            cloudRepo.uploadFile(userId, capture(itemSlot), any(), any(), any(), any())
        } returns "cloud-id"

        withStrippingNeutralised { useCase(userId) }

        assertEquals(originalMs, itemSlot.captured.dateTaken)
    }

    // ─── compression tiers (#108) ─────────────────────────────────────────────

    @Test
    fun `photo compression reads the photo tier not the video tier`() = runTest {
        // The two tiers are independent keys. The photo path must hand the image compressor the PHOTO
        // tier even when the (distinct) video tier is set to something else.
        every { mockPrefsRef[SettingsKeys.COMPRESS_ON_UPLOAD] } returns true
        every { mockPrefsRef[SettingsKeys.COMPRESS_UPLOAD_TIER] } returns UploadCompressionTier.LIGHT.ordinal
        every { mockPrefsRef[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] } returns UploadCompressionTier.SPACE_SAVER.ordinal
        every { syncStateRepo.observeAll(userId) } returns
            flowOf(listOf(syncState("uri://img", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://img") } returns localItem("uri://img")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"

        val photoTierSlot = slot<UploadCompressionTier>()
        // The compressor produces nothing so the upload proceeds with the original bytes; the test only
        // cares which tier the branch hands it. mockkObject unmocks on block exit.
        mockkObject(UploadImageCompressor) {
            every { UploadImageCompressor.skipsCompressionForGainMap(any(), any(), any(), any()) } returns false
            every {
                UploadImageCompressor.compress(any(), any(), capture(photoTierSlot), any())
            } returns UploadImageCompressor.Outcome(null, CompressionSkipReason.NOT_SMALLER, 1024L)
            useCase(userId)
        }

        assertEquals(UploadCompressionTier.LIGHT, photoTierSlot.captured)
    }

    @Test
    fun `a compressed heic uploads under a jpeg name and type that match its bytes`() = runTest {
        every { mockPrefsRef[SettingsKeys.COMPRESS_ON_UPLOAD] } returns true
        val heic = LocalMediaItem(
            uri = "uri://heic", dateTaken = 1000L, displayName = "IMG_0007.HEIC",
            mimeType = "image/heic", sizeBytes = 4096L, bucketName = "Camera",
        )
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://heic", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://heic") } returns heic
        val sent = slot<LocalMediaItem>()
        coEvery { cloudRepo.uploadFile(userId, capture(sent), any(), any(), any(), any()) } returns "cloud-id"
        val temp = java.io.File.createTempFile("compressed_", ".jpg").apply { writeBytes(ByteArray(100)) }
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers {
            mockk<Uri> { every { this@mockk.toString() } returns "file://" + firstArg<java.io.File>().path }
        }
        mockkObject(UploadImageCompressor) {
            every { UploadImageCompressor.skipsCompressionForGainMap(any(), any(), any(), any()) } returns false
            every { UploadImageCompressor.compress(any(), any(), any(), any()) } returns
                UploadImageCompressor.Outcome(temp, null, 4096L)
            useCase(userId)
        }
        io.mockk.unmockkStatic(Uri::class)

        assertEquals("IMG_0007.JPG", sent.captured.displayName)
        assertEquals("image/jpeg", sent.captured.mimeType)
        assertEquals(100L, sent.captured.sizeBytes)
        temp.delete()
    }

    @Test
    fun `a compressed mov uploads under an mp4 name and type that match its bytes`() = runTest {
        every { mockPrefsRef[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns true
        val mov = videoItem("uri://mov").copy(displayName = "IMG_0001.MOV", mimeType = "video/quicktime")
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://mov", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.freshMedia() } returns listOf(mov)
        coEvery { localRepo.queryByUri("uri://mov") } returns mov
        val sent = slot<LocalMediaItem>()
        coEvery { cloudRepo.uploadFile(userId, capture(sent), any(), any(), any(), any()) } returns "cloud-id"
        val temp = java.io.File.createTempFile("videocompress_", ".mp4").apply { writeBytes(ByteArray(10)) }
        coEvery {
            videoCompression.compress(any(), any(), any(), any(), any(), any())
        } returns VideoUploadCompression.Attempt(temp, CompressionOutcome.COMPRESSED, null, 10_000_000L, "video/avc", 10L)
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers {
            mockk<Uri> { every { this@mockk.toString() } returns "file://" + firstArg<java.io.File>().path }
        }

        useCase(userId)
        io.mockk.unmockkStatic(Uri::class)

        assertEquals("IMG_0001.MP4", sent.captured.displayName)
        assertEquals("video/mp4", sent.captured.mimeType)
        temp.delete()
    }

    @Test
    fun `video compression plans with the video tier, distinct from the photo tier`() = runTest {
        every { mockPrefsRef[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns true
        every { mockPrefsRef[SettingsKeys.COMPRESS_UPLOAD_TIER] } returns UploadCompressionTier.LIGHT.ordinal
        every { mockPrefsRef[SettingsKeys.COMPRESS_UPLOAD_TIER_VIDEO] } returns UploadCompressionTier.SPACE_SAVER.ordinal
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://vid", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.freshMedia() } returns listOf(videoItem("uri://vid"))
        coEvery { localRepo.queryByUri("uri://vid") } returns videoItem("uri://vid")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"
        val profile = slot<VideoCompressionProfile>()
        coEvery {
            videoCompression.compress(any(), capture(profile), any(), any(), any(), any())
        } returns skippedAttempt()

        useCase(userId)

        assertEquals(UploadCompressionTier.SPACE_SAVER, profile.captured.tier)
        assertEquals(VideoCodecChoice.KEEP_SOURCE, profile.captured.codec)
    }

    @Test
    fun `photos keep uploading in parallel while a video transcodes`() = runTest {
        // Two videos and three photos. The transcode is held open, and each photo upload returns only
        // once all three are in flight at the same time, which needs every upload slot: the videos
        // must hand theirs back while they transcode or wait for the transcode gate.
        every { mockPrefsRef[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns true
        val uris = listOf("uri://v1", "uri://v2", "uri://p1", "uri://p2", "uri://p3")
        every { syncStateRepo.observeAll(userId) } returns flowOf(uris.map { syncState(it, SyncStatus.LOCAL_ONLY) })
        val items = uris.map { if (it.startsWith("uri://v")) videoItem(it) else localItem(it) }
        coEvery { localRepo.freshMedia() } returns items
        coEvery { localRepo.queryByUri(any()) } answers { items.first { it.uri == firstArg<String>() } }

        val transcodeRelease = CompletableDeferred<Unit>()
        coEvery {
            videoCompression.compress(any(), any(), any(), any(), any(), any())
        } coAnswers {
            transcodeRelease.await()
            skippedAttempt()
        }
        val photosInFlight = java.util.concurrent.atomic.AtomicInteger(0)
        val allPhotosInFlight = CompletableDeferred<Unit>()
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } coAnswers {
            val item = arg<LocalMediaItem>(1)
            if (item.mimeType.startsWith("image/")) {
                if (photosInFlight.incrementAndGet() == 3) allPhotosInFlight.complete(Unit)
                allPhotosInFlight.await()
            }
            "cloud-" + item.uri
        }

        val batch = launch { useCase(userId) }
        // The uploads run on real worker threads, so the wait is measured in real time: a virtual-time
        // timeout under runTest fires at once whenever the test scheduler has nothing else to run.
        withContext(Dispatchers.Default.limitedParallelism(1)) {
            withTimeout(10_000L) { allPhotosInFlight.await() }
        }
        // The photos made it through while the transcode was still running.
        assertTrue(!transcodeRelease.isCompleted)
        transcodeRelease.complete(Unit)
        batch.join()
        coVerify(exactly = 5) { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a compressed video is queued around its transcode and then encrypts`() = runTest {
        every { mockPrefsRef[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns true
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://vid", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.freshMedia() } returns listOf(videoItem("uri://vid"))
        coEvery { localRepo.queryByUri("uri://vid") } returns videoItem("uri://vid")
        coEvery { cloudRepo.uploadFile(userId, any(), any(), any(), any(), any()) } returns "cloud-id"
        val temp = java.io.File.createTempFile("videocompress_", ".mp4").apply { writeBytes(ByteArray(10)) }
        coEvery {
            videoCompression.compress(any(), any(), any(), any(), any(), any())
        } coAnswers {
            val onPlanned = arg<(VideoCompressionPlan.Transcode) -> Unit>(4)
            val onProgress = arg<(VideoUploadCompressor.Progress) -> Unit>(5)
            onPlanned(transcodePlan())
            onProgress(VideoUploadCompressor.Progress(0.5f, VideoCodec.HEVC, 1.8f))
            VideoUploadCompression.Attempt(temp, CompressionOutcome.COMPRESSED, null, 10_000_000L, "video/hevc", 10L)
        }
        val frames = mutableListOf<UploadProgress>()
        val collector = launch { useCase.progress.collect { frames += it } }
        // android.net.Uri is a stub on the JVM; the upload path turns the compressed temp into a
        // file:// URI string, so hand back a real-looking one.
        mockkStatic(Uri::class)
        every { Uri.fromFile(any()) } answers {
            mockk<Uri> { every { this@mockk.toString() } returns "file://" + firstArg<java.io.File>().path }
        }

        useCase(userId)
        advanceUntilIdle()
        collector.cancel()
        io.mockk.unmockkStatic(Uri::class)

        val statuses = frames.filter { it.uri == "uri://vid" }.map { it.status }
            .fold(mutableListOf<UploadStatus>()) { acc, st -> if (acc.lastOrNull() != st) acc += st; acc }
        assertEquals(
            listOf(
                UploadStatus.Encrypting, UploadStatus.Queued, UploadStatus.Compressing, UploadStatus.Queued,
                UploadStatus.Encrypting, UploadStatus.Done,
            ),
            statuses,
        )
        val compressing = frames.filter { it.status == UploadStatus.Compressing }
        assertEquals("video/hevc", compressing.last().compressCodecMime)
        assertTrue(compressing.any { it.compressFraction == 0.5f && it.compressSpeedX == 1.8f })
        temp.delete()
    }

    private fun videoItem(uri: String) = LocalMediaItem(
        uri = uri,
        dateTaken = 1000L,
        displayName = "clip.mp4",
        mimeType = "video/mp4",
        sizeBytes = 10_000_000L,
        bucketName = "Camera",
    )

    // ── A device file another app changed ──

    private val changedStore = InMemoryChangedCopyReplaceStore()
    private val linkCheck = mockk<CloudLinkCheck>()

    private fun replacingUseCase(): UploadPendingUseCase {
        val replacer = eu.akoos.photos.data.upload.ChangedCopyReplacer(
            cloudRepo, syncStateRepo, changedStore, mockk(relaxed = true), linkCheck, mockk(relaxed = true),
        )
        return UploadPendingUseCase(
            syncStateRepo, localRepo, cloudRepo, mockk(relaxed = true), networkObserver,
            mockk(relaxed = true), uploadAlbumTargetDao, mockk(relaxed = true), mockk(relaxed = true),
            UploadStructuralStripper(context), UploadCompressionStep(context, UploadStructuralStripper(context), videoCompression), context,
            kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined + kotlinx.coroutines.CoroutineExceptionHandler { _, _ -> }),
            eu.akoos.photos.util.AlbumListEventBus(),
            changedCopyReplacer = replacer,
        )
    }

    private fun changedFileOf(driveFacts: DriveLinkFacts?) {
        changedStore.entries["uri://1"] = PendingChangedCopy("uri://1", "old", "sha")
        every { syncStateRepo.observeAll(userId) } returns flowOf(listOf(syncState("uri://1", SyncStatus.LOCAL_ONLY)))
        coEvery { localRepo.queryByUri("uri://1") } returns localItem("uri://1")
        coEvery { linkCheck.facts(userId, "old") } returns driveFacts
        coEvery { linkCheck.isLive(userId, "old") } returns true
        coEvery { cloudRepo.cloudPhotosByLinkIds(userId, listOf("old")) } returns listOf(
            CloudPhoto("old", "s", "v", 1_600_000_000L, "Trip.jpg", "image/jpeg", 10L, null, "r"),
        )
        coEvery { cloudRepo.deleteFiles(userId, listOf("old")) } returns
            eu.akoos.photos.data.repository.drive.CloudTrashOutcome(setOf("old"), emptySet())
    }

    private fun liveFacts(tags: Set<Int> = emptySet()) = DriveLinkFacts(true, "image/jpeg", tags, false, 1_600_000_000L)

    @Test
    fun `a changed file goes up under its Drive name and capture time, marked as replacing its Drive copy`() = runTest {
        changedFileOf(liveFacts())
        val sent = slot<LocalMediaItem>()
        val xAttr = slot<eu.akoos.photos.data.repository.drive.UploadXAttrMetadata>()
        coEvery { cloudRepo.uploadFile(userId, capture(sent), any(), any(), capture(xAttr), any()) } returns "new"

        replacingUseCase()(userId)

        assertEquals("old", xAttr.captured.replacesLinkId)
        assertEquals("Trip.jpg", sent.captured.displayName)
        assertEquals(1_600_000_000_000L, sent.captured.dateTaken)
        coVerify(exactly = 1) { cloudRepo.deleteFiles(userId, listOf("old")) }
        assertTrue(changedStore.entries.isEmpty())
    }

    @Test
    fun `a changed Live Photo is not uploaded and its file stays on the Drive copy`() = runTest {
        changedFileOf(liveFacts(tags = setOf(3)))

        replacingUseCase()(userId)

        coVerify(exactly = 0) { cloudRepo.uploadFile(any(), any(), any(), any(), any(), any()) }
        coVerify {
            syncStateRepo.upsert(match { it.cloudFileId == "old" && it.status == SyncStatus.SYNCED && it.backedUpAtMs == null }, userId)
        }
        coVerify(exactly = 0) { cloudRepo.deleteFiles(any(), any()) }
        assertTrue(changedStore.entries.isEmpty())
    }

    @Test
    fun `a changed file whose Drive copy is gone counts as removed from Drive`() = runTest {
        changedFileOf(null)

        replacingUseCase()(userId)

        coVerify(exactly = 0) { cloudRepo.uploadFile(any(), any(), any(), any(), any(), any()) }
        coVerify { syncStateRepo.markRemovedFromDrive("uri://1") }
        assertTrue(changedStore.entries.isEmpty())
    }

    @Test
    fun `a changed file already up from a stopped run is linked, not sent again, and replaces its Drive copy`() = runTest {
        changedFileOf(liveFacts())
        coEvery { cloudRepo.findUploadedPhoto(userId, "Trip.jpg", any()) } returns "new"

        replacingUseCase()(userId)

        coVerify(exactly = 0) { cloudRepo.uploadFile(any(), any(), any(), any(), any(), any()) }
        coVerify { syncStateRepo.upsert(match { it.cloudFileId == "new" && it.status == SyncStatus.SYNCED }, userId) }
        coVerify(exactly = 1) { cloudRepo.deleteFiles(userId, listOf("old")) }
    }

    private fun skippedAttempt() =
        VideoUploadCompression.Attempt(null, CompressionOutcome.SKIPPED, CompressionSkipReason.ALREADY_EFFICIENT)

    private fun transcodePlan() = VideoCompressionPlan.Transcode(
        codec = VideoCodec.HEVC, plannedFallback = null, hardware = true, scaleToShortSide = 0,
        frameRateCap = null, hdr = HdrHandling.SDR_SOURCE, targetBitrate = 3_500_000,
    )

    /**
     * Runs [block] with [ExifHelper]'s strip entry points stubbed to a clean no-op, unmocking on exit
     * (the scoped [mockkObject] form). The strip helpers do real Android temp-file / EXIF / MIME work
     * that a plain JVM fixture can't run; the capture-time tests only need the flooring branch (which
     * runs before the strip fork), so a null / Failed strip result simply uploads the original bytes.
     */
    private inline fun withStrippingNeutralised(block: () -> Unit) {
        mockkObject(ExifHelper) {
            every { ExifHelper.stripToTempFile(any(), any(), any<MetadataStripConfig>()) } returns null
            every {
                ExifHelper.stripFieldsInPlace(any(), any(), any<MetadataStripConfig>(), any())
            } returns StripResult.Failed
            block()
        }
    }
}
