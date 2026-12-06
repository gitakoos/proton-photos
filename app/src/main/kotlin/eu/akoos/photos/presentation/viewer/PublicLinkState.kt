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

import eu.akoos.photos.domain.entity.LinkRole
import eu.akoos.photos.domain.entity.PhotoPublicLink

/** Per-photo public-link state for [ManagePublicLinkSheet], reset to [None] on every page/selection
 *  change so a link from the previous photo can't bleed onto the next. */
sealed class PublicLinkState {
    /** No link exists (or the photo isn't backed up). The sheet offers "Create link". */
    data object None : PublicLinkState()
    /** A create/lookup round-trip is in flight. */
    data object Loading : PublicLinkState()
    /** A live link; [hasPassword] true when visitors must also type a custom password. */
    data class Active(
        val url: String,
        val hasPassword: Boolean = false,
        /** Epoch ms when the link stops working; null when it never does. */
        val expiresAt: Long? = null,
        val role: LinkRole = LinkRole.VIEWER,
        /** False for a legacy link, which a change gives a new URL. */
        val canUpdate: Boolean = true,
        /** A change that failed on this link, already localized; the link itself is as shown. */
        val error: String? = null,
    ) : PublicLinkState() {
        constructor(link: PhotoPublicLink, error: String? = null) :
            this(link.url, link.hasCustomPassword, link.expiresAt, link.role, link.canUpdate, error)
    }
    /** The last operation failed; [message] is already localized for display. [readFailed]: the
     *  link could not even be read, so trying again reads it rather than creating one. */
    data class Error(val message: String, val readFailed: Boolean = false) : PublicLinkState()
}

/** What flipping the link card's switch does from [state]. */
enum class LinkSwitchAction { CREATE, UPLOAD_AND_CREATE, CONFIRM_REMOVE, NONE }

fun linkSwitchAction(state: PublicLinkState, needsUpload: Boolean): LinkSwitchAction = when (state) {
    is PublicLinkState.Active -> LinkSwitchAction.CONFIRM_REMOVE
    is PublicLinkState.Loading -> LinkSwitchAction.NONE
    is PublicLinkState.None, is PublicLinkState.Error ->
        if (needsUpload) LinkSwitchAction.UPLOAD_AND_CREATE else LinkSwitchAction.CREATE
}
