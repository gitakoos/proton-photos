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

import android.content.ComponentCallbacks2
import coil.memory.MemoryCache

/** Keeps the most recently used half of the cache, the step Coil itself takes on a low-memory signal. */
internal fun MemoryCache.shedHalf() {
    @Suppress("DEPRECATION")
    trimMemory(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
}

/** Heap-pressure steps: halve at [high], empty if the next sample is still at [high], re-arm below [low]. */
internal class HeapReliefValve(private val high: Double, private val low: Double) {

    enum class Step { NONE, HALVE, CLEAR }

    private var stepsTaken = 0

    fun onSample(heapUsedRatio: Double): Step {
        if (heapUsedRatio < low) stepsTaken = 0
        if (heapUsedRatio < high) return Step.NONE
        return when (stepsTaken) {
            0 -> Step.HALVE.also { stepsTaken = 1 }
            1 -> Step.CLEAR.also { stepsTaken = 2 }
            else -> Step.NONE
        }
    }
}
