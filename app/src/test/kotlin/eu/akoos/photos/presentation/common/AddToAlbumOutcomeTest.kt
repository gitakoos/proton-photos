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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pins the decision every "add to album" surface (the timeline selection controller, location detail,
 * device folders) reads its result wording from, so a full success stays quiet, a partial or full
 * reject is always surfaced, and a thrown error can never read as a silent success. The message pick
 * keeps a photo that is only queued to upload from ever reading as added.
 *
 * No Android, no Context, no Robolectric: plain JVM assertions over the counts.
 */
class AddToAlbumOutcomeTest {

    @Test
    fun `every photo added owes no failure`() {
        val outcome = addToAlbumOutcome(requested = 5, succeededLinkIds = 5, failedLinkIds = 0, threw = false)
        assertEquals(AddToAlbumOutcome(added = 5, failed = 0), outcome)
        assertFalse(outcome.isPartialOrFullFailure)
    }

    @Test
    fun `a partial reject keeps both counts and reports a failure`() {
        val outcome = addToAlbumOutcome(requested = 13, succeededLinkIds = 10, failedLinkIds = 3, threw = false)
        assertEquals(10, outcome.added)
        assertEquals(3, outcome.failed)
        assertTrue(outcome.isPartialOrFullFailure)
    }

    @Test
    fun `a total server reject added nothing and reports a failure`() {
        val outcome = addToAlbumOutcome(requested = 4, succeededLinkIds = 0, failedLinkIds = 4, threw = false)
        assertEquals(0, outcome.added)
        assertEquals(4, outcome.failed)
        assertTrue(outcome.isPartialOrFullFailure)
    }

    @Test
    fun `a thrown error counts every requested photo as failed`() {
        val outcome = addToAlbumOutcome(requested = 7, succeededLinkIds = 0, failedLinkIds = 0, threw = true)
        assertEquals(0, outcome.added)
        assertEquals(7, outcome.failed)
        assertTrue(outcome.isPartialOrFullFailure)
    }

    @Test
    fun `photos that all joined now read as added`() {
        assertEquals(AddToAlbumMessage.Added, addToAlbumMessage(joined = 4, queued = 0))
    }

    @Test
    fun `a mix of joined and queued photos names the ones still uploading`() {
        assertEquals(AddToAlbumMessage.AddedAndUploading(uploading = 3), addToAlbumMessage(joined = 2, queued = 3))
    }

    @Test
    fun `photos that were only queued never read as added`() {
        assertEquals(AddToAlbumMessage.Uploading(uploading = 5), addToAlbumMessage(joined = 0, queued = 5))
    }

    @Test
    fun `nothing joined and nothing queued reads as nothing added`() {
        assertEquals(AddToAlbumMessage.NothingAdded, addToAlbumMessage(joined = 0, queued = 0))
    }

    @Test
    fun `photos the album already held are neither added nor failed`() {
        val outcome = addToAlbumOutcome(requested = 3, succeededLinkIds = 1, failedLinkIds = 0, threw = false, already = 2)
        assertEquals(AddToAlbumOutcome(added = 1, failed = 0, already = 2), outcome)
        assertFalse(outcome.isPartialOrFullFailure)
    }

    @Test
    fun `an add that found every photo already there says so`() {
        assertEquals(AddToAlbumMessage.AlreadyInAlbum(count = 2), addToAlbumMessage(joined = 0, queued = 0, already = 2))
    }

    @Test
    fun `an add that joined some photos reads as added even when others were already there`() {
        assertEquals(AddToAlbumMessage.Added, addToAlbumMessage(joined = 1, queued = 0, already = 2))
    }
}
