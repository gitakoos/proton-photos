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

package eu.akoos.photos.domain.usecase

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.hidden.HiddenCloudCarry
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import kotlinx.coroutines.CancellationException
import me.proton.core.domain.entity.UserId
import javax.inject.Inject

private const val TAG = "CarryOverToCopy"

/**
 * Gives an edited copy what its original has, and leaves the original as it is: every album the original
 * is in, its favourite, its labels and its hide. The counterpart of [CarryOverToReplacement], which moves
 * these to a copy that takes the original's place. Each part stands alone, so one that fails costs that
 * part only and never the saved copy.
 */
class CarryOverToCopy @Inject constructor(
    @ApplicationContext private val context: Context,
    private val cloudRepo: DrivePhotoRepository,
    private val photoListingDao: PhotoListingDao,
    private val photoLabels: PhotoLabelRepository,
    private val hiddenCarry: HiddenCloudCarry,
) {
    /**
     * Carries [original] over to its Drive copy [copyLinkId]. [openedFromAlbum], the album the editor was
     * opened from, is joined too, in case the album listing does not name it. [labels] is false when the
     * labels already went onto the device copy, from where they follow it to Drive. Returns whether the
     * copy joined every album.
     */
    suspend fun toDriveCopy(
        userId: UserId,
        original: CloudPhoto,
        copyLinkId: String,
        openedFromAlbum: String? = null,
        labels: Boolean = true,
    ): Boolean {
        if (copyLinkId.isBlank() || copyLinkId == original.linkId) return true
        step("hide") { hiddenCarry.carry(original.linkId, copyLinkId) }
        val membership = step("album list") { cloudRepo.getVerifiedAlbumIdsByPhoto(userId) }
        val albums = membership?.get(original.linkId).orEmpty() + listOfNotNull(openedFromAlbum)
        var joinedAll = membership != null
        for (albumId in albums - membership?.get(copyLinkId).orEmpty()) {
            val joined = step("album") {
                cloudRepo.addPhotosToAlbum(userId, albumId, listOf(copyLinkId)).succeededLinkIds.contains(copyLinkId)
            } == true
            if (!joined) joinedAll = false
        }
        val listed = step("read the original") { photoListingDao.getByLinkId(original.linkId)?.toDomain() } ?: original
        if (listed.isFavoriteOnCloud) {
            step("favourite") { cloudRepo.setCloudFavorite(userId, listed.copy(linkId = copyLinkId), favorite = true) }
        }
        if (labels) step("labels") { photoLabels.copyLabels(listOf(original.linkId), copyLinkId) }
        return joinedAll
    }

    /** Carries the photo known by [originalKeys] (its device uri, and its Drive link when it has one) over to
     *  its device copy [copyUri]: the heart a device-only photo keeps on the device, and the labels. */
    suspend fun toDeviceCopy(originalKeys: List<String>, copyUri: String) {
        if (copyUri.isBlank() || copyUri in originalKeys) return
        step("favourite") {
            context.settingsDataStore.edit { prefs ->
                val ids = prefs[SettingsKeys.FAVORITE_IDS] ?: emptySet()
                if (originalKeys.any { it in ids } && copyUri !in ids) prefs[SettingsKeys.FAVORITE_IDS] = ids + copyUri
            }
        }
        step("labels") { photoLabels.copyLabels(originalKeys, copyUri) }
    }

    private suspend fun <T> step(what: String, block: suspend () -> T): T? =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "carrying the $what over failed: ${e.message}")
            null
        }
}
