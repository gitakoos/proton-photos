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

package eu.akoos.photos.data.repository.drive

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.db.entity.CloudAlbumEntity
import eu.akoos.photos.domain.entity.Album
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The owned album cache follows a completed listing, an empty one included, and is left alone by a
 * listing that fails, stops early or is cancelled.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OwnedAlbumCacheRefreshTest {

    private lateinit var db: TestDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
    }

    @After
    fun tearDown() = db.close()

    private suspend fun seedCache() {
        db.cloudAlbumDao().upsertAll(
            listOf(
                CloudAlbumEntity(linkId = "trip", name = "Trip", photoCount = 3, lastFetchedMs = 1_000L),
                CloudAlbumEntity(linkId = "pets", name = "Pets", photoCount = 2, lastFetchedMs = 1_000L),
                CloudAlbumEntity(linkId = "theirs", name = "Theirs", photoCount = 1, sharedByEmail = "friend@example.com", lastFetchedMs = 1_000L),
            ),
        )
    }

    private suspend fun cachedIds(): Set<String> =
        (db.cloudAlbumDao().getOwned() + db.cloudAlbumDao().getSharedWithMe()).map { it.linkId }.toSet()

    private fun album(linkId: String) =
        Album(linkId = linkId, name = linkId, photoCount = 1, coverLinkId = null, lastActivityTimeMs = null)

    @Test
    fun `a completed empty listing drops every owned album and keeps the shared ones`() = runTest {
        seedCache()

        refreshOwnedAlbumCache(db.cloudAlbumDao(), listingStartedMs = 5_000L, nowMs = { 6_000L }) { emptyList() }

        assertEquals(setOf("theirs"), cachedIds())
    }

    @Test
    fun `a completed listing keeps the albums it returned and drops the rest`() = runTest {
        seedCache()

        refreshOwnedAlbumCache(db.cloudAlbumDao(), listingStartedMs = 5_000L, nowMs = { 6_000L }) { listOf(album("trip")) }

        assertEquals(setOf("trip", "theirs"), cachedIds())
    }

    @Test
    fun `a failed listing leaves the cache as it was`() = runTest {
        seedCache()

        val result = runCatching {
            refreshOwnedAlbumCache(db.cloudAlbumDao(), listingStartedMs = 5_000L, nowMs = { 6_000L }) {
                throw IOException("offline")
            }
        }

        assertEquals(IOException::class.java, result.exceptionOrNull()?.javaClass)
        assertEquals(setOf("trip", "pets", "theirs"), cachedIds())
    }

    @Test
    fun `a cancelled listing leaves the cache as it was and stays cancelled`() = runTest {
        seedCache()

        val result = runCatching {
            refreshOwnedAlbumCache(db.cloudAlbumDao(), listingStartedMs = 5_000L, nowMs = { 6_000L }) {
                throw CancellationException("left the screen")
            }
        }

        assertEquals(CancellationException::class.java, result.exceptionOrNull()?.javaClass)
        assertEquals(setOf("trip", "pets", "theirs"), cachedIds())
    }

    @Test
    fun `an album created here while the listing ran survives the prune`() = runTest {
        seedCache()

        refreshOwnedAlbumCache(db.cloudAlbumDao(), listingStartedMs = 5_000L, nowMs = { 6_000L }) {
            db.cloudAlbumDao().upsertAll(listOf(createdAlbumRow(album("new"), nowMs = 5_500L)))
            emptyList()
        }

        assertEquals(setOf("new", "theirs"), cachedIds())
    }

    @Test
    fun `the next page anchor is null after the last page`() {
        assertNull(nextAlbumPageAnchor(more = false, anchorId = "a1"))
    }

    @Test
    fun `the next page anchor is the server's anchor while more pages follow`() {
        assertEquals("a1", nextAlbumPageAnchor(more = true, anchorId = "a1"))
    }

    @Test
    fun `a page that reports more without an anchor fails the listing`() {
        assertThrows(IllegalStateException::class.java) { nextAlbumPageAnchor(more = true, anchorId = null) }
    }

    @Test
    fun `every owned album a completed listing no longer returned goes through the album drop`() = runTest {
        seedCache()
        val dropped = mutableListOf<String>()

        refreshOwnedAlbumCache(
            db.cloudAlbumDao(),
            listingStartedMs = 5_000L,
            nowMs = { 6_000L },
            dropAlbum = { dropped += it },
        ) { listOf(album("trip")) }

        assertEquals(listOf("pets"), dropped)
    }

    @Test
    fun `a failed listing sends no album through the album drop`() = runTest {
        seedCache()
        val dropped = mutableListOf<String>()

        runCatching {
            refreshOwnedAlbumCache(
                db.cloudAlbumDao(),
                listingStartedMs = 5_000L,
                nowMs = { 6_000L },
                dropAlbum = { dropped += it },
            ) { throw IOException("offline") }
        }

        assertEquals(emptyList<String>(), dropped)
    }
}
