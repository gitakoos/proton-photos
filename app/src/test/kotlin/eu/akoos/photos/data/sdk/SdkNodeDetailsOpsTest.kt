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

package eu.akoos.photos.data.sdk

import eu.akoos.photos.data.api.dto.BatchLinkDto
import eu.akoos.photos.data.api.dto.LinkCoreDto
import eu.akoos.photos.data.api.dto.LinkPhotoDto
import eu.akoos.photos.data.api.dto.PhotoActiveRevisionDto
import eu.akoos.photos.data.details.AuthorCheck
import eu.akoos.photos.data.details.DriveNodeFacts
import eu.akoos.photos.data.details.DriveRevisionFacts
import me.proton.drive.sdk.SignatureVerificationException
import me.proton.drive.sdk.entity.Author
import me.proton.drive.sdk.entity.FileContentDigests
import me.proton.drive.sdk.entity.FileRevision
import me.proton.drive.sdk.entity.LegacyNodeUid
import me.proton.drive.sdk.entity.LegacyParentNodeUid
import me.proton.drive.sdk.entity.LegacyRevisionUid
import me.proton.drive.sdk.entity.MemberRole
import me.proton.drive.sdk.entity.OwnedBy
import me.proton.drive.sdk.entity.PhotoNode
import me.proton.drive.sdk.entity.RevisionState
import me.proton.drive.sdk.entity.ScopeId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset

/** How a photo's SDK node and Drive's own listing of its link become the facts the details show. */
class SdkNodeDetailsOpsTest {

    private val owner = Result.success(Author("owner@example.test"))

    private val node = PhotoNode(
        uid = LegacyNodeUid(volumeId = "vol", linkId = "file1"),
        parentUid = LegacyParentNodeUid(volumeId = "vol", linkId = "folder1"),
        treeEventScopeId = ScopeId("vol"),
        name = Result.success("IMG_0001.jpg"),
        mediaType = "image/jpeg",
        creationTime = Instant.ofEpochSecond(9),
        trashTime = null,
        nameAuthor = owner,
        keyAuthor = owner,
        ownedBy = OwnedBy(email = "owner@example.test", organization = null),
        activeRevision = FileRevision(
            uid = LegacyRevisionUid(volumeId = "vol", linkId = "file1", revisionId = "rev1"),
            state = RevisionState.ACTIVE,
            creationTime = Instant.ofEpochSecond(9),
            storageSize = 2_048_576,
            claimedSize = 2_000_000,
            claimedDigests = FileContentDigests(byteArrayOf(0x0a, 0xff.toByte(), 0x00), true),
            claimedModificationTime = OffsetDateTime.of(2025, 12, 24, 19, 0, 0, 0, ZoneOffset.ofHours(1)),
            thumbnails = emptyList(),
            claimedAdditionalMetadata = emptyList(),
            contentAuthor = Result.failure(SignatureVerificationException(Author("uploader@example.test"), "bad signature", null)),
        ),
        totalStorageSize = 2_100_000,
        isShared = true,
        isSharedByUrl = false,
        directRole = MemberRole.ADMIN,
        membership = null,
        errors = emptyList(),
        captureTime = Instant.ofEpochSecond(1),
        albumUids = emptyList(),
        deprecatedShareId = null,
        tags = emptyList(),
        relatedPhotoUids = emptyList(),
        contentHash = null,
    )

    private val link = BatchLinkDto(
        link = LinkCoreDto(linkId = "file1", type = 2, createTime = 1_772_619_630, modifyTime = 1_778_051_289),
        photo = LinkPhotoDto(
            activeRevision = PhotoActiveRevisionDto(revisionId = "rev1", encryptedSize = 2_048_576, createTime = 1_778_051_289, isImported = true),
            totalEncryptedSize = 2_100_000,
        ),
    )

    @Test
    fun `the node gives the signers, digest and sizes, the listing the times and the Easy Switch mark`() {
        val expected = DriveNodeFacts(
            uid = "vol~file1",
            parentUid = "vol~folder1",
            name = "IMG_0001.jpg",
            keyAuthor = AuthorCheck.Verified("owner@example.test"),
            nameAuthor = AuthorCheck.Verified("owner@example.test"),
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
                contentAuthor = AuthorCheck.Failed("uploader@example.test", "bad signature"),
                storageSize = 2_048_576,
                claimedSize = 2_000_000,
                claimedModificationTimeMs = 1_766_599_200_000,
                sha1 = "0aff00",
                sha1Verified = true,
                isImported = true,
            ),
        )

        assertEquals(expected, driveNodeFactsOf("vol", "file1", node, link))
    }

    @Test
    fun `without the SDK the listing still gives the uid, sizes, times and Easy Switch mark, with no signers`() {
        val expected = DriveNodeFacts(
            uid = "vol~file1",
            type = "photo",
            creationTimeMs = 1_772_619_630_000,
            modificationTimeMs = 1_778_051_289_000,
            totalStorageSize = 2_100_000,
            activeRevision = DriveRevisionFacts(creationTimeMs = 1_778_051_289_000, storageSize = 2_048_576, isImported = true),
        )

        assertEquals(expected, driveNodeFactsOf("vol", "file1", null, link))
    }

    @Test
    fun `nothing is known when neither the node nor the listing came`() {
        assertNull(driveNodeFactsOf("vol", "file1", null, null))
    }

    @Test
    fun `a blank signer address reads as anonymous`() {
        assertEquals(AuthorCheck.Verified(null), authorCheckOf(Result.success(Author(""))))
    }

    @Test
    fun `a failure that is not a signature check claims no address`() {
        assertEquals(AuthorCheck.Failed(null, "offline"), authorCheckOf(Result.failure(IllegalStateException("offline"))))
    }
}
