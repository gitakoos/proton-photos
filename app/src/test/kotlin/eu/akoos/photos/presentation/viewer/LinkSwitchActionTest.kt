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

import org.junit.Assert.assertEquals
import org.junit.Test

/** What the public-link card's switch does in each state of the link. */
class LinkSwitchActionTest {

    private val active = PublicLinkState.Active(url = "https://drive.proton.me/urls/T#p")

    @Test
    fun switching_an_active_link_off_asks_before_removing_it() {
        assertEquals(LinkSwitchAction.CONFIRM_REMOVE, linkSwitchAction(active, needsUpload = false))
    }

    @Test
    fun switching_on_creates_the_link() {
        assertEquals(LinkSwitchAction.CREATE, linkSwitchAction(PublicLinkState.None, needsUpload = false))
    }

    @Test
    fun switching_on_a_photo_not_backed_up_uploads_it_first() {
        assertEquals(LinkSwitchAction.UPLOAD_AND_CREATE, linkSwitchAction(PublicLinkState.None, needsUpload = true))
    }

    @Test
    fun after_a_failure_the_switch_tries_to_create_again() {
        assertEquals(LinkSwitchAction.CREATE, linkSwitchAction(PublicLinkState.Error("x"), needsUpload = false))
    }

    @Test
    fun the_switch_does_nothing_while_a_change_is_in_flight() {
        assertEquals(LinkSwitchAction.NONE, linkSwitchAction(PublicLinkState.Loading, needsUpload = false))
    }
}
