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
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The frame one walk took of a Drive video's original, kept so the other walk reads it without a second
 * download: used once by each walk, then gone, and never kept past a day or a sign-out.
 */
class VideoFrameStoreTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val frame = byteArrayOf(1, 2, 3)
    private var now = 1_000_000_000_000L

    private fun dir() = File(temp.root, "frames")

    private fun store(read: (File) -> ByteArray? = { it.readBytes() }) =
        VideoFrameStore(dir(), nowMs = { now }, write = { file, bytes -> file.writeBytes(bytes) }, read = read)

    private fun ageAll(byMs: Long) {
        dir().listFiles()!!.forEach { it.setLastModified(now - byMs) }
    }

    @Test
    fun `the other walk reads the frame one walk kept`() {
        val store = store()
        store.put("k", frame, MlWalkKind.FACES)

        assertArrayEquals(frame, store.take("k", MlWalkKind.SEARCH))
    }

    @Test
    fun `the frame goes once both walks have used it`() {
        val store = store()
        store.put("k", frame, MlWalkKind.FACES)
        store.take("k", MlWalkKind.SEARCH)

        assertNull(store.take("k", MlWalkKind.SEARCH))
        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun `the frame stays while only the walk that kept it has used it`() {
        val store = store()
        store.put("k", frame, MlWalkKind.SEARCH)

        assertArrayEquals(frame, store.take("k", MlWalkKind.SEARCH))
        assertArrayEquals(frame, store.take("k", MlWalkKind.FACES))
    }

    @Test
    fun `no frame kept reads as none`() {
        assertNull(store().take("k", MlWalkKind.FACES))
    }

    @Test
    fun `a frame older than a day is dropped`() {
        val store = store()
        store.put("k", frame, MlWalkKind.FACES)
        ageAll(VIDEO_FRAME_MAX_AGE_MS + 1)

        assertNull(store.take("k", MlWalkKind.SEARCH))
        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun `a frame just under a day old is still read`() {
        val store = store()
        store.put("k", frame, MlWalkKind.FACES)
        ageAll(VIDEO_FRAME_MAX_AGE_MS - 1_000)

        assertArrayEquals(frame, store.take("k", MlWalkKind.SEARCH))
    }

    @Test
    fun `clear drops every frame`() {
        val store = store()
        store.put("a", frame, MlWalkKind.FACES)
        store.put("b", frame, MlWalkKind.SEARCH)

        store.clear()

        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun `a frame that no longer reads is dropped`() {
        val store = store(read = { null })
        store.put("k", frame, MlWalkKind.FACES)

        assertNull(store.take("k", MlWalkKind.SEARCH))
        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun `a write that fails keeps nothing`() {
        val store = VideoFrameStore(dir(), nowMs = { now }, write = { _, _ -> throw java.io.IOException("full") })

        store.put("k", frame, MlWalkKind.FACES)

        assertEquals(0, dir().listFiles()!!.size)
    }

    @Test
    fun `a new revision of the same video has its own frame`() {
        assertNotEquals(videoFrameKey("acct", "v1", "rev-a"), videoFrameKey("acct", "v1", "rev-b"))
    }

    @Test
    fun `another account never shares a frame`() {
        assertNotEquals(videoFrameKey("acct", "v1", "rev-a"), videoFrameKey("other", "v1", "rev-a"))
    }
}
