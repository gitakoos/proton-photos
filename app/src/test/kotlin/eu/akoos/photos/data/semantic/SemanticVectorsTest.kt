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

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The half-precision copy picks the photos a content search scores exactly. The query is the x-axis unit
 * vector, so a stored (score, rest) vector scores exactly its first component against it.
 */
class SemanticVectorsTest {

    private val query = floatArrayOf(1f, 0f)

    private fun blob(vararg values: Float): ByteArray =
        ByteBuffer.allocate(values.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN).apply { values.forEach { putFloat(it) } }.array()

    private fun vectors(vararg rows: Pair<String, ByteArray>): SemanticVectors =
        SemanticVectors.Builder("user", generation = 0, dim = 2).apply { rows.forEach { (key, blob) -> add(key, blob) } }.build()

    @Test
    fun `a photo just over the floor stays a candidate though its half-precision score falls under it`() {
        val copy = vectors("edge" to blob(0.22501f, 0.97436f))

        assertEquals(listOf("edge"), copy.candidates(query, limit = 10, minScore = 0.225f))
    }

    @Test
    fun `a photo well under the floor is not a candidate`() {
        val copy = vectors("keep" to blob(0.5f, 0.866f), "drop" to blob(0.2f, 0.98f))

        assertEquals(listOf("keep"), copy.candidates(query, limit = 10, minScore = 0.225f))
    }

    @Test
    fun `beyond the limit only photos that can still reach the best are candidates`() {
        val copy = vectors("a" to blob(0.9f, 0.436f), "b" to blob(0.8f, 0.6f), "c" to blob(0.3f, 0.954f))

        assertEquals(listOf("a", "b"), copy.candidates(query, limit = 2, minScore = 0.225f))
    }

    @Test
    fun `two photos closer than half precision tells apart are both candidates for the last place`() {
        val copy = vectors("a" to blob(0.9f, 0.436f), "b" to blob(0.50001f, 0.866f), "c" to blob(0.50002f, 0.866f))

        assertEquals(listOf("a", "b", "c"), copy.candidates(query, limit = 2, minScore = 0.225f))
    }

    @Test
    fun `a zero vector and a vector of another width are not kept`() {
        val copy = vectors("zero" to blob(0f, 0f), "wide" to blob(0.9f, 0.1f, 0.1f), "real" to blob(0.6f, 0.8f))

        assertEquals(1, copy.size)
        assertEquals(3, copy.rows)
    }

    @Test
    fun `a vector half precision cannot hold is always a candidate`() {
        val copy = vectors("huge" to blob(70000f, 0f))

        assertEquals(listOf("huge"), copy.candidates(query, limit = 10, minScore = 0.225f))
    }

    @Test
    fun `vectors past one block are all kept and scored`() {
        val rows = Array(1030) { "p$it" to blob(0.1f, 0.995f) }.also { it[1029] = "last" to blob(0.7f, 0.714f) }
        val copy = vectors(*rows)

        assertEquals(listOf("last"), copy.candidates(query, limit = 10, minScore = 0.225f))
    }

    @Test
    fun `half precision keeps a value it can hold exactly`() {
        assertEquals(0.5f, halfToFloat(halfBits(0.5f)))
    }

    @Test
    fun `half precision rounds a value to the nearest it can hold`() {
        assertEquals(0.2249755859375f, halfToFloat(halfBits(0.22501f)))
    }

    @Test
    fun `half precision keeps a tiny value as a subnormal`() {
        assertEquals(5.9604645E-8f, halfToFloat(halfBits(6e-8f)))
    }

    @Test
    fun `half precision turns a value past its range into infinity`() {
        assertEquals(Float.POSITIVE_INFINITY, halfToFloat(halfBits(70000f)))
    }
}
