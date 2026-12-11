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

package eu.akoos.photos.presentation.gallery

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** The kept timeline screen is written newest-only, one write at a time, under the key read for that screen. */
class LatestScreenWriterTest {

    private val written = Collections.synchronizedList(mutableListOf<String>())

    @Test
    fun `the newest offered screen is the one written`() = runBlocking {
        val writer = LatestScreenWriter<String>({ "key-$it" }) { key, value -> written += "$key:$value" }
        writer.offer("old")
        writer.offer("new")

        val result = writer.flush()

        assertEquals("new", result)
        assertEquals(listOf("key-new:new"), written)
        assertFalse(writer.hasPending)
    }

    @Test
    fun `a screen offered while the key is read replaces the stale one`() = runBlocking {
        val keyAsked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val writer = LatestScreenWriter<String>({ value ->
            if (value == "old") {
                keyAsked.complete(Unit)
                release.await()
            }
            "key-$value"
        }) { key, value -> written += "$key:$value" }
        writer.offer("old")

        val flush = async(Dispatchers.Default) { writer.flush() }
        keyAsked.await()
        writer.offer("new")
        release.complete(Unit)

        assertEquals("new", flush.await())
        assertEquals(listOf("key-new:new"), written)
    }

    @Test
    fun `a newer screen is written after an older write still running`() = runBlocking {
        val writing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val writer = LatestScreenWriter<String>({ "key-$it" }) { key, value ->
            if (value == "old") {
                writing.countDown()
                finish.await(5, TimeUnit.SECONDS)
            }
            written += "$key:$value"
        }
        writer.offer("old")
        val first = async(Dispatchers.IO) { writer.flush() }
        assertTrue(writing.await(5, TimeUnit.SECONDS))

        writer.offer("new")
        val second = async(Dispatchers.IO) { writer.flush() }
        finish.countDown()
        first.await()
        second.await()

        assertEquals(listOf("key-old:old", "key-new:new"), written)
    }

    @Test
    fun `nothing is written when no screen waits`() = runBlocking {
        val writer = LatestScreenWriter<String>({ "key" }) { key, value -> written += "$key:$value" }

        assertNull(writer.flush())
        assertEquals(emptyList<String>(), written)
    }

    @Test
    fun `a screen with no key yet stays waiting`() = runBlocking {
        val writer = LatestScreenWriter<String>({ null }) { key, value -> written += "$key:$value" }
        writer.offer("screen")

        assertNull(writer.flush())
        assertEquals(emptyList<String>(), written)
        assertTrue(writer.hasPending)
    }
}
