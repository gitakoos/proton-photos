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

import eu.akoos.photos.data.api.dto.BatchLinkDto
import eu.akoos.photos.data.api.dto.BatchLinksResponse
import eu.akoos.photos.data.api.dto.LinkCoreDto
import eu.akoos.photos.data.api.dto.LinkFileActiveRevisionDto
import eu.akoos.photos.data.api.dto.LinkFilePropertiesDto
import eu.akoos.photos.data.api.dto.LinkPhotoDto
import eu.akoos.photos.data.api.dto.PhotoActiveRevisionDto
import eu.akoos.photos.data.api.dto.ThumbnailEntryDto
import eu.akoos.photos.util.VideoOriginalPlan
import eu.akoos.photos.util.VideoThumbnailProbe
import eu.akoos.photos.util.videoOriginalPlan
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Whether Drive's details of a video say for sure that it has no thumbnail, and how large it is. */
class VideoProbeTest {

    private fun detail(
        size: Long? = 4_096L,
        fileThumbnails: List<ThumbnailEntryDto>? = null,
        photoThumbnails: List<ThumbnailEntryDto>? = null,
    ) = BatchLinkDto(
        link = LinkCoreDto(
            linkId = "v1",
            type = 2,
            state = 1,
            size = size,
            fileProperties = LinkFilePropertiesDto(activeRevision = LinkFileActiveRevisionDto(thumbnails = fileThumbnails)),
        ),
        photo = LinkPhotoDto(activeRevision = PhotoActiveRevisionDto(thumbnails = photoThumbnails)),
    )

    /** One link as `drive/photos/volumes/{volumeID}/links` answers it: no Size on the link, no FileProperties,
     *  the revision and the sizes under Photo. */
    private fun photosEndpointAnswer(thumbnails: String) = """
        {
          "Code": 1000,
          "Links": [
            {
              "Link": {
                "LinkID": "v1", "Type": 2, "ParentLinkID": "root", "State": 1,
                "CreateTime": 1764201600, "ModifyTime": 1764201600, "TrashTime": null,
                "Name": "-----BEGIN PGP MESSAGE-----", "NameHash": "ab", "NodeKey": "k", "NodePassphrase": "p",
                "NodePassphraseSignature": "s", "SignatureEmail": null, "NameSignatureEmail": null,
                "ThirdParty": false, "Sdk": false
              },
              "Photo": {
                "ActiveRevision": {
                  "RevisionID": "r1", "CreateTime": 1764201600, "EncryptedSize": 7340032, "ChecksumVerified": true,
                  "Thumbnails": $thumbnails, "IsImported": false, "ThirdParty": false, "Sdk": false
                },
                "CaptureTime": 1764201600, "MainPhotoLinkID": null, "ContentHash": "cd", "RelatedPhotosLinkIDs": [],
                "Albums": [], "Tags": [], "TotalEncryptedSize": 7340544, "ContentKeyPacket": "ckp", "MediaType": "video/mp4"
              },
              "Sharing": null, "Membership": null, "Album": null
            }
          ]
        }
    """.trimIndent()

    private val lenientJson = Json { ignoreUnknownKeys = true }

    private fun parsed(thumbnails: String): BatchLinkDto =
        lenientJson.decodeFromString(BatchLinksResponse.serializer(), photosEndpointAnswer(thumbnails)).links.single()

    @Test
    fun `the photos endpoint's answer for a video with no thumbnail reads as none, with its size, and fetches the original`() {
        val probe = videoProbeOf(parsed("[]"))

        assertEquals(VideoThumbnailProbe.NO_THUMBNAIL, probe.thumbnail)
        assertEquals(7_340_032L, probe.sizeBytes)
        assertEquals(VideoOriginalPlan.FETCH, videoOriginalPlan(probe.thumbnail, probe.sizeBytes))
    }

    @Test
    fun `the photos endpoint's answer with a null thumbnail list reads as none`() {
        assertEquals(VideoThumbnailProbe.NO_THUMBNAIL, videoProbeOf(parsed("null")).thumbnail)
    }

    @Test
    fun `the photos endpoint's answer for a video with a thumbnail says it has one`() {
        val probe = videoProbeOf(parsed("""[{"ThumbnailID": "t1", "Type": 1, "Hash": "h", "EncryptedSize": 100}]"""))

        assertEquals(VideoThumbnailProbe.HAS_THUMBNAIL, probe.thumbnail)
    }

    @Test
    fun `no answer says nothing`() {
        val probe = videoProbeOf(null)

        assertEquals(VideoThumbnailProbe.UNKNOWN, probe.thumbnail)
        assertNull(probe.sizeBytes)
    }

    @Test
    fun `an answer without any revision says nothing about the thumbnail`() {
        val bare = BatchLinkDto(link = LinkCoreDto(linkId = "v1", type = 2, size = 4_096L))

        assertEquals(VideoThumbnailProbe.UNKNOWN, videoProbeOf(bare).thumbnail)
    }

    @Test
    fun `a revision without a thumbnail list has none`() {
        assertEquals(VideoThumbnailProbe.NO_THUMBNAIL, videoProbeOf(detail()).thumbnail)
    }

    @Test
    fun `empty thumbnail lists are a definite none`() {
        val probe = videoProbeOf(detail(fileThumbnails = emptyList(), photoThumbnails = emptyList()))

        assertEquals(VideoThumbnailProbe.NO_THUMBNAIL, probe.thumbnail)
    }

    @Test
    fun `a thumbnail in either list counts`() {
        val probe = videoProbeOf(detail(fileThumbnails = emptyList(), photoThumbnails = listOf(ThumbnailEntryDto("t1"))))

        assertEquals(VideoThumbnailProbe.HAS_THUMBNAIL, probe.thumbnail)
    }

    @Test
    fun `the size comes from the link`() {
        assertEquals(4_096L, videoProbeOf(detail(fileThumbnails = emptyList())).sizeBytes)
    }

    @Test
    fun `without a link size the whole file's stored size counts`() {
        val noRevisionSize = BatchLinkDto(
            link = LinkCoreDto(linkId = "v1", type = 2),
            photo = LinkPhotoDto(activeRevision = PhotoActiveRevisionDto(thumbnails = emptyList()), totalEncryptedSize = 8_192L),
        )

        assertEquals(8_192L, videoProbeOf(noRevisionSize).sizeBytes)
    }

    @Test
    fun `a zero size reads as unknown`() {
        assertNull(videoProbeOf(detail(size = 0L, fileThumbnails = emptyList())).sizeBytes)
    }
}
