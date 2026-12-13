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

package eu.akoos.photos.presentation.common

import eu.akoos.photos.domain.entity.GalleryItem

/** How a photo is hidden, which decides what may still be done with it. */
enum class HiddenKind {
    NONE,

    /** A device photo held in the vault, an app-private file that only the vault's own writers keep hidden. */
    VAULT,

    /** A Drive photo hidden by its link, on its own or through a hidden album; a new photo made from it is not. */
    CLOUD,
}

/** The actions a hidden photo is offered or refused, in the viewer and in the Hidden page's selection alike. */
enum class PhotoAction {
    ADD_TO_ALBUM,
    SHARE_WITH_PEOPLE,
    PUBLIC_LINK,
    SEND_TO_APP,
    BACK_UP,
    EDIT,
    MAKE_GIF,
    LABELS,
    FACES,
    COMPRESS,
    FAVORITE,
    EDIT_METADATA,
    STRIP_METADATA,
    RENAME,
    OFFLINE,
    SAVE_TO_DEVICE,
    DELETE,
}

/**
 * What would take a hidden photo out of Hidden. Hidden is a list kept on this phone, so anything that
 * puts the photo, or a new photo made from it, where that list does not reach is left out: an album or
 * a share others see, a back-up or compressed copy on Drive, an edited copy or a GIF saved to the
 * timeline, labels and faces that search and People read. The photo editor writes a vaulted photo's
 * copy back into the vault, so a vaulted photo keeps it; the video editor and the GIF maker do not.
 */
object HiddenPhotoActions {

    private val LEAVES_HIDDEN: Set<PhotoAction> = setOf(
        PhotoAction.ADD_TO_ALBUM,
        PhotoAction.SHARE_WITH_PEOPLE,
        PhotoAction.PUBLIC_LINK,
        PhotoAction.BACK_UP,
        PhotoAction.MAKE_GIF,
        PhotoAction.LABELS,
        PhotoAction.FACES,
        PhotoAction.COMPRESS,
    )

    /** Whether a photo hidden as [kind] is offered [action]; one that is not is left out, never greyed. */
    fun offered(action: PhotoAction, kind: HiddenKind, isVideo: Boolean = false): Boolean = when {
        kind == HiddenKind.NONE -> true
        action in LEAVES_HIDDEN -> false
        action == PhotoAction.EDIT -> kind == HiddenKind.VAULT && !isVideo
        else -> true
    }

    /**
     * Whether "Save as copy" copies [item] on Drive rather than on this phone. A hidden Drive photo's
     * device file would give a plain copy in the camera folder; a Drive copy is hidden the way the
     * photo is. [driveHidden] says whether its Drive photo is hidden.
     */
    fun copiesOnDrive(item: GalleryItem, driveHidden: Boolean): Boolean = when (item) {
        is GalleryItem.CloudOnly -> true
        is GalleryItem.Synced -> driveHidden
        is GalleryItem.LocalOnly -> false
    }

    /**
     * How [item] is hidden. [vaulted] answers for its device file; [hiddenLinkIds] are the Drive photos
     * hidden one by one; [inHiddenArea] is true when the viewer was opened from Hidden or from a hidden
     * album, where every Drive photo shown is hidden. A device photo outside the vault is never hidden here.
     */
    fun kindOf(
        item: GalleryItem?,
        vaulted: Boolean,
        hiddenLinkIds: Set<String>,
        inHiddenArea: Boolean,
    ): HiddenKind {
        val linkId = when (item) {
            is GalleryItem.CloudOnly -> item.cloud.linkId
            is GalleryItem.Synced -> item.cloud.linkId
            is GalleryItem.LocalOnly, null -> null
        }
        return when {
            item == null -> HiddenKind.NONE
            vaulted -> HiddenKind.VAULT
            linkId != null && (inHiddenArea || linkId in hiddenLinkIds) -> HiddenKind.CLOUD
            else -> HiddenKind.NONE
        }
    }
}
