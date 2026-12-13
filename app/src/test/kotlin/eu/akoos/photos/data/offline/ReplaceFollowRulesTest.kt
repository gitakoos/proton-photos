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

package eu.akoos.photos.data.offline

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Which photo took a trashed photo's place, by the same rules the desktop app follows. */
class ReplaceFollowRulesTest {

    private val old = facts("old", live = false, trashed = true, createTime = 1_000L, trashTime = 10_100L, sha1 = "aaa")

    private fun facts(
        linkId: String,
        live: Boolean = true,
        trashed: Boolean = false,
        createTime: Long = 10_000L,
        trashTime: Long = 0L,
        name: String? = "IMG_1.jpg",
        captureTime: Long = 500L,
        mark: String? = null,
        sha1: String? = "bbb",
    ) = ReplaceLinkFacts(linkId, live, trashed, createTime, trashTime, name, captureTime, mark, sha1, "image/jpeg")

    @Test
    fun `a live photo marked as replacing the trashed one is its replacement`() {
        val found = replacementOf(old, listOf(old, facts("new", mark = "old")))

        assertEquals(FoundReplacement("old", "new", byMark = true), found)
    }

    @Test
    fun `a mark on a copy made more than twelve hours before the trash does not count`() {
        val copy = facts("new", createTime = 10_100L - REPLACE_WINDOW_SEC - 1, mark = "old", sha1 = "aaa")

        assertNull(replacementOf(old, listOf(old, copy)))
    }

    @Test
    fun `a mark on a copy made after the original went to the trash does not count`() {
        val late = facts("new", createTime = 10_100L + 301L, mark = "old", sha1 = "aaa")

        assertNull(replacementOf(old, listOf(old, late)))
    }

    @Test
    fun `a chain is followed through a trashed middle`() {
        val middle = facts("mid", live = false, trashed = true, createTime = 10_000L, trashTime = 10_200L, mark = "old")
        val last = facts("last", createTime = 10_150L, mark = "mid")

        assertEquals(FoundReplacement("old", "last", byMark = true), replacementOf(old, listOf(old, middle, last)))
    }

    @Test
    fun `a replacement under another name is found by its mark`() {
        val renamed = facts("new", name = "other.png", mark = "old")

        assertEquals(FoundReplacement("old", "new", byMark = true), replacementOf(old, listOf(renamed), mapOf("old" to "new")))
    }

    @Test
    fun `a photo out of the trash has no replacement`() {
        val live = facts("old", sha1 = "aaa")

        assertNull(replacementOf(live, listOf(live, facts("new", mark = "old"))))
    }

    @Test
    fun `without a mark, one photo of the same name, capture time and other bytes uploaded near the trash is the replacement`() {
        val found = replacementOf(old, listOf(old, facts("new", createTime = 10_100L + UNMARKED_WINDOW_SEC)))

        assertEquals(FoundReplacement("old", "new", byMark = false), found)
    }

    @Test
    fun `the same bytes put back are not a replacement`() {
        assertNull(replacementOf(old, listOf(old, facts("new", sha1 = "aaa"))))
    }

    @Test
    fun `another capture time is not a replacement`() {
        assertNull(replacementOf(old, listOf(old, facts("new", captureTime = 501L))))
    }

    @Test
    fun `an unknown digest on either side is not a replacement`() {
        val noDigest = old.copy(sha1 = null)

        assertNull(replacementOf(noDigest, listOf(noDigest, facts("new"))))
        assertNull(replacementOf(old, listOf(old, facts("new", sha1 = null))))
    }

    @Test
    fun `an upload more than ten minutes from the trash is not a replacement`() {
        assertNull(replacementOf(old, listOf(old, facts("new", createTime = 10_100L + UNMARKED_WINDOW_SEC + 1))))
    }

    @Test
    fun `two candidates are not a replacement`() {
        assertNull(replacementOf(old, listOf(old, facts("new1"), facts("new2"))))
    }

    @Test
    fun `a replacement may go up under the stem in each written format`() {
        assertEquals(
            listOf("IMG_1.HEIC", "IMG_1.jpg", "IMG_1.jpeg", "IMG_1.png", "IMG_1.webp", "IMG_1.mp4"),
            nameVariants("IMG_1.HEIC"),
        )
    }

    @Test
    fun `the record keeps the newest entries up to its cap`() {
        val once = ReplaceRecords.put(setOf("1|a|b", "2|c|d"), "e", "f", nowMs = 3L, cap = 2, onePerFirst = false)

        assertEquals(listOf("c" to "d", "e" to "f"), ReplaceRecords.pairs(once).sortedBy { it.first })
    }

    @Test
    fun `a mark record keeps one entry per replaced link`() {
        val updated = ReplaceRecords.put(setOf("1|a|b"), "a", "c", nowMs = 2L, cap = 10, onePerFirst = true)

        assertEquals(setOf("2|a|c"), updated)
    }
}
