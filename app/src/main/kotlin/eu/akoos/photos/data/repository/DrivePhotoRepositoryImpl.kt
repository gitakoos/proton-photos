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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.db.dao.ListingSweepSnapshotDao
import eu.akoos.photos.data.db.dao.PerceptualHashDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.dao.SyncStateDao
import eu.akoos.photos.data.db.dao.DayMetaDao
import eu.akoos.photos.data.db.entity.PhotoListingDisplayRow
import eu.akoos.photos.data.db.entity.sentCopiesBesideOriginals
import eu.akoos.photos.data.hidden.HiddenStorageManager
import eu.akoos.photos.data.offline.OfflineStorageManager
import eu.akoos.photos.data.repository.drive.AlbumService
import eu.akoos.photos.data.repository.drive.AlbumSharingService
import eu.akoos.photos.data.repository.drive.CloudTrashService
import eu.akoos.photos.data.repository.drive.PhotoDownloadService
import eu.akoos.photos.data.repository.drive.PhotoStreamService
import eu.akoos.photos.data.repository.drive.PhotoUploadService
import eu.akoos.photos.data.repository.drive.PhotosShareService
import eu.akoos.photos.data.repository.drive.RecentUploadsTracker
import eu.akoos.photos.data.repository.drive.ThumbnailDecryptScheduler
import eu.akoos.photos.data.repository.drive.ThumbnailUrlStore
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.AlbumChild
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.CloudTrashItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.PendingInvitation
import eu.akoos.photos.domain.entity.ShareInvitation
import eu.akoos.photos.domain.entity.ShareMember
import eu.akoos.photos.domain.entity.SharedPhoto
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.VaultWipe
import eu.akoos.photos.util.combineSqlChunks
import eu.akoos.photos.util.flatMapSqlChunks
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Thin façade that satisfies the [DrivePhotoRepository] contract by delegating to the
 * focused Drive services under `data/repository/drive/`. Every public method is a
 * one-line delegator; no business logic lives here.
 *
 * The façade exists so ViewModels can keep depending on a single `DrivePhotoRepository`
 * interface while the Drive backend is split into per-concern services internally.
 */
@Singleton
class DrivePhotoRepositoryImpl @Inject constructor(
    private val cryptoHelper: DriveCryptoHelper,
    private val shareService: PhotosShareService,
    private val albumService: AlbumService,
    private val streamService: PhotoStreamService,
    private val downloadService: PhotoDownloadService,
    private val uploadService: PhotoUploadService,
    private val recentUploadsTracker: RecentUploadsTracker,
    private val cloudTrashService: CloudTrashService,
    private val albumSharingService: AlbumSharingService,
    private val thumbnailScheduler: ThumbnailDecryptScheduler,
    private val sharedAlbumKeyStore: eu.akoos.photos.data.repository.drive.SharedAlbumKeyStore,
    private val thumbnailUrlStore: ThumbnailUrlStore,
    private val cloudGpsBackfillScheduler: CloudGpsBackfillScheduler,
    private val videoDurationBackfillScheduler: VideoDurationBackfillScheduler,
    private val localExifBackfillScheduler: LocalExifBackfillScheduler,
    private val faceIndexingScheduler: eu.akoos.photos.data.face.FaceIndexingScheduler,
    private val semanticIndexingScheduler: eu.akoos.photos.data.semantic.SemanticIndexingScheduler,
    private val firstScanGate: dagger.Lazy<eu.akoos.photos.data.sharedbackup.FirstScanDriveGate>,
    private val replaceFollower: dagger.Lazy<eu.akoos.photos.data.offline.ReplaceFollower>,
    private val faceDao: eu.akoos.photos.data.db.dao.FaceDao,
    private val personDao: eu.akoos.photos.data.db.dao.PersonDao,
    private val faceScanDao: eu.akoos.photos.data.db.dao.FaceScanDao,
    private val notPersonDao: eu.akoos.photos.data.db.dao.NotPersonDao,
    private val personCoverDao: eu.akoos.photos.data.db.dao.PersonCoverDao,
    private val personManualPhotoDao: eu.akoos.photos.data.db.dao.PersonManualPhotoDao,
    private val clusterSummaryDao: eu.akoos.photos.data.db.dao.ClusterSummaryDao,
    private val personNameDao: eu.akoos.photos.data.db.dao.PersonNameDao,
    private val personHiddenDao: eu.akoos.photos.data.db.dao.PersonHiddenDao,
    private val albumOrderDao: eu.akoos.photos.data.db.dao.AlbumOrderDao,
    private val faceCurationTimeDao: eu.akoos.photos.data.db.dao.FaceCurationTimeDao,
    private val photoLabels: eu.akoos.photos.data.label.PhotoLabelRepository,
    private val photoListingDao: PhotoListingDao,
    private val listingSweepSnapshotDao: ListingSweepSnapshotDao,
    private val syncStateDao: SyncStateDao,
    private val dayMetaDao: DayMetaDao,
    private val perceptualHashDao: PerceptualHashDao,
    private val offlineStore: OfflineStorageManager,
    private val hiddenStore: HiddenStorageManager,
    private val transferCenter: eu.akoos.photos.data.transfer.TransferCenter,
    private val sdkDriveClientProvider: eu.akoos.photos.data.sdk.SdkDriveClientProvider,
    private val widgetSignOut: eu.akoos.photos.widget.PhotoWidgetSignOut,
    private val mlSyncSignOut: eu.akoos.photos.data.mlsync.MlSyncSignOut,
    private val driveFolderMemory: eu.akoos.photos.data.mlsync.DriveFolderMemory,
    private val pendingMetadataEditDao: eu.akoos.photos.data.db.dao.PendingMetadataEditDao,
    private val importStagedDao: eu.akoos.photos.data.db.dao.ImportStagedDao,
    private val importHistoryDao: eu.akoos.photos.data.db.dao.ImportHistoryDao,
    private val importUploadedDao: eu.akoos.photos.data.db.dao.ImportUploadedDao,
    private val importAlbumMemberDao: eu.akoos.photos.data.db.dao.ImportAlbumMemberDao,
    private val photoLocationDao: eu.akoos.photos.data.db.dao.PhotoLocationDao,
    private val ownerAlbumKeyCache: eu.akoos.photos.data.repository.drive.OwnerAlbumKeyCache,
) : DrivePhotoRepository {

    // Long-lived scope for fire-and-forget DAO lookups in the thumbnail request path.
    // Cells call requestThumbnailDecrypt as a non-suspend bridge from Compose, but the
    // actual entity fetch is a DAO suspend call — launching it on an IO supervisor scope
    // keeps the Compose call site cheap and isolates DB failures from leaking out.
    private val thumbnailRequestScope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO +
            // A transient SQLite CursorWindow read error (a row/window that will not read while a
            // sync writes concurrently) must never escape this fire-and-forget scope and crash the
            // app; log and drop it, the cell re-requests on the next scroll.
            CoroutineExceptionHandler { _, e -> Log.w("DrivePhotoRepo", "thumbnail request failed: ${e.message}") },
    )

    // App-lifetime scope for repository-owned StateFlows (this repo is a @Singleton). Replaces
    // GlobalScope for the shared-album save mirror so the flow is owned/cancellable and stops
    // collecting once no screen observes it.
    private val repoScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    override suspend fun getVolumeId(userId: UserId): String = shareService.getVolumeId(userId)

    override suspend fun getShareId(userId: UserId, volumeId: String): String =
        shareService.getShareId(userId, volumeId)

    override fun cloudContentHash(localSha1Hex: String): String? =
        shareService.rootNodeHashKeyBytes()?.let { cryptoHelper.computeNameHash(localSha1Hex, it) }

    override fun observeCloudPhotos(userId: UserId): Flow<List<CloudPhoto>> =
        streamService.observeCloudPhotos(userId)

    override suspend fun cloudPhotosCaptured(userId: UserId, fromSec: Long, untilSec: Long): List<CloudPhoto> =
        streamService.cloudPhotosCaptured(userId, fromSec, untilSec)

    override suspend fun cloudPhotosByLinkIds(userId: UserId, linkIds: Collection<String>): List<CloudPhoto> =
        streamService.cloudPhotosByLinkIds(userId, linkIds)

    override fun observeHiddenAlbumMemberLinkIds(): Flow<Set<String>> =
        albumService.observeHiddenAlbumMemberLinkIds()

    override fun observePhotosByLinkIds(linkIds: List<String>): Flow<List<CloudPhoto>> =
        streamService.observePhotosByLinkIds(linkIds)

    // Each refresh may bring a pinned photo's trash from another device; its pin follows the replacement in the background.
    override suspend fun refreshCloudPhotos(userId: UserId, force: Boolean) {
        streamService.refreshCloudPhotos(userId, force)
        replaceFollower.get().afterRefresh(userId)
    }

    override suspend fun refreshCloudPhotosIncremental(userId: UserId) {
        streamService.refreshCloudPhotosIncremental(userId)
        replaceFollower.get().afterRefresh(userId)
    }

    override suspend fun loadAlbums(userId: UserId): List<Album> =
        albumService.loadAlbums(userId)

    override suspend fun loadAlbumsCached(): List<Album> =
        albumService.loadAlbumsCached()

    override suspend fun getCachedAlbumIdsForPhoto(photoLinkId: String): Set<String> =
        albumService.getCachedAlbumIdsForPhoto(photoLinkId)

    override fun observeAlbumsCached(): Flow<List<Album>> =
        albumService.observeAlbumsCached()

    override suspend fun loadSharedAddableAlbumsCached(): List<Album> =
        albumService.loadSharedAddableAlbumsCached()

    override suspend fun loadSharedWithMeAlbumsCached(): List<Album> =
        albumService.loadSharedWithMeAlbumsCached()

    override suspend fun prefetchAlbumsMembership(userId: UserId, albums: List<Album>) =
        albumService.prefetchAlbumsMembership(userId, albums)

    override suspend fun prefetchSharedAlbumsMembership(userId: UserId, albums: List<Album>) =
        albumService.prefetchSharedAlbumsMembership(userId, albums)

    override suspend fun createDriveAlbum(userId: UserId, name: String): Album =
        albumService.createDriveAlbum(userId, name)

    override suspend fun loadAlbumChildren(userId: UserId, albumLinkId: String): List<AlbumChild> =
        albumService.loadAlbumChildren(userId, albumLinkId)

    override suspend fun loadAlbumPhotos(
        userId: UserId,
        albumLinkId: String,
        volumeId: String?,
        sharingShareId: String?,
        onLinkIdsResolved: ((List<String>) -> Unit)?,
    ): List<CloudPhoto> =
        albumService.loadAlbumPhotos(userId, albumLinkId, volumeId, sharingShareId, onLinkIdsResolved)

    override suspend fun loadAlbumPhotosCached(albumLinkId: String): List<CloudPhoto> =
        albumService.loadAlbumPhotosCached(albumLinkId)

    /**
     * Routes by where the album lives. An album on this user's own volume takes the add-to-album
     * call; one shared with them lives on the sharer's volume, where a membership cannot reference
     * a photo of ours, so it goes through a cross-volume copy instead.
     *
     * The lookup is cache-only and falls through to the owned path when it finds nothing, which is
     * the common case: only shared-with-me albums carry a sharer, so an unknown album is treated as
     * ours exactly as before.
     */
    override suspend fun addPhotosToAlbum(
        userId: UserId,
        albumLinkId: String,
        photoLinkIds: List<String>,
    ): DrivePhotoRepository.AddPhotosToAlbumResult {
        val sharedAlbum = runCatching { albumService.loadSharedAddableAlbumsCached() }
            .getOrNull().orEmpty().firstOrNull { it.linkId == albumLinkId }
        return if (sharedAlbum != null) {
            albumSharingService.addPhotosToSharedAlbum(userId, sharedAlbum, photoLinkIds)
        } else {
            albumService.addPhotosToAlbum(userId, albumLinkId, photoLinkIds)
        }
    }

    override suspend fun deleteAlbum(userId: UserId, albumLinkId: String, deletePhotosToo: Boolean): Unit =
        albumService.deleteAlbum(userId, albumLinkId, deletePhotosToo)

    override suspend fun getAlbumMemberships(userId: UserId): Map<String, String> =
        albumService.getAlbumMemberships(userId)

    override suspend fun getAlbumIdsByPhoto(userId: UserId): Map<String, Set<String>> =
        albumService.getAlbumIdsByPhoto(userId)

    override suspend fun getVerifiedAlbumIdsByPhoto(userId: UserId): Map<String, Set<String>> =
        albumService.getVerifiedAlbumIdsByPhoto(userId)

    /**
     * Routed the same way as the add: an album shared with this user sits on the sharer's volume,
     * so the request has to be addressed there. Unlike the add it needs nothing else, since
     * dropping a membership never leaves the album's own volume.
     */
    override suspend fun removePhotosFromAlbum(
        userId: UserId,
        albumLinkId: String,
        photoLinkIds: List<String>,
    ): List<String> {
        val sharedAlbum = runCatching { albumService.loadSharedAddableAlbumsCached() }
            .getOrNull().orEmpty().firstOrNull { it.linkId == albumLinkId }
        return albumService.removePhotosFromAlbum(
            userId, albumLinkId, photoLinkIds, albumVolumeId = sharedAlbum?.volumeId,
        )
    }

    override suspend fun renameAlbum(userId: UserId, albumLinkId: String, newName: String): Unit =
        albumService.renameAlbum(userId, albumLinkId, newName)

    override suspend fun setAlbumCover(userId: UserId, albumLinkId: String, coverPhotoLinkId: String): Unit =
        albumService.setAlbumCover(userId, albumLinkId, coverPhotoLinkId)

    override suspend fun downloadFullResPhoto(
        userId: UserId,
        photo: CloudPhoto,
        preResolvedLinkDetail: eu.akoos.photos.data.api.dto.BatchLinkDto?,
        onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)?,
    ): eu.akoos.photos.data.localcrypto.CachedOriginal = downloadService.downloadFullResPhoto(
        userId, photo, preResolvedLinkDetail, onProgress,
    )

    override suspend fun recordFileLocation(userId: UserId, photo: CloudPhoto, fileUri: String) =
        downloadService.recordFileFix(userId, photo, fileUri)

    override suspend fun fileMayFillPlace(userId: UserId, photo: CloudPhoto): Boolean =
        runCatching { downloadService.fileMayFillPlaceOf(userId, photo) }
            .onFailure { if (it is kotlinx.coroutines.CancellationException) throw it }
            .getOrDefault(false)

    override suspend fun uploadFile(
        userId: UserId,
        item: LocalMediaItem,
        sha1HexContentDigest: String,
        uploadUri: String,
        xAttrMetadata: eu.akoos.photos.data.repository.drive.UploadXAttrMetadata,
        onProgress: ((
            phase: eu.akoos.photos.data.repository.drive.UploadPhase,
            doneBytes: Long,
            totalBytes: Long,
        ) -> Unit)?,
    ): String = uploadService.uploadFile(
        userId, item, sha1HexContentDigest, uploadUri, xAttrMetadata, onProgress = onProgress,
    )

    override suspend fun findUploadedPhoto(userId: UserId, name: String, sha1Hex: String): String? =
        uploadService.findUploadedPhoto(userId, name, sha1Hex, cloudContentHash(sha1Hex))

    override suspend fun carryToExistingPhoto(userId: UserId, item: LocalMediaItem, linkId: String) =
        uploadService.carryToExistingPhoto(userId, item, linkId)

    override suspend fun uploadFileLinked(
        userId: UserId,
        item: LocalMediaItem,
        sha1HexContentDigest: String,
        uploadUri: String,
        xAttrMetadata: eu.akoos.photos.data.repository.drive.UploadXAttrMetadata,
        mainPhotoLinkId: String?,
        extraTags: Set<Int>,
        onProgress: ((
            phase: eu.akoos.photos.data.repository.drive.UploadPhase,
            doneBytes: Long,
            totalBytes: Long,
        ) -> Unit)?,
    ): String = uploadService.uploadFile(
        userId, item, sha1HexContentDigest, uploadUri, xAttrMetadata,
        mainPhotoLinkId = mainPhotoLinkId, extraTags = extraTags, onProgress = onProgress,
    )

    override fun discardPartialDownload(photo: CloudPhoto) =
        downloadService.discardPartialDownload(photo.linkId, photo.mimeType)

    override suspend fun retryPendingOrphanDeletes(userId: UserId) =
        uploadService.retryPendingOrphanDeletes(userId)

    override suspend fun copyCloudPhotoAs(
        userId: UserId,
        photo: CloudPhoto,
        newName: String,
    ): String = cloudTrashService.copyCloudPhotoAs(userId, photo, newName)

    override suspend fun setCloudFavorite(userId: UserId, photo: CloudPhoto, favorite: Boolean): Boolean =
        cloudTrashService.setCloudFavorite(userId, photo, favorite)

    override suspend fun setCloudTag(userId: UserId, photo: CloudPhoto, tagId: Int, add: Boolean): Boolean =
        cloudTrashService.setCloudTag(userId, photo, tagId, add)

    override suspend fun deleteFiles(userId: UserId, linkIds: List<String>) =
        cloudTrashService.deleteFiles(userId, linkIds)

    override suspend fun getCloudTrash(userId: UserId): List<CloudTrashItem> =
        cloudTrashService.getCloudTrash(userId)

    override suspend fun restoreFromCloudTrash(userId: UserId, linkIds: List<String>) =
        cloudTrashService.restoreFromCloudTrash(userId, linkIds)

    override suspend fun deleteFromCloudForever(userId: UserId, linkIds: List<String>) =
        cloudTrashService.deleteFromCloudForever(userId, linkIds)

    override suspend fun createAlbumShareLink(
        userId: UserId,
        albumLinkId: String,
    ): eu.akoos.photos.domain.entity.AlbumShareLink =
        albumSharingService.createAlbumShareLink(userId, albumLinkId)

    override suspend fun createPhotoShareLink(userId: UserId, photoLinkId: String): String =
        albumSharingService.createPhotoShareLink(userId, photoLinkId)

    override suspend fun getPhotoPublicLink(userId: UserId, photoLinkId: String) =
        albumSharingService.getPhotoPublicLink(userId, photoLinkId)

    override suspend fun revokePhotoShareLink(userId: UserId, photoLinkId: String) =
        albumSharingService.revokePhotoShareLink(userId, photoLinkId)

    override suspend fun setPhotoLinkPassword(userId: UserId, photoLinkId: String, password: String?) =
        albumSharingService.setPhotoLinkPassword(userId, photoLinkId, password)

    override suspend fun setPhotoLinkExpiration(userId: UserId, photoLinkId: String, expiresAt: Long?) =
        albumSharingService.setPhotoLinkExpiration(userId, photoLinkId, expiresAt)

    override suspend fun inviteToAlbum(
        userId: UserId,
        albumLinkId: String,
        email: String,
        permissions: Int,
    ): String = albumSharingService.inviteToAlbum(userId, albumLinkId, email, permissions)

    override suspend fun saveSharedAlbumToOwnLibrary(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
        sourceAlbumDecryptedName: String,
        sourceVolumeId: String,
    ): DrivePhotoRepository.SaveSharedAlbumOutcome {
        val result = albumSharingService.saveSharedAlbumToOwnLibrary(
            userId = userId,
            sharingShareId = sharingShareId,
            sourceAlbumLinkId = sourceAlbumLinkId,
            sourceAlbumDecryptedName = sourceAlbumDecryptedName,
            sourceVolumeId = sourceVolumeId,
        )
        return DrivePhotoRepository.SaveSharedAlbumOutcome(
            newAlbumLinkId = result.newAlbumLinkId,
            copiedCount = result.copiedCount,
            failedCount = result.failedCount,
            totalRequested = result.totalRequested,
        )
    }

    override suspend fun saveSharedPhotosToOwnLibrary(
        userId: UserId,
        albumLinkId: String,
        photoLinkIds: List<String>,
    ): DrivePhotoRepository.SaveSharedPhotosOutcome {
        val album = loadSharedWithMeAlbumsCached().firstOrNull { it.linkId == albumLinkId }
        val shareId = album?.sharingShareId ?: error("the shared album is not known")
        val volumeId = album.volumeId ?: error("the shared album has no volume")
        val result = albumSharingService.saveSharedPhotosToOwnLibrary(
            userId = userId,
            sharingShareId = shareId,
            sourceAlbumLinkId = albumLinkId,
            sourceVolumeId = volumeId,
            photoLinkIds = photoLinkIds,
        )
        return DrivePhotoRepository.SaveSharedPhotosOutcome(result.copiedCount, result.failedCount, result.skippedCount)
    }

    override fun startSaveSharedAlbumToOwnLibrary(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
        sourceAlbumDecryptedName: String,
        sourceVolumeId: String,
    ) {
        albumSharingService.startSaveSharedAlbumToOwnLibrary(
            userId = userId,
            sharingShareId = sharingShareId,
            sourceAlbumLinkId = sourceAlbumLinkId,
            sourceAlbumDecryptedName = sourceAlbumDecryptedName,
            sourceVolumeId = sourceVolumeId,
        )
    }

    override val saveSharedAlbumState: kotlinx.coroutines.flow.StateFlow<DrivePhotoRepository.SaveSharedAlbumProgress> =
        albumSharingService.saveToLibraryState
            .map { state ->
                when (state) {
                    is AlbumSharingService.SaveToLibraryState.Idle -> DrivePhotoRepository.SaveSharedAlbumProgress.Idle
                    is AlbumSharingService.SaveToLibraryState.Running -> DrivePhotoRepository.SaveSharedAlbumProgress.Running(
                        sourceAlbumLinkId = state.sourceAlbumLinkId,
                        copied = state.copied,
                        total = state.total,
                    )
                    is AlbumSharingService.SaveToLibraryState.Done -> DrivePhotoRepository.SaveSharedAlbumProgress.Done(
                        sourceAlbumLinkId = state.sourceAlbumLinkId,
                        newAlbumLinkId = state.newAlbumLinkId,
                        copiedCount = state.copiedCount,
                        failedCount = state.failedCount,
                        totalRequested = state.totalRequested,
                    )
                    is AlbumSharingService.SaveToLibraryState.Failed -> DrivePhotoRepository.SaveSharedAlbumProgress.Failed(
                        sourceAlbumLinkId = state.sourceAlbumLinkId,
                        reason = state.reason,
                    )
                    is AlbumSharingService.SaveToLibraryState.Cancelled -> DrivePhotoRepository.SaveSharedAlbumProgress.Cancelled(
                        sourceAlbumLinkId = state.sourceAlbumLinkId,
                        copied = state.copied,
                        total = state.total,
                    )
                }
            }
            .stateIn(
                scope = repoScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = DrivePhotoRepository.SaveSharedAlbumProgress.Idle,
            )

    override fun acknowledgeSaveSharedAlbumResult() {
        albumSharingService.acknowledgeSaveToLibraryResult()
    }

    override fun cancelSaveSharedAlbumToOwnLibrary() {
        albumSharingService.cancelSaveToLibrary()
    }


    override suspend fun deleteShare(userId: UserId, shareId: String) =
        albumSharingService.deleteShare(userId, shareId)

    override suspend fun leaveSharedAlbum(userId: UserId, shareId: String, albumLinkId: String) =
        albumSharingService.leaveSharedAlbum(userId, shareId, albumLinkId)

    override suspend fun revokeShareUrlOnly(userId: UserId, shareId: String) =
        albumSharingService.revokeShareUrlOnly(userId, shareId)

    override suspend fun changeMemberPermission(
        userId: UserId,
        shareId: String,
        memberId: String,
        permissions: Int,
    ) = albumSharingService.changeMemberPermission(userId, shareId, memberId, permissions)

    override suspend fun changeInvitationPermission(
        userId: UserId,
        shareId: String,
        invitationId: String,
        permissions: Int,
    ) = albumSharingService.changeInvitationPermission(userId, shareId, invitationId, permissions)

    override suspend fun loadSharedWithMeAlbums(userId: UserId): List<Album> =
        albumSharingService.loadSharedWithMeAlbums(userId)

    override suspend fun prefetchSharedAlbumCovers(userId: UserId, albums: List<Album>) =
        albumSharingService.prefetchSharedAlbumCovers(userId, albums)

    override suspend fun loadSharedByMePhotos(userId: UserId): List<SharedPhoto> =
        albumSharingService.loadSharedByMePhotos(userId)

    override fun observeSharedByMePhotos(linkIds: List<String>): Flow<List<SharedPhoto>> =
        // Chunked: the shared-by-me feed grows with how much the user has shared. The comparator
        // restates observeDisplayRowsByLinkIds' ORDER BY, though the feed order below is what actually ships.
        linkIds.combineSqlChunks(compareByDescending<PhotoListingDisplayRow> { it.captureTime }) { chunk ->
            photoListingDao.observeDisplayRowsByLinkIds(chunk)
        }.map { rows ->
            val byId = rows.associateBy { it.linkId }
            // Preserve the caller's order (the feed order) and drop rows the DB doesn't have yet.
            linkIds.mapNotNull { id ->
                byId[id]?.let { row ->
                    SharedPhoto(
                        linkId = row.linkId,
                        displayName = row.displayName,
                        isVideo = row.mimeType.startsWith("video/"),
                        thumbnailUrl = row.thumbnailUrl,
                    )
                }
            }
        }

    override suspend fun loadShareInvitations(userId: UserId, shareId: String): List<ShareInvitation> =
        albumSharingService.loadShareInvitations(userId, shareId)

    override suspend fun revokeShareInvitation(userId: UserId, shareId: String, invitationId: String) =
        albumSharingService.revokeShareInvitation(userId, shareId, invitationId)

    override suspend fun loadShareMembers(userId: UserId, shareId: String): List<ShareMember> =
        albumSharingService.loadShareMembers(userId, shareId)

    override suspend fun removeShareMember(userId: UserId, shareId: String, memberId: String) =
        albumSharingService.removeShareMember(userId, shareId, memberId)

    override suspend fun loadPendingInvitations(userId: UserId): List<PendingInvitation> =
        albumSharingService.loadPendingInvitations(userId)

    override suspend fun declineInvitation(userId: UserId, invitationId: String) =
        albumSharingService.declineInvitation(userId, invitationId)

    override suspend fun acceptInvitation(userId: UserId, invitationId: String) =
        albumSharingService.acceptInvitation(userId, invitationId)

    /** Sends the corrected copies of edits still queued, whose originals are still on Drive, to the trash. */
    private suspend fun trashSentEditCopies(userId: UserId) {
        val rows = pendingMetadataEditDao.getAll().filter { it.userId == userId.id && it.newLinkId != null }
        if (rows.isEmpty()) return
        val listed = rows.map { it.linkId }.flatMapSqlChunks { photoListingDao.listedLinkIds(userId.id, it) }.toSet()
        val copies = sentCopiesBesideOriginals(rows, userId.id, listed)
        if (copies.isNotEmpty()) deleteFiles(userId, copies)
    }

    override suspend fun clearCacheForSignOut(userId: UserId, vault: VaultWipe) {
        // FIRST, and awaited, on every sign-out route: an ML sync save or restore calls into this
        // account's Drive SDK client and writes its face data, both of which go below. Its client is
        // closed to new calls, the job cancelled, and its run waited for (bounded), so nothing calls
        // into a freed client, re-creates one for the leaving account, or commits an import after the
        // face wipe. A no-op when the Settings sign-out has stopped it already.
        runCatching { mlSyncSignOut.stopFor(userId) }
        // Then, and awaited: the full cloud walk runs on the app scope so it survives the screen
        // that started it, which also means it survives sign-out unless stopped here. Every wipe
        // below is undone by a walk still paginating past it — rows land back in photo_listing for
        // an account that is gone, decrypted with material wipeKeyCache is about to zero. Every
        // sign-out route reaches this method (explicit sign-out, force-logout, 2FA and key-check
        // failures all converge on onAccountDisabled), so this is the one place that covers them.
        runCatching { streamService.cancelRefreshFor(userId) }
        // The map's GPS walk runs on its own scope too and would write fixes for the leaving account.
        runCatching { cloudGpsBackfillScheduler.stop() }
        // Stop the background face-indexing walk and drop its in-session state BEFORE the rows below
        // are wiped, so it is already standing down when the wipe lands and writes no face for the
        // account that is leaving. Face embeddings are biometric data, so the rows go with the session.
        runCatching { faceIndexingScheduler.reset() }
        // Same treatment for the semantic index: stop the walk and drop this account's image embeddings,
        // which are private derived data that leave with the session rather than lingering for the next.
        runCatching { semanticIndexingScheduler.reset(userId) }
        runCatching { faceDao.clearForUser(userId.id) }
        runCatching { personDao.clearForUser(userId.id) }
        runCatching { faceScanDao.clearForUser(userId.id) }
        // The person NAME lives in these three plus the cluster centroids in the fourth, all keyed by
        // account; clearing only the first three above left names, boxes and covers on disk for a
        // departed account. Biometric data leaves with the session, so wipe all six face tables.
        runCatching { notPersonDao.clearForUser(userId.id) }
        runCatching { personCoverDao.clearForUser(userId.id) }
        runCatching { personManualPhotoDao.clearForUser(userId.id) }
        runCatching { clusterSummaryDao.clearForUser(userId.id) }
        runCatching { personNameDao.clearStates(userId.id) }
        runCatching { personNameDao.clearChanges(userId.id) }
        runCatching { personHiddenDao.clearForUser(userId.id) }
        runCatching { albumOrderDao.deleteForUser(userId.id) }
        runCatching { faceCurationTimeDao.clearForUser(userId.id) }
        // The account's photo labels are its own private notes about its photos and leave with it.
        runCatching { photoLabels.clearForUser(userId) }
        // Where the account's Drive data folders were found leaves with it too.
        runCatching { driveFolderMemory.clearUser(userId.id) }
        // What the account queued and imported is free text and coordinates (descriptions, places, file
        // and album names) about a library the next person on this phone does not own.
        runCatching { trashSentEditCopies(userId) }
        runCatching { pendingMetadataEditDao.clear() }
        runCatching { importStagedDao.deleteAll() }
        runCatching { importHistoryDao.deleteAll() }
        runCatching { importUploadedDao.deleteAll() }
        runCatching { importAlbumMemberDao.deleteAll() }
        // The plaintext an ML sync import or export passes through, left behind by a run killed part
        // way, and the names still waiting to be put back on detected faces go with the face rows.
        runCatching { mlSyncSignOut.wipePlaintext() }
        // Close and drop this account's Drive SDK client so nothing reuses it after the session ends. It
        // stays closed to new calls until the account signs in again, and a call still running closes it
        // on its way out rather than having it freed underneath.
        runCatching { sdkDriveClientProvider.remove(userId) }
        // Wipe all plaintext key material before the user's tokens disappear, so even if the
        // process keeps running afterwards a heap inspection can't pull keys from this Singleton.
        shareService.wipeKeyCache()
        cryptoHelper.clearAllCaches()
        recentUploadsTracker.clearInMemory()
        thumbnailScheduler.clear()
        // Decrypted share and album keys for albums other users shared with this one. Held in a
        // Singleton that nothing else empties, so without this they outlive the session that could
        // read them, in a process that can keep running long after the account is gone.
        sharedAlbumKeyStore.clear()
        // The account's own album keys the location and declared-size readers decrypted, held the same way.
        ownerAlbumKeyCache.clear()
        // Cancel any in-flight Save-to-my-library copy and reset its state to Idle so a
        // re-login by a different user doesn't pick up a stale Running banner against the
        // old account's album linkId. The Job is rooted in a Singleton-scoped SupervisorJob
        // that otherwise survives ViewModel teardown.
        runCatching { albumSharingService.cancelSaveToLibrary() }
        // Drop the cached cloud rows for THIS user so a re-login starts from a clean fetch
        // instead of replaying the previous session's stale entries. The stale photo_listing
        // rows were the cause of photos reappearing with black thumbnails after re-login (their
        // decrypt material was gone), and stale pairing/day-meta rows lingered too. Per-user
        // (userId-scoped) so any other account still signed in is left intact.
        runCatching { photoListingDao.deleteAll(userId.id) }
        // The refresh sweep's candidate set names the same rows, so it goes with them.
        runCatching { listingSweepSnapshotDao.clearForUser(userId.id) }
        runCatching { syncStateDao.deleteAll(userId.id) }
        runCatching { dayMetaDao.deleteAll(userId.id) }
        // Where the account's photos were taken, Drive copies and device files alike, keyed by this account.
        // A guest's fixes are stored under their own partition and stay.
        runCatching { photoLocationDao.deleteForUser(userId.id) }
        // Drop the cached cloud album list so the next signed-in user doesn't see the previous
        // account's albums. Awaited now (the method is suspend) so the wipe completes before the
        // account is disabled.
        runCatching { albumService.clearAlbumCache() }
        // Wipe the offline-pinned full-res blobs. They are decrypted photo content in the app
        // sandbox, so a revoked or force-logged-out session must leave none resident. Blobs are
        // keyed by volume-unique linkId (not user-partitioned), so this clears every pin's bytes;
        // a still-signed-in account simply re-downloads its pins on demand.
        runCatching { offlineStore.clearAllAndUnpin() }
        // Empty the Hidden vault as far as the caller decided, file by named file. A vault file is the
        // only copy a device-only photo has, so only the files the caller has dealt with go: a file it
        // never looked at, such as one a hide was still moving, stays.
        runCatching {
            when (vault) {
                VaultWipe.None -> Unit
                is VaultWipe.Only -> hiddenStore.deleteVaultFiles(vault.uris)
            }
        }
        // Drop the cached perceptual fingerprints so one account's near-duplicate prints don't
        // linger for the next signed-in user. Keyed by linkId / uri (not user-partitioned), so
        // this clears every row; the background scheduler refills on demand for whoever is next.
        runCatching { perceptualHashDao.clearAll() }
        // Wipe the background-transfer history. It holds album names, timestamps and device-URI
        // thumbnails of the previous session's uploads and downloads, kept in its own store that the
        // settings-key wipe does not reach, so the next signed-in user must not inherit it.
        // Decrypted full-resolution copies and the upload resume dirs both hold this account's
        // plaintext: `fullres` the photos themselves, each `upload_*` a manifest carrying the file's
        // session key. Neither is user-partitioned and neither ages out on this path, so signing out
        // left the previous account's readable bytes on disk for the next person to hold the phone.
        runCatching { downloadService.clearDecryptedCaches() }
        runCatching { transferCenter.clearHistory() }
        // A placed widget's bitmap is a decrypted photo of this account drawn on the launcher, so it
        // goes here, where a session the server ended is cleared as well as a Settings sign-out.
        runCatching { widgetSignOut.clear(userId) }
    }

    override fun requestThumbnailDecrypt(userId: UserId, linkId: String) {
        // Look up the persisted encrypted material; the scheduler dedup's so it's safe to
        // fire this from a LaunchedEffect that may re-run on recomposition.
        thumbnailRequestScope.launch {
            val entity = runCatching { photoListingDao.getByLinkId(linkId) }.getOrNull() ?: return@launch
            thumbnailScheduler.request(userId, entity)
        }
    }

    override fun cancelThumbnailDecrypt(linkId: String) {
        thumbnailScheduler.cancel(linkId)
    }

    override suspend fun clearCachedThumbnailUrls() {
        photoListingDao.clearCachedThumbnailUrls()
        // Also drop the in-memory store, else it keeps dead file:// entries pointing at just-deleted
        // thumbnails until process death, and cells stay blank instead of re-decrypting.
        thumbnailUrlStore.clear()
    }

    override fun prefetchThumbnailDecrypt(userId: UserId, linkIds: List<String>) {
        if (linkIds.isEmpty()) return
        thumbnailRequestScope.launch {
            val entities = runCatching { linkIds.flatMapSqlChunks { photoListingDao.getByLinkIds(it) } }
                .getOrElse { emptyList() }
            if (entities.isNotEmpty()) thumbnailScheduler.prefetch(userId, entities)
        }
    }

    override fun requestThumbnailDecrypt(userId: UserId, linkIds: List<String>) {
        if (linkIds.isEmpty()) return
        thumbnailRequestScope.launch {
            // Sliced: an import run's detail warms the whole run, which can pass SQLite's host-variable cap.
            val entities = runCatching { linkIds.flatMapSqlChunks { photoListingDao.getByLinkIds(it) } }
                .getOrElse { emptyList() }
            entities.forEach { thumbnailScheduler.request(userId, it) }
        }
    }

    override fun backfillThumbnails(userId: UserId) {
        thumbnailScheduler.backfillAll(userId)
    }

    override fun startCloudGpsBackfill(userId: UserId, respectHealthGate: Boolean) {
        cloudGpsBackfillScheduler.start(userId, respectHealthGate)
    }

    override suspend fun backfillVideoDurations(userId: UserId) {
        videoDurationBackfillScheduler.backfillAll(userId)
    }

    override suspend fun backfillLocalExif(userId: UserId) {
        localExifBackfillScheduler.backfillAll(userId)
    }

    override suspend fun backfillFaces(userId: UserId?) {
        // A first scan waiting for the faces other devices saved starts the walk itself once they are in.
        if (firstScanGate.get().holds(eu.akoos.photos.data.mlsync.MlDriveFileKind.FACES)) return
        faceIndexingScheduler.indexAll(userId)
    }

    override suspend fun backfillSemantic(userId: UserId?) {
        if (firstScanGate.get().holds(eu.akoos.photos.data.mlsync.MlDriveFileKind.SEARCH)) return
        semanticIndexingScheduler.indexAll(userId)
    }
}
