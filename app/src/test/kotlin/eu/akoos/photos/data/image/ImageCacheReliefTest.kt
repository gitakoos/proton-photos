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

package eu.akoos.photos.data.image

import android.content.Context
import android.graphics.Bitmap
import coil.memory.MemoryCache
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageCacheReliefTest {

    private val context: Context = RuntimeEnvironment.getApplication()

    private fun tile() = MemoryCache.Value(Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888))

    @Test
    fun `shedding keeps the most recently used half of the image cache`() {
        val cache = MemoryCache.Builder(context).maxSizeBytes(1_000_000).weakReferencesEnabled(false).build()
        listOf("a", "b", "c", "d").forEach { cache[MemoryCache.Key(it)] = tile() }

        cache.shedHalf()

        assertEquals(80_000, cache.size)
        assertEquals(setOf(MemoryCache.Key("c"), MemoryCache.Key("d")), cache.keys)
    }

    @Test
    fun `the valve halves the caches when the heap first reaches the high mark`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)

        assertEquals(HeapReliefValve.Step.HALVE, valve.onSample(0.86))
    }

    @Test
    fun `the valve empties the caches when the heap is still high on the next sample`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)
        valve.onSample(0.86)

        assertEquals(HeapReliefValve.Step.CLEAR, valve.onSample(0.90))
    }

    @Test
    fun `the valve does nothing more while the heap stays high`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)
        valve.onSample(0.86)
        valve.onSample(0.90)

        assertEquals(HeapReliefValve.Step.NONE, valve.onSample(0.88))
    }

    @Test
    fun `the valve stays off between the marks until the heap drops below the low mark`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)
        valve.onSample(0.86)
        valve.onSample(0.80)

        assertEquals(HeapReliefValve.Step.CLEAR, valve.onSample(0.86))
    }

    @Test
    fun `the valve re-arms after the heap drops below the low mark`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)
        valve.onSample(0.86)
        valve.onSample(0.90)
        valve.onSample(0.60)

        assertEquals(HeapReliefValve.Step.HALVE, valve.onSample(0.86))
    }

    @Test
    fun `the valve does nothing below the high mark`() {
        val valve = HeapReliefValve(high = 0.85, low = 0.70)

        assertEquals(HeapReliefValve.Step.NONE, valve.onSample(0.84))
    }
}
