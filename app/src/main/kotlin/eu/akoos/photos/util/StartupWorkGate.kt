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

import eu.akoos.photos.di.AppScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Longest the start-up work waits for the timeline's first frame (a start into another screen, a locked app). */
private const val FIRST_FRAME_TIMEOUT_MS = 10_000L

/** How long after the first frame the start-up work still waits, so the first scrolls do not compete with it. */
private const val AFTER_FRAME_SETTLE_MS = 2_000L

/** Holds start-up background work until [settleMs] after the timeline's first frame, or [timeoutMs] without one. */
@Singleton
class StartupWorkGate internal constructor(
    scope: CoroutineScope,
    timeoutMs: Long,
    settleMs: Long,
) {
    @Inject constructor(@AppScope scope: CoroutineScope) : this(scope, FIRST_FRAME_TIMEOUT_MS, AFTER_FRAME_SETTLE_MS)

    private val frame = CompletableDeferred<Unit>()
    private val frameOrTimeout = CompletableDeferred<Unit>()
    private val released = CompletableDeferred<Unit>()

    init {
        scope.launch {
            val shown = withTimeoutOrNull(timeoutMs) { frame.await() } != null
            frameOrTimeout.complete(Unit)
            if (shown) delay(settleMs)
            released.complete(Unit)
            runCatching { PerfDiagnostics.mark("startup:deferred-released", if (shown) 1 else 0) }
        }
    }

    fun firstFrameShown() {
        frame.complete(Unit)
    }

    suspend fun awaitRelease() = released.await()

    /** Turns [hold] on until the release, and off at the release or when the caller stops waiting. */
    suspend fun holdUntilRelease(hold: (Boolean) -> Unit) {
        hold(true)
        try {
            awaitRelease()
        } finally {
            hold(false)
        }
    }

    /** Without the settle after the frame. */
    suspend fun awaitFirstFrame() = frameOrTimeout.await()
}
