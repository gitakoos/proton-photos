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

package eu.akoos.photos.presentation.editor

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.db.entity.SyncStateEntity
import eu.akoos.photos.data.repository.SyncStateRepositoryImpl
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.usecase.StaleUploadClaims
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins the row an editor save holds on the copy it uploads itself ([EditUploadClaim]): an UPLOADING row with
 * no cloud copy, which reconcile and the upload pass leave alone, so one save is one upload. The reset of a
 * dead process's claims runs before it and so never resets it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditUploadClaimTest {

    private lateinit var db: TestDatabase
    private lateinit var dao: SyncStateDao
    private lateinit var repo: SyncStateRepositoryImpl
    private val user = UserId("user1")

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

    private fun editClaim(queueForRetry: Boolean) =
        EditUploadClaim(repo, StaleUploadClaims(repo), user, queueForRetry, now = { 42L })

    @Test
    fun `a claim holds the copy as uploading with no cloud copy`() = runTest {
        editClaim(queueForRetry = false).claim("uri://copy", localHash = "h", sizeBytes = 7L)

        val row = dao.getByUri("uri://copy")!!
        assertEquals(SyncStatus.UPLOADING, row.status)
        assertNull(row.cloudFileId)
        assertEquals("h", row.localHash)
        assertEquals(7L, row.sizeBytes)
    }

    @Test
    fun `a claim queued for retry carries the editor's upload intent`() = runTest {
        editClaim(queueForRetry = true).claim("uri://copy")

        val row = dao.getByUri("uri://copy")!!
        assertTrue(row.queued)
        assertEquals(QueueSource.EDITOR, row.queueSource)
        assertEquals(42L, row.queuedAt)
    }

    @Test
    fun `a claim not queued for retry leaves the row unqueued`() = runTest {
        editClaim(queueForRetry = false).claim("uri://copy")

        assertFalse(dao.getByUri("uri://copy")!!.queued)
    }

    @Test
    fun `claiming first frees a dead process's claim and keeps its own`() = runTest {
        dao.upsert(
            SyncStateEntity(
                localUri = "uri://dead",
                userId = "user1",
                cloudFileId = null,
                localHash = "",
                cloudHash = null,
                status = SyncStatus.UPLOADING,
                lastSyncAttemptMs = 0L,
                lastSyncSuccessMs = null,
                backedUpAtMs = null,
                sizeBytes = 1L,
            ),
        )

        editClaim(queueForRetry = false).claim("uri://copy")

        assertEquals(SyncStatus.LOCAL_ONLY, dao.getByUri("uri://dead")!!.status)
        assertEquals(SyncStatus.UPLOADING, dao.getByUri("uri://copy")!!.status)
    }

    @Test
    fun `releasing drops the row of a copy whose save failed`() = runTest {
        val claim = editClaim(queueForRetry = true)
        claim.claim("uri://copy")

        claim.release()

        assertNull(dao.getByUri("uri://copy"))
        assertNull(claim.placeholder)
    }
}
