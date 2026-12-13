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

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.dao.ImageEmbeddingDao
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.sqrt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/** Rows read from the database per page while the vectors load. */
internal const val VECTOR_LOAD_PAGE = 500

/** Vectors per stored block, so the copy never needs one huge array. */
private const val BLOCK_ROWS = 1024

/** How long the vectors stay after the last search before they are let go. */
private const val IDLE_RELEASE_MS = 3 * 60 * 1000L

/** Heap that must stay free once the vectors are held; with less, a search reads the database instead. */
private const val HEAP_HEADROOM_BYTES = 96L * 1024 * 1024

/** Rough heap a held row costs besides its vector: the key string, its array slot and its bound. */
private const val ROW_OVERHEAD_BYTES = 120L

/**
 * The account's stored image vectors kept in memory at half precision while Search is in use, so a
 * content search ranks them without reading every vector through the encrypted database again.
 *
 * A held copy stays valid only while the table is unchanged: every write to it moves a counter, a copy
 * read before the latest write is read again, and a search also checks the row count it is given. The
 * copy is let go when Search closes, after [IDLE_RELEASE_MS] without a search, and when the app leaves the
 * screen or memory runs low. With too little free heap nothing is held and the search reads the database.
 */
@Singleton
class SemanticVectorCache internal constructor(
    private val dao: ImageEmbeddingDao,
    private val tableChanges: Flow<*>,
    private val dim: Int,
    private val freeHeapBytes: () -> Long,
    private val idleReleaseMs: Long,
    dispatcher: CoroutineDispatcher,
) : ComponentCallbacks2 {

    @Inject
    constructor(@ApplicationContext context: Context, db: AppDatabase, dao: ImageEmbeddingDao) : this(
        dao = dao,
        tableChanges = db.invalidationTracker.createFlow(TABLE, emitInitialState = true),
        dim = ClipTextEncoder.DIM,
        freeHeapBytes = ::freeHeap,
        idleReleaseMs = IDLE_RELEASE_MS,
        dispatcher = Dispatchers.Default,
    ) {
        context.registerComponentCallbacks(this)
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val generation = AtomicLong()

    private var held: SemanticVectors? = null
    private var loading: Load? = null
    private var watching: Watch? = null
    private var idleRelease: Job? = null

    private class Load(val account: String, val generation: Long, val result: Deferred<SemanticVectors?>)

    private class Watch(val job: Job, val ready: CompletableDeferred<Unit>)

    /**
     * The vectors of [account] as stored now, loaded when the held copy is missing, of another account,
     * older than the latest write or holding other than [rows] rows. Null when the heap has no room for
     * them or the load was stopped by a release. A search that is cancelled while it waits leaves the
     * load running for the next one.
     */
    suspend fun vectorsFor(account: String, rows: Int): SemanticVectors? {
        val current = synchronized(lock) {
            held?.takeIf { it.account == account && it.generation == generation.get() && it.rows == rows }
        }
        val vectors = current ?: try {
            loadFor(account).await()
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        }
        keepForNow()
        return vectors
    }

    /** Starts loading the vectors of [account] in the background unless they are held or loading. */
    fun warm(account: String) {
        synchronized(lock) {
            val copy = held
            if (copy != null && copy.account == account && copy.generation == generation.get()) return
        }
        loadFor(account)
        keepForNow()
    }

    /** Lets the held vectors go and stops a load still running. */
    fun release() {
        synchronized(lock) {
            loading?.result?.cancel()
            loading = null
            held = null
            watching?.job?.cancel()
            watching = null
            idleRelease?.cancel()
            idleRelease = null
        }
    }

    override fun onTrimMemory(level: Int) {
        @Suppress("DEPRECATION")
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) release()
    }

    override fun onConfigurationChanged(newConfig: Configuration) = Unit

    override fun onLowMemory() = release()

    private fun loadFor(account: String): Deferred<SemanticVectors?> = synchronized(lock) {
        val watch = watchChanges()
        val gen = generation.get()
        loading?.let { if (it.account == account && it.generation == gen) return it.result }
        loading?.result?.cancel()
        held = null
        val result = scope.async {
            watch.ready.await()
            val vectors = readAll(account, gen)
            synchronized(lock) { if (loading?.generation == gen && loading?.account == account) held = vectors }
            vectors
        }
        loading = Load(account, gen, result)
        result.invokeOnCompletion { synchronized(lock) { if (loading?.result === result) loading = null } }
        result
    }

    /**
     * Starts counting table writes when nothing counts them yet. The first value only says the watch is on.
     * A watch that ends for any reason counts as a write, so a copy read before it is never trusted again.
     */
    private fun watchChanges(): Watch {
        watching?.takeIf { it.job.isActive }?.let { return it }
        val ready = CompletableDeferred<Unit>()
        val job = scope.launch {
            try {
                var first = true
                tableChanges.collect {
                    if (first) ready.complete(Unit) else generation.incrementAndGet()
                    first = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
            } finally {
                generation.incrementAndGet()
                ready.complete(Unit)
            }
        }
        return Watch(job, ready).also { watching = it }
    }

    private fun keepForNow() {
        synchronized(lock) {
            idleRelease?.cancel()
            idleRelease = scope.launch {
                delay(idleReleaseMs)
                release()
            }
        }
    }

    private suspend fun readAll(account: String, gen: Long): SemanticVectors? {
        val expected = dao.countForUser(account).toLong()
        if (expected * (dim * Short.SIZE_BYTES + ROW_OVERHEAD_BYTES) + HEAP_HEADROOM_BYTES > freeHeapBytes()) return null
        val builder = SemanticVectors.Builder(account, gen, dim)
        var afterKey = ""
        while (true) {
            val page = dao.pageAfterKey(account, afterKey, VECTOR_LOAD_PAGE)
            for (row in page) builder.add(row.photoKey, row.embedding)
            if (page.size < VECTOR_LOAD_PAGE) break
            afterKey = page.last().photoKey
        }
        return builder.build()
    }

    private companion object {
        const val TABLE = "image_embedding"

        fun freeHeap(): Long {
            val runtime = Runtime.getRuntime()
            return runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory())
        }
    }
}

/**
 * One account's vectors at half precision, each with how far its half-precision score can stray from
 * the exact one per unit of query length. Zero vectors (the photos the indexer could not read) and
 * vectors of another width are not kept: neither can rank.
 */
class SemanticVectors private constructor(
    val account: String,
    val generation: Long,
    /** Every row read for the account, kept or not, to compare with a fresh count. */
    val rows: Int,
    val dim: Int,
    private val keys: Array<String>,
    private val blocks: Array<ShortArray>,
    private val errors: FloatArray,
) {
    val size: Int get() = keys.size

    /**
     * The keys of every vector that can be among the [limit] best scoring at least [minScore] against
     * [query]. Each half-precision score is widened by its rounding bound, so the exact best are always
     * among them; scoring these exactly gives the same result as scoring every stored vector.
     */
    fun candidates(query: FloatArray, limit: Int, minScore: Float): List<String> {
        require(minScore > 0f) { "a zero vector is not kept, so the floor must be above zero" }
        if (limit <= 0 || size == 0 || query.size != dim) return emptyList()
        val queryLength = sqrt(query.fold(0.0) { sum, v -> sum + v.toDouble() * v }).toFloat()
        val approx = FloatArray(size)
        val margin = FloatArray(size)
        for (i in 0 until size) {
            val block = blocks[i / BLOCK_ROWS]
            val base = (i % BLOCK_ROWS) * dim
            var dot = 0f
            for (d in 0 until dim) dot += HALF_TO_FLOAT[block[base + d].toInt() and 0xFFFF] * query[d]
            approx[i] = dot
            margin[i] = errors[i] * queryLength + SCORE_SLACK
        }
        val floor = if (size < limit) {
            minScore
        } else {
            val lower = FloatArray(size) { if (margin[it].isFinite()) approx[it] - margin[it] else Float.NEGATIVE_INFINITY }
            lower.sort()
            max(minScore, lower[size - limit])
        }
        val out = ArrayList<String>()
        for (i in 0 until size) if (!margin[i].isFinite() || approx[i] + margin[i] >= floor) out += keys[i]
        return out
    }

    internal class Builder(private val account: String, private val generation: Long, private val dim: Int) {
        private val keys = ArrayList<String>()
        private val blocks = ArrayList<ShortArray>()
        private var errors = FloatArray(BLOCK_ROWS)
        private var rows = 0

        fun add(photoKey: String, embedding: ByteArray) {
            rows++
            if (embedding.size != dim * Float.SIZE_BYTES) return
            val buffer = java.nio.ByteBuffer.wrap(embedding).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val index = keys.size
            if (index % BLOCK_ROWS == 0) blocks += ShortArray(BLOCK_ROWS * dim)
            val block = blocks.last()
            val base = (index % BLOCK_ROWS) * dim
            var length = 0.0
            var error = 0.0
            for (d in 0 until dim) {
                val value = buffer.float
                val half = halfBits(value)
                block[base + d] = half.toShort()
                length += value.toDouble() * value
                val diff = HALF_TO_FLOAT[half].toDouble() - value
                error += diff * diff
            }
            if (length == 0.0) {
                if (index % BLOCK_ROWS == 0) blocks.removeAt(blocks.lastIndex)
                return
            }
            if (index == errors.size) errors = errors.copyOf(errors.size * 2)
            // A dot product strays by at most the error vector's length per unit of query length.
            errors[index] = (sqrt(error) + sqrt(length) * SUM_ROUNDING).toFloat().let { if (it.isFinite()) it else Float.POSITIVE_INFINITY }
            keys += photoKey
        }

        fun build() = SemanticVectors(account, generation, rows, dim, keys.toTypedArray(), blocks.toTypedArray(), errors.copyOf(keys.size))
    }

    private companion object {
        /** A float sum of the 512 terms loses at most about 512 float roundings of the largest partial sum. */
        const val SUM_ROUNDING = 1.0 / 8192

        /** Covers the exact score's own rounding to a float. */
        const val SCORE_SLACK = 1e-6f
    }
}

/** Every half-precision bit pattern as a float, so a stored value is read with one lookup. */
private val HALF_TO_FLOAT = FloatArray(65536) { bits ->
    val sign = if (bits and 0x8000 != 0) -1f else 1f
    val exponent = (bits ushr 10) and 0x1F
    val fraction = bits and 0x3FF
    when (exponent) {
        0 -> sign * Math.scalb(fraction.toFloat(), -24)
        0x1F -> if (fraction == 0) sign * Float.POSITIVE_INFINITY else Float.NaN
        else -> sign * Math.scalb(1f + fraction / 1024f, exponent - 15)
    }
}

/** [value] as half-precision bits, rounded to the nearest. */
internal fun halfBits(value: Float): Int {
    val bits = value.toRawBits()
    val sign = (bits ushr 16) and 0x8000
    val magnitude = bits and 0x7FFFFFFF
    return when {
        magnitude > 0x7F800000 -> sign or 0x7E00
        magnitude >= 0x477FF000 -> sign or 0x7C00
        magnitude < 0x38800000 -> sign or Math.round(Float.fromBits(magnitude) * 16777216f)
        else -> sign or ((magnitude + 0x0FFF + ((magnitude ushr 13) and 1) - 0x38000000) ushr 13)
    }
}

/** A half-precision bit pattern as a float. */
internal fun halfToFloat(bits: Int): Float = HALF_TO_FLOAT[bits and 0xFFFF]
