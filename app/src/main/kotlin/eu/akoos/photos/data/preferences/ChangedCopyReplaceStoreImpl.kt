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

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.domain.repository.ChangedCopyReplaceStore
import eu.akoos.photos.domain.repository.PendingChangedCopy
import kotlinx.coroutines.flow.first
import javax.inject.Inject
import javax.inject.Singleton

/** [ChangedCopyReplaceStore] in the settings store, one `oldLinkId,stalledLinkIds|sha1|uri` entry per device file. */
@Singleton
class ChangedCopyReplaceStoreImpl internal constructor(
    private val store: () -> DataStore<Preferences>,
) : ChangedCopyReplaceStore {

    @Inject
    constructor(@ApplicationContext context: Context) : this({ context.settingsDataStore })

    override suspend fun all(): List<PendingChangedCopy> =
        (store().data.first()[SettingsKeys.CHANGED_COPY_REPLACES] ?: emptySet()).mapNotNull(::parse)

    override suspend fun pendingFor(deviceUri: String): PendingChangedCopy? = all().firstOrNull { it.deviceUri == deviceUri }

    override suspend fun add(entry: PendingChangedCopy) {
        store().edit { p ->
            val kept = (p[SettingsKeys.CHANGED_COPY_REPLACES] ?: emptySet()).filterNot { parse(it)?.deviceUri == entry.deviceUri }
            val links = (listOf(entry.oldLinkId) + entry.stalledLinkIds).joinToString(",")
            p[SettingsKeys.CHANGED_COPY_REPLACES] = kept.toSet() + "$links|${entry.deviceSha1}|${entry.deviceUri}"
        }
    }

    override suspend fun remove(deviceUri: String) {
        store().edit { p ->
            p[SettingsKeys.CHANGED_COPY_REPLACES] =
                (p[SettingsKeys.CHANGED_COPY_REPLACES] ?: emptySet()).filterNot { parse(it)?.deviceUri == deviceUri }.toSet()
        }
    }

    override suspend fun baselineMs(nowMs: Long): Long {
        var baseline = nowMs
        store().edit { p ->
            val stored = p[SettingsKeys.CHANGED_COPY_BASELINE_MS]
            if (stored != null) baseline = stored else p[SettingsKeys.CHANGED_COPY_BASELINE_MS] = nowMs
        }
        return baseline
    }

    private fun parse(entry: String): PendingChangedCopy? {
        val links = entry.substringBefore('|', "").split(',').filter { it.isNotEmpty() }
        val rest = entry.substringAfter('|', "")
        val sha1 = rest.substringBefore('|', "")
        val uri = rest.substringAfter('|', "")
        if (links.isEmpty() || sha1.isEmpty() || uri.isEmpty()) return null
        return PendingChangedCopy(uri, links.first(), sha1, links.drop(1).toSet())
    }
}
