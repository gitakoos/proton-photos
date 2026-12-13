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

package eu.akoos.photos.data.crypto

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The app's own upload writes the replaces mark into a photo's extended attributes the way the desktop app reads it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoXAttrJsonTest {

    private fun json(replaces: String?) = photoXAttrJson(
        modificationTimeIso = "2026-10-23T08:00:00Z",
        sizeBytes = 10L,
        blockSizes = listOf(10L),
        width = 4,
        height = 3,
        durationMillis = 0L,
        sha1HexDigest = "ABCDEF0123",
        replacesLinkId = replaces,
    )

    @Test
    fun `a replacement carries the replaces mark beside the other sections`() {
        val parsed = JSONObject(json("oldLink=="))

        assertEquals("oldLink==", parsed.getJSONObject("PhotosForProton").getString("Replaces"))
        assertEquals(10L, parsed.getJSONObject("Common").getLong("Size"))
        assertEquals(4, parsed.getJSONObject("Media").getInt("Width"))
    }

    @Test
    fun `the exact JSON of a replacement`() {
        assertEquals(
            """{"Common":{"ModificationTime":"2026-10-23T08:00:00Z","Size":10,"BlockSizes":[10],"Digests":{"SHA1":"ABCDEF0123"}},""" +
                """"Media":{"Width":4,"Height":3,"Duration":0},"PhotosForProton":{"Replaces":"oldLink=="}}""",
            json("oldLink=="),
        )
    }

    @Test
    fun `a link id that needs escaping still gives valid JSON`() {
        assertEquals("a\"b\\c", parseReplacesMark(json("a\"b\\c")))
    }

    @Test
    fun `an upload that replaces nothing carries no mark`() {
        assertFalse(JSONObject(json(null)).has("PhotosForProton"))
        assertFalse(JSONObject(json("")).has("PhotosForProton"))
        assertNull(parseReplacesMark(json(null)))
    }

    @Test
    fun `the mark is read only when it names a link`() {
        assertEquals("x", parseReplacesMark("""{"PhotosForProton":{"Replaces":"x"}}"""))
        assertNull(parseReplacesMark("""{"PhotosForProton":{"Replaces":""}}"""))
        assertNull(parseReplacesMark("""{"PhotosForProton":{"Replaces":7}}"""))
        assertNull(parseReplacesMark("""{"PhotosForProton":"x"}"""))
        assertNull(parseReplacesMark("not json"))
    }

    @Test
    fun `the recorded SHA-1 is read lower-cased`() {
        assertEquals("abcdef0123", parseXAttrSha1(json(null)))
        assertNull(parseXAttrSha1("""{"Common":{"Size":1}}"""))
        assertNull(parseXAttrSha1("""{"Common":{"Digests":{"SHA1":""}}}"""))
    }
}
