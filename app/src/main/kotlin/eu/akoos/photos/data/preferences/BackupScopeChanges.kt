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

import androidx.datastore.preferences.core.Preferences
import kotlinx.coroutines.delay

/** Which device files the folder backup covers, as the settings hold it. */
data class BackupScope(
    val backupEverything: Boolean,
    val selectedFolders: Set<String>?,
    val excludedFolders: Set<String>,
) {
    companion object {
        fun of(prefs: Preferences) = BackupScope(
            backupEverything = prefs[SettingsKeys.BACKUP_EVERYTHING] ?: false,
            selectedFolders = prefs[SettingsKeys.SYNC_FOLDER_NAMES],
            excludedFolders = prefs[SettingsKeys.EXCLUDED_FOLDER_NAMES] ?: emptySet(),
        )
    }
}

/** When a settings screen last changed the backup scope; a reconcile pass waits [SETTLE_MS] past it, so a choice undone at once is never acted on. */
object BackupScopeChanges {
    const val SETTLE_MS = 4_000L

    @Volatile
    private var changedAtMs = 0L

    fun markChanged() {
        changedAtMs = nowMs()
    }

    suspend fun awaitSettled() {
        while (true) {
            val wait = settleWaitMs(changedAtMs, nowMs())
            if (wait <= 0L) return
            delay(wait)
        }
    }

    private fun nowMs() = System.nanoTime() / 1_000_000L
}

/** How long a pass still waits after a change at [changedAtMs] (0 = none), at most [BackupScopeChanges.SETTLE_MS]. */
internal fun settleWaitMs(changedAtMs: Long, nowMs: Long): Long =
    if (changedAtMs == 0L) 0L
    else (changedAtMs + BackupScopeChanges.SETTLE_MS - nowMs).coerceIn(0L, BackupScopeChanges.SETTLE_MS)
