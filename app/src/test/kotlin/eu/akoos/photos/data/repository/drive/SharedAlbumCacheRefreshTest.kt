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
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The shared-with-me rows of the album cache follow a complete listing, an empty one included, and are
 * left alone by a listing that failed or read only part of the server's answer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedAlbumCacheRefreshTest {

    private lateinit var db: TestDatabase
    private val dropped = mutableListOf<String>()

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
                CloudAlbumEntity(linkId = "mine", name = "Mine", photoCount = 3, lastFetchedMs = 1_000L),
                CloudAlbumEntity(linkId = "trip", name = "Trip", photoCount = 2, sharedByEmail = "friend@example.com", lastFetchedMs = 1_000L),
                CloudAlbumEntity(linkId = "party", name = "Party", photoCount = 1, sharedByEmail = "friend@example.com", lastFetchedMs = 1_000L),
            ),
        )
    }

    private suspend fun cachedIds(): Set<String> =
        (db.cloudAlbumDao().getOwned() + db.cloudAlbumDao().getSharedWithMe()).map { it.linkId }.toSet()

    private suspend fun refresh(listing: suspend () -> SharedAlbumListing): List<Album> =
        refreshSharedAlbumCache(
            db.cloudAlbumDao(),
            listingStartedMs = 5_000L,
            nowMs = { 6_000L },
            dropAlbum = { linkId ->
                dropped += linkId
                db.cloudAlbumDao().deleteByLinkId(linkId)
            },
            listing = listing,
        )

    private fun shared(linkId: String) = Album(
        linkId = linkId,
        name = linkId,
        photoCount = 1,
        coverLinkId = null,
        lastActivityTimeMs = null,
        sharedByEmail = "friend@example.com",
    )

    private val feedDown = SharedListingFailure("shared-with-me feed", IOException("offline"))

    @Test
    fun `a complete empty listing drops every shared album and keeps the owned ones`() = runTest {
        seedCache()

        refresh { SharedAlbumListing.Complete(emptyList()) }

        assertEquals(setOf("mine"), cachedIds())
    }

    @Test
    fun `a complete listing hands each album it no longer returned to the album cleanup`() = runTest {
        seedCache()

        refresh { SharedAlbumListing.Complete(listOf(shared("trip"))) }

        assertEquals(listOf("party"), dropped)
    }

    @Test
    fun `a complete listing keeps the shared albums it returned`() = runTest {
        seedCache()

        refresh { SharedAlbumListing.Complete(listOf(shared("trip"))) }

        assertEquals(setOf("mine", "trip"), cachedIds())
    }

    @Test
    fun `a failed listing throws its feed error and leaves the cache as it was`() = runTest {
        seedCache()

        val result = runCatching { refresh { SharedAlbumListing.Failed(listOf(feedDown)) } }

        assertSame(feedDown.error, result.exceptionOrNull())
        assertEquals(setOf("mine", "trip", "party"), cachedIds())
    }

    @Test
    fun `a partial listing with a feed failure writes what it read and drops nothing`() = runTest {
        seedCache()

        val albums = refresh { SharedAlbumListing.Partial(listOf(shared("new")), listOf(feedDown)) }

        assertEquals(listOf(shared("new")), albums)
        assertEquals(setOf("mine", "trip", "party", "new"), cachedIds())
        assertTrue(dropped.isEmpty())
    }

    @Test
    fun `a partial listing whose failed shares are known drops every other album`() = runTest {
        seedCache()
        val shareFailed = SharedListingFailure("share s1 key", IllegalStateException("bad key"), lostLinkIds = setOf("trip"))

        refresh { SharedAlbumListing.Partial(emptyList(), listOf(shareFailed)) }

        assertEquals(setOf("mine", "trip"), cachedIds())
    }

    @Test
    fun `a partial listing keeps every album the known failures lost`() = runTest {
        seedCache()
        val failures = listOf(
            SharedListingFailure("share s1 key", IllegalStateException("bad key"), lostLinkIds = setOf("trip")),
            SharedListingFailure("link party", IOException("timeout"), lostLinkIds = setOf("party")),
        )

        refresh { SharedAlbumListing.Partial(emptyList(), failures) }

        assertEquals(setOf("mine", "trip", "party"), cachedIds())
    }

    @Test
    fun `a partial listing with a known and a feed failure drops nothing`() = runTest {
        seedCache()
        val failures = listOf(
            SharedListingFailure("share s1 key", IllegalStateException("bad key"), lostLinkIds = setOf("trip")),
            feedDown,
        )

        refresh { SharedAlbumListing.Partial(emptyList(), failures) }

        assertEquals(setOf("mine", "trip", "party"), cachedIds())
    }

    @Test
    fun `a shared album written while the listing ran survives the prune`() = runTest {
        seedCache()

        refresh {
            db.cloudAlbumDao().upsertAll(listOf(CloudAlbumEntity.fromDomain(shared("accepted"), nowMs = 5_500L)))
            SharedAlbumListing.Complete(emptyList())
        }

        assertEquals(setOf("mine", "accepted"), cachedIds())
    }

    @Test
    fun `a listing where every feed answered and nothing failed is complete`() {
        assertEquals(
            SharedAlbumListing.Complete(listOf(shared("trip"))),
            sharedAlbumListingOf(listOf(shared("trip")), feedsAnswered = 2, failures = emptyList()),
        )
    }

    @Test
    fun `a listing that answered nothing because none are shared is complete and empty`() {
        assertEquals(
            SharedAlbumListing.Complete(emptyList()),
            sharedAlbumListingOf(emptyList(), feedsAnswered = 2, failures = emptyList()),
        )
    }

    @Test
    fun `a listing with one feed down is partial`() {
        assertEquals(
            SharedAlbumListing.Partial(listOf(shared("trip")), listOf(feedDown)),
            sharedAlbumListingOf(listOf(shared("trip")), feedsAnswered = 1, failures = listOf(feedDown)),
        )
    }

    @Test
    fun `a listing whose feeds answered but a share failed is partial`() {
        val shareFailed = SharedListingFailure("share s1 key", IllegalStateException("bad key"))

        assertEquals(
            SharedAlbumListing.Partial(emptyList(), listOf(shareFailed)),
            sharedAlbumListingOf(emptyList(), feedsAnswered = 2, failures = listOf(shareFailed)),
        )
    }

    @Test
    fun `a listing where no feed answered has failed`() {
        val photosDown = SharedListingFailure("photos feed", IOException("offline"))

        assertEquals(
            SharedAlbumListing.Failed(listOf(photosDown, feedDown)),
            sharedAlbumListingOf(emptyList(), feedsAnswered = 0, failures = listOf(photosDown, feedDown)),
        )
    }
}
