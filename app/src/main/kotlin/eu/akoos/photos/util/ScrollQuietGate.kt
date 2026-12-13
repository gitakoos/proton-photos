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

package eu.akoos.photos.util

import android.view.MotionEvent
import kotlin.math.hypot
import kotlinx.coroutines.delay

/** Holds background model work while a list scrolls or flings, until [quietMs] after the finger last moved. */
class ScrollQuietGate(
    private val quietMs: Long = SCROLL_QUIET_MS,
    private val now: () -> Long,
) {
    @Volatile private var lastMoveMs = Long.MIN_VALUE

    fun markMove() {
        lastMoveMs = now()
    }

    /** How long work still waits before it may start, 0 once the screen has been still for [quietMs]. */
    fun remainingMs(): Long {
        val last = lastMoveMs
        if (last == Long.MIN_VALUE) return 0L
        return (quietMs - (now() - last)).coerceAtLeast(0L)
    }

    /** Returns once the screen has been still for [quietMs], at once when it already has. */
    suspend fun awaitQuiet() {
        while (true) {
            val wait = remainingMs()
            if (wait <= 0L) return
            delay(wait)
        }
    }
}

/** How long after the last scroll move the walks wait, long enough for a fling to come to rest. */
const val SCROLL_QUIET_MS = 1_500L

/** Tells a finger that moved more than [slop] pixels from where it went down, or a pinch, apart from a tap. */
class TouchMoveDetector(private val slop: Float) {
    private var downX = 0f
    private var downY = 0f
    private var dragging = false

    fun moved(ev: MotionEvent): Boolean = moved(ev.actionMasked, ev.x, ev.y, ev.pointerCount)

    fun moved(action: Int, x: Float, y: Float, pointers: Int): Boolean = when (action) {
        MotionEvent.ACTION_DOWN -> {
            downX = x
            downY = y
            dragging = false
            false
        }
        MotionEvent.ACTION_MOVE -> {
            if (pointers > 1 || hypot(x - downX, y - downY) > slop) dragging = true
            dragging
        }
        else -> false
    }
}
