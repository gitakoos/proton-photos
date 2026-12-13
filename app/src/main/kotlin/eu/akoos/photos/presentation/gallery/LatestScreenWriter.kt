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

package eu.akoos.photos.presentation.gallery

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicReference

/** Keeps only the newest offered value and writes it one write at a time, under the key read for that same value. */
internal class LatestScreenWriter<T : Any>(
    private val keyOf: suspend (T) -> String?,
    private val write: (String, T) -> Unit,
) {
    private val pending = AtomicReference<T?>(null)
    private val lock = Mutex()

    val hasPending: Boolean get() = pending.get() != null

    fun offer(value: T) {
        pending.set(value)
    }

    /** Writes the newest offered value and returns it; null when nothing waits or no key can be read. */
    suspend fun flush(): T? = lock.withLock {
        var value = pending.get() ?: return@withLock null
        var key = keyOf(value) ?: return@withLock null
        while (pending.get() !== value) {
            value = pending.get() ?: return@withLock null
            key = keyOf(value) ?: return@withLock null
        }
        write(key, value)
        pending.compareAndSet(value, null)
        value
    }
}
