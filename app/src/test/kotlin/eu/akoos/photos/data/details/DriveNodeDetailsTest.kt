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

package eu.akoos.photos.data.details

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.Locale

/** The signature line, the exact sizes, the save name and the JSON the details write, in the desktop's shape. */
class DriveNodeDetailsTest {

    private val owner = AuthorCheck.Verified("owner@example.test")

    private fun photo(contentAuthor: AuthorCheck? = AuthorCheck.Failed("uploader@example.test", "Signature by uploader@example.test is invalid")) =
        DriveNodeFacts(
            uid = "vol~file1",
            parentUid = "vol~folder1",
            name = "IMG_0001.jpg",
            keyAuthor = owner,
            nameAuthor = owner,
            directRole = "admin",
            type = "photo",
            mediaType = "image/jpeg",
            isShared = true,
            isSharedByUrl = false,
            creationTimeMs = 1_772_619_630_000,
            modificationTimeMs = 1_778_051_289_000,
            totalStorageSize = 2_100_000,
            activeRevision = DriveRevisionFacts(
                uid = "vol~file1~rev1",
                creationTimeMs = 1_778_051_289_000,
                contentAuthor = contentAuthor,
                storageSize = 2_048_576,
                claimedSize = 2_000_000,
                claimedModificationTimeMs = 1_766_599_200_000,
                sha1 = "da39a3ee5e6b4b0d3255bfef95601890afd80709",
                sha1Verified = true,
                isImported = true,
            ),
        )

    @Test
    fun `a photo whose key, name and content signatures all held is verified by its content signer`() {
        val state = signatureState(photo(contentAuthor = AuthorCheck.Verified("uploader@example.test")))

        assertEquals(SignatureState.Verified("uploader@example.test"), state)
    }

    @Test
    fun `an anonymous content signer verifies with no address`() {
        val state = signatureState(photo(contentAuthor = AuthorCheck.Verified(null)))

        assertEquals(SignatureState.Verified(null), state)
    }

    @Test
    fun `every failed signature is named, key first and content last`() {
        val failed = AuthorCheck.Failed(null, null)
        val facts = photo(contentAuthor = failed).copy(keyAuthor = failed)

        assertEquals(SignatureState.Unverified(listOf(SignaturePart.KEY, SignaturePart.CONTENT)), signatureState(facts))
    }

    @Test
    fun `a photo with no content signer read is not verified`() {
        val facts = photo().copy(activeRevision = null)

        assertEquals(SignatureState.Unverified(listOf(SignaturePart.CONTENT)), signatureState(facts))
    }

    @Test
    fun `nothing is claimed when the key and name signers were not read`() {
        val facts = photo().copy(keyAuthor = null, nameAuthor = null)

        assertNull(signatureState(facts))
    }

    @Test
    fun `the address shown is the verified one or the one claimed`() {
        assertEquals("owner@example.test", owner.shownAddress())
        assertEquals("x@example.test", AuthorCheck.Failed("x@example.test", "bad").shownAddress())
    }

    @Test
    fun `a byte count is written in full with the locale's grouping`() {
        assertEquals("2,048,576 B", exactBytes(2_048_576, Locale.US))
        assertEquals("0 B", exactBytes(0, Locale.US))
    }

    @Test
    fun `the full copy is saved under the photo's own name with unsafe characters replaced`() {
        assertEquals("a_b_c-details.json", detailsFileName("a/b:c", sensitive = true))
    }

    @Test
    fun `a photo without a name is saved as item`() {
        assertEquals("item-details.json", detailsFileName("  ", sensitive = true))
    }

    @Test
    fun `the copy without sensitive data is saved under the kind only`() {
        assertEquals("file-details.json", detailsFileName("IMG_0001.jpg", sensitive = false))
    }

    @Test
    fun `times are written with three millisecond digits in UTC`() {
        assertEquals("2026-03-04T10:20:30.000Z", isoTime(1_772_619_630_000))
    }

    @Test
    fun `the full data lists every field in the desktop's order with names, addresses and digest`() {
        val expected = """
            {
              "uid": "vol~file1",
              "parentUid": "vol~folder1",
              "name": "IMG_0001.jpg",
              "keyAuthor": {
                "ok": true,
                "value": "owner@example.test"
              },
              "nameAuthor": {
                "ok": true,
                "value": "owner@example.test"
              },
              "directRole": "admin",
              "type": "photo",
              "mediaType": "image/jpeg",
              "isShared": true,
              "isSharedByUrl": false,
              "creationTime": "2026-03-04T10:20:30.000Z",
              "modificationTime": "2026-05-06T07:08:09.000Z",
              "totalStorageSize": 2100000,
              "activeRevision": {
                "uid": "vol~file1~rev1",
                "creationTime": "2026-05-06T07:08:09.000Z",
                "contentAuthor": {
                  "ok": false,
                  "error": {
                    "claimedAuthor": "uploader@example.test",
                    "error": "Signature by uploader@example.test is invalid"
                  }
                },
                "storageSize": 2048576,
                "claimedSize": 2000000,
                "claimedModificationTime": "2025-12-24T18:00:00.000Z",
                "claimedDigests": {
                  "sha1": "da39a3ee5e6b4b0d3255bfef95601890afd80709",
                  "sha1Verified": true
                },
                "isImported": true
              }
            }

        """.trimIndent()

        assertEquals(expected, detailsJsonText(photo(), sensitive = true))
    }

    @Test
    fun `the copy without sensitive data keeps the signature results but no name, address or digest`() {
        val expected = """
            {
              "uid": "vol~file1",
              "parentUid": "vol~folder1",
              "keyAuthor": {
                "ok": true
              },
              "nameAuthor": {
                "ok": true
              },
              "directRole": "admin",
              "type": "photo",
              "mediaType": "image/jpeg",
              "isShared": true,
              "isSharedByUrl": false,
              "creationTime": "2026-03-04T10:20:30.000Z",
              "modificationTime": "2026-05-06T07:08:09.000Z",
              "totalStorageSize": 2100000,
              "activeRevision": {
                "uid": "vol~file1~rev1",
                "creationTime": "2026-05-06T07:08:09.000Z",
                "contentAuthor": {
                  "ok": false
                },
                "storageSize": 2048576,
                "claimedSize": 2000000,
                "claimedModificationTime": "2025-12-24T18:00:00.000Z",
                "isImported": true
              }
            }

        """.trimIndent()

        assertEquals(expected, detailsJsonText(photo(), sensitive = false))
    }

    @Test
    fun `the copy without sensitive data never carries an address`() {
        assertFalse(detailsJsonText(photo(), sensitive = false).contains("@"))
    }

    @Test
    fun `an anonymous verified signer is written as a null value`() {
        val json = detailsJsonText(photo().copy(keyAuthor = AuthorCheck.Verified(null)), sensitive = true)

        assertEquals(true, json.contains("\"keyAuthor\": {\n    \"ok\": true,\n    \"value\": null\n  }"))
    }

    @Test
    fun `fields Drive did not give are left out`() {
        val facts = DriveNodeFacts(uid = "vol~file1")

        assertEquals("{\n  \"uid\": \"vol~file1\"\n}\n", detailsJsonText(facts, sensitive = true))
    }

    @Test
    fun `the media type shown is the stored one when it names a kind`() {
        assertEquals("image/png", mediaTypeShown("image/png", "image/jpeg", "a.jpg"))
    }

    @Test
    fun `the media type shown is the one the extension stands for when plain bytes are stored`() {
        assertEquals("image/jpeg", mediaTypeShown("application/octet-stream", "application/octet-stream", "a.JPG"))
    }

    @Test
    fun `the media type shown is Drive's when the device has none`() {
        assertEquals("image/tiff", mediaTypeShown("", "image/tiff", "scan"))
    }

    @Test
    fun `the media type shown is the extension's when nothing is stored`() {
        assertEquals("video/mp4", mediaTypeShown(null, null, "clip.mp4"))
    }

    @Test
    fun `no media type is shown for a name nothing stands for`() {
        assertNull(mediaTypeShown("application/octet-stream", null, "a.bin"))
        assertNull(mediaTypeShown(null, null, "README"))
    }
}
