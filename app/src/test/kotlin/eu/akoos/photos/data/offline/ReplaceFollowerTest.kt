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

package eu.akoos.photos.data.offline

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.CloudPhoto
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A photo pinned for offline and replaced on another device hands its pin to the photo that took its place. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReplaceFollowerTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val userId = UserId("u")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val source = FakeSource()
    private val pins = mockk<OfflinePinMover>()
    private val follower = ReplaceFollower(context, source, pins, scope)

    private val old = facts("old", live = false, trashed = true, createTime = 1_000L, trashTime = 10_100L, sha1 = "aaa")

    private fun facts(
        linkId: String,
        live: Boolean = true,
        trashed: Boolean = false,
        createTime: Long = 10_000L,
        trashTime: Long = 0L,
        name: String = "IMG_1.jpg",
        captureTime: Long = 500L,
        mark: String? = null,
        sha1: String? = "bbb",
    ) = ReplaceLinkFacts(linkId, live, trashed, createTime, trashTime, name, captureTime, mark, sha1, "image/jpeg")

    private fun photo(linkId: String) = CloudPhoto(
        linkId = linkId, shareId = "s", volumeId = "v", captureTime = 500L, displayName = "IMG_1.jpg",
        mimeType = "image/jpeg", sizeBytes = 0L, thumbnailUrl = null, revisionId = "",
    )

    @Before
    fun setUp(): Unit = runBlocking {
        context.settingsDataStore.edit {
            it.remove(SettingsKeys.REPLACE_FOLLOWED)
            it.remove(SettingsKeys.REPLACE_MARKS)
        }
        coEvery { pins.pinnedLinkIds() } returns setOf("old")
        coEvery { pins.move(any(), any(), any()) } returns true
    }

    @After
    fun tearDown() = scope.cancel()

    @Test
    fun `a marked replacement takes the pin, once`() = runBlocking {
        source.drive += listOf(old, facts("new", mark = "old"))
        source.listing += facts("new", mark = "old")

        val first = follower.follow(userId)
        val second = follower.follow(userId)

        assertEquals(1, first)
        assertEquals(0, second)
        coVerify(exactly = 1) { pins.move(userId, "old", photo("new")) }
    }

    @Test
    fun `a chain through a trashed middle takes the pin to its last photo`() = runBlocking {
        val middle = facts("mid", live = false, trashed = true, createTime = 10_000L, trashTime = 10_200L, name = "IMG_1_edit.jpg", captureTime = 9L, mark = "old")
        val last = facts("last", createTime = 10_150L, name = "renamed.jpg", captureTime = 500L, mark = "mid")
        source.drive += listOf(old, middle, last)
        source.listing += last

        val moved = follower.follow(userId)

        assertEquals(1, moved)
        coVerify { pins.move(userId, "old", photo("last")) }
    }

    @Test
    fun `a marked copy made outside the window does not take the pin`() = runBlocking {
        val early = facts("new", createTime = 10_100L - REPLACE_WINDOW_SEC - 1, mark = "old")
        source.drive += listOf(old, early)
        source.listing += early

        val moved = follower.follow(userId)

        assertEquals(0, moved)
        coVerify(exactly = 0) { pins.move(any(), any(), any()) }
    }

    @Test
    fun `an unmarked photo of the same name, capture time and other bytes takes the pin`() = runBlocking {
        val unmarked = facts("new", createTime = 10_300L)
        source.drive += listOf(old, unmarked)
        source.listing += unmarked

        val moved = follower.follow(userId)

        assertEquals(1, moved)
        coVerify { pins.move(userId, "old", photo("new")) }
    }

    @Test
    fun `a lookup that fails moves nothing and is asked again next time`() = runBlocking {
        source.drive += listOf(old, facts("new", mark = "old"))
        source.listing += facts("new", mark = "old")
        source.failNext = true

        try {
            follower.follow(userId)
            fail("the failed lookup must reach the caller")
        } catch (e: IOException) {
            assertEquals("offline", e.message)
        }
        coVerify(exactly = 0) { pins.move(any(), any(), any()) }

        val moved = follower.follow(userId)

        assertEquals(1, moved)
    }

    @Test
    fun `a pin whose move fails is asked again next time`() = runBlocking {
        source.drive += listOf(old, facts("new", mark = "old"))
        source.listing += facts("new", mark = "old")
        coEvery { pins.move(any(), any(), any()) } returnsMany listOf(false, true)

        val first = follower.follow(userId)
        val second = follower.follow(userId)

        assertEquals(0, first)
        assertEquals(1, second)
    }

    @Test
    fun `a pinned photo still in the listing is not looked up`() = runBlocking {
        source.listing += facts("old")

        val moved = follower.follow(userId)

        assertEquals(0, moved)
        assertEquals(0, source.factCalls)
    }

    @Test
    fun `with no pins nothing is asked of Drive`() = runBlocking {
        coEvery { pins.pinnedLinkIds() } returns emptySet()

        val moved = follower.follow(userId)

        assertEquals(0, moved)
        assertEquals(0, source.factCalls)
        assertEquals(0, source.listedCalls)
    }

    private inner class FakeSource : ReplaceFollowSource {
        val drive = mutableListOf<ReplaceLinkFacts>()
        val listing = mutableListOf<ReplaceLinkFacts>()
        var failNext = false
        var factCalls = 0
        var listedCalls = 0

        override suspend fun facts(userId: UserId, linkIds: Collection<String>): Map<String, ReplaceLinkFacts> {
            factCalls++
            if (failNext) {
                failNext = false
                throw IOException("offline")
            }
            return drive.filter { it.linkId in linkIds }.associateBy { it.linkId }
        }

        override suspend fun listed(userId: UserId, linkIds: Collection<String>): Set<String> {
            listedCalls++
            return listing.map { it.linkId }.filter { it in linkIds }.toSet()
        }

        override suspend fun sameNamed(userId: UserId, names: Collection<String>): List<String> =
            listing.filter { it.name in names }.map { it.linkId }

        override suspend fun sameCaptured(userId: UserId, captureTime: Long, limit: Int): List<String> =
            listing.filter { it.captureTime == captureTime }.map { it.linkId }.take(limit)

        override suspend fun photoOf(userId: UserId, facts: ReplaceLinkFacts): CloudPhoto = photo(facts.linkId)
    }
}
