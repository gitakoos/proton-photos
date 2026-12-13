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

package eu.akoos.photos.data.hidden

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.util.combineSqlChunks
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import me.proton.core.accountmanager.domain.AccountManager
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Which vaulted photos still have a Drive copy, for every surface that tells the user so: the cloud
 * badge on a vault photo, the viewer's status pill and details, and the sign-out count of photos Drive
 * keeps.
 *
 * The vault records the Drive copy a photo was paired to when it was hidden, and that record alone
 * proves nothing now: the copy may have been trashed or deleted since, or never have reached Drive. A
 * photo counts as having one only while the account's cloud listing holds it
 * ([HiddenVaultDecisions.confirmedDriveCopies]), the same rule that shows a device photo as backed up.
 */
@Singleton
class HiddenVaultDriveCopies @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountManager: AccountManager,
    private val photoListingDao: PhotoListingDao,
) {

    /** The vault uris whose Drive copy the listing holds, updated as the records or the listing change. Empty with
     *  no account. */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeConfirmedUris(): Flow<Set<String>> =
        accountManager.getPrimaryUserId()
            .distinctUntilChanged()
            .flatMapLatest { userId ->
                if (userId == null) return@flatMapLatest flowOf(emptySet())
                context.settingsDataStore.data
                    .map { HiddenVaultDecisions.cloudIdsByUri(it[SettingsKeys.HIDDEN_URI_CLOUD_ID_MAP] ?: emptySet()) }
                    .distinctUntilChanged()
                    .flatMapLatest { cloudIdByUri ->
                        cloudIdByUri.values.toSet()
                            .combineSqlChunks(naturalOrder()) { photoListingDao.observeListedLinkIds(userId.id, it) }
                            .map { listed -> HiddenVaultDecisions.confirmedDriveCopies(cloudIdByUri, listed.toSet()) }
                    }
            }
            .distinctUntilChanged()
}
