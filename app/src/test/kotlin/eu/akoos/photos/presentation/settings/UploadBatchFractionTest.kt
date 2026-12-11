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

package eu.akoos.photos.presentation.settings

import org.junit.Assert.assertEquals
import org.junit.Test

/** The Sync card's percentage while files are still going up. */
class UploadBatchFractionTest {

    private fun row(status: UploadEventStatus, size: Long, sent: Long) =
        UploadEvent(uri = "u$size$sent", displayName = "f", status = status, sizeBytes = size, doneBytes = sent)

    @Test
    fun `a half-sent file counts as half a file`() {
        assertEquals(0.25f, uploadBatchFraction(done = 0, total = 2, events = listOf(row(UploadEventStatus.Uploading, 1000, 500))), 0.0001f)
    }

    @Test
    fun `finished files and sent parts add up`() {
        val events = listOf(row(UploadEventStatus.Uploading, 4000, 1000), row(UploadEventStatus.Uploading, 100, 100))
        assertEquals(0.5625f, uploadBatchFraction(done = 1, total = 4, events = events), 0.0001f)
    }

    @Test
    fun `encrypting compressing and queued files add nothing`() {
        val events = listOf(
            row(UploadEventStatus.Encrypting, 1000, 900),
            row(UploadEventStatus.Compressing, 1000, 900),
            row(UploadEventStatus.Queued, 1000, 0),
        )
        assertEquals(0.5f, uploadBatchFraction(done = 2, total = 4, events = events), 0.0001f)
    }

    @Test
    fun `a file of unknown size adds nothing`() {
        assertEquals(0f, uploadBatchFraction(done = 0, total = 3, events = listOf(row(UploadEventStatus.Uploading, 0, 500))), 0.0001f)
    }

    @Test
    fun `a sent count past the size stops at the whole file`() {
        assertEquals(0.5f, uploadBatchFraction(done = 0, total = 2, events = listOf(row(UploadEventStatus.Uploading, 100, 300))), 0.0001f)
    }

    @Test
    fun `an empty batch reads zero`() {
        assertEquals(0f, uploadBatchFraction(done = 0, total = 0, events = emptyList()), 0.0001f)
    }

    @Test
    fun `the share never passes the whole batch`() {
        assertEquals(1f, uploadBatchFraction(done = 2, total = 2, events = listOf(row(UploadEventStatus.Uploading, 100, 50))), 0.0001f)
    }
}
