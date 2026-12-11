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

package eu.akoos.photos.data.repository

import android.util.Log
import eu.akoos.photos.crypto.CryptoServiceClient
import eu.akoos.photos.crypto.DecryptPriority
import eu.akoos.photos.crypto.DecryptPriorityContext
import eu.akoos.photos.data.api.dto.BatchLinkDto
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.crypto.parseReplacesMark
import eu.akoos.photos.data.crypto.parseXAttrSha1
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.offline.ReplaceFollowSource
import eu.akoos.photos.data.offline.ReplaceLinkFacts
import eu.akoos.photos.data.repository.drive.LINK_STATE_TRASHED
import eu.akoos.photos.data.repository.drive.LinkDetailHelpers
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.util.flatMapSqlChunks
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import me.proton.core.domain.entity.UserId
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ReplaceFollowSource"
private const val LINK_STATE_ACTIVE = 1

/**
 * [ReplaceFollowSource] over Drive's link endpoint and the timeline listing. A link's name and extended
 * attributes are decrypted with its parent's key (the photos root, or an own album), at background priority.
 */
@Singleton
class DriveReplaceFollowSource @Inject constructor(
    private val cloudRepo: DrivePhotoRepository,
    private val linkDetails: LinkDetailHelpers,
    private val photoListingDao: PhotoListingDao,
    private val parentKeys: XAttrClaimedSizeReader,
    private val cryptoHelper: DriveCryptoHelper,
    private val cryptoServiceClient: CryptoServiceClient,
) : ReplaceFollowSource {

    override suspend fun facts(userId: UserId, linkIds: Collection<String>): Map<String, ReplaceLinkFacts> {
        if (linkIds.isEmpty()) return emptyMap()
        val volumeId = cloudRepo.getVolumeId(userId)
        val details = linkDetails.batchFetchLinkDetails(userId, volumeId, linkIds.distinct(), strict = true)
        return withContext(DecryptPriorityContext(DecryptPriority.BACKGROUND)) {
            details.mapValues { (_, dto) -> factsOf(userId, volumeId, dto) }
        }
    }

    override suspend fun listed(userId: UserId, linkIds: Collection<String>): Set<String> =
        linkIds.toList().flatMapSqlChunks { photoListingDao.listedLinkIds(userId.id, it) }.toSet()

    override suspend fun sameNamed(userId: UserId, names: Collection<String>): List<String> {
        val exact = names.toSet()
        return exact.map { it.lowercase() }.distinct()
            .flatMapSqlChunks { photoListingDao.ownStreamByLowerNames(userId.id, it) }
            .filter { it.displayName in exact }
            .map { it.linkId }
    }

    override suspend fun sameCaptured(userId: UserId, captureTime: Long, limit: Int): List<String> =
        photoListingDao.ownStreamLinkIdsCapturedAt(userId.id, captureTime, limit)

    override suspend fun photoOf(userId: UserId, facts: ReplaceLinkFacts): CloudPhoto =
        photoListingDao.getByLinkId(facts.linkId)?.toDomain() ?: CloudPhoto(
            linkId = facts.linkId,
            shareId = "",
            volumeId = cloudRepo.getVolumeId(userId),
            captureTime = facts.captureTime,
            displayName = facts.name.orEmpty(),
            mimeType = facts.mimeType,
            sizeBytes = 0L,
            thumbnailUrl = null,
            revisionId = "",
        )

    private suspend fun factsOf(userId: UserId, volumeId: String, dto: BatchLinkDto): ReplaceLinkFacts {
        val link = dto.link
        val parentKey = link.parentLinkId?.let { parentId ->
            guarded("parent key") { parentKeys.parentKeyBytes(userId, parentId, volumeId) }
        }
        val name = if (parentKey != null) link.name?.let { guarded("name") { cryptoHelper.decryptLinkName(it, parentKey) } } else null
        val armoredXAttr = dto.photo?.activeRevision?.xAttr
            ?: link.fileProperties?.activeRevision?.xAttr
            ?: link.activeRevision?.xAttr
        val nodeKey = link.nodeKey
        val nodePassphrase = link.nodePassphrase
        val xAttrJson = if (parentKey != null && armoredXAttr != null && nodeKey != null && nodePassphrase != null) {
            guarded("extended attributes") {
                cryptoServiceClient.decryptXAttr(armoredXAttr, cryptoServiceClient.decryptNodeKey(nodeKey, nodePassphrase, parentKey))
            }
        } else {
            null
        }
        return ReplaceLinkFacts(
            linkId = link.linkId,
            live = link.state == LINK_STATE_ACTIVE,
            trashed = link.state == LINK_STATE_TRASHED,
            createTime = link.createTime ?: 0L,
            trashTime = link.trashTime ?: 0L,
            name = name,
            captureTime = dto.photo?.captureTime ?: 0L,
            mark = xAttrJson?.let(::parseReplacesMark),
            sha1 = xAttrJson?.let(::parseXAttrSha1),
            mimeType = link.mimeType.orEmpty(),
        )
    }

    /** [block]'s result, or null when it fails: a link whose name or attributes do not open is still a link. */
    private suspend fun <T> guarded(what: String, block: suspend () -> T?): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "$what could not be read: ${e::class.simpleName}")
        null
    }
}
