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

package eu.akoos.photos.data.ml

import eu.akoos.photos.util.SourcePassTally
import eu.akoos.photos.util.SourceRetryBook
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

class OriginalTurnTest {

    private val originals = CloudVideoOriginals(
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
        mockk(relaxed = true), mockk(relaxed = true), mockk(relaxed = true),
    )

    private val videos = (1..12).map { "video-$it" }

    @Test
    fun `videos racing for the original in parallel are all read and none counts a try`() = runBlocking(Dispatchers.Default) {
        val book = SourceRetryBook()
        val tally = SourcePassTally(book)
        val queue = Channel<String>(Channel.UNLIMITED).apply { videos.forEach { trySend(it) }; close() }
        val read = Collections.synchronizedList(mutableListOf<String>())
        val inside = AtomicInteger(0)
        val mostInside = AtomicInteger(0)

        val workers = List(3) {
            launch {
                for (key in queue) {
                    originals.withOriginalTurn {
                        mostInside.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                        delay(5)
                        read.add(key)
                        inside.decrementAndGet()
                    }
                    tally.movedOn(key)
                }
            }
        }
        withTimeout(10_000) { workers.forEach { it.join() } }

        assertEquals(videos.toSet(), read.toSet())
        assertEquals(12, tally.moved)
        assertEquals(0, book.size())
        assertEquals(0, tally.overBudget)
        assertEquals(1, mostInside.get())
    }

    @Test
    fun `a video waiting for its turn stops with the walk`() = runBlocking(Dispatchers.Default) {
        val holding = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val holder = launch { originals.withOriginalTurn { holding.complete(Unit); release.await() } }
        holding.await()
        var ran = false

        val waiter = launch { originals.withOriginalTurn { ran = true } }
        delay(50)
        waiter.cancel()
        waiter.join()
        release.complete(Unit)
        holder.join()

        assertTrue(waiter.isCancelled)
        assertFalse(ran)
        assertFalse(originals.originalLock.isLocked)
    }
}
