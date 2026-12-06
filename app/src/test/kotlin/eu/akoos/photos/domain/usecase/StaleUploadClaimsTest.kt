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
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.db.entity.SyncStateEntity
import eu.akoos.photos.data.repository.SyncStateRepositoryImpl
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.SyncStateRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the once-per-process reset of upload claims a dead process left ([StaleUploadClaims]): the first call
 * frees them for the backup, and a claim made after it (an editor uploading its own copy) is never taken for a
 * stale one by a later upload pass, which would upload that copy a second time.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StaleUploadClaimsTest {

    private lateinit var db: TestDatabase
    private lateinit var dao: SyncStateDao
    private lateinit var repo: SyncStateRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        dao = db.syncStateDao()
        repo = SyncStateRepositoryImpl(dao)
    }

    @After
    fun tearDown() = db.close()

    private fun uploading(uri: String) = SyncStateEntity(
        localUri = uri,
        userId = "user1",
        cloudFileId = null,
        localHash = "",
        cloudHash = null,
        status = SyncStatus.UPLOADING,
        lastSyncAttemptMs = 0L,
        lastSyncSuccessMs = null,
        backedUpAtMs = null,
        sizeBytes = 1024L,
    )

    /** A repository whose reset is held at [gate] and counted. */
    private class GatedReset(private val real: SyncStateRepository) : SyncStateRepository by real {
        val gate = CompletableDeferred<Unit>()
        var resets = 0

        override suspend fun resetStaleUploadingClaims() {
            resets++
            gate.await()
            real.resetStaleUploadingClaims()
        }
    }

    @Test
    fun `the first call frees a claim a dead process left`() = runTest {
        dao.upsert(uploading("uri://dead"))

        StaleUploadClaims(repo).recoverOnce()

        assertEquals(SyncStatus.LOCAL_ONLY, dao.getByUri("uri://dead")!!.status)
    }

    @Test
    fun `a claim made after the first call survives every later call`() = runTest {
        val claims = StaleUploadClaims(repo)
        claims.recoverOnce()
        dao.upsert(uploading("uri://editor-copy"))

        claims.recoverOnce()

        assertEquals(SyncStatus.UPLOADING, dao.getByUri("uri://editor-copy")!!.status)
    }

    @Test
    fun `a caller that arrives during the reset waits for it, and the reset runs once`() = runTest {
        dao.upsert(uploading("uri://dead"))
        val gated = GatedReset(repo)
        val claims = StaleUploadClaims(gated)
        launch { claims.recoverOnce() }
        runCurrent()

        val second = launch { claims.recoverOnce() }
        runCurrent()
        assertFalse("the second caller must wait for the running reset", second.isCompleted)

        gated.gate.complete(Unit)
        advanceUntilIdle()
        assertTrue(second.isCompleted)
        assertEquals(1, gated.resets)
        assertEquals(SyncStatus.LOCAL_ONLY, dao.getByUri("uri://dead")!!.status)
    }
}
