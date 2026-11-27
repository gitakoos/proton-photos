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

package eu.akoos.photos.data.repository.drive

import eu.akoos.photos.util.safeFileId
import android.content.Context
import android.net.Uri
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.proton.core.crypto.common.pgp.SessionKey
import me.proton.core.domain.entity.UserId
import me.proton.core.network.data.ApiProvider
import eu.akoos.photos.data.api.DriveApiService
import eu.akoos.photos.data.api.dto.BatchLinkDto
import eu.akoos.photos.data.api.dto.RevisionBlockDto
import eu.akoos.photos.crypto.CryptoServiceClient
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.crypto.fileMayFillPlace
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.sdk.SdkDownloadException
import eu.akoos.photos.data.sdk.SdkRoute
import eu.akoos.photos.data.sdk.sdkDownloadComplete
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.util.isNotExistsApiError
import eu.akoos.photos.data.localcrypto.CacheFiles
import eu.akoos.photos.data.localcrypto.CachedOriginal
import eu.akoos.photos.data.localcrypto.LocalFiles
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "PhotoDownloadSvc"

/** Per-revision parallelism for block fetch+decrypt. Block-level only; orthogonal to the
 *  high-level [PhotosShareService.networkSemaphore] used for API calls. */
private const val BLOCK_PARALLELISM = 4

/** Heuristic encrypted-block size used to estimate total bytes when the server reports
 *  neither [CloudPhoto.sizeBytes] nor a per-block [RevisionBlockDto.size]. Matches the
 *  4 MiB Proton Drive block size so the denominator is close to reality. */
private const val DEFAULT_BLOCK_SIZE = 4L * 1024 * 1024

/**
 * Thrown by [PhotoDownloadService.downloadFullResPhoto] when the server answered and the photo cannot be
 * fetched however often it is retried: its link, its node keys, its parent album or its revision are
 * gone. A failure to get an answer at all (offline, a timeout, a busy server) is never this. An
 * [IllegalStateException], so every caller that already handles the download's failures handles it
 * unchanged.
 */
class PhotoUnavailableException(message: String) : IllegalStateException(message)

/**
 * Full-res photo download.
 *
 * Delegates the raw CDN byte fetch to [CdnBlockFetcher] (which holds the pinned
 * [@CdnOkHttpClient] client) because content blocks need `pm-storage-token` headers
 * instead of `Authorization: Bearer`, bypassing the ApiProvider stack.
 */
@Singleton
class PhotoDownloadService @Inject constructor(
    private val apiProvider: ApiProvider,
    private val cryptoHelper: DriveCryptoHelper,
    private val cryptoServiceClient: CryptoServiceClient,
    private val shareService: PhotosShareService,
    private val linkDetailHelpers: LinkDetailHelpers,
    private val cdnBlockFetcher: CdnBlockFetcher,
    private val albumCryptoChain: AlbumCryptoChain,
    private val sharedAlbumKeyStore: SharedAlbumKeyStore,
    private val photoListingDao: PhotoListingDao,
    private val sdkRouting: eu.akoos.photos.data.sdk.SdkRouting,
    private val sdkPhotoDownloadOps: eu.akoos.photos.data.sdk.SdkPhotoDownloadOps,
    private val photoLocationDao: eu.akoos.photos.data.db.dao.PhotoLocationDao,
    private val photoLocationResolver: eu.akoos.photos.data.repository.PhotoLocationResolver,
    @ApplicationContext private val context: Context,
) {
    private val semaphore get() = shareService.networkSemaphore

    /**
     * Single-flight per linkId so multiple viewer entries for the SAME photo don't fire
     * parallel block downloads that race on tempFile writes. Observed for a 98-block
     * cloud video the user kept swiping back to: each settledPage change re-ran
     * loadCloud → fired a fresh downloadFullResPhoto → all writers stomped on the same
     * .tmp, never published the renamed outputFile, and the badge looped through
     * "Downloading…" forever. With this map the second/third caller joins the first
     * via the shared CompletableDeferred and returns the same File once it completes.
     *
     * Cleanup: the OWNER coroutine's `finally` runs on every exit path (success, error,
     * CancellationException) so a normal download removes its entry. The bounded
     * backstop below catches the theoretical case where the map grows during a long
     * carousel of distinct linkIds — we log a warning and sweep any stale completed
     * entries that might have slipped through (defense-in-depth; should be empty in
     * practice because the finally runs reliably).
     */
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<CachedOriginal>>()
    private val inFlightWarnThreshold = 64

    /**
     * Drop every decrypted full-resolution copy and every upload resume dir.
     *
     * Both hold the signed-out account's plaintext: `fullres` the photos themselves, each `upload_*`
     * a manifest carrying that file's session key. Neither is partitioned by user and neither is
     * aged out on the sign-out path, so without this the previous account's readable bytes stayed on
     * disk for whoever holds the phone next.
     */
    fun clearDecryptedCaches() {
        // Decrypted image caches (all regenerable) plus the upload resume dirs. None is partitioned by
        // user, so every sign-out route must clear them; the server-side force-logout path runs ONLY
        // this method, so the decrypted thumbnails and Coil's on-disk images (cacheDir/coil_cache) have
        // to be wiped here too, not just on the deliberate sign-out.
        listOf("fullres", "fullres-session", "thumbnails", "import_thumbs", "coil_cache").forEach {
            runCatching { java.io.File(context.cacheDir, it).deleteRecursively() }
        }
        // The previews made of videos Drive holds no thumbnail of are kept outside the cache, and go too.
        runCatching { eu.akoos.photos.data.ml.VideoPreviewStore.dirOf(context).deleteRecursively() }
        runCatching {
            context.cacheDir.listFiles()
                ?.filter { it.isDirectory && it.name.startsWith("upload_") }
                ?.forEach { it.deleteRecursively() }
        }
    }

    /**
     * Downloads the full-resolution bytes for [photo] into the on-disk cache, where they are kept encrypted
     * ([CachedOriginal] is the only way to read them).
     *
     * [onProgress] (optional) receives `(doneBytes, totalBytes)` while blocks decrypt. Callback
     * is throttled to ~once per 250 ms (plus a guaranteed final 100% emission) so callers can
     * render a percentage without thrashing recomposition. `totalBytes` comes from
     * [CloudPhoto.sizeBytes] when non-zero, otherwise the sum of per-block encrypted sizes
     * (or a 4 MiB-per-block estimate) is used as a best-effort fallback so the UI can show a
     * percentage instead of a bare spinner. Called from the IO dispatcher — callbacks fire
     * on whichever thread is currently running the block coroutine.
     */
    suspend fun downloadFullResPhoto(
        userId: UserId,
        photo: CloudPhoto,
        preResolvedLinkDetail: BatchLinkDto? = null,
        onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): CachedOriginal {
        inFlight[photo.linkId]?.takeIf { !it.isCompleted }?.let { return it.await() }
        val deferred = CompletableDeferred<CachedOriginal>()
        val prev = inFlight.putIfAbsent(photo.linkId, deferred)
        if (prev != null && !prev.isCompleted) return prev.await()
        // Bounded backstop: sweep any stale completed entries the finally somehow
        // missed (e.g. a future bug short-circuits the cleanup) and warn if the live
        // count is still climbing. Keeps the map from growing without bound across a
        // session of thousands of distinct linkIds.
        if (inFlight.size > inFlightWarnThreshold) {
            inFlight.entries.removeAll { it.value.isCompleted }
            if (inFlight.size > inFlightWarnThreshold) {
                Log.w(TAG, "downloadFullResPhoto: inFlight=${inFlight.size} exceeds threshold $inFlightWarnThreshold — investigate cleanup")
            }
        }
        try {
            val file = CachedOriginal(doDownload(userId, photo, preResolvedLinkDetail, onProgress))
            deferred.complete(file)
            recordFileFix(userId, photo, file.fileUri.toString())
            return file
        } catch (t: Throwable) {
            // CancellationException also lands here; completeExceptionally + the finally
            // below propagate the cancel to any joiners and remove the entry.
            deferred.completeExceptionally(t)
            throw t
        } finally {
            inFlight.remove(photo.linkId, deferred)
        }
    }

    /**
     * Removes what a stopped download of [linkId] left in the cache: the finished copy a cancel caught
     * before the save could delete it, the half-stitched `.tmp`, the per-block resume files and their
     * hash sidecar. Left alone while another caller is still downloading the same photo, since those
     * files are its working state.
     */
    fun discardPartialDownload(linkId: String, mimeType: String) {
        if (inFlight[linkId]?.isCompleted == false) return
        val cacheDir = File(context.cacheDir, "fullres")
        val ext = eu.akoos.photos.util.mimeToFileExtension(mimeType)
        File(cacheDir, "${safeFileId(linkId)}.$ext").delete()
        File(cacheDir, "${safeFileId(linkId)}.$ext.tmp").delete()
        cacheDir.listFiles { _, name -> isBlockEncFileOf(name, linkId) }?.forEach { it.delete() }
        dropBlockResumeState(cacheDir, linkId)
    }

    /**
     * The map reads a cloud photo's place from its Drive attributes, which some uploaders leave without a
     * Location. Once the file is here ([fileUri], a downloaded or pinned copy) its own GPS fills that gap,
     * so the photo is plotted like the rest, unless [fileMayFillPlace] says the place was left out on
     * purpose. Never throws.
     */
    suspend fun recordFileFix(userId: UserId, photo: CloudPhoto, fileUri: String) {
        try {
            val existing = photoLocationDao.getById(userId.id, photo.linkId)
            if (existing != null) return
            val fix = eu.akoos.photos.util.PhotoGpsResolver.localGps(context, fileUri, photo.mimeType)
            val row = eu.akoos.photos.util.PhotoGpsResolver.fileFixToStore(existing, fix, userId.id, photo.linkId)
                ?: return
            if (!fileMayFillPlaceOf(userId, photo)) return
            photoLocationDao.upsert(listOf(row))
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "file GPS for ${photo.linkId} not recorded: ${e.message}")
        }
    }

    /** [fileMayFillPlace] for [photo], its XAttr taken from its listing row or its revision; false when no row
     *  is stored, and throws when the revision fetch fails. */
    suspend fun fileMayFillPlaceOf(userId: UserId, photo: CloudPhoto): Boolean {
        if (!photo.mimeType.startsWith("image/")) return true
        val row = photoListingDao.getByLinkId(photo.linkId) ?: return false
        val armored = row.encXAttr
            ?: linkDetailHelpers.fetchRevisionXAttrOrThrow(userId, row.volumeId, row.shareId, row.linkId, row.revisionId)
        val json = armored?.let { photoLocationResolver.decryptXAttr(userId, row, it) }
        return fileMayFillPlace(photo.mimeType, armored != null, json)
    }

    /** Whether a full download of [linkId] is running right now. */
    fun isDownloading(linkId: String): Boolean = inFlight[linkId]?.isCompleted == false

    private suspend fun doDownload(
        userId: UserId,
        photo: CloudPhoto,
        preResolvedLinkDetail: BatchLinkDto? = null,
        onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): File = withContext(Dispatchers.IO) {
        val cacheDir = File(context.cacheDir, "fullres").also { it.mkdirs() }
        // Single-source-of-truth MIME→extension mapping (see util/MimeExtensions.kt for
        // the rationale — ExoPlayer / Coil rely on the suffix to infer container/codec).
        val ext = eu.akoos.photos.util.mimeToFileExtension(photo.mimeType)
        val outputFile = File(cacheDir, "${safeFileId(photo.linkId)}.$ext")
        val tempFile = File(cacheDir, "${safeFileId(photo.linkId)}.$ext.tmp")
        // Atomic temp-rename: writes go to a `.tmp` sibling and only get renamed to
        // outputFile after the byte stream + manifest verification both finish. Without
        // this, a partial download from process death / network failure / mid-write
        // backgrounding lands at outputFile directly and the cache-hit check below treats
        // it as complete; ExoPlayer's FileDataSource then opens it, reads the truncated
        // MOOV header, and throws FileDataSourceException → black screen on
        // swipe-back-to-video.
        // A cached copy sealed with a key this phone no longer has is fetched again.
        if (outputFile.exists() && eu.akoos.photos.data.localcrypto.VaultFiles.isLocked(context, outputFile)) outputFile.delete()
        if (outputFile.exists() && outputFile.length() > 0) {
            // Size-validate against the cloud metadata so any truncated file (from an
            // older app version without atomic-rename, or any other source) doesn't keep
            // getting served as a "cache hit" — that path is how FileDataSourceException
            // resurfaces after first install. photo.sizeBytes is 0 when the server didn't
            // report a size (rare for photos, common for older album-share items); in that
            // case we trust whatever we have.
            val have = LocalFiles.plainLength(outputFile)
            val matches = have > 0L && (photo.sizeBytes == 0L || have == photo.sizeBytes)
            if (matches) {
                onProgress?.invoke(have, have)
                return@withContext outputFile
            }
            Log.w(TAG, "downloadFullResPhoto: cached file size mismatch (have=$have want=${photo.sizeBytes}), downloading again")
            outputFile.delete()
        }
        // Sweep any stale .tmp from a prior aborted concat so we re-stitch cleanly.
        // (Per-block dec_*.bin files are NOT swept — they are the resume state.)
        if (tempFile.exists()) tempFile.delete()

        // The Drive SDK route: a photo on this user's own volume follows the download switch, one on another
        // user's volume (inside an album shared with this user) the shared-albums switch, since the SDK
        // reaches it through the album's share itself. A failed, unverified or short SDK download runs the
        // app's own fetches below instead, share-scoped for a shared album's photo.
        val ownVolume = runCatching { shareService.getVolumeId(userId) }.getOrNull()
        if (ownVolume != null && photo.volumeId.isNotBlank()) {
            val viaSdk = sdkRouting.run(
                if (photo.volumeId == ownVolume) SdkRoute.DOWNLOAD else SdkRoute.SHARED,
                viaSdk = {
                    val got = sdkPhotoDownloadOps.streamToFile(userId, photo.volumeId, photo.linkId, tempFile, onProgress, photo.sizeBytes)
                    if (!sdkDownloadComplete(got, photo.sizeBytes)) {
                        throw SdkDownloadException("got $got bytes, Drive says ${photo.sizeBytes}")
                    }
                    true
                },
            ) {
                tempFile.delete()
                false
            }
            if (viaSdk) {
                if (!tempFile.renameTo(outputFile)) {
                    tempFile.inputStream().use { src -> outputFile.outputStream().use { dst -> src.copyTo(dst) } }
                    tempFile.delete()
                }
                // The blocks and sidecar an interrupted download of the app's own left behind are moot now.
                dropBlockResumeState(cacheDir, photo.linkId)
                val size = LocalFiles.plainLength(outputFile)
                onProgress?.invoke(size, size)
                return@withContext outputFile
            }
        }

        val rootLinkKeyBytes = shareService.getRootLinkKeyBytes(userId) ?: error("Cannot decrypt root link key")
        val manager = apiProvider.get<DriveApiService>(userId)

        // ── Shared-album routing ─────────────────────────────────────────────────
        // A photo inside an album another user shared comes back from the API with a NULL
        // ParentLinkID, because the recipient cannot see the owner's photos root. The stored row is
        // the only place the album is still named: the recipient-side load pins parentLinkId to the
        // album linkId. Resolving the album's SharingContext here is what lets the fetches below run
        // through the share instead of a volume this user is not a member of. Null for every photo
        // the user owns, which leaves the whole owner path untouched.
        val sharingContext: AlbumCryptoChain.SharingContext? = run {
            // A photo sitting on this user's own volume cannot be inside an album someone else
            // shared, so the owner path settles here and pays for none of the lookups below. The
            // volume id is cached after the first read, and a failure to read it falls through to
            // the lookups, which answer null for an owned photo anyway.
            val ownVolumeId = runCatching { shareService.getVolumeId(userId) }.getOrNull()
            if (ownVolumeId != null && photo.volumeId == ownVolumeId) return@run null
            val albumLinkId = try {
                photoListingDao.getByLinkId(photo.linkId)?.parentLinkId
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "downloadFullResPhoto: listing row lookup failed for ${photo.linkId}: ${e.message}")
                null
            }
            albumLinkId?.takeIf { it != shareService.photosRootLinkId() }
                ?.let { sharedAlbumKeyStore.contextFor(userId, it) }
        }

        // Names which of the two routes this photo takes, so a failure below can be told apart
        // from one that never entered the shared branch at all. Everything between here and the
        // content-key resolution throws without logging, which otherwise leaves no trace.
        Log.d(TAG, "downloadFullResPhoto: ${photo.linkId} route=${if (sharingContext != null) "share ${sharingContext.sharingShareId}" else "own volume"}")

        // ── Node key ─────────────────────────────────────────────────────────────
        // Use the caller-prefetched link detail when present (bulk-download path resolved it in a
        // 50-wide batch up front); otherwise fall back to the per-file one-element batch fetch.
        // Keyed strictly by this photo's linkId, so no cross-file key material can leak in. A shared
        // album's photo goes through the share endpoint, the only one that answers for a link on
        // someone else's volume. Strict, so a link the map leaves out is one the server said is gone,
        // never one it could not be asked about.
        val linkDetail: BatchLinkDto = preResolvedLinkDetail ?: run {
            val fetched = if (sharingContext != null) {
                linkDetailHelpers.batchFetchLinkDetailsViaShare(
                    userId, sharingContext.sharingShareId, listOf(photo.linkId), strict = true,
                )
            } else {
                linkDetailHelpers.batchFetchLinkDetails(userId, photo.volumeId, listOf(photo.linkId), strict = true)
            }
            fetched[photo.linkId]
        } ?: throw PhotoUnavailableException("Link not found: ${photo.linkId}")
        val link = linkDetail.link
        val nodeKeyArmored = link.nodeKey ?: throw PhotoUnavailableException("No nodeKey for ${photo.linkId}")
        val nodePassphraseArmored = link.nodePassphrase
            ?: throw PhotoUnavailableException("No nodePassphrase for ${photo.linkId}")

        val parentLinkId = link.parentLinkId
        val parentKeyBytes: ByteArray = if (sharingContext != null) {
            // [AlbumCryptoChain.selectPhotoParentKey] holds the rule: the sender rewraps every
            // photo's NodePassphrase to the album key when adding it, so the album key is the only
            // one that opens it for a recipient, whatever the wire parent says.
            albumCryptoChain.selectPhotoParentKey(
                rootLinkKeyBytes = rootLinkKeyBytes,
                albumKeyBytes = sharingContext.albumKeyBytes,
                photoParentLinkId = parentLinkId,
                photosRootLinkId = shareService.photosRootLinkId(),
                sharingContext = sharingContext,
            ) ?: throw PhotoUnavailableException("No album key for shared photo ${photo.linkId}")
        } else if (parentLinkId == null || parentLinkId == shareService.photosRootLinkId()) {
            rootLinkKeyBytes
        } else {
            val albumDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, photo.volumeId, listOf(parentLinkId), strict = true)
            val albumLink = albumDetailMap[parentLinkId]?.link
                ?: throw PhotoUnavailableException("Parent album link not found for ${photo.linkId}: $parentLinkId")
            val albumNodeKey = albumLink.nodeKey
                ?: throw PhotoUnavailableException("No nodeKey on parent album $parentLinkId")
            val albumNodePass = albumLink.nodePassphrase
                ?: throw PhotoUnavailableException("No nodePassphrase on parent album $parentLinkId")
            // A failed parent key is fatal, matching both official clients. Substituting the root key
            // can never open a passphrase wrapped to the album, so it only trades a precise error for
            // a decrypt failure one step later.
            cryptoServiceClient.decryptNodeKey(albumNodeKey, albumNodePass, rootLinkKeyBytes)
        }
        val nodeKeyBytes = cryptoServiceClient.decryptNodeKey(nodeKeyArmored, nodePassphraseArmored, parentKeyBytes)

        // ── Revision ID ───────────────────────────────────────────────────────────
        // Priority:
        //   1. stored entity revisionId (from buildPhotoEntity, already resolved)
        //   2. Link.FileProperties.ActiveRevision.ID  ← canonical per official SDK
        //   3. Photo.ActiveRevision.RevisionID        ← Photos-API field
        //   4. Link.ActiveRevision.ID                 ← legacy fallback
        //   5. listRevisions API call
        // Source 3 stays null on the shared path: the share endpoint fills only `link`, leaving the
        // `photo` / `album` / `folder` sub-fields unset, so the chain simply falls through it.
        val revisionId: String = photo.revisionId.ifEmpty {
            link.fileProperties?.activeRevision?.id?.takeIf { it.isNotEmpty() }
                ?: linkDetail.photo?.activeRevision?.revisionId?.takeIf { it.isNotEmpty() }
                ?: link.activeRevision?.id?.takeIf { it.isNotEmpty() }
        } ?: run {
            Log.d(TAG, "downloadFullResPhoto: revisionId missing, trying listRevisions for ${photo.linkId}")
            try {
                // The row's own shareId is this user's primary share, which does not cover a link on
                // the owner's volume, so a shared album's photo is listed through its sharing share.
                val revListShareId = sharingContext?.sharingShareId ?: photo.shareId
                val revList = semaphore.withPermit {
                    manager.invoke { listRevisions(revListShareId, photo.linkId) }.valueOrThrow
                }
                (revList.revisions.firstOrNull { it.state == 1 } ?: revList.revisions.firstOrNull())?.id
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "downloadFullResPhoto: listRevisions failed: ${e.message}")
                // Only the server's own "does not exist" stands for an absent revision; any other
                // failure is no answer and stays retryable.
                if (!isNotExistsApiError(e)) throw e
                null
            }
        } ?: throw PhotoUnavailableException("No revisionId for ${photo.linkId}")

        // ── Fetch revision (for block download URLs) ──────────────────────────────
        // The sharing share reaches a revision on the owner's volume; the volume endpoint does not,
        // so a shared album's photo asks the share directly rather than paying a failed call first.
        val revisionResp = semaphore.withPermit {
            if (sharingContext != null) {
                manager.invoke {
                    getRevisionViaShare(sharingContext.sharingShareId, photo.linkId, revisionId)
                }.valueOrThrow
            } else {
                try {
                    manager.invoke { getRevisionByVolume(photo.volumeId, photo.linkId, revisionId) }.valueOrThrow
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "downloadFullResPhoto: volume getRevision failed (${e.message}), trying share-based")
                    manager.invoke { getRevisionViaShare(photo.shareId, photo.linkId, revisionId) }.valueOrThrow
                }
            }
        }

        // ── Session key via CKP ───────────────────────────────────────────────────
        // Content blocks in Proton Drive are SEIPD-only packets — they do NOT contain an
        // embedded key packet (PKESK).  The session key must come from ContentKeyPacket
        // which is a separate PKESK encrypted to the node's public key.
        //
        // ContentKeyPacket resolution order (most-reliable first):
        //   1. Photo.ContentKeyPacket  — primary location for Photos (FileProperties is null for photos)
        //   2. FileProperties.ContentKeyPacket — primary for standard Drive files
        //   3. Revision.ContentKeyPacket / Revision.Photo.ContentKeyPacket — legacy fallbacks
        //   4. ActiveRevision.ContentKeyPacket — wrong place but kept as last resort
        val ckpBatchPhoto = linkDetail.photo?.contentKeyPacket                     // ← PRIMARY for photos
        val ckpFileProps  = link.fileProperties?.contentKeyPacket                  // standard Drive files
        val ckpRev        = revisionResp.revision.contentKeyPacket                 // revision endpoint (legacy)
        val ckpPhoto      = revisionResp.revision.photo?.contentKeyPacket          // photo sub-object in revision
        val ckpLink       = link.activeRevision?.contentKeyPacket                  // wrong location, kept as fallback
        Log.d(TAG, "downloadFullResPhoto CKP sources: batchPhoto=${ckpBatchPhoto?.take(20)} fileProps=${ckpFileProps?.take(20)} rev=${ckpRev?.take(20)} photoRev=${ckpPhoto?.take(20)} link=${ckpLink?.take(20)}")
        Log.d(TAG, "downloadFullResPhoto revision fields: id=${revisionResp.revision.id} blocks=${revisionResp.revision.blocks.size} state=${revisionResp.revision.state} manifestSig=${revisionResp.revision.manifestSignature?.take(10)}")
        var ckp = ckpBatchPhoto ?: ckpFileProps ?: ckpRev ?: ckpPhoto ?: ckpLink

        // Fallback: the Photos batch API (POST drive/photos/volumes/{v}/links) omits
        // FileProperties.ContentKeyPacket.  The canonical single-link endpoint
        // GET drive/shares/{shareId}/links/{linkId} (no "v2" prefix) returns the full
        // LinkDto including FileProperties.ContentKeyPacket.
        if (ckp == null) {
            Log.d(TAG, "downloadFullResPhoto: all batch CKP sources null — fetching via getFullLinkDetails")
            ckp = runCatching {
                val resp = semaphore.withPermit {
                    manager.invoke { getFullLinkDetails(photo.shareId, photo.linkId) }.valueOrThrow
                }
                val fromFileProps = resp.link.fileProperties?.contentKeyPacket
                val fromActiveRev = resp.link.activeRevision?.contentKeyPacket
                Log.d(TAG, "downloadFullResPhoto: getFullLinkDetails fileProps=${fromFileProps?.take(20) ?: "null"} activeRev=${fromActiveRev?.take(20) ?: "null"}")
                fromFileProps ?: fromActiveRev
            }.getOrElse { e ->
                Log.w(TAG, "downloadFullResPhoto: getFullLinkDetails failed: ${e.message}")
                null
            }
        }

        val sessionKey = ckp?.let { cryptoServiceClient.decryptSessionKey(it, nodeKeyBytes) }
        if (ckp != null) Log.d(TAG, "downloadFullResPhoto: CKP present (${ckp.take(20)}…), sessionKey=${if (sessionKey != null) "OK" else "FAILED"}")
        else Log.d(TAG, "downloadFullResPhoto: no CKP in any source — will attempt per-block binary-PGP (thumbnails only)")

        val blocks = revisionResp.revision.blocks.sortedBy { it.index }
        if (blocks.isEmpty()) throw PhotoUnavailableException("No blocks in revision for ${photo.linkId}")

        // ── Progress accounting ──────────────────────────────────────────────────
        // The viewer pill is gated on totalBytes > 0 (otherwise it falls back to a bare
        // spinner with no percentage), so we always derive a non-zero denominator when
        // we possibly can:
        //   1. CloudPhoto.sizeBytes when the server reported it
        //   2. Otherwise sum the per-block encrypted Size field
        //   3. Otherwise estimate at 4 MiB per block (Drive's chunking constant)
        // The estimate is close enough to the decrypted total for percentage purposes —
        // the PGP overhead per block is small relative to the block payload.
        val totalBytes: Long = when {
            photo.sizeBytes > 0 -> photo.sizeBytes
            else -> blocks.sumOf { it.size ?: DEFAULT_BLOCK_SIZE }
        }
        val doneBytes = AtomicLong(0L)
        val lastEmitMs = AtomicLong(0L)

        // ── Resume scan ──────────────────────────────────────────────────────────
        // Per-block dec_${linkId}_${index}.bin files survive across viewer entries /
        // process death, so a 5 GB MKV that got 60 % through can pick up where it left
        // off instead of starting from zero. A dec file is trusted iff it exists and
        // length > 0 (decrypt-on-success is the only writer; a torn write would have
        // ended up at 0 bytes). Resumed blocks contribute their bytes to doneBytes.
        //
        // Integrity: a sibling sidecar `<linkId>.hashes` (written after the prior
        // run's manifest verification) lets us (a) recompute the dec file's SHA-256
        // and detect bit-rot, dropping any tampered block back into the re-fetch set,
        // and (b) fill the resumed blocks' encrypted-hash slots so the manifest verify
        // below can run end-to-end instead of being skipped. If the sidecar is absent
        // (older app version, or first download), we trust the dec file's existence
        // alone and fall back to the legacy skip-verify behaviour.
        // Sidecar rows are positional: row[i] corresponds to blocks[i] (the index-sorted
        // list). Block.index is a Drive-server-assigned int that typically starts at 1,
        // so we can't use it as a list index — iterate with withIndex() and look up by
        // position instead.
        val sidecar = readBlockHashSidecar(cacheDir, photo.linkId, expectedCount = blocks.size)
        val resumedBytes = ConcurrentHashMap<Int, ByteArray>()
        val resumedBlockEncryptedHashes = ConcurrentHashMap<Int, ByteArray>()
        var resumedSize = 0L
        var sidecarMismatches = 0
        for ((position, block) in blocks.withIndex()) {
            val decFile = blockDecFile(cacheDir, photo.linkId, block.index)
            if (!decFile.exists() || decFile.length() <= 0) continue
            // Kept encrypted; one that does not open is deleted there and fetched again.
            val bytes = CacheFiles.readBytesOrNull(decFile, context) ?: continue
            val expected = sidecar?.get(position)
            if (expected != null) {
                val actualDec = cryptoHelper.sha256(bytes)
                if (!actualDec.contentEquals(expected.decrypted)) {
                    Log.w(TAG, "downloadFullResPhoto: resume sidecar mismatch on block ${block.index} of ${photo.linkId} — dropping for re-fetch")
                    decFile.delete()
                    sidecarMismatches++
                    continue
                }
                resumedBlockEncryptedHashes[block.index] = expected.encrypted
            }
            resumedBytes[block.index] = bytes
            resumedSize += bytes.size.toLong()
        }
        if (sidecarMismatches > 0) {
            Log.w(TAG, "downloadFullResPhoto: ${photo.linkId} — $sidecarMismatches resumed block(s) failed sidecar check; will re-fetch")
        }
        if (resumedBytes.isNotEmpty()) {
            doneBytes.set(resumedSize)
            // Emit immediately so the UI reflects the resume state before the parallel
            // fetch even spins up — otherwise the user sees 0 % flash to e.g. 60 %
            // after the first new block lands ~1 s later.
            if (onProgress != null) {
                val denom = if (totalBytes > 0) totalBytes else resumedSize
                onProgress(resumedSize, denom)
                lastEmitMs.set(System.currentTimeMillis())
            }
            Log.d(TAG, "downloadFullResPhoto: resuming ${photo.linkId} — ${resumedBytes.size}/${blocks.size} blocks already on disk (${resumedSize} bytes)")
        } else {
            // Initial 0% so the UI can show "Downloading 0%" instead of a blank spinner.
            if (onProgress != null) onProgress(0L, totalBytes)
        }

        // ── Parallel block download + decrypt ────────────────────────────────────
        // Block-level semaphore (4) caps how many CDN fetch+decrypt pipelines run at
        // once. Each coroutine writes to its own dec_*.bin so there is no shared
        // output-stream contention. The encrypted + decrypted SHA-256 of each freshly
        // downloaded block goes into a ConcurrentHashMap so we can (a) stitch the
        // manifest in index order at the end and (b) persist a sidecar of decrypted
        // hashes for bit-rot detection on a future resumed download.
        val blockSemaphore = Semaphore(BLOCK_PARALLELISM)
        val freshHashes = ConcurrentHashMap<Int, BlockHashes>()
        val toDownload = blocks.filter { it.index !in resumedBytes.keys }
        coroutineScope {
            toDownload.map { block ->
                async {
                    blockSemaphore.withPermit {
                        val hashes = downloadAndDecryptBlock(
                            block = block,
                            cacheDir = cacheDir,
                            linkId = photo.linkId,
                            sessionKey = sessionKey,
                            nodeKeyBytes = nodeKeyBytes,
                            onProgress = onProgress,
                            doneBytes = doneBytes,
                            totalBytes = totalBytes,
                            lastEmitMsRef = lastEmitMs,
                        )
                        freshHashes[block.index] = hashes
                    }
                }
            }.awaitAll()
        }

        // Final guaranteed emit so the UI lands on 100 % even if the 250 ms throttle
        // ate the last per-block update.
        if (onProgress != null) {
            val finalDone = doneBytes.get()
            val denom = if (totalBytes > 0) totalBytes else finalDone
            onProgress(finalDone, denom)
        }

        // ── Manifest signature verify ────────────────────────────────────────────
        // Manifest = concat(blockHashes in index order) detached-signed by the uploader.
        // For freshly downloaded blocks we have the encrypted SHA-256 in [freshHashes].
        // For resumed blocks the encrypted bytes are gone, so we fill the corresponding
        // slots from the sidecar (written after a previous run's manifest verification
        // succeeded). Without a sidecar the hashes simply are not there to compare, so
        // that case skips with a warning; the dec bytes themselves still came out of the
        // authenticated PGP decrypt.
        //
        // Three outcomes, and which one applies is decided BEFORE the comparison: skip when
        // the hashes are unavailable, skip when another account signed the revision (their
        // signature does not verify against our keys and never will), and otherwise compare
        // and refuse the bytes on a mismatch.
        val manifestSig = revisionResp.revision.manifestSignature
        val signerEmail = revisionResp.revision.signatureAddress
        var manifestVerified = false
        if (manifestSig != null) {
            val canVerify = resumedBytes.isEmpty() ||
                resumedBlockEncryptedHashes.size == resumedBytes.size
            if (!canVerify) {
                Log.w(TAG, "VERIFY_SKIP manifest linkId=${photo.linkId} signer=$signerEmail (resumed ${resumedBytes.size}/${blocks.size} blocks, sidecar missing/partial — encrypted hashes unavailable)")
            } else if (
                // Our keys only answer for what our own addresses signed. A photo in an album another
                // user shared carries THEIR signature, and this is the same method that downloads it,
                // so a mismatch there says nothing about the bytes and must not fail the download.
                // Deciding by signer is also what lets a real mismatch be fatal below: without it, the
                // only way to keep shared albums working was to let every failure through.
                signerEmail.isNullOrBlank() ||
                signerEmail.lowercase() !in cryptoHelper.getOwnEmailAddresses(userId)
            ) {
                Log.d(TAG, "VERIFY_SKIP manifest linkId=${photo.linkId} signer=$signerEmail (signed by another account, not verifiable with our keys)")
            } else {
                val ownPublicKeys = cryptoHelper.getOwnPublicKeysArmored(userId)
                if (ownPublicKeys.isNotEmpty()) {
                    // The uploader (see PhotoUploadService.signManifest call) PREPENDS each
                    // thumbnail's encrypted SHA-256 to the block hashes before signing — the
                    // canonical SDK convention is type-1 (default) thumb at "index" -5, then
                    // type-2 (photo) thumb at -4, then content blocks at 1, 2, 3, … Reproduce
                    // that ordering here.
                    //
                    // Source order: the revision response is authoritative — the batch link
                    // endpoint we fetched earlier omits the Thumbnails list, so falling back to
                    // it would silently leave thumbnail hashes out and the verify would fail.
                    val revisionThumbs = revisionResp.revision.thumbnails
                    val linkThumbs = link.fileProperties?.activeRevision?.thumbnails
                    val thumbnailHashBytes: List<ByteArray> = (revisionThumbs ?: linkThumbs)
                        ?.sortedBy { it.type }
                        ?.mapNotNull { entry ->
                            entry.hash?.let { h ->
                                runCatching { android.util.Base64.decode(h, android.util.Base64.DEFAULT) }.getOrNull()
                            }
                        }
                        ?: emptyList()
                    val downloadedBlockHashes = blocks.map { b ->
                        freshHashes[b.index]?.encrypted
                            ?: resumedBlockEncryptedHashes[b.index]
                            ?: error("Missing hash for block ${b.index}")
                    }
                    val manifestBytes = (thumbnailHashBytes + downloadedBlockHashes)
                        .fold(ByteArray(0)) { acc, h -> acc + h }
                    val ok = cryptoHelper.verifyDetachedSignature(manifestBytes, manifestSig, ownPublicKeys)
                    if (!ok) {
                        Log.w(TAG, "VERIFY_FAIL manifest linkId=${photo.linkId} signer=$signerEmail (downloaded ${freshHashes.size} fresh + ${resumedBlockEncryptedHashes.size} resumed blocks, ${thumbnailHashBytes.size} thumb hashes prepended)")
                        // Our own signature over our own bytes did not match, so these bytes are not
                        // the ones that were uploaded. Refuse them: the concat + atomic rename below
                        // publishes whatever reaches it, and a check that only logs is not a check.
                        // Wipe the sidecar and every dec_*.bin first, so the retry starts from a
                        // clean full re-fetch rather than re-reading the same suspect cache. This is
                        // fatal whether or not any block was resumed: a fresh download is the common
                        // case, and it is the one where nothing else has verified the bytes.
                        blockHashSidecar(cacheDir, photo.linkId).delete()
                        for (b in blocks) blockDecFile(cacheDir, photo.linkId, b.index).delete()
                        Log.w(TAG, "downloadFullResPhoto: ${photo.linkId} — wiped sidecar + dec cache after verify-fail; next call will re-fetch from scratch")
                        error("Manifest verification failed for ${photo.linkId}")
                    } else {
                        manifestVerified = true
                    }
                }
            }
        }

        // ── Persist sidecar ──────────────────────────────────────────────────────
        // Only write once the manifest verification succeeded — a sidecar written
        // before verification could capture a corrupted state and poison every future
        // resume. When no manifest signature exists, write the sidecar opportunistically
        // anyway (the decrypted hashes still buy us bit-rot detection on resume) but
        // leave the encrypted-hash side empty would defeat manifest verify; require all
        // blocks to have BOTH hashes from this run before persisting.
        val haveAllFreshThisRun = freshHashes.size == blocks.size
        if (haveAllFreshThisRun && (manifestVerified || manifestSig == null)) {
            val ordered = blocks.map { freshHashes[it.index] ?: error("Missing fresh hashes for block ${it.index}") }
            writeBlockHashSidecar(cacheDir, photo.linkId, ordered)
        }

        // ── Concat per-block files into tempFile ────────────────────────────────
        // We concat in index order so the output is byte-identical to a streamed
        // sequential download. The per-block files survive partial runs (resume),
        // but once the full concat + atomic-rename succeeds we delete them.
        // Written encrypted as it goes; each block is read back decrypted.
        CacheFiles.encryptingStream(java.io.FileOutputStream(tempFile), context).use { out ->
            for (block in blocks) {
                val decFile = blockDecFile(cacheDir, photo.linkId, block.index)
                val input = LocalFiles.openForRead(context, decFile)
                    ?: throw java.io.IOException("block ${block.index} of ${photo.linkId} does not open")
                input.use { it.copyTo(out) }
            }
        }

        // Atomic publish — once renameTo completes, outputFile holds the fully-verified
        // bytes. If renameTo fails (rare; e.g. cacheDir filesystem quirk) fall back to a
        // copy-then-delete so the file at outputFile is still complete.
        val renamed = tempFile.renameTo(outputFile)
        if (!renamed) {
            tempFile.inputStream().use { src ->
                outputFile.outputStream().use { dst -> src.copyTo(dst) }
            }
            tempFile.delete()
        }

        // Clean up per-block files only on full success — leaving them around would
        // be a cache leak and would also confuse the resume-scan on a later re-download
        // (e.g. after the user clears the outputFile manually). The hash sidecar is
        // resume-only state too, so it goes here as well.
        for (block in blocks) {
            blockDecFile(cacheDir, photo.linkId, block.index).delete()
        }
        blockHashSidecar(cacheDir, photo.linkId).delete()

        Log.d(TAG, "downloadFullResPhoto: saved ${LocalFiles.plainLength(outputFile)} bytes for ${photo.linkId}")
        outputFile
    }

    /**
     * Fetches one encrypted block, decrypts it to `dec_${linkId}_${index}.bin`, and
     * returns the SHA-256 of BOTH the encrypted bytes (for manifest verification) and
     * the decrypted bytes (for on-disk bit-rot detection on later resumes).
     *
     * Retries the network leg up to 4 times with backoff and honours `Retry-After` on
     * 429/503. The decrypt leg is not retried — a decrypt failure means corrupted
     * ciphertext or a bad session key, neither of which is recoverable by retry.
     *
     * Progress is reported by atomic-add to [doneBytes] and a 250 ms-throttled
     * [onProgress] emit guarded by CAS on [lastEmitMsRef] so multiple block coroutines
     * don't race on the timestamp.
     */
    private suspend fun downloadAndDecryptBlock(
        block: RevisionBlockDto,
        cacheDir: File,
        linkId: String,
        sessionKey: SessionKey?,
        nodeKeyBytes: ByteArray,
        onProgress: ((doneBytes: Long, totalBytes: Long) -> Unit)?,
        doneBytes: AtomicLong,
        totalBytes: Long,
        lastEmitMsRef: AtomicLong,
    ): BlockHashes {
        val bareUrl = block.bareUrl ?: block.url
            ?: error("No URL for block ${block.index} of $linkId")
        val encBytes = cdnBlockFetcher.fetchBlock(url = bareUrl, token = block.token, maxAttempts = 4)
        val encHash = cryptoHelper.sha256(encBytes)

        // Proton Drive content blocks are SEIPD-only — the session key from
        // ContentKeyPacket is the primary (and normally the only) decrypt path.
        // Binary-PGP (PKESK+SEIPD) is used as a last-resort fallback for any
        // self-contained PGP messages that might appear (e.g., legacy blocks).
        val decFile = blockDecFile(cacheDir, linkId, block.index)
        // Disambiguate the encrypted scratch file per-block so two coroutines on
        // adjacent blocks of the same linkId don't collide on the same enc_ path.
        val encFile = File(cacheDir, "enc_${safeFileId(linkId)}_${block.index}.bin")
        // The plaintext comes back in memory (through a pipe from :crypto) and is written only encrypted. The
        // Drive-encrypted input goes through a file so a multi-MB block stays under the binder limit.
        encFile.writeBytes(encBytes)
        val decryptedBytes: ByteArray = try {
            if (sessionKey != null) {
                val result = runCatching { cryptoServiceClient.decryptWithSessionKey(sessionKey, encFile) }
                // Binary-PGP as the last resort before giving up.
                result.getOrNull()
                    ?: cryptoServiceClient.decryptBinaryFile(encFile, nodeKeyBytes)
                    ?: error("Block ${block.index} decrypt failed: sessionKey path: ${result.exceptionOrNull()?.message}")
            } else {
                // No session key: binary-PGP only works if the block has an embedded PKESK.
                cryptoServiceClient.decryptBinaryFile(encFile, nodeKeyBytes)
                    ?: error("Block ${block.index} decrypt failed: no session key and binary-PGP returned null")
            }
        } finally {
            encFile.delete()
        }

        CacheFiles.write(decFile, decryptedBytes, tempPrefix = "dec_seal_", context = context)
        val decHash = cryptoHelper.sha256(decryptedBytes)

        // Atomic-add to the shared accumulator then throttle the emit. The CAS on
        // lastEmitMsRef means the first coroutine past the 250 ms window wins and the
        // others bail; without it, four coroutines finishing within the same ~ms would
        // each fire an emit and the UI would see redundant updates.
        if (onProgress != null) {
            val newDone = doneBytes.addAndGet(decryptedBytes.size.toLong())
            val nowMs = System.currentTimeMillis()
            val last = lastEmitMsRef.get()
            if (nowMs - last >= 250 && lastEmitMsRef.compareAndSet(last, nowMs)) {
                val denom = if (totalBytes > 0) totalBytes else newDone
                onProgress(newDone, denom)
            }
        }

        return BlockHashes(encHash, decHash)
    }

    /** SHA-256 of the encrypted ciphertext (used for manifest signature verification) and
     *  of the decrypted plaintext (used for detecting bit-rot of the on-disk `dec_*.bin`
     *  file on a later resumed download). */
    private data class BlockHashes(val encrypted: ByteArray, val decrypted: ByteArray)

    private fun blockDecFile(cacheDir: File, linkId: String, index: Int): File =
        File(cacheDir, "dec_${safeFileId(linkId)}_${index}.bin")

    /** Deletes [linkId]'s resume state: every `dec_<linkId>_<index>.bin` (an exact name match, so another
     *  photo whose id starts the same is left alone) and its hash sidecar. */
    private fun dropBlockResumeState(cacheDir: File, linkId: String) {
        cacheDir.listFiles { _, name -> isBlockDecFileOf(name, linkId) }?.forEach { it.delete() }
        blockHashSidecar(cacheDir, linkId).delete()
        File(cacheDir, "${safeFileId(linkId)}.hashes.tmp").delete()
    }

    /**
     * Per-revision sidecar listing the encrypted + decrypted SHA-256 of every block in
     * index order. Written once after a successful manifest verification so a later
     * resumed download can both (a) re-verify the full manifest signature and (b)
     * detect bit-rot of any on-disk `dec_*.bin` before stitching the final blob.
     *
     * Format: one line per block, `<encryptedHex>:<decryptedHex>`. Trailing newline. The
     * `:` delimiter is unambiguous because both halves are fixed-length lowercase hex.
     * Encrypted hash matches what the Drive manifest signs; decrypted hash matches the
     * bytes actually stored in `dec_*.bin` and can be recomputed locally on resume.
     */
    private fun blockHashSidecar(cacheDir: File, linkId: String): File =
        File(cacheDir, "${safeFileId(linkId)}.hashes")

    private fun writeBlockHashSidecar(cacheDir: File, linkId: String, hashes: List<BlockHashes>) {
        val sidecar = blockHashSidecar(cacheDir, linkId)
        try {
            val tmp = File(cacheDir, "${safeFileId(linkId)}.hashes.tmp")
            // Two-step write: only rename a fully-written file into place so a process
            // death mid-write can never leave a half-line sidecar that would silently
            // corrupt the next resume's integrity check.
            tmp.bufferedWriter().use { w ->
                for (h in hashes) {
                    w.write(h.encrypted.toHex())
                    w.write(":")
                    w.write(h.decrypted.toHex())
                    w.newLine()
                }
            }
            if (!tmp.renameTo(sidecar)) {
                tmp.inputStream().use { src ->
                    sidecar.outputStream().use { dst -> src.copyTo(dst) }
                }
                tmp.delete()
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "writeBlockHashSidecar: $linkId failed: ${e.message}")
            // Best-effort cleanup of any partial write.
            File(cacheDir, "${safeFileId(linkId)}.hashes.tmp").delete()
        }
    }

    /**
     * Loads the sidecar for [linkId] and returns the parsed list of [BlockHashes] in
     * index order, or null if the sidecar is absent / unreadable / malformed / has a
     * row count != [expectedCount]. A `null` return triggers the legacy "no sidecar,
     * trust dec files, skip manifest verify" branch.
     */
    private fun readBlockHashSidecar(
        cacheDir: File,
        linkId: String,
        expectedCount: Int,
    ): List<BlockHashes>? {
        val sidecar = blockHashSidecar(cacheDir, linkId)
        if (!sidecar.exists() || sidecar.length() == 0L) return null
        return try {
            val lines = sidecar.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            if (lines.size != expectedCount) {
                Log.w(TAG, "readBlockHashSidecar: $linkId rowCount=${lines.size} expected=$expectedCount — discarding")
                return null
            }
            lines.map { line ->
                val parts = line.split(':')
                if (parts.size != 2 || parts[0].length != 64 || parts[1].length != 64) {
                    Log.w(TAG, "readBlockHashSidecar: $linkId malformed row — discarding sidecar")
                    return null
                }
                BlockHashes(parts[0].hexToByteArray(), parts[1].hexToByteArray())
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "readBlockHashSidecar: $linkId failed: ${e.message}")
            null
        }
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }

    private fun String.hexToByteArray(): ByteArray {
        val out = ByteArray(length / 2)
        for (i in out.indices) {
            out[i] = ((Character.digit(this[i * 2], 16) shl 4) +
                Character.digit(this[i * 2 + 1], 16)).toByte()
        }
        return out
    }

    companion object {
        /**
         * Full-res cache TTL — files older than this are reclaimed on the next prune pass.
         * 30 minutes gives the swipe-back-to-same-photo flow free reuse while bounding the
         * disk footprint for casual browsing. Anything still wanted past the window is
         * re-downloaded on demand.
         */
        const val FULLRES_TTL_MS: Long = 30L * 60L * 1000L
        // Download resume scratch (dec_*.bin / .tmp) is kept far longer than a finalized blob so a
        // paused or resumable download survives, but not forever: a deep clean reclaims scratch
        // abandoned beyond this age so a swiped-away large download cannot strand cache indefinitely.
        const val RESUME_TTL_MS: Long = 7L * 24L * 60L * 60L * 1000L

        /**
         * Returns the canonical on-disk path for the full-res blob of [photo], or null when
         * the mime-type can't be mapped to a file extension. Same derivation as [doDownload]
         * — `<cacheDir>/fullres/<linkId>.<ext>` — kept in the companion so any caller (the
         * downloader, a pre-flight cache check, the viewer's metered-network gate) ends up
         * agreeing on exactly one filename.
         */
        fun fullResFile(context: Context, photo: CloudPhoto): File? {
            val ext = eu.akoos.photos.util.mimeToFileExtension(photo.mimeType)
            if (ext.isEmpty()) return null
            val cacheDir = File(context.cacheDir, "fullres")
            return File(cacheDir, "${safeFileId(photo.linkId)}.$ext")
        }

        /**
         * True when the full-res blob for [photo] is already on disk with non-zero size.
         * Cheap synchronous filesystem stat — safe to call from the UI dispatcher. Used by
         * the viewer's metered-network gate to skip the wifi-only prompt when nothing
         * actually needs fetching.
         */
        fun isFullResCached(context: Context, photo: CloudPhoto): Boolean {
            val file = fullResFile(context, photo) ?: return false
            return file.exists() && file.length() > 0 && !eu.akoos.photos.data.localcrypto.VaultFiles.isLocked(context, file)
        }

        /**
         * Sweeps `cacheDir/fullres/` for FINAL output files older than [FULLRES_TTL_MS]
         * and deletes them. Per-block scratch (`dec_*.bin`, `.tmp`) belongs to an in-flight or
         * resumable download, so a normal sweep leaves it; a [deepClean] pass additionally
         * reclaims resume scratch older than [RESUME_TTL_MS] (a swiped-away large download can
         * otherwise strand GBs of `dec_*.bin`). Only the periodic worker passes [deepClean] so the
         * synchronous startup and viewer-close callers stay cheap. A `.hashes` sidecar
         * adjacent to a swept blob is also removed; an orphan sidecar would never be
         * consulted again (the blob it described is gone) and just wastes inodes.
         *
         * When [networkAvailable] is false the sweep is a no-op so cached photos remain
         * viewable while the device is offline. TTL eviction resumes the next time this
         * runs with a live network.
         */
        fun pruneStaleFullResCache(
            context: android.content.Context,
            networkAvailable: Boolean,
            deepClean: Boolean = false,
        ) {
            if (!networkAvailable) {
                Log.d(TAG, "pruneStaleFullResCache: skipping — offline grace")
                return
            }
            val cacheDir = File(context.cacheDir, "fullres")
            if (!cacheDir.isDirectory) return
            val now = System.currentTimeMillis()
            val cutoff = now - FULLRES_TTL_MS
            val resumeCutoff = now - RESUME_TTL_MS
            var deleted = 0
            cacheDir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val name = f.name
                // dec_* (resume state) and .tmp (in-flight publish) belong to an in-flight or
                // resumable download; enc_* is transient per-block scratch deleted inline after
                // decrypt, so an old enc_* is an orphan from a crash mid-block that the TTL cutoff
                // sweeps like a finalized blob. A deep clean reclaims resume scratch abandoned past
                // RESUME_TTL_MS; deleting a stale one is safe because the resume scan only trusts a
                // dec_* that still exists with length > 0 and re-fetches a missing block.
                if (name.startsWith("dec_") || name.endsWith(".tmp")) {
                    if (deepClean && f.lastModified() in 1..resumeCutoff && f.delete()) deleted++
                    return@forEach
                }
                if (f.lastModified() in 1..cutoff) {
                    if (f.delete()) deleted++
                    // Wipe the linkId.hashes sidecar alongside any swept blob so we don't
                    // leave behind orphaned hash files describing data the OS no longer
                    // has.  Mirror name pattern: `<linkId>.<ext>` → `<linkId>.hashes`.
                    if (!name.endsWith(".hashes")) {
                        val base = name.substringBeforeLast('.')
                        if (base.isNotEmpty()) {
                            val sidecar = File(cacheDir, "$base.hashes")
                            if (sidecar.exists()) sidecar.delete()
                        }
                    }
                }
            }
            if (deleted > 0) Log.d(TAG, "pruneStaleFullResCache: removed $deleted stale fullres file(s)")
        }
    }
}

/** Whether [name] is one of [linkId]'s decrypted block files, `dec_<linkId>_<index>.bin`. */
internal fun isBlockDecFileOf(name: String, linkId: String): Boolean = isBlockFileOf("dec_", name, linkId)

/** Whether [name] is one of [linkId]'s encrypted block scratch files, `enc_<linkId>_<index>.bin`. */
internal fun isBlockEncFileOf(name: String, linkId: String): Boolean = isBlockFileOf("enc_", name, linkId)

private fun isBlockFileOf(kind: String, name: String, linkId: String): Boolean {
    val prefix = "$kind${safeFileId(linkId)}_"
    if (!name.startsWith(prefix) || !name.endsWith(".bin")) return false
    val index = name.substring(prefix.length, name.length - ".bin".length)
    return index.isNotEmpty() && index.all { it.isDigit() }
}
