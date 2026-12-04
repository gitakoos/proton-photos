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

package eu.akoos.photos.presentation.viewer

import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.presentation.common.HiddenKind
import eu.akoos.photos.presentation.common.HiddenPhotoActions
import eu.akoos.photos.presentation.common.PhotoAction

/**
 * The viewer actions whose answer turns on whether the photo is hidden: the ones that send it somewhere
 * else, and the ones that make a new photo from it or record it where search and People read.
 */
data class ViewerOutboundActions(
    val backUpToDrive: Boolean,
    val addToAlbum: Boolean,
    val sendToApp: Boolean,
    val shareWithPeople: Boolean,
    val publicLink: Boolean,
    val edit: Boolean,
    val makeGif: Boolean,
    val labels: Boolean,
    val faces: Boolean,
    val compress: Boolean,
) {
    /** Whether the share drawer still has a row to draw, and so whether Share is worth opening. */
    val anyShareRoute: Boolean get() = sendToApp || shareWithPeople || publicLink

    companion object {
        val NONE = ViewerOutboundActions(
            backUpToDrive = false,
            addToAlbum = false,
            sendToApp = false,
            shareWithPeople = false,
            publicLink = false,
            edit = false,
            makeGif = false,
            labels = false,
            faces = false,
            compress = false,
        )
    }
}

object PhotoViewerVaultGate {

    /**
     * The vault file [item] renders from, or null when it is an ordinary photo.
     *
     * Asked of the item rather than of the screen the viewer was opened from, so a vaulted photo is
     * gated wherever it is reached. Only a device-backed item can name one; a cloud photo has no
     * device file, and its own hide is a filter that leaves the photo where it is.
     */
    fun vaultUriOf(item: GalleryItem?, isVaultUri: (String) -> Boolean): String? = when (item) {
        is GalleryItem.LocalOnly -> item.local.uri.takeIf(isVaultUri)
        is GalleryItem.Synced -> item.local.uri.takeIf(isVaultUri)
        is GalleryItem.CloudOnly, null -> null
    }

    /**
     * Which of the gated actions [item], hidden as [hidden], is offered, by [HiddenPhotoActions]. Every
     * other gate the viewer applies (a shared-with-me album, a missing cloud id, no account) stays where
     * it is and narrows this further.
     */
    fun outboundActions(item: GalleryItem?, hidden: HiddenKind): ViewerOutboundActions {
        if (item == null) return ViewerOutboundActions.NONE
        val isVideo = when (item) {
            is GalleryItem.LocalOnly -> item.local.mimeType
            is GalleryItem.Synced -> item.local.mimeType
            is GalleryItem.CloudOnly -> item.cloud.mimeType
        }.startsWith("video/")
        fun offered(action: PhotoAction) = HiddenPhotoActions.offered(action, hidden, isVideo)
        return ViewerOutboundActions(
            // Only a photo with no cloud copy has anything to back up.
            backUpToDrive = item is GalleryItem.LocalOnly && offered(PhotoAction.BACK_UP),
            addToAlbum = offered(PhotoAction.ADD_TO_ALBUM),
            sendToApp = offered(PhotoAction.SEND_TO_APP),
            shareWithPeople = offered(PhotoAction.SHARE_WITH_PEOPLE),
            publicLink = offered(PhotoAction.PUBLIC_LINK),
            edit = offered(PhotoAction.EDIT),
            makeGif = offered(PhotoAction.MAKE_GIF),
            labels = offered(PhotoAction.LABELS),
            faces = offered(PhotoAction.FACES),
            compress = offered(PhotoAction.COMPRESS),
        )
    }
}
