/*
 * Photos for Proton
 * Copyright (C) 2026 Akoos <https://akoos.eu>
 *
 * Source:  https://github.com/gitakoos/photos-desktop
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

package eu.akoos.photos.data.ocr

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update

/**
 * The reads the user is waiting on right now (Copy text in the viewer), counted process-wide so the
 * background text pass starts no read of its own while one is in flight. The viewer holds its own
 * reader, so it never queues behind the background one; this only keeps the two from competing for the
 * processor and for memory while the user watches.
 */
object InteractiveTextReads {

    private val inFlight = MutableStateFlow(0)

    /** Runs [block] counted as an interactive read. */
    suspend fun <T> run(block: suspend () -> T): T {
        inFlight.update { it + 1 }
        try {
            return block()
        } finally {
            inFlight.update { it - 1 }
        }
    }

    /** Suspends until no interactive read is in flight. */
    suspend fun awaitIdle() {
        inFlight.first { it == 0 }
    }
}
