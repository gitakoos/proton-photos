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

package eu.akoos.photos.domain.entity

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Drive's public-link password, role and expiry rules, as the share sheet and the link update use them. */
class PublicLinkRulesTest {

    private val generated = "AbCdEfGhIjKl"

    @Test
    fun a_generated_link_carries_its_whole_password_in_the_fragment() {
        assertEquals(generated, PublicLinkRules.fragmentOf(2L, generated))
    }

    @Test
    fun a_link_with_a_custom_password_carries_only_the_generated_part() {
        assertEquals(generated, PublicLinkRules.fragmentOf(3L, generated + "secret"))
    }

    @Test
    fun legacy_links_have_a_bare_url() {
        assertNull(PublicLinkRules.fragmentOf(0L, "anything"))
        assertNull(PublicLinkRules.fragmentOf(1L, "typedpassword"))
    }

    @Test
    fun custom_password_is_read_from_the_custom_flag() {
        assertTrue(PublicLinkRules.hasCustomPassword(3L))
        assertTrue(PublicLinkRules.hasCustomPassword(1L))
        assertFalse(PublicLinkRules.hasCustomPassword(2L))
        assertFalse(PublicLinkRules.hasCustomPassword(0L))
    }

    @Test
    fun the_generated_part_is_kept_so_the_url_stays_the_same() {
        assertEquals(generated, PublicLinkRules.generatedPartOf(3L, generated + "secret"))
        assertEquals(generated, PublicLinkRules.generatedPartOf(2L, generated))
    }

    @Test
    fun a_legacy_or_short_password_needs_a_new_generated_part() {
        assertNull(PublicLinkRules.generatedPartOf(1L, "typedpassword"))
        assertNull(PublicLinkRules.generatedPartOf(2L, "short"))
        assertNull(PublicLinkRules.generatedPartOf(2L, "AbCdEfGhIjKlM"))
        assertNull(PublicLinkRules.generatedPartOf(3L, "short"))
    }

    @Test
    fun the_custom_part_is_what_follows_the_generated_one() {
        assertEquals("secret", PublicLinkRules.customPartOf(3L, generated + "secret"))
        assertEquals("typedpassword", PublicLinkRules.customPartOf(1L, "typedpassword"))
        assertNull(PublicLinkRules.customPartOf(2L, generated))
    }

    @Test
    fun flags_follow_whether_a_custom_password_is_set() {
        assertEquals(3L, PublicLinkRules.flagsFor("secret"))
        assertEquals(2L, PublicLinkRules.flagsFor(null))
        assertEquals(2L, PublicLinkRules.flagsFor(""))
    }

    @Test
    fun a_custom_password_may_be_one_to_fifty_characters() {
        assertTrue(PublicLinkRules.isCustomPasswordAllowed("a"))
        assertTrue(PublicLinkRules.isCustomPasswordAllowed("x".repeat(50)))
        assertFalse(PublicLinkRules.isCustomPasswordAllowed("x".repeat(51)))
        assertFalse(PublicLinkRules.isCustomPasswordAllowed(""))
    }

    @Test
    fun roles_map_to_drive_permission_bitmaps() {
        assertEquals(4L, LinkRole.VIEWER.permissions)
        assertEquals(6L, LinkRole.EDITOR.permissions)
        assertEquals(LinkRole.EDITOR, LinkRole.fromPermissions(6L))
        assertEquals(LinkRole.VIEWER, LinkRole.fromPermissions(4L))
    }

    @Test
    fun a_missing_or_unknown_bitmap_reads_as_viewer() {
        assertEquals(LinkRole.VIEWER, LinkRole.fromPermissions(null))
        assertEquals(LinkRole.VIEWER, LinkRole.fromPermissions(2L))
    }

    @Test
    fun expiry_may_be_set_from_tomorrow_to_ninety_days_ahead() {
        val range = PublicLinkRules.expiryRange(LocalDate.of(2026, 12, 4))
        assertEquals(LocalDate.of(2026, 12, 5), range.start)
        assertEquals(LocalDate.of(2027, 3, 4), range.endInclusive)
    }

    @Test
    fun a_picked_day_expires_at_the_end_of_that_day_in_local_time() {
        val zone = ZoneId.of("Europe/Budapest")
        assertEquals(1796511599999L, PublicLinkRules.expiryOf(LocalDate.of(2026, 12, 5), zone))
        assertEquals(1782943199999L, PublicLinkRules.expiryOf(LocalDate.of(2026, 7, 1), zone))
    }

    @Test
    fun expiry_goes_to_the_server_in_whole_seconds() {
        assertEquals(1796511599L, PublicLinkRules.toServerSeconds(1796511599999L))
        assertNull(PublicLinkRules.toServerSeconds(null))
    }

    @Test
    fun a_zero_or_missing_server_expiry_means_never() {
        assertNull(PublicLinkRules.fromServerSeconds(0L))
        assertNull(PublicLinkRules.fromServerSeconds(null))
        assertEquals(1796511599000L, PublicLinkRules.fromServerSeconds(1796511599L))
    }

    @Test
    fun the_picker_opens_on_the_day_an_expiry_falls_on() {
        val zone = ZoneId.of("Europe/Budapest")
        assertEquals(LocalDate.of(2026, 12, 5), PublicLinkRules.dayOf(1796511599999L, zone))
    }
}
