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


package eu.akoos.photos.data.sdk

import kotlinx.coroutines.runBlocking
import me.proton.core.domain.entity.UserId
import org.junit.Assert.assertEquals
import org.junit.Test

class PublicKeysCacheTest {

    private var now = 0L
    private var loads = 0
    private val cache = PublicKeysCache(ttlMs = 1_000L, nowMs = { now })
    private val user = UserId("u1")

    private suspend fun keys(email: String = "a@b.c", result: List<ByteArray> = listOf(byteArrayOf(1))) =
        cache.get(user, email) { loads++; result }

    @Test
    fun `a second ask within the time limit is not fetched again`() = runBlocking {
        keys()
        now = 999L

        keys()

        assertEquals(1, loads)
    }

    @Test
    fun `an ask after the time limit fetches again`() = runBlocking {
        keys()
        now = 1_000L

        keys()

        assertEquals(2, loads)
    }

    @Test
    fun `the address is matched without regard to case`() = runBlocking {
        keys("A@B.C")

        keys("a@b.c")

        assertEquals(1, loads)
    }

    @Test
    fun `an empty answer is not kept`() = runBlocking {
        keys(result = emptyList())

        keys(result = emptyList())

        assertEquals(2, loads)
    }

    @Test
    fun `another address is fetched on its own`() = runBlocking {
        keys("a@b.c")

        keys("x@y.z")

        assertEquals(2, loads)
    }
}
