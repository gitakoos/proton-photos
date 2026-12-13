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

package eu.akoos.photos.data.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import eu.akoos.photos.domain.repository.PendingChangedCopy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The replaces a changed device file waits for are kept on disk, so a restart does not lose them. */
class ChangedCopyReplaceStoreImplTest {

    @get:Rule
    val folder = TemporaryFolder()

    private fun <T> withStore(file: File, block: suspend (ChangedCopyReplaceStoreImpl) -> T): T {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope, produceFile = { file })
        return try {
            runBlocking { block(ChangedCopyReplaceStoreImpl { dataStore }) }
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun `a recorded replace and the baseline survive a restart`() {
        val file = File(folder.root, "settings.preferences_pb")
        withStore(file) { store ->
            store.add(PendingChangedCopy("content://media/1", "old-1", "sha-1"))
            store.add(PendingChangedCopy("content://media/2", "old-2", "sha-2", setOf("stalled-a", "stalled-b")))
            store.baselineMs(1_000L)
        }

        withStore(file) { store ->
            assertEquals(PendingChangedCopy("content://media/1", "old-1", "sha-1"), store.pendingFor("content://media/1"))
            assertEquals(setOf("stalled-a", "stalled-b"), store.pendingFor("content://media/2")?.stalledLinkIds)
            assertEquals(setOf("old-1", "old-2", "stalled-a", "stalled-b"), store.heldLinkIds())
            assertEquals(1_000L, store.baselineMs(9_000L))
        }
    }

    @Test
    fun `a new record for the same file takes the old one's place and removal forgets it`() {
        val file = File(folder.root, "settings.preferences_pb")
        withStore(file) { store ->
            store.add(PendingChangedCopy("content://media/1", "old-1", "sha-1"))
            store.add(PendingChangedCopy("content://media/1", "old-2", "sha-2"))
            assertEquals(listOf(PendingChangedCopy("content://media/1", "old-2", "sha-2")), store.all())

            store.remove("content://media/1")
            assertNull(store.pendingFor("content://media/1"))
        }
    }
}
