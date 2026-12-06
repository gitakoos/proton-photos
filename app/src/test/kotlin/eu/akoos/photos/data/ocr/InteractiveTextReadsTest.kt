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

package eu.akoos.photos.data.ocr

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Test

/** The background text pass waits for the user's own Copy text, and only for as long as it runs. */
class InteractiveTextReadsTest {

    @Test
    fun `a background read waits while an interactive read is in flight`() = runTest {
        val release = CompletableDeferred<Unit>()
        launch { InteractiveTextReads.run { release.await() } }
        runCurrent()

        val idle = withTimeoutOrNull(1_000L) { InteractiveTextReads.awaitIdle() }

        assertEquals(null, idle)
        release.complete(Unit)
    }

    @Test
    fun `a background read goes ahead once the interactive read ends, even one that threw`() = runTest {
        runCatching { InteractiveTextReads.run<Unit> { error("read failed") } }

        val idle = withTimeoutOrNull(1_000L) { InteractiveTextReads.awaitIdle() }

        assertEquals(Unit, idle)
    }
}
