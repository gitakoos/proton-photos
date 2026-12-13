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

package eu.akoos.photos.data.semantic

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import eu.akoos.photos.data.db.dao.ImageEmbeddingDaoTestDatabase
import eu.akoos.photos.data.db.entity.ImageEmbeddingEntity
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The held copy of an account's vectors is read once and reused, and read again after any write to the
 * table, a changed row count, a release or a quiet spell. Table writes are signalled by a fake change feed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SemanticVectorCacheTest {

    private lateinit var db: ImageEmbeddingDaoTestDatabase
    private lateinit var dao: ImageEmbeddingDao
    private val changes = MutableStateFlow(0)
    private var cache: SemanticVectorCache? = null

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ImageEmbeddingDaoTestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        dao = db.imageEmbeddingDao()
    }

    @After
    fun tearDown() {
        cache?.release()
        db.close()
    }

    private fun TestScope.newCache(freeHeap: Long = Long.MAX_VALUE, tableChanges: Flow<*> = changes) = SemanticVectorCache(
        dao = dao,
        tableChanges = tableChanges,
        dim = 2,
        freeHeapBytes = { freeHeap },
        idleReleaseMs = IDLE_MS,
        dispatcher = StandardTestDispatcher(testScheduler),
    ).also { cache = it }

    private fun row(photoKey: String, userId: String = USER, x: Float = 0.6f, y: Float = 0.8f) = ImageEmbeddingEntity(
        userId,
        photoKey,
        ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putFloat(x).putFloat(y).array(),
        modelVersion = 2,
        indexedAt = 1_000L,
    )

    @Test
    fun `a second search reuses the vectors read for the first`() = runTest {
        dao.upsert(listOf(row("a"), row("b")))
        val cache = newCache()

        val first = cache.vectorsFor(USER, rows = 2)

        assertSame(first, cache.vectorsFor(USER, rows = 2))
    }

    @Test
    fun `a write to the table makes the next search read the vectors again`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        val first = cache.vectorsFor(USER, rows = 1)

        dao.upsert(row("a"))
        changes.value = 1
        runCurrent()

        assertNotSame(first, cache.vectorsFor(USER, rows = 1))
    }

    @Test
    fun `a different row count makes the next search read the vectors again`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        cache.vectorsFor(USER, rows = 1)

        dao.upsert(row("b"))

        assertEquals(2, cache.vectorsFor(USER, rows = 2)?.size)
    }

    @Test
    fun `another account's search reads that account's vectors`() = runTest {
        dao.upsert(listOf(row("a"), row("b", userId = OTHER_USER), row("c", userId = OTHER_USER)))
        val cache = newCache()
        cache.vectorsFor(USER, rows = 1)

        assertEquals(2, cache.vectorsFor(OTHER_USER, rows = 2)?.size)
    }

    @Test
    fun `with too little free heap nothing is held`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache(freeHeap = 0L)

        assertNull(cache.vectorsFor(USER, rows = 1))
    }

    @Test
    fun `a release lets the vectors go`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        val first = cache.vectorsFor(USER, rows = 1)

        cache.release()

        assertNotSame(first, cache.vectorsFor(USER, rows = 1))
    }

    @Test
    fun `the vectors are let go after a quiet spell without a search`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        val first = cache.vectorsFor(USER, rows = 1)

        advanceTimeBy(IDLE_MS + 1)

        assertNotSame(first, cache.vectorsFor(USER, rows = 1))
    }

    @Test
    fun `vectors warmed before the first search are the ones it uses`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        cache.warm(USER)
        runCurrent()
        dao.upsert(row("b"))

        assertEquals("the warmed copy, read before the second row, is reused", 1, cache.vectorsFor(USER, rows = 1)?.size)
    }

    @Test
    fun `memory running low lets the vectors go`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache()
        val first = cache.vectorsFor(USER, rows = 1)

        @Suppress("DEPRECATION")
        cache.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)

        assertNotSame(first, cache.vectorsFor(USER, rows = 1))
    }

    @Test
    fun `a release while a search waits for the load leaves that search with no vectors`() = runTest {
        dao.upsert(row("a"))
        val cache = newCache(tableChanges = MutableSharedFlow<Int>())
        val search = async { cache.vectorsFor(USER, rows = 1) }
        runCurrent()

        cache.release()

        assertNull(search.await())
    }

    @Test
    fun `a photo's vector rewritten in the database makes the next search read the vectors again`() = runTest {
        dao.upsert(row("a", x = 0f, y = 0f))
        val cache = newCache(tableChanges = db.invalidationTracker.createFlow("image_embedding", emitInitialState = true))
        cache.vectorsFor(USER, rows = 1)

        dao.upsert(row("a", x = 0.6f, y = 0.8f))
        runCurrent()

        assertEquals("the zero vector became a real one", 1, cache.vectorsFor(USER, rows = 1)?.size)
    }

    private companion object {
        const val USER = "user-1"
        const val OTHER_USER = "user-2"
        const val IDLE_MS = 60_000L
    }
}
