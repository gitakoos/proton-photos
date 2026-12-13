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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UploadBatchProgressTest {

    private val mib = 1024L * 1024L

    private fun event(
        uri: String,
        status: UploadStatus,
        size: Long = 0L,
        done: Long = 0L,
        prepared: Long = 0L,
        compress: Float = 0f,
    ) = UploadProgress(
        uri = uri, displayName = uri, status = status, doneIdx = 0, totalCount = 2,
        sizeBytes = size, doneBytes = done, preparedBytes = prepared, compressFraction = compress,
    )

    @Test
    fun `a finished file counts by its size plus the per-file cost`() {
        val batch = UploadBatchProgress(mapOf("video" to 12 * mib, "photo" to 0L))

        val result = batch.record(event("video", UploadStatus.Done))

        assertEquals(0.8f, result, 0.0001f)
    }

    @Test
    fun `reading the file moves the bar before any block is sent`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))

        val result = batch.record(event("video", UploadStatus.Encrypting, size = 100 * mib, done = 50 * mib))

        assertEquals(0.26f, result, 0.0001f)
    }

    @Test
    fun `sent blocks move the bar on top of the read part`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))

        val result = batch.record(event("video", UploadStatus.Uploading, size = 100 * mib, done = 50 * mib, prepared = 100 * mib))

        assertEquals(0.72f, result, 0.0001f)
    }

    @Test
    fun `a fully sent file waiting for Drive stays short of done`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))

        val result = batch.record(event("video", UploadStatus.Uploading, size = 100 * mib, done = 100 * mib, prepared = 100 * mib))

        assertEquals(0.95f, result, 0.0001f)
    }

    @Test
    fun `compression fills the first part of the file`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))

        val result = batch.record(event("video", UploadStatus.Compressing, size = 100 * mib, compress = 0.5f))

        assertEquals(0.24f, result, 0.0001f)
    }

    @Test
    fun `the upload after compression starts where the compression ended`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))
        batch.record(event("video", UploadStatus.Compressing, size = 100 * mib, compress = 1f))

        val result = batch.record(event("video", UploadStatus.Encrypting, size = 40 * mib))

        assertEquals(0.45f, result, 0.0001f)
    }

    @Test
    fun `a late older frame never moves the bar back`() {
        val batch = UploadBatchProgress(mapOf("video" to 100 * mib))
        val ahead = batch.record(event("video", UploadStatus.Uploading, size = 100 * mib, done = 80 * mib, prepared = 100 * mib))

        val result = batch.record(event("video", UploadStatus.Encrypting, size = 100 * mib, done = 10 * mib))

        assertEquals(ahead, result, 0f)
    }

    @Test
    fun `a failed file counts as finished`() {
        val batch = UploadBatchProgress(mapOf("photo" to 0L))

        assertEquals(1f, batch.record(event("photo", UploadStatus.Failed)), 0f)
    }

    @Test
    fun `a file outside the batch changes nothing`() {
        val batch = UploadBatchProgress(mapOf("photo" to mib))

        assertEquals(0f, batch.record(event("other", UploadStatus.Done)), 0f)
    }

    @Test
    fun `an empty batch reads zero`() {
        assertEquals(0f, UploadBatchProgress(emptyMap()).record(event("x", UploadStatus.Done)), 0f)
    }

    @Test
    fun `a file entering the pipeline moves the bar a little`() {
        val batch = UploadBatchProgress(mapOf("photo" to mib))

        val result = batch.record(event("photo", UploadStatus.Encrypting, size = mib))

        assertTrue(result > 0f)
    }
}
