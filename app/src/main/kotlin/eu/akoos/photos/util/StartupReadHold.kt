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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** The longest the whole-library reads wait for the timeline's first list. */
private const val READ_HOLD_MAX_MS = 10_000L

/** Holds the whole-library reads (device scan, Drive listing, sync rows) while the timeline's first list is read. */
@Singleton
class StartupReadHold internal constructor(private val scope: CoroutineScope, private val maxMs: Long) {
    @Inject constructor(@AppScope scope: CoroutineScope) : this(scope, READ_HOLD_MAX_MS)

    private val armed = AtomicBoolean(false)
    private val gate = AtomicReference<CompletableDeferred<Unit>?>(null)

    /** Starts the hold; only the first call of the process does, and the hold ends by itself after [maxMs]. */
    fun arm() {
        if (!armed.compareAndSet(false, true)) return
        gate.set(CompletableDeferred())
        runCatching { PerfDiagnostics.mark("startup:reads-held", 0) }
        scope.launch {
            delay(maxMs)
            release()
        }
    }

    fun release() {
        val held = gate.getAndSet(null) ?: return
        held.complete(Unit)
        runCatching { PerfDiagnostics.mark("startup:reads-released", 0) }
    }

    /** Returns at once unless the hold is on. */
    suspend fun await() {
        gate.get()?.await()
    }

    companion object {
        /** A hold that is never armed, for code run without one. */
        fun none(scope: CoroutineScope): StartupReadHold = StartupReadHold(scope, 0L).also { it.armed.set(true) }
    }
}
