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
import eu.akoos.photos.data.details.AuthorCheck
import eu.akoos.photos.data.details.DriveNodeFacts
import eu.akoos.photos.data.details.DriveRevisionFacts
import me.proton.core.domain.entity.UserId
import me.proton.drive.sdk.SignatureVerificationException
import me.proton.drive.sdk.entity.Author
import me.proton.drive.sdk.entity.FileNode
import me.proton.drive.sdk.entity.FileRevision
import me.proton.drive.sdk.entity.LegacyNodeUid
import me.proton.drive.sdk.entity.Node
import me.proton.drive.sdk.entity.PhotoNode
import me.proton.drive.sdk.extension.getNameOrNull
import javax.inject.Inject
import javax.inject.Singleton

/** Reads one photo's node through the Drive SDK, the only place its signatures are checked. */
@Singleton
class SdkNodeDetailsOps @Inject constructor(
    private val clientProvider: SdkDriveClientProvider,
) {
    /** The node of the photo [linkId] on [volumeId], or null on a device the SDK cannot run on. */
    suspend fun node(userId: UserId, volumeId: String, linkId: String): Node? =
        clientProvider.withPhotosClient(userId) { client -> client.getNode(LegacyNodeUid(volumeId = volumeId, linkId = linkId)) }
}

internal fun authorCheckOf(result: Result<Author>): AuthorCheck = result.fold(
    onSuccess = { AuthorCheck.Verified(it.emailAddress.ifBlank { null }) },
    onFailure = { e ->
        val failed = e as? SignatureVerificationException
        AuthorCheck.Failed(failed?.claimedAuthor?.emailAddress?.ifBlank { null }, e.message)
    },
)

private fun ByteArray.toLowerHex(): String = joinToString("") { "%02x".format(it) }

private fun revisionFactsOf(revision: FileRevision?, link: BatchLinkDto?): DriveRevisionFacts? {
    val listed = link?.photo?.activeRevision
    if (revision == null && listed == null) return null
    return DriveRevisionFacts(
        uid = revision?.uid?.value,
        creationTimeMs = listed?.createTime?.let { it * 1000L },
        contentAuthor = revision?.contentAuthor?.let(::authorCheckOf),
        storageSize = revision?.storageSize ?: listed?.encryptedSize,
        claimedSize = revision?.claimedSize,
        claimedModificationTimeMs = revision?.claimedModificationTime?.toInstant()?.toEpochMilli(),
        sha1 = revision?.claimedDigests?.sha1?.takeIf { it.isNotEmpty() }?.toLowerHex(),
        sha1Verified = revision?.claimedDigests?.sha1Verified == true,
        isImported = listed?.isImported,
    )
}

/**
 * The facts the details show for one photo, from the SDK's [node] (signers, digest, sizes) and Drive's own
 * listing of the link [link] (times and the Easy Switch mark, which the SDK does not carry, and its times
 * come back shifted by the phone's offset). Either may be missing; null when both are.
 */
internal fun driveNodeFactsOf(volumeId: String, linkId: String, node: Node?, link: BatchLinkDto?): DriveNodeFacts? {
    if (node == null && link == null) return null
    val revision = (node as? PhotoNode)?.activeRevision ?: (node as? FileNode)?.activeRevision
    val listedPhoto = link?.photo
    return DriveNodeFacts(
        uid = node?.uid?.value ?: LegacyNodeUid(volumeId = volumeId, linkId = linkId).value,
        parentUid = node?.parentUid?.value,
        name = node?.getNameOrNull(),
        keyAuthor = node?.let { authorCheckOf(it.keyAuthor) },
        nameAuthor = node?.let { authorCheckOf(it.nameAuthor) },
        directRole = node?.directRole?.name?.lowercase(),
        type = when (node) {
            is PhotoNode -> "photo"
            is FileNode -> "file"
            else -> if (listedPhoto != null) "photo" else null
        },
        mediaType = (node as? PhotoNode)?.mediaType ?: (node as? FileNode)?.mediaType ?: link?.link?.mimeType,
        isShared = node?.isShared,
        isSharedByUrl = node?.isSharedByUrl,
        creationTimeMs = link?.link?.createTime?.let { it * 1000L },
        modificationTimeMs = link?.link?.modifyTime?.let { it * 1000L },
        totalStorageSize = (node as? PhotoNode)?.totalStorageSize ?: (node as? FileNode)?.totalStorageSize ?: listedPhoto?.totalEncryptedSize,
        activeRevision = revisionFactsOf(revision, link),
    )
}
