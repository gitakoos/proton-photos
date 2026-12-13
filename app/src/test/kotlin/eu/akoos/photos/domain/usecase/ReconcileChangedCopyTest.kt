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
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.PhotoPairingRow
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.upload.LocalRewrites
import eu.akoos.photos.data.upload.OwnWriteJournal
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DeviceMediaScan
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.domain.repository.PendingChangedCopy
import eu.akoos.photos.domain.repository.SyncStateRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** A backed-up file another app changed is queued to take its Drive copy's place, and that copy is held for it. */
class ReconcileChangedCopyTest {

    @get:Rule
    val folder = TemporaryFolder()

    private lateinit var localRepo: LocalMediaRepository
    private lateinit var cloudRepo: DrivePhotoRepository
    private lateinit var syncStateRepo: SyncStateRepository
    private lateinit var listingDao: PhotoListingDao
    private lateinit var journal: OwnWriteJournal
    private val store = InMemoryChangedCopyReplaceStore(baseline = BASELINE)
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val userId = UserId("test-user")
    private val written = slot<List<SyncState>>()
    private val guarded = slot<List<SyncState>>()
    private lateinit var useCase: ReconcileSyncStateUseCase
    private lateinit var context: Context

    @Before
    fun setUp() {
        LocalRewrites.clear()
        localRepo = mockk()
        coEvery { localRepo.confirmedGone(any()) } answers { firstArg<Collection<String>>().toSet() }
        coEvery { localRepo.fileStamp(any()) } returns null
        cloudRepo = mockk(relaxed = true)
        every { cloudRepo.cloudContentHash(any()) } answers { "hmac-${firstArg<String>()}" }
        syncStateRepo = mockk(relaxed = true)
        coEvery { syncStateRepo.upsertAll(capture(written), userId) } returns Unit
        coEvery { syncStateRepo.updateDomainColumnsIfNotSyncedWithCloudAll(capture(guarded), userId) } returns emptySet()
        syncStateRepo.answerReadsFromObserveAll()
        listingDao = mockk()
        journal = OwnWriteJournal(folder.newFile("own_device_writes"))

        val prefs = mockk<Preferences>(relaxed = true)
        val dataStore = mockk<DataStore<Preferences>>()
        mockkStatic("eu.akoos.photos.data.preferences.SettingsDataStoreKt")
        context = mockk<Context>()
        every { context.settingsDataStore } returns dataStore
        every { dataStore.data } returns flowOf(prefs)
        every { prefs[SettingsKeys.SYNC_FOLDER_NAMES] } returns setOf("Camera")
        every { prefs[SettingsKeys.BACKUP_EVERYTHING] } returns false
        every { prefs[SettingsKeys.EXCLUDED_FOLDER_NAMES] } returns emptySet()
        every { prefs[SettingsKeys.STRIP_ON_UPLOAD] } returns false
        every { prefs[SettingsKeys.COMPRESS_ON_UPLOAD] } returns false
        every { prefs[SettingsKeys.COMPRESS_VIDEO_ON_UPLOAD] } returns false
        every { prefs.asMap() } returns emptyMap()

        useCase = ReconcileSyncStateUseCase(
            localRepo, cloudRepo, syncStateRepo, listingDao, context, appScope,
            InMemoryShortCloudCopyStore(), FakeClaimedSizes(), changedCopies = store, ownWrites = journal,
        )
    }

    @After
    fun tearDown() {
        appScope.cancel()
        LocalRewrites.clear()
    }

    private fun device(uri: String, size: Long, modifiedSec: Long = 0L) = LocalMediaItem(
        uri = uri,
        dateTaken = 1000L,
        displayName = "${uri.substringAfterLast('/')}.jpg",
        mimeType = "image/jpeg",
        sizeBytes = size,
        bucketName = "Camera",
        dateModified = modifiedSec,
    )

    private fun row(uri: String, cloudId: String?, localHash: String, size: Long, basis: Int = LinkBasis.PROVEN) = SyncState(
        localUri = uri,
        cloudFileId = cloudId,
        localHash = localHash,
        cloudHash = null,
        status = SyncStatus.SYNCED,
        lastSyncAttemptMs = 0L,
        lastSyncSuccessMs = 0L,
        backedUpAtMs = STAMP,
        sizeBytes = size,
        linkBasis = basis,
    )

    private fun cloud(linkId: String, contentHash: String, name: String = "cloud-$linkId.jpg", captureSec: Long = 99L) =
        PhotoPairingRow(linkId = linkId, contentHash = contentHash, captureTime = captureSec, displayName = name, sizeBytes = 1_000_000L)

    private suspend fun pass(devices: List<LocalMediaItem>, rows: List<SyncState>, listing: List<PhotoPairingRow>) {
        coEvery { localRepo.freshScan() } returns DeviceMediaScan(devices, complete = true)
        coEvery { listingDao.getOwnStreamPairingRows(userId.id) } returns listing
        every { syncStateRepo.observeAll(userId) } returns flowOf(rows)
        useCase(userId).toList()
    }

    private fun queuedToReplace(uri: String) {
        coVerify {
            syncStateRepo.upsert(
                match { it.localUri == uri && it.status == SyncStatus.LOCAL_ONLY && it.cloudFileId == null && it.backedUpAtMs == null },
                userId,
            )
        }
        coVerify { syncStateRepo.markQueued(uri, QueueSource.AUTO_FOLDER, any()) }
    }

    @Test
    fun `a file whose size changed is queued to replace its Drive copy`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "edited"

        pass(listOf(device("uri://1", 2048L)), listOf(row("uri://1", "L1", "orig", 1024L)), listOf(cloud("L1", "hmac-orig")))

        assertEquals(PendingChangedCopy("uri://1", "L1", "edited"), store.entries["uri://1"])
        queuedToReplace("uri://1")
        assertTrue(written.captured.none { it.localUri == "uri://1" })
    }

    @Test
    fun `a file changed at the same size after the baseline is found by its modified time`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "rotated"

        pass(
            listOf(device("uri://1", 1024L, modifiedSec = (BASELINE + 60_000L) / 1000L)),
            listOf(row("uri://1", "L1", "orig", 1024L)),
            listOf(cloud("L1", "hmac-orig")),
        )

        assertEquals("L1", store.entries["uri://1"]?.oldLinkId)
        queuedToReplace("uri://1")
    }

    @Test
    fun `a same-size change from before the baseline is never read`() = runTest {
        pass(
            listOf(device("uri://1", 1024L, modifiedSec = (BASELINE - 60_000L) / 1000L)),
            listOf(row("uri://1", "L1", "orig", 1024L)),
            listOf(cloud("L1", "hmac-orig")),
        )

        coVerify(exactly = 0) { localRepo.sha1(any()) }
        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun `an unchanged file with a new modified time is read once`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "orig"
        val devices = listOf(device("uri://1", 1024L, modifiedSec = (BASELINE + 60_000L) / 1000L))
        val rows = listOf(row("uri://1", "L1", "orig", 1024L))

        pass(devices, rows, listOf(cloud("L1", "hmac-orig")))
        pass(devices, rows, listOf(cloud("L1", "hmac-orig")))

        coVerify(exactly = 1) { localRepo.sha1("uri://1") }
        assertEquals(STAMP, written.captured.single().backedUpAtMs)
    }

    @Test
    fun `an unchanged file found before a restart is not read again after it`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "orig"
        val devices = listOf(device("uri://1", 1024L, modifiedSec = (BASELINE + 60_000L) / 1000L))
        val rows = listOf(row("uri://1", "L1", "orig", 1024L))
        val checks = eu.akoos.photos.data.upload.UnchangedCheckStore(folder.newFile("unchanged_checks"))
        useCase = restartedUseCase(checks)
        pass(devices, rows, listOf(cloud("L1", "hmac-orig")))

        useCase = restartedUseCase(checks)
        pass(devices, rows, listOf(cloud("L1", "hmac-orig")))

        coVerify(exactly = 1) { localRepo.sha1("uri://1") }
    }

    @Test
    fun `a file found unchanged is read again after a restart once its modified time moves`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "orig"
        val rows = listOf(row("uri://1", "L1", "orig", 1024L))
        val checks = eu.akoos.photos.data.upload.UnchangedCheckStore(folder.newFile("unchanged_checks"))
        useCase = restartedUseCase(checks)
        pass(listOf(device("uri://1", 1024L, modifiedSec = (BASELINE + 60_000L) / 1000L)), rows, listOf(cloud("L1", "hmac-orig")))

        useCase = restartedUseCase(checks)
        pass(listOf(device("uri://1", 1024L, modifiedSec = (BASELINE + 120_000L) / 1000L)), rows, listOf(cloud("L1", "hmac-orig")))

        coVerify(exactly = 2) { localRepo.sha1("uri://1") }
    }

    private fun restartedUseCase(checks: eu.akoos.photos.data.upload.UnchangedCheckStore) = ReconcileSyncStateUseCase(
        localRepo, cloudRepo, syncStateRepo, listingDao, context, appScope,
        InMemoryShortCloudCopyStore(), FakeClaimedSizes(), changedCopies = store, ownWrites = journal, unchangedChecks = checks,
    )

    @Test
    fun `a rewrite this app recorded on the row replaces nothing`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "metadata-written"

        pass(
            listOf(device("uri://1", 2048L)),
            listOf(row("uri://1", "L1", "orig", 1024L).copy(originalHash = "metadata-written")),
            listOf(cloud("L1", "hmac-orig")),
        )

        assertTrue(store.entries.isEmpty())
        assertEquals(STAMP, written.captured.single().backedUpAtMs)
    }

    @Test
    fun `a rewrite this app began but never recorded replaces nothing`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "written"
        val began = journal.started("uri://1", nowMs = BASELINE + 60_000L)

        pass(
            listOf(device("uri://1", 2048L, modifiedSec = (began + 1_000L) / 1000L)),
            listOf(row("uri://1", "L1", "orig", 1024L)),
            listOf(cloud("L1", "hmac-orig")),
        )

        assertTrue(store.entries.isEmpty())
        assertNull(written.captured.single().backedUpAtMs)
        assertEquals("L1", written.captured.single().cloudFileId)
    }

    @Test
    fun `a file linked by name alone keeps its old copy`() = runTest {
        coEvery { localRepo.sha1("uri://1") } returns "edited"

        pass(
            listOf(device("uri://1", 2048L)),
            listOf(row("uri://1", "L1", "orig", 1024L, basis = LinkBasis.NAME)),
            listOf(cloud("L1", "hmac-orig", name = "1.jpg", captureSec = 1L)),
        )

        assertTrue(store.entries.isEmpty())
    }

    @Test
    fun `a held Drive copy is never paired to its file by name and capture time`() = runTest {
        store.entries["uri://1"] = PendingChangedCopy("uri://1", "L1", "edited")

        pass(
            listOf(device("uri://1", 2048L)),
            listOf(row("uri://1", null, "edited", 2048L).copy(status = SyncStatus.LOCAL_ONLY, backedUpAtMs = null)),
            listOf(cloud("L1", "hmac-orig", name = "1.jpg", captureSec = 1L)),
        )

        assertNull(guarded.captured.single().cloudFileId)
        assertEquals(SyncStatus.LOCAL_ONLY, guarded.captured.single().status)
    }

    @Test
    fun `without a held entry the same file pairs by name and capture time`() = runTest {
        pass(
            listOf(device("uri://1", 2048L)),
            listOf(row("uri://1", null, "edited", 2048L).copy(status = SyncStatus.LOCAL_ONLY, backedUpAtMs = null)),
            listOf(cloud("L1", "hmac-orig", name = "1.jpg", captureSec = 1L)),
        )

        assertEquals("L1", written.captured.single().cloudFileId)
    }

    private companion object {
        const val STAMP = 5_000L
        const val BASELINE = 1_700_000_000_000L
    }
}
