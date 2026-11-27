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

package eu.akoos.photos.data.ml

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A no-thumbnail video's kept preview: one per revision and account, replaced by a new revision, never lost lightly. */
class VideoPreviewStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val preview = byteArrayOf(1, 2, 3)
    private val newer = byteArrayOf(4, 5, 6)
    private var now = 1_000_000_000_000L

    private fun root() = File(temp.root, "video_previews")

    private fun store(
        write: (File, ByteArray) -> Unit = { file, bytes -> file.writeBytes(bytes) },
        read: (File) -> ByteArray? = { it.readBytes() },
    ) = VideoPreviewStore(root(), write, read, nowMs = { now })

    private fun fileCount() = root().walkTopDown().count { it.isFile }

    @Test
    fun `a kept preview reads back for its revision`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        assertTrue(store.has("acct", "v1", "rev-a"))
        assertArrayEquals(preview, store.read("acct", "v1", "rev-a"))
    }

    @Test
    fun `a new revision of the video has no preview`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        assertFalse(store.has("acct", "v1", "rev-b"))
        assertNull(store.read("acct", "v1", "rev-b"))
    }

    @Test
    fun `a preview of a new revision replaces the older one`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        store.put("acct", "v1", "rev-b", newer)

        assertFalse(store.has("acct", "v1", "rev-a"))
        assertArrayEquals(newer, store.read("acct", "v1", "rev-b"))
        assertEquals(1, fileCount())
    }

    @Test
    fun `another video keeps its own preview`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        store.put("acct", "v2", "rev-a", newer)

        assertArrayEquals(preview, store.read("acct", "v1", "rev-a"))
        assertArrayEquals(newer, store.read("acct", "v2", "rev-a"))
    }

    @Test
    fun `another account never sees the preview`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        assertFalse(store.has("other", "v1", "rev-a"))
        assertNull(store.read("other", "v1", "rev-a"))
    }

    @Test
    fun `no preview kept reads as none`() {
        assertNull(store().read("acct", "v1", "rev-a"))
    }

    @Test
    fun `a preview that will not open now is kept for a later read`() {
        var opens = false
        val store = store(read = { if (opens) it.readBytes() else null })
        store.put("acct", "v1", "rev-a", preview)

        assertNull(store.read("acct", "v1", "rev-a"))
        opens = true

        assertArrayEquals(preview, store.read("acct", "v1", "rev-a"))
    }

    @Test
    fun `a write that fails leaves the older preview as it was`() {
        var failWrites = false
        val store = store(write = { file, bytes -> if (failWrites) throw java.io.IOException("full") else file.writeBytes(bytes) })
        store.put("acct", "v1", "rev-a", preview)
        failWrites = true

        store.put("acct", "v1", "rev-b", newer)

        assertArrayEquals(preview, store.read("acct", "v1", "rev-a"))
        assertFalse(store.has("acct", "v1", "rev-b"))
    }

    @Test
    fun `the preview of a video the library stopped listing stays through the grace`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)
        store.keepOnly("acct", mapOf("v2" to "rev-a"))
        now += UNLISTED_VIDEO_PREVIEW_GRACE_MS - 1_000

        store.keepOnly("acct", mapOf("v2" to "rev-a"))

        assertTrue(store.has("acct", "v1", "rev-a"))
    }

    @Test
    fun `the preview of a video the library stopped listing goes after the grace`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)
        store.keepOnly("acct", mapOf("v2" to "rev-a"))
        now += UNLISTED_VIDEO_PREVIEW_GRACE_MS + 1_000

        store.keepOnly("acct", mapOf("v2" to "rev-a"))

        assertFalse(store.has("acct", "v1", "rev-a"))
        assertEquals(0, fileCount())
    }

    @Test
    fun `a video listed again before the grace ends keeps its preview for good`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)
        store.keepOnly("acct", mapOf("v2" to "rev-a"))
        store.keepOnly("acct", mapOf("v1" to "rev-a"))
        now += UNLISTED_VIDEO_PREVIEW_GRACE_MS + 1_000

        store.keepOnly("acct", mapOf("v1" to "rev-a"))

        assertTrue(store.has("acct", "v1", "rev-a"))
        assertEquals(1, fileCount())
    }

    @Test
    fun `the preview of a revision the library no longer lists is dropped`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        store.keepOnly("acct", mapOf("v1" to "rev-b"))

        assertFalse(store.has("acct", "v1", "rev-a"))
        assertEquals(0, fileCount())
    }

    @Test
    fun `an empty library read drops nothing`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)

        store.keepOnly("acct", emptyMap())

        assertTrue(store.has("acct", "v1", "rev-a"))
    }

    @Test
    fun `dropping one account's old previews leaves another account's`() {
        val store = store()
        store.put("acct", "v1", "rev-a", preview)
        store.put("other", "v9", "rev-a", newer)

        store.keepOnly("acct", mapOf("v1" to "rev-b"))

        assertFalse(store.has("acct", "v1", "rev-a"))
        assertTrue(store.has("other", "v9", "rev-a"))
    }

    @Test
    fun `a landscape frame larger than a grid thumbnail is scaled to a 512 pixel long edge`() {
        assertEquals(512 to 288, gridThumbnailSize(1920, 1080))
    }

    @Test
    fun `a portrait frame larger than a grid thumbnail is scaled to a 512 pixel long edge`() {
        assertEquals(288 to 512, gridThumbnailSize(1080, 1920))
    }

    @Test
    fun `a frame no larger than a grid thumbnail keeps its size`() {
        assertEquals(512 to 400, gridThumbnailSize(512, 400))
    }

    @Test
    fun `a very thin frame keeps at least one pixel across`() {
        assertEquals(512 to 1, gridThumbnailSize(4000, 2))
    }
}
