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
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import me.proton.core.auth.domain.repository.AuthRepository
import me.proton.core.domain.entity.UserId
import me.proton.core.key.domain.entity.key.canEncrypt
import me.proton.core.key.domain.repository.PublicAddressRepository
import me.proton.core.network.data.ApiProvider
import me.proton.core.network.domain.session.SessionProvider
import eu.akoos.photos.data.api.DriveApiService
import eu.akoos.photos.data.api.dto.AcceptInvitationRequest
import eu.akoos.photos.data.api.dto.AlbumDto
import eu.akoos.photos.data.api.dto.BatchLinksRequest
import eu.akoos.photos.data.api.dto.CreateExternalInvitationRequest
import eu.akoos.photos.data.api.dto.CreateInvitationRequest
import eu.akoos.photos.data.api.dto.CreateShareRequest
import eu.akoos.photos.data.api.dto.CreateShareUrlRequest
import eu.akoos.photos.data.api.dto.ExternalInvitationBodyDto
import eu.akoos.photos.data.api.dto.GlobalInvitationDto
import eu.akoos.photos.data.api.dto.InvitationBodyDto
import eu.akoos.photos.data.api.dto.LinkCoreDto
import eu.akoos.photos.data.api.dto.SharedWithMeLinkDto
import eu.akoos.photos.data.api.dto.UpdateShareMemberRequest
import eu.akoos.photos.data.api.dto.UpdateShareUrlRequest
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.domain.entity.Album
import eu.akoos.photos.domain.entity.AlbumShareLink
import eu.akoos.photos.domain.entity.LinkRole
import eu.akoos.photos.domain.entity.PhotoPublicLink
import eu.akoos.photos.domain.entity.PublicLinkRules
import eu.akoos.photos.domain.entity.PendingInvitation
import eu.akoos.photos.domain.entity.ShareExternalInvitation
import eu.akoos.photos.domain.entity.ShareInvitation
import eu.akoos.photos.domain.entity.ShareMember
import eu.akoos.photos.domain.entity.SharedPhoto
import eu.akoos.photos.util.flatMapSqlChunks
import eu.akoos.photos.util.isBatteryLow
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "AlbumSharingSvc"
private const val BATCH_SIZE = 50

/**
 * How many shared albums one cover-prefetch pass may fetch for. Every request it makes is charged to
 * the album's OWNER, so the pass stays near what the grid's leading rows need rather than sweeping
 * the whole list.
 */
private const val MAX_COVER_PREFETCH = 12

/**
 * The shared-with-me albums a cover fetch would actually help, in the order the grid draws them.
 *
 * A cover already resolvable on disk or in the listing DB leaves [Album.coverThumbnailUrl] set by the
 * time the list is built, so filtering on that is the "missing only" test at no extra cost. The other
 * conditions are what the share-scoped fetch needs to run at all: a cover link to fetch, the share
 * that unlocks it, and the owner's volume its thumbnail URL is minted on.
 *
 * [attempted] carries the albums this process already ran, so a cover that never resolves costs one
 * pass rather than one per open of the tab.
 *
 * Pure lists → no DI, no DB, no network.
 */
internal fun sharedCoverPrefetchTargets(
    albums: List<Album>,
    cap: Int,
    attempted: Set<String> = emptySet(),
): List<Album> {
    if (cap <= 0) return emptyList()
    return albums.asSequence()
        .filter { it.coverThumbnailUrl.isNullOrBlank() }
        .filter { it.coverLinkId != null && it.sharingShareId != null && it.volumeId != null }
        .filter { it.linkId !in attempted }
        .distinctBy { it.linkId }
        .take(cap)
        .toList()
}

/**
 * Album-sharing + invitation flows: public share-URL creation, invite-by-email,
 * accept/decline/list pending invitations on the receiving side, member listing/removal,
 * and the `sharedwithme` album listing. Looks up plaintext album names via
 * [AlbumService.loadAlbums] when minting a new share.
 */
@Singleton
class AlbumSharingService @Inject constructor(
    private val apiProvider: ApiProvider,
    private val cryptoHelper: DriveCryptoHelper,
    private val publicAddressRepository: PublicAddressRepository,
    private val shareService: PhotosShareService,
    private val linkDetailHelpers: LinkDetailHelpers,
    private val albumService: AlbumService,
    private val thumbnailHelpers: ThumbnailHelpers,
    private val thumbnailDecryptScheduler: ThumbnailDecryptScheduler,
    private val sharedAlbumKeyStore: SharedAlbumKeyStore,
    private val photoListingDao: PhotoListingDao,
    private val albumPhotoMembershipDao: eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao,
    private val cloudAlbumDao: eu.akoos.photos.data.db.dao.CloudAlbumDao,
    private val albumCacheCleanup: AlbumCacheCleanup,
    private val authRepository: AuthRepository,
    private val sessionProvider: SessionProvider,
    private val cryptoContext: me.proton.core.crypto.common.context.CryptoContext,
    private val userAddressRepository: me.proton.core.user.domain.repository.UserAddressRepository,
    private val sdkRouting: eu.akoos.photos.data.sdk.SdkRouting,
    private val sdkSharedOps: eu.akoos.photos.data.sdk.SdkSharedOps,
    private val sdkAlbumOps: eu.akoos.photos.data.sdk.SdkAlbumOps,
    @ApplicationContext private val context: Context,
) {
    /**
     * Rehydrates a shared-with-me album cover from local sources — the shared endpoint never
     * returns a CDN thumbnail URL, so we look it up in the listing DB then the on-disk cache.
     */
    private suspend fun resolveOfflineCoverUrl(coverLinkId: String?, albumLinkId: String? = null): String? {
        val thumbnailCacheDir = File(context.cacheDir, "thumbnails")
        if (coverLinkId != null) {
            photoListingDao.getByLinkId(coverLinkId)?.thumbnailUrl?.let { return it }
            val file = File(thumbnailCacheDir, "thumb_${safeFileId(coverLinkId)}.jpg")
            if (file.exists() && file.length() > 0) return "file://${file.absolutePath}"
        }
        // Membership fallback: cross-account shares rewrite linkIds, so coverLinkId often
        // doesn't match the recipient's view. Any decrypted photo works as a stand-in cover.
        if (albumLinkId != null) {
            val memberIds = runCatching { albumPhotoMembershipDao.getPhotoLinkIds(albumLinkId) }
                .getOrDefault(emptyList())
            if (memberIds.isNotEmpty()) {
                // Chunked: an album's membership is unbounded, and an oversized IN list would fail the
                // read outright, dropping the cover back to the disk-cache scan below for no reason.
                val firstFromDb = memberIds.flatMapSqlChunks { photoListingDao.getByLinkIds(it) }
                    .firstOrNull { !it.thumbnailUrl.isNullOrBlank() }
                    ?.thumbnailUrl
                if (firstFromDb != null) return firstFromDb
                for (mid in memberIds) {
                    val file = File(thumbnailCacheDir, "thumb_${safeFileId(mid)}.jpg")
                    if (file.exists() && file.length() > 0) return "file://${file.absolutePath}"
                }
            }
        }
        return null
    }
    private val semaphore get() = shareService.networkSemaphore

    /**
     * Creates (or reuses) the album's Drive share and then mints a public share-URL on
     * top of it. Returns the user-shareable URL and the share id it was minted on.
     */
    suspend fun createAlbumShareLink(userId: UserId, albumLinkId: String): AlbumShareLink = withContext(Dispatchers.IO) {
        Log.d(TAG, "createAlbumShareLink: ENTER albumLinkId=$albumLinkId")
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)
        Log.d(TAG, "createAlbumShareLink: prepared volumeId=$volumeId signingEmail=${signingKey.email}")

        // Step 1 — find or create the album's share (same path as inviteToAlbum). On reuse we
        // need the share session key (PKESK plaintext) so step 2 can re-encrypt it under the
        // salted URL password; for new shares it falls out of generateShareForAlbum.
        val albumLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(albumLinkId))[albumLinkId]
            ?: error("Album $albumLinkId not found while creating share link")
        val existingShareId: String? = albumLinkDetails.sharing?.shareId
        val (albumShareId, shareSessionKey) = if (existingShareId != null) {
            // v1 bootstrap endpoint — v2 404s on newly created album shares (type 4).
            val bootstrap = semaphore.withPermit {
                manager.invoke { getShareBootstrap(existingShareId) }.valueOrThrow
            }
            val passphraseArmored = bootstrap.passphrase
                ?: error("Existing share $existingShareId has no Passphrase — cannot mint a URL")
            Log.d(TAG, "createAlbumShareLink: reusing existing share $existingShareId")
            existingShareId to cryptoHelper.decryptSharePassphraseSessionKey(userId, passphraseArmored)
        } else {
            Log.d(TAG, "createAlbumShareLink: no existing share — creating one")
            val generated = buildAlbumShareMaterial(userId, albumLinkId, albumLinkDetails, signingKey)
            val resp = semaphore.withPermit {
                manager.invoke {
                    createVolumeShare(
                        volumeId,
                        CreateShareRequest(
                            // STANDARD (2): sub-share exposing one link. PHOTO (4) is the root
                            // Photos volume share and is rejected for individual album shares.
                            type = 2,
                            addressId = signingKey.addressId,
                            name = SHARE_DISPLAY_NAME,
                            rootLinkId = albumLinkId,
                            shareKey = generated.shareKeyArmored,
                            sharePassphrase = generated.sharePassphraseArmored,
                            sharePassphraseSignature = generated.sharePassphraseSignature,
                            passphraseKeyPacket = generated.passphraseKeyPacketBase64,
                            nameKeyPacket = generated.nameKeyPacketBase64,
                        ),
                    )
                }.valueOrThrow
            }
            Log.d(TAG, "createAlbumShareLink: share created shareId=${resp.share.shareId} — will roll back if URL minting fails")
            resp.share.shareId to generated.passphraseSessionKey
        }
        val isFreshShare = existingShareId == null

        // Step 2 — mint the public URL on the share (shared with the photo-link path).
        val finalUrl = mintShareUrlOnShare(userId, manager, albumShareId, shareSessionKey, signingKey, isFreshShare)
        Log.d(TAG, "createAlbumShareLink: SUCCESS url=$finalUrl")
        AlbumShareLink(url = finalUrl, shareId = albumShareId)
    }

    /**
     * Mints a public share-URL on an already-resolved share (album or single photo). The
     * backend requires the full SRP + salted-passphrase + encrypted-URL-password bundle (8
     * fields) on every new share URL. [shareSessionKey] is the PKESK plaintext of the share's
     * passphrase, re-encrypted under the salted URL password. On failure, an orphan share (no
     * URL/members/invitations) is deleted so it doesn't strand a misleading "shared by me" badge.
     */
    private suspend fun mintShareUrlOnShare(
        userId: UserId,
        manager: me.proton.core.network.domain.ApiManager<out DriveApiService>,
        shareId: String,
        shareSessionKey: me.proton.core.crypto.common.pgp.SessionKey,
        signingKey: eu.akoos.photos.data.crypto.AddressSigningKey,
        isFreshShare: Boolean,
    ): String {
        Log.d(TAG, "mintShareUrlOnShare: shareId=$shareId fetching modulus")
        val sessionId = sessionProvider.getSessionId(userId)
        val modulus = authRepository.randomModulus(sessionId)
        Log.d(TAG, "mintShareUrlOnShare: modulus fetched (id=${modulus.modulusId.take(8)}…) — building crypto package")
        val pkg = cryptoHelper.buildShareUrlCryptoPackage(
            addressPublicKeyArmored = signingKey.publicKeyArmored,
            shareSessionKey = shareSessionKey,
            modulus = modulus.modulus,
            modulusId = modulus.modulusId,
        )
        Log.d(TAG, "mintShareUrlOnShare: crypto package built — POSTing /urls")
        val urlResp = try {
            semaphore.withPermit {
                manager.invoke {
                    createShareUrl(
                        shareId,
                        CreateShareUrlRequest(
                            // Required field — null is rejected with "Missing required attribute
                            // MaxAccesses". 0 means unlimited.
                            maxAccesses = 0L,
                            creatorEmail = signingKey.email,
                            permissions = pkg.permissions,
                            urlPasswordSalt = pkg.urlPasswordSalt,
                            sharePasswordSalt = pkg.sharePasswordSalt,
                            srpVerifier = pkg.srpVerifier,
                            srpModulusId = pkg.srpModulusId,
                            flags = pkg.flags,
                            sharePassphraseKeyPacket = pkg.sharePassphraseKeyPacketBase64,
                            encryptedUrlPassword = pkg.encryptedUrlPassword,
                        ),
                    )
                }.valueOrThrow
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "mintShareUrlOnShare: createShareUrl failed shareId=$shareId msg=${e.message}", e)
            // Auto-rollback an orphan share (no URL/members/invitations) so it doesn't surface a
            // misleading "shared by me" badge. Runs unconditionally so a retry after a prior
            // failed mint isn't permanently stuck with the leftover share.
            runCatching {
                // Each probe carries its own outcome rather than defaulting to an empty list. A
                // failure to READ a share says nothing about what is on it, and the failure that
                // usually brings us here (no network, a rate limit) fails these three the same way.
                // Defaulting to empty therefore read as "nobody is on this share" at exactly the
                // moment that could not be known, and the delete below revoked every real member.
                val members = runCatching {
                    semaphore.withPermit { manager.invoke { getShareMembers(shareId) }.valueOrThrow }.members
                }
                val invitations = runCatching {
                    semaphore.withPermit { manager.invoke { listShareInvitations(shareId) }.valueOrThrow }.invitations
                }
                val urls = runCatching {
                    semaphore.withPermit { manager.invoke { getShareUrls(shareId) }.valueOrThrow }.shareUrls
                }
                val readEverything =
                    members.isSuccess && invitations.isSuccess && urls.isSuccess
                val nothingOnIt = members.getOrNull().isNullOrEmpty() &&
                    invitations.getOrNull().isNullOrEmpty() &&
                    urls.getOrNull().isNullOrEmpty()
                // Only a share this call created is ours to withdraw. One that was already carrying
                // the album's sharing before the mint is never rolled back, whatever the probes say.
                if (!isFreshShare) {
                    Log.d(TAG, "mintShareUrlOnShare: keeping pre-existing share $shareId")
                } else if (!readEverything) {
                    Log.w(TAG, "mintShareUrlOnShare: keeping share $shareId — could not read its members")
                } else if (nothingOnIt) {
                    Log.d(TAG, "mintShareUrlOnShare: rolling back orphan share $shareId (no members/invites/urls)")
                    semaphore.withPermit { manager.invoke { deleteShare(shareId) }.valueOrThrow }
                } else {
                    Log.d(TAG, "mintShareUrlOnShare: keeping share $shareId — it carries members, invitations or urls")
                }
            }.onFailure { rb ->
                Log.w(TAG, "mintShareUrlOnShare: orphan cleanup attempt failed: ${rb.message}", rb)
            }
            Log.d(TAG, "mintShareUrlOnShare: cleanup pass complete (isFreshShare=$isFreshShare)")
            throw e
        }
        // A freshly minted URL is a random-password link (Flags=2): the password must ride in
        // the #fragment or the recipient gets prompted. pkg.urlPassword is the SRP plaintext.
        val baseUrl = urlResp.shareUrl?.publicUrl
            ?: "https://drive.proton.me/urls/${urlResp.shareUrl?.token}"
        return "$baseUrl#${pkg.urlPassword}"
    }

    /**
     * Reassembles the full openable public link for an existing/refetched share-URL item. The
     * generated half of the link password rides in the #fragment, which the bare PublicUrl omits,
     * so the stored password is decrypted with the user's address key; a custom password never
     * goes into the URL (see [PublicLinkRules.fragmentOf]). Decrypt-only.
     */
    private suspend fun fullPublicLink(userId: UserId, dto: eu.akoos.photos.data.api.dto.ShareUrlDto): String =
        describePublicLink(userId, dto).url

    private suspend fun describePublicLink(
        userId: UserId,
        dto: eu.akoos.photos.data.api.dto.ShareUrlDto,
    ): PhotoPublicLink {
        val baseUrl = dto.publicUrl ?: "https://drive.proton.me/urls/${dto.token}"
        val flags = dto.flags ?: 0L
        val describe = { password: String? ->
            val fragment = password?.let { PublicLinkRules.fragmentOf(flags, it) }
            PhotoPublicLink(
                url = if (fragment.isNullOrEmpty()) baseUrl else "$baseUrl#$fragment",
                hasCustomPassword = PublicLinkRules.hasCustomPassword(flags),
                expiresAt = PublicLinkRules.fromServerSeconds(dto.expirationTime),
                role = LinkRole.fromPermissions(dto.permissions),
                canUpdate = password != null && PublicLinkRules.generatedPartOf(flags, password) != null,
            )
        }
        val encryptedPassword = dto.encryptedUrlPassword
        if (flags == 0L || encryptedPassword.isNullOrBlank()) return describe(null)
        val password = runCatching {
            cryptoHelper.decryptUrlPassword(userId, encryptedPassword)
        }.getOrElse { e ->
            // Password from another address we cannot open: fall back to the bare URL.
            // The share token is a capability secret, so it stays out of the log line.
            Log.w(TAG, "describePublicLink: URL password decrypt failed, returning bare URL: ${e.message}")
            return describe(null)
        }
        return describe(password)
    }

    /**
     * Creates (or reuses) a Drive share on a single photo link and mints (or reuses) a public
     * share-URL on top of it. Like [createAlbumShareLink], plus a reuse guard: if the photo
     * already has a share with a public URL, return that instead of minting a duplicate.
     * Only share metadata is created — the photo's content blocks and revision are untouched.
     */
    suspend fun createPhotoShareLink(userId: UserId, photoLinkId: String): String = withContext(Dispatchers.IO) {
        Log.d(TAG, "createPhotoShareLink: ENTER photoLinkId=$photoLinkId")
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)
        Log.d(TAG, "createPhotoShareLink: prepared volumeId=$volumeId signingEmail=${signingKey.email}")

        // Step 1 — find or create the photo's share. On reuse we need the share session key
        // (PKESK plaintext) so the mint step can re-encrypt it under the salted URL password.
        val photoLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(photoLinkId))[photoLinkId]
            ?: error("Photo $photoLinkId not found while creating share link")
        val existingShareId: String? = photoLinkDetails.sharing?.shareId
        val (photoShareId, shareSessionKey) = if (existingShareId != null) {
            // Reuse guard, before any crypto: if the share already has a public URL, hand it back.
            val existingUrl = runCatching {
                semaphore.withPermit {
                    manager.invoke { getShareUrls(existingShareId) }.valueOrThrow
                }.shareUrls
            }.getOrDefault(emptyList())
                .firstOrNull()
            if (existingUrl != null) {
                val reused = fullPublicLink(userId, existingUrl)
                Log.d(TAG, "createPhotoShareLink: reusing existing share $existingShareId + url=$reused")
                return@withContext reused
            }
            // v1 bootstrap endpoint — v2 404s on newly created shares. Recover the passphrase
            // session key to mint the URL.
            val bootstrap = semaphore.withPermit {
                manager.invoke { getShareBootstrap(existingShareId) }.valueOrThrow
            }
            val passphraseArmored = bootstrap.passphrase
                ?: error("Existing share $existingShareId has no Passphrase — cannot mint a URL")
            Log.d(TAG, "createPhotoShareLink: reusing existing share $existingShareId (no url yet — will mint)")
            existingShareId to cryptoHelper.decryptSharePassphraseSessionKey(userId, passphraseArmored)
        } else {
            Log.d(TAG, "createPhotoShareLink: no existing share — creating one")
            // buildAlbumShareMaterial is link-agnostic: the parent is always the Photos root key.
            val generated = buildAlbumShareMaterial(userId, photoLinkId, photoLinkDetails, signingKey)
            val resp = semaphore.withPermit {
                manager.invoke {
                    createVolumeShare(
                        volumeId,
                        CreateShareRequest(
                            // STANDARD (2): sub-share exposing one link. PHOTO (4) is the root
                            // Photos volume share and is rejected for individual link shares.
                            type = 2,
                            addressId = signingKey.addressId,
                            name = SHARE_DISPLAY_NAME,
                            rootLinkId = photoLinkId,
                            shareKey = generated.shareKeyArmored,
                            sharePassphrase = generated.sharePassphraseArmored,
                            sharePassphraseSignature = generated.sharePassphraseSignature,
                            passphraseKeyPacket = generated.passphraseKeyPacketBase64,
                            nameKeyPacket = generated.nameKeyPacketBase64,
                        ),
                    )
                }.valueOrThrow
            }
            Log.d(TAG, "createPhotoShareLink: share created shareId=${resp.share.shareId} — will roll back if URL minting fails")
            resp.share.shareId to generated.passphraseSessionKey
        }
        val isFreshShare = existingShareId == null

        // Step 2 — mint the public URL on the share (shared SRP-bundle path + orphan rollback).
        val finalUrl = mintShareUrlOnShare(userId, manager, photoShareId, shareSessionKey, signingKey, isFreshShare)
        Log.d(TAG, "createPhotoShareLink: SUCCESS url=$finalUrl")
        finalUrl
    }

    /**
     * Returns the existing public share-URL for a single photo, or null if the photo isn't
     * shared by link (no share, or a share with no URL). Read-only — no share or URL is
     * created here.
     */
    suspend fun getPhotoPublicLink(userId: UserId, photoLinkId: String): PhotoPublicLink? = withContext(Dispatchers.IO) {
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val photoLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(photoLinkId))[photoLinkId]
            ?: return@withContext null
        val shareId = photoLinkDetails.sharing?.shareId ?: return@withContext null
        val urls = runCatching {
            semaphore.withPermit {
                manager.invoke { getShareUrls(shareId) }.valueOrThrow
            }.shareUrls
        }.getOrDefault(emptyList())
        val first = urls.firstOrNull() ?: return@withContext null
        describePublicLink(userId, first)
    }

    /**
     * Stops sharing a single photo by link: deletes every public URL on the share, then the
     * share itself when nobody else is on it. Each step is wrapped independently; "already gone" is treated as success.
     * Only share metadata is removed — the photo's content blocks and revision are untouched.
     */
    suspend fun revokePhotoShareLink(userId: UserId, photoLinkId: String): Unit = withContext(Dispatchers.IO) {
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val photoLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(photoLinkId))[photoLinkId]
        val shareId = photoLinkDetails?.sharing?.shareId
        Log.w(TAG, "revokePhotoShareLink: photo=$photoLinkId resolvedShareId=$shareId")
        if (shareId == null) {
            Log.w(TAG, "revokePhotoShareLink: photo $photoLinkId has no share — nothing to revoke (stale link details?)")
            return@withContext
        }

        // 1. Delete every URL on the share, tolerating "already gone".
        val urls = runCatching {
            semaphore.withPermit {
                manager.invoke { getShareUrls(shareId) }.valueOrThrow
            }.shareUrls
        }.getOrDefault(emptyList())
        Log.w(TAG, "revokePhotoShareLink: shareId=$shareId urlCount=${urls.size}")
        for (url in urls) {
            val urlId = url.shareUrlId ?: continue
            runCatching {
                semaphore.withPermit {
                    manager.invoke { deleteShareUrl(shareId, urlId) }.valueOrThrow
                }
                Log.w(TAG, "revokePhotoShareLink: deleted url $urlId on share $shareId")
            }.onFailure { e ->
                Log.w(TAG, "revokePhotoShareLink: deleteShareUrl failed shareId=$shareId urlId=$urlId msg=${e.message}", e)
            }
        }

        // 2. Delete the share only when nobody else is on it: a photo shared with people (the
        // desktop invites to a photo) keeps them when its link is switched off. A share whose
        // people could not be read is kept too.
        val members = runCatching {
            semaphore.withPermit { manager.invoke { getShareMembers(shareId) }.valueOrThrow }.members
        }
        val invitations = runCatching {
            semaphore.withPermit { manager.invoke { listShareInvitations(shareId) }.valueOrThrow }.invitations
        }
        val externalInvitations = runCatching {
            semaphore.withPermit { manager.invoke { listExternalInvitations(shareId) }.valueOrThrow }.externalInvitations
        }
        val nobodyElse = members.getOrNull()?.isEmpty() == true &&
            invitations.getOrNull()?.isEmpty() == true &&
            externalInvitations.getOrNull()?.isEmpty() == true
        if (!nobodyElse) {
            Log.w(TAG, "revokePhotoShareLink: keeping share $shareId, it has people on it or they could not be read")
            return@withContext
        }
        runCatching {
            semaphore.withPermit {
                manager.invoke { deleteShare(shareId) }.valueOrThrow
            }
            Log.w(TAG, "revokePhotoShareLink: deleted share $shareId for photo $photoLinkId")
        }.onFailure { e ->
            Log.w(TAG, "revokePhotoShareLink: deleteShare failed shareId=$shareId msg=${e.message}", e)
        }
    }

    /** Sets ([password] non-blank) or clears the custom password on a photo's public link. */
    suspend fun setPhotoLinkPassword(userId: UserId, photoLinkId: String, password: String?): PhotoPublicLink =
        updatePhotoLink(userId, photoLinkId, PhotoLinkChange.Password(password?.takeIf { it.isNotBlank() }))

    /** Sets ([expiresAt] in epoch ms) or clears (null) the expiry of a photo's public link. */
    suspend fun setPhotoLinkExpiration(userId: UserId, photoLinkId: String, expiresAt: Long?): PhotoPublicLink =
        updatePhotoLink(userId, photoLinkId, PhotoLinkChange.Expiration(expiresAt))

    private sealed interface PhotoLinkChange {
        data class Password(val custom: String?) : PhotoLinkChange
        data class Expiration(val expiresAt: Long?) : PhotoLinkChange
    }

    /**
     * Changes one setting of a photo's public link. The PUT rewrites every setting at once (the
     * Drive SDK's `updateURLAccess` payload), so the others are read off the link and sent back.
     * The generated half of the password is kept, so the URL stays the same; a legacy link
     * (no 12-character generated part) gets a new one, and with it a new URL. Only share
     * metadata is touched.
     */
    private suspend fun updatePhotoLink(
        userId: UserId,
        photoLinkId: String,
        change: PhotoLinkChange,
    ): PhotoPublicLink = withContext(Dispatchers.IO) {
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)

        val photoLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(photoLinkId))[photoLinkId]
            ?: error("Photo $photoLinkId not found while updating its public link")
        val shareId = photoLinkDetails.sharing?.shareId
            ?: error("Photo $photoLinkId has no share; create a public link first")
        val shareUrl = runCatching {
            semaphore.withPermit { manager.invoke { getShareUrls(shareId) }.valueOrThrow }.shareUrls
        }.getOrDefault(emptyList()).firstOrNull()
            ?: error("Share $shareId has no public URL; create a public link first")
        val shareUrlId = shareUrl.shareUrlId
            ?: error("Share URL on share $shareId is missing its ShareURLID")

        val bootstrap = semaphore.withPermit {
            manager.invoke { getShareBootstrap(shareId) }.valueOrThrow
        }
        val passphraseArmored = bootstrap.passphrase
            ?: error("Share $shareId has no Passphrase — cannot rebuild the URL password")
        val shareSessionKey = cryptoHelper.decryptSharePassphraseSessionKey(userId, passphraseArmored)

        val oldFlags = shareUrl.flags ?: 0L
        val oldPassword = shareUrl.encryptedUrlPassword?.takeIf { it.isNotBlank() }
            ?.let { cryptoHelper.decryptUrlPassword(userId, it) }
            .orEmpty()
        // A legacy link is replaced rather than changed, as the Drive SDK does: it gets a new
        // generated password, so a new URL, and keeps none of its old settings.
        val kept = PublicLinkRules.generatedPartOf(oldFlags, oldPassword)
        val generated = kept ?: cryptoHelper.generateRandomUrlPassword()
        val custom = when (change) {
            is PhotoLinkChange.Password -> change.custom
            is PhotoLinkChange.Expiration -> if (kept != null) PublicLinkRules.customPartOf(oldFlags, oldPassword) else null
        }
        val expiresAt = when (change) {
            is PhotoLinkChange.Expiration -> change.expiresAt
            is PhotoLinkChange.Password -> if (kept != null) PublicLinkRules.fromServerSeconds(shareUrl.expirationTime) else null
        }
        val permissions = LinkRole.fromPermissions(shareUrl.permissions).permissions

        val sessionId = sessionProvider.getSessionId(userId)
        val modulus = authRepository.randomModulus(sessionId)
        val pkg = cryptoHelper.buildShareUrlCryptoPackageFromPassword(
            addressPublicKeyArmored = signingKey.publicKeyArmored,
            shareSessionKey = shareSessionKey,
            modulus = modulus.modulus,
            modulusId = modulus.modulusId,
            password = generated + custom.orEmpty(),
            flags = PublicLinkRules.flagsFor(custom),
        )

        val resp = semaphore.withPermit {
            manager.invoke {
                updateShareUrl(
                    shareId,
                    shareUrlId,
                    UpdateShareUrlRequest(
                        flags = pkg.flags,
                        permissions = permissions,
                        expirationTime = PublicLinkRules.toServerSeconds(expiresAt),
                        maxAccesses = 0L,
                        sharePassphraseKeyPacket = pkg.sharePassphraseKeyPacketBase64,
                        encryptedUrlPassword = pkg.encryptedUrlPassword,
                        urlPasswordSalt = pkg.urlPasswordSalt,
                        sharePasswordSalt = pkg.sharePasswordSalt,
                        srpVerifier = pkg.srpVerifier,
                        srpModulusId = pkg.srpModulusId,
                    ),
                )
            }.valueOrThrow
        }
        val baseUrl = resp.shareUrl?.publicUrl
            ?: shareUrl.publicUrl
            ?: "https://drive.proton.me/urls/${resp.shareUrl?.token ?: shareUrl.token}"
        PhotoPublicLink(
            url = "$baseUrl#$generated",
            hasCustomPassword = custom != null,
            expiresAt = expiresAt,
            role = LinkRole.fromPermissions(permissions),
        )
    }

    /**
     * Deletes every public URL on a share without touching its member shares, so members and
     * invitations keep working. Looks up the URLs via [getShareUrls] since callers usually
     * only hold the parent shareId.
     */
    suspend fun revokeShareUrlOnly(userId: UserId, shareId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val urls = semaphore.withPermit {
            manager.invoke { getShareUrls(shareId) }.valueOrThrow
        }.shareUrls
        if (urls.isEmpty()) return@withContext
        for (url in urls) {
            val urlId = url.shareUrlId ?: continue
            try {
                semaphore.withPermit {
                    manager.invoke { deleteShareUrl(shareId, urlId) }.valueOrThrow
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.e(TAG, "revokeShareUrlOnly failed: shareId=$shareId urlId=$urlId msg=${e.message}", e)
                throw e
            }
        }
    }

    /** Changes a member's permission bitmap on an album share. Drive accepts only 4 (viewer)
     *  and 6 (editor); other bitmaps are rejected server-side. */
    suspend fun changeMemberPermission(
        userId: UserId,
        shareId: String,
        memberId: String,
        permissions: Int,
    ): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        try {
            semaphore.withPermit {
                manager.invoke {
                    updateShareMember(
                        shareId,
                        memberId,
                        UpdateShareMemberRequest(permissions = permissions.toLong()),
                    )
                }.valueOrThrow
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "changeMemberPermission failed: shareId=$shareId memberId=$memberId perms=$permissions msg=${e.message}", e)
            throw e
        }
    }

    /** Permission swap for a pending (not-yet-accepted) invitation — permissions-only, no
     *  key-packet rework. */
    suspend fun changeInvitationPermission(
        userId: UserId,
        shareId: String,
        invitationId: String,
        permissions: Int,
    ): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        try {
            semaphore.withPermit {
                manager.invoke {
                    updateShareInvitation(
                        shareId,
                        invitationId,
                        UpdateShareMemberRequest(permissions = permissions.toLong()),
                    )
                }.valueOrThrow
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "changeInvitationPermission failed: shareId=$shareId invitationId=$invitationId perms=$permissions msg=${e.message}", e)
            throw e
        }
    }

    /**
     * Invites a Proton account by email to an album. Reuses the album's existing
     * `sharing.shareId` when present, else POSTs `drive/volumes/{volumeId}/shares` — the only
     * endpoint the backend accepts (the legacy `drive/v2/shares/.../share` returns "Path not found").
     *
     * Returns the share the invitation lands on, so the caller can manage it (members, permissions,
     * revoking) without a second lookup to discover an id this call already resolved.
     *
     * [permissions] is the Drive bitmap the invitation is created with (4 = viewer, 6 = editor); it
     * travels on the invitation body, so the role the invitee accepts into is the one that was picked.
     */
    suspend fun inviteToAlbum(
        userId: UserId,
        albumLinkId: String,
        email: String,
        permissions: Int,
    ): String = withContext(Dispatchers.IO) {
        val volumeId = shareService.getVolumeId(userId)
        val manager = apiProvider.get<DriveApiService>(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)

        val albumLinkDetails = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, listOf(albumLinkId))[albumLinkId]
            ?: error("Album $albumLinkId not found while inviting to share")
        val existingShareId: String? = albumLinkDetails.sharing?.shareId

        // All Photos crypto must sign with the address that bootstrapped the volume, not
        // today's primary (which differs after an alias promotion). A mismatch surfaces on the
        // recipient as "Item cannot be decrypted" — they verify against the volume-owner address.
        var inviterSigningKey: eu.akoos.photos.data.crypto.AddressSigningKey = signingKey
        val volumeMainShareIdEarly = shareService.shareId()
        if (volumeMainShareIdEarly != null) {
            runCatching {
                val volumeMainBootstrap = semaphore.withPermit {
                    manager.invoke { getShareBootstrap(volumeMainShareIdEarly) }.valueOrThrow
                }
                val volumeOwnerAddressId = volumeMainBootstrap.addressId
                if (volumeOwnerAddressId != null && volumeOwnerAddressId != inviterSigningKey.addressId) {
                    Log.d(TAG, "inviteToAlbum: Photos volume owner address ($volumeOwnerAddressId) differs from current primary (${inviterSigningKey.addressId}) — switching inviter key BEFORE share work")
                    inviterSigningKey = cryptoHelper.getAddressSigningKeyById(userId, volumeOwnerAddressId)
                } else {
                    Log.d(TAG, "inviteToAlbum: Photos volume owner address matches current primary ${inviterSigningKey.addressId}")
                }
            }.onFailure { ex ->
                Log.w(TAG, "inviteToAlbum: could not read Photos main-share bootstrap — falling back to primary ${inviterSigningKey.email}: ${ex.message}")
            }
        } else {
            Log.w(TAG, "inviteToAlbum: photos main shareId not cached — using current primary ${inviterSigningKey.email}")
        }

        // shareSessionKey encrypts the share's passphrase message; it gets re-encrypted to the
        // invitee's public key in the invitation.
        // A share created with the wrong owner address (earlier-build bug) makes the backend
        // reject every invitation with code 2008 "inviter address is not the one used in the
        // context share." Detect the mismatch, delete the stale share, recreate consistent
        // with the volume owner (deleting an un-decryptable share is safe).
        val staleShareId: String? = if (existingShareId != null) {
            val staleBootstrap = runCatching {
                semaphore.withPermit {
                    manager.invoke { getShareBootstrap(existingShareId) }.valueOrThrow
                }
            }.getOrNull()
            val staleAddressId = staleBootstrap?.addressId
            if (staleAddressId != null && staleAddressId != inviterSigningKey.addressId) {
                Log.w(TAG, "inviteToAlbum: existing share $existingShareId is owned by $staleAddressId (≠ volume owner ${inviterSigningKey.addressId}) — deleting stale share and recreating")
                existingShareId
            } else null
        } else null
        if (staleShareId != null) {
            runCatching {
                semaphore.withPermit {
                    manager.invoke { deleteShare(staleShareId) }.valueOrThrow
                }
                Log.d(TAG, "inviteToAlbum: deleted stale share $staleShareId — fresh share will be created with volume owner")
            }.onFailure { ex ->
                Log.w(TAG, "inviteToAlbum: stale share $staleShareId delete failed: ${ex.message} — continuing with existing share path; invitation will likely fail")
            }
        }
        val effectiveExistingShareId = if (staleShareId != null) null else existingShareId
        val (albumShareId, shareSessionKey) = if (effectiveExistingShareId != null) {
            // v1 bootstrap endpoint — v2 404s on newly created album shares (type 4).
            val bootstrap = semaphore.withPermit {
                manager.invoke { getShareBootstrap(effectiveExistingShareId) }.valueOrThrow
            }
            val passphraseArmored = bootstrap.passphrase
                ?: error("Existing share $effectiveExistingShareId has no Passphrase")
            effectiveExistingShareId to cryptoHelper.decryptSharePassphraseSessionKey(userId, passphraseArmored)
        } else {
            // Build share material via the public-link path, signed with the VOLUME-OWNER's key
            // (not the current primary): the share key's address-PKESK must target the volume
            // owner or the recipient can't verify the chain. A self-encrypted/wrong-shape body
            // gets rejected with code 2001 "outdated version of the app".
            val generated = buildAlbumShareMaterial(userId, albumLinkId, albumLinkDetails, inviterSigningKey)
            // Per-field length trace — the backend's "latest version" rejection is opaque on the
            // wire, so log the measurable inputs to pinpoint which field changed between releases.
            Log.d(TAG, "inviteToAlbum: createVolumeShare PREP" +
                " volumeId=$volumeId" +
                " albumLinkId=$albumLinkId" +
                " addressId=${inviterSigningKey.addressId}" +
                " shareKeyLen=${generated.shareKeyArmored.length}" +
                " sharePassphraseLen=${generated.sharePassphraseArmored.length}" +
                " sharePassphraseSigLen=${generated.sharePassphraseSignature.length}" +
                " passphraseKeyPacketLen=${generated.passphraseKeyPacketBase64.length}" +
                " nameKeyPacketLen=${generated.nameKeyPacketBase64.length}")
            val createResp = try {
                semaphore.withPermit {
                    manager.invoke {
                        createVolumeShare(
                            volumeId,
                            CreateShareRequest(
                                // STANDARD (2): sub-share exposing one link. PHOTO (4) is the
                                // root Photos volume share, rejected for individual album shares.
                                type = 2,
                                addressId = inviterSigningKey.addressId,
                                name = SHARE_DISPLAY_NAME,
                                rootLinkId = albumLinkId,
                                shareKey = generated.shareKeyArmored,
                                sharePassphrase = generated.sharePassphraseArmored,
                                sharePassphraseSignature = generated.sharePassphraseSignature,
                                passphraseKeyPacket = generated.passphraseKeyPacketBase64,
                                nameKeyPacket = generated.nameKeyPacketBase64,
                            ),
                        )
                    }.valueOrThrow
                }
            } catch (t: Throwable) {
                if (t is kotlinx.coroutines.CancellationException) throw t
                // Surface every cause-chain layer — the rejection could be a SemVer parse
                // failure, a missing field, or a crypto-shape mismatch.
                Log.e(TAG, "inviteToAlbum: createVolumeShare FAILED" +
                    " volumeId=$volumeId" +
                    " albumLinkId=$albumLinkId" +
                    " type=${t.javaClass.name}" +
                    " message=${t.message}" +
                    " cause=${t.cause?.let { "${it.javaClass.name}: ${it.message}" } ?: "null"}", t)
                throw t
            }
            Log.d(TAG, "inviteToAlbum: created share ${createResp.share.shareId} for album $albumLinkId (inviterAddressId=${inviterSigningKey.addressId})")
            createResp.share.shareId to generated.passphraseSessionKey
        }

        // PublicAddressInfo groups keys into address / catchAll / unverified buckets; the
        // address bucket is the direct match for the email.
        val publicAddressInfo = runCatching {
            publicAddressRepository.getPublicAddressInfo(userId, email)
        }.getOrElse { e ->
            // A known unknown-recipient shape means the address has no Proton account: that is the
            // signal to send an external invitation (#54), not an error. Anything else is transient
            // and surfaces the raw cause without blaming the user.
            val raw = e.message.orEmpty()
            val isNotProton = raw.contains("does not exist", ignoreCase = true) ||
                raw.contains("invalid recipient", ignoreCase = true) ||
                raw.contains("no such user", ignoreCase = true) ||
                raw.contains("Email address is not allowed", ignoreCase = true) ||
                raw.contains("Address does not exist", ignoreCase = true)
            // The keys lookup occasionally returns HTML (404 page, login redirect, captcha),
            // surfacing as a JSON parse error — treat as transient, not a bad recipient.
            val isHtmlResponse = raw.contains("Unexpected JSON token", ignoreCase = true) ||
                raw.contains("Expected start of the object", ignoreCase = true) ||
                raw.contains("<html", ignoreCase = true) ||
                raw.contains("but had '<'", ignoreCase = true)
            if (isNotProton) {
                // #54: the recipient has no Proton address, so there is no published key to seal the
                // share session key to. Fall back to an EXTERNAL invitation. The inviter SIGNS (but
                // does not encrypt) the invitee-email|session-key binding with the share OWNER's key,
                // and the server emails the recipient a prompt to open the album with a new account.
                val externalSignature = cryptoHelper.signExternalInvitation(
                    inviteeEmail   = email,
                    sessionKey     = shareSessionKey,
                    signerKeyBytes = inviterSigningKey.unlockedKeyBytes,
                )
                val externalRequest = CreateExternalInvitationRequest(
                    externalInvitation = ExternalInvitationBodyDto(
                        inviterAddressId            = inviterSigningKey.addressId,
                        inviteeEmail                = email,
                        permissions                 = permissions,
                        externalInvitationSignature = externalSignature,
                    ),
                    // The album name lives encrypted on the link; decrypting it only to title the
                    // notification email is not worth a round-trip, so send no EmailDetails.
                    emailDetails = null,
                )
                try {
                    semaphore.withPermit {
                        manager.invoke { inviteExternalToShare(albumShareId, externalRequest) }.valueOrThrow
                    }
                } catch (ex: Exception) {
                    if (ex is kotlinx.coroutines.CancellationException) throw ex
                    Log.e(TAG, "inviteToAlbum: external invitation failed: shareId=$albumShareId msg=${ex.message}", ex)
                    throw ex
                }
                Log.d(TAG, "inviteToAlbum: sent external invitation on share $albumShareId (non-Proton recipient)")
                return@withContext albumShareId
            }
            // Genuine failures still surface; a bad-recipient message never swallows a real error.
            val friendly = when {
                isHtmlResponse -> "Couldn't reach the directory for $email — try again in a moment or double-check the address"
                else -> "Could not invite $email: ${raw.take(140)}"
            }
            throw IllegalArgumentException(friendly)
        }
        // Pick an encryption-capable key for the invitee, preferring primary then any
        // canEncrypt key, address bucket before unverified. Without the canEncrypt filter
        // gopenpgp can pick an obsolete/emailNoEncrypt key and bail with "SessionKey cannot
        // be encrypted".
        val candidateKey =
            publicAddressInfo.address.keys
                .firstOrNull { it.publicKey.isPrimary && it.canEncrypt() }
                ?: publicAddressInfo.address.keys
                    .firstOrNull { it.canEncrypt() }
                ?: publicAddressInfo.unverified?.keys
                    ?.firstOrNull { it.publicKey.isPrimary && it.canEncrypt() }
                ?: publicAddressInfo.unverified?.keys
                    ?.firstOrNull { it.canEncrypt() }
        Log.d(TAG, "inviteToAlbum: recipient=$email addressKeys=${publicAddressInfo.address.keys.size} " +
            "unverifiedKeys=${publicAddressInfo.unverified?.keys?.size ?: 0} " +
            "chosen=${if (candidateKey == null) "none" else "primary=${candidateKey.publicKey.isPrimary} canEncrypt=${candidateKey.canEncrypt()} flags=${candidateKey.flags}"} " +
            "sessionKeySize=${shareSessionKey.key.size}")
        val inviteePublicKeyArmored = candidateKey?.publicKey?.key
            ?: throw IllegalArgumentException("Couldn't send the invite to this address. Please check it and try again.")

        // PKESK-encrypt the share-passphrase session key to the invitee, detached-signed with
        // the SHARE OWNER's keys (not primary) — the backend matches InviterAddressID against
        // the share's owner address.
        val (keyPacket, keyPacketSignature) = cryptoHelper.encryptAndSignSessionKeyForInvitee(
            sessionKey              = shareSessionKey,
            inviteePublicKeyArmored = inviteePublicKeyArmored,
            signerKeyBytes          = inviterSigningKey.unlockedKeyBytes,
        )

        // POST the invitation carrying the caller's chosen bitmap: 4 = viewer, 6 = viewer+editor.
        try {
            semaphore.withPermit {
                manager.invoke {
                    inviteToShare(
                        albumShareId,
                        CreateInvitationRequest(
                            invitation = InvitationBodyDto(
                                inviterEmail       = inviterSigningKey.email,
                                inviteeEmail       = email,
                                permissions        = permissions,
                                keyPacket          = keyPacket,
                                keyPacketSignature = keyPacketSignature,
                            ),
                        ),
                    )
                }.valueOrThrow
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "inviteToAlbum failed: shareId=$albumShareId msg=${e.message}", e)
            throw e
        }
        albumShareId
    }

    suspend fun deleteShare(userId: UserId, shareId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        try {
            semaphore.withPermit {
                manager.invoke { deleteShare(shareId) }.valueOrThrow
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "deleteShare failed: shareId=$shareId msg=${e.message}", e)
            throw e
        }
    }

    /**
     * Recipient-side "Leave album" — removes the user's own membership from a shared-with-me
     * album so it disappears from their library. Owner's copy and other members stay intact.
     */
    suspend fun leaveSharedAlbum(userId: UserId, shareId: String, albumLinkId: String): Unit = withContext(Dispatchers.IO) {
        // The SDK names the album by its volume, which the cached shared row carries; without one the
        // app's own path, which works from the share, does the leave.
        val albumVolumeId = runCatching { cloudAlbumDao.getByLinkId(albumLinkId)?.volumeId }.getOrNull()
        val leftViaSdk = sdkRouting.run(
            eu.akoos.photos.data.sdk.SdkRoute.SHARED,
            viaSdk = {
                sdkSharedOps.leave(userId, albumVolumeId ?: error("no volume"), albumLinkId)
                true
            },
            on = albumVolumeId != null,
        ) { false }
        if (leftViaSdk) {
            Log.d(TAG, "leaveSharedAlbum: left album=$albumLinkId through the SDK")
            albumCacheCleanup.dropCachedAlbum(userId, albumLinkId)
            return@withContext
        }
        val manager = apiProvider.get<DriveApiService>(userId)

        // 1. Resolve our own memberId from the share bootstrap's Memberships array (scoped to
        //    the caller). The v2 members listing is admin-only — a plain member gets 403 there,
        //    which is the error recipients saw when leaving.
        val ownAddressIds = runCatching {
            userAddressRepository.getAddresses(userId).map { it.addressId.id }.toSet()
        }.getOrDefault(emptySet())
        val bootstrapMember = runCatching {
            val bootstrap = semaphore.withPermit {
                manager.invoke { getShareBootstrap(shareId) }.valueOrThrow
            }
            // Memberships are caller-scoped; the addressId filter only matters for
            // multi-address invitations returning multiple rows.
            bootstrap.memberships.firstOrNull { it.addressId in ownAddressIds }
                ?: bootstrap.memberships.firstOrNull()
        }.getOrNull()

        // 2. Owner-side fallback (owners can list members; their own membership isn't in a
        //    member-share bootstrap).
        val ownMemberId = bootstrapMember?.memberId ?: run {
            val ownEmails = cryptoHelper.getOwnEmailAddresses(userId).toSet()
            val membersResp = runCatching {
                semaphore.withPermit {
                    manager.invoke { getShareMembers(shareId) }.valueOrThrow
                }
            }.getOrNull()
            membersResp?.members
                ?.filter { m ->
                    val inviter = m.inviterEmail?.takeIf { it.isNotBlank() }?.lowercase()
                    inviter == null || inviter !in ownEmails
                }
                ?.firstOrNull { m ->
                    listOfNotNull(
                        m.email?.takeIf { it.isNotBlank() }?.lowercase(),
                        m.inviteeEmail?.takeIf { it.isNotBlank() }?.lowercase(),
                    ).any { it in ownEmails }
                }
                ?.memberId
        }

        if (ownMemberId == null) {
            // No resolvable membership — server leave is a no-op, but still wipe local cache so
            // the album disappears instead of lingering as an orphan until the next refresh.
            Log.w(TAG, "leaveSharedAlbum: own membership not found on shareId=$shareId — local-cache wipe only")
            albumCacheCleanup.dropCachedAlbum(userId, albumLinkId)
            return@withContext
        }

        // 3. Delete the membership.
        try {
            semaphore.withPermit {
                manager.invoke {
                    removeShareMember(shareId, ownMemberId)
                }.valueOrThrow
            }
            Log.d(TAG, "leaveSharedAlbum: left shareId=$shareId memberId=$ownMemberId")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "leaveSharedAlbum failed: shareId=$shareId memberId=$ownMemberId msg=${e.message}", e)
            throw e
        }

        // 4. Local cache cleanup so the grid updates immediately. The album's photo rows go with it:
        //    a guest's copy exists only to back this album, and the timeline relies on the very
        //    membership rows being dropped here to keep those photos out.
        albumCacheCleanup.dropCachedAlbum(userId, albumLinkId)
    }

    /**
     * Lists albums other users have shared with this user. Primary path is
     * `drive/photos/albums/shared-with-me`, the only endpoint that reliably returns
     * Photos-album member-shares (`drive/v2/sharedwithme` excludes album-type shares). The v2
     * feed is used as a backup, merged + de-duplicated by linkId.
     *
     * The cached shared rows follow the answer through [refreshSharedAlbumCache]: a complete listing,
     * empty included, drops the albums it no longer returned; a partial one drops nothing; one that read
     * no feed throws and leaves the cache as it was.
     */
    suspend fun loadSharedWithMeAlbums(userId: UserId): List<Album> = withContext(Dispatchers.IO) {
        refreshSharedAlbumCache(
            cloudAlbumDao,
            listingStartedMs = System.currentTimeMillis(),
            dropAlbum = { linkId -> albumCacheCleanup.dropCachedAlbum(userId, linkId) },
        ) {
            sdkRouting.run(
                eu.akoos.photos.data.sdk.SdkRoute.SHARED,
                viaSdk = { SharedAlbumListing.Complete(listSharedWithMeViaSdk(userId)) },
            ) { listSharedWithMeOwnPath(userId) }
        }
    }

    /** The shared-with-me list through the SDK, named and pictured the way the app's own listing does it. */
    private suspend fun listSharedWithMeViaSdk(userId: UserId): List<Album> {
        val cachedSharedNames: Map<String, String> = runCatching {
            cloudAlbumDao.getSharedWithMe().associate { it.linkId to it.name }
        }.getOrDefault(emptyMap())
        return sdkSharedOps.listSharedAlbums(userId).map { shared ->
            Album(
                linkId = shared.linkId,
                name = resolveSharedAlbumName(shared.name, cachedSharedNames[shared.linkId], shared.linkId),
                photoCount = shared.photoCount,
                coverLinkId = shared.coverLinkId,
                lastActivityTimeMs = shared.lastActivityTimeMs,
                coverThumbnailUrl = resolveOfflineCoverUrl(shared.coverLinkId, shared.linkId),
                sharingShareId = shared.shareId,
                sharedByEmail = shared.sharedByEmail,
                volumeId = shared.volumeId,
                permissions = shared.permissions,
            )
        }.also { Log.d(TAG, "loadSharedWithMeAlbums: ${it.size} album(s) through the SDK") }
    }

    /** The app's own shared-with-me listing: the Photos album feed, then the v2 shared-with-me feed as a backup. */
    private suspend fun listSharedWithMeOwnPath(userId: UserId): SharedAlbumListing {
        val manager = apiProvider.get<DriveApiService>(userId)
        val result = mutableListOf<Album>()
        val seenLinkIds = mutableSetOf<String>()
        // Each step that loses albums the server listed is recorded, so a prune never runs on a
        // listing that only looks complete.
        val failures = mutableListOf<SharedListingFailure>()
        var feedsAnswered = 0
        // Resolved once for the whole walk: every share bootstrap below carries the caller's own
        // membership rows, and the address is what identifies which row is ours when an invitation
        // went to more than one of the user's addresses.
        val ownAddressIds = runCatching {
            userAddressRepository.getAddresses(userId).map { it.addressId.id }.toSet()
        }.getOrDefault(emptySet())
        // Read once for the whole walk, projected to linkId -> name so no entity is held across it:
        // the name a shared album is already listed under, and this device's own record that the
        // entry IS an album. Both answers are what [resolveSharedAlbumName] and
        // [resolveBackupFeedAlbumName] fall back on when a name will not decrypt.
        val cachedSharedNames: Map<String, String> = runCatching {
            cloudAlbumDao.getSharedWithMe().associate { it.linkId to it.name }
        }.getOrDefault(emptyMap())

        // Primary: Photos-specific endpoint — the official client's path for album shares.
        val albumStubs = mutableListOf<AlbumDto>()
        var anchorId: String? = null
        var photosEndpointPages = 0
        try {
            do {
                val response = semaphore.withPermit {
                    manager.invoke { getSharedWithMeAlbums(anchorId) }.valueOrThrow
                }
                photosEndpointPages++
                Log.d(TAG, "loadSharedWithMeAlbums: photos endpoint page=$photosEndpointPages albums=${response.albums.size} more=${response.more} anchor=${response.anchorId}")
                albumStubs.addAll(response.albums)
                anchorId = nextAlbumPageAnchor(response.more, response.anchorId)
            } while (anchorId != null)
            feedsAnswered++
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // Don't fail the whole call if the Photos endpoint hiccups — let the v2 backup run.
            Log.w(TAG, "loadSharedWithMeAlbums: drive/photos/albums/shared-with-me failed: ${e.message}", e)
            failures += SharedListingFailure("photos feed", e)
        }
        Log.d(TAG, "loadSharedWithMeAlbums: photos endpoint total stubs=${albumStubs.size}")

        // Group by shareId — each album needs its shareId to decrypt its metadata.
        val byShare = albumStubs.groupBy { it.shareId }
        Log.d(TAG, "loadSharedWithMeAlbums: stubs grouped by shareId — groups=${byShare.size} nullShareIdGroup=${byShare[null]?.size ?: 0}")

        for ((shareId, stubs) in byShare) {
            if (shareId == null) {
                // No shareId — nothing to decrypt with, so the name this album already carries is
                // the best one available.
                for (stub in stubs) {
                    if (!seenLinkIds.add(stub.linkId)) continue
                    result.add(Album(
                        linkId = stub.linkId,
                        name = resolveSharedAlbumName(null, cachedSharedNames[stub.linkId], stub.linkId),
                        photoCount = stub.photoCount,
                        coverLinkId = stub.coverLinkId,
                        lastActivityTimeMs = stub.lastActivityTime?.let { it * 1000L },
                        coverThumbnailUrl = resolveOfflineCoverUrl(stub.coverLinkId, stub.linkId),
                    ))
                }
                continue
            }

            val stubLinkIds = stubs.mapTo(HashSet()) { it.linkId }
            try {
                // v1 bootstrap (`drive/shares/{id}`), not v2 — v2 404s for freshly created
                // album sub-shares while v1 resolves both.
                val shareDetails = semaphore.withPermit {
                    manager.invoke { getShareBootstrap(shareId) }.valueOrThrow
                }
                val shareKeyArmored = shareDetails.key
                val sharePassphraseArmored = shareDetails.passphrase
                if (shareKeyArmored == null || sharePassphraseArmored == null) {
                    Log.w(TAG, "loadSharedWithMeAlbums: share $shareId returned without Key/Passphrase — dropping ${stubs.size} stub(s). creator=${shareDetails.creator}")
                    failures += SharedListingFailure("share $shareId", IllegalStateException("share returned without its key"), stubLinkIds)
                    continue
                }

                val shareKeyBytes = try {
                    cryptoHelper.decryptExternalShareKey(userId, shareKeyArmored, sharePassphraseArmored)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "loadSharedWithMeAlbums: share key decrypt failed shareId=$shareId: ${e.message}", e)
                    failures += SharedListingFailure("share $shareId key", e, stubLinkIds)
                    continue
                }
                Log.d(TAG, "loadSharedWithMeAlbums: shareKey decrypted for shareId=$shareId, processing ${stubs.size} stub(s)")

                val fetchedLinks = mutableListOf<LinkCoreDto>()
                for (chunk in stubs.map { it.linkId }.chunked(BATCH_SIZE)) {
                    try {
                        semaphore.withPermit {
                            val resp = manager.invoke {
                                fetchLinkMetadata(shareId, BatchLinksRequest(chunk))
                            }.valueOrThrow
                            fetchedLinks.addAll(resp.links)
                        }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.w(TAG, "loadSharedWithMeAlbums: fetchLinkMetadata failed shareId=$shareId: ${e.message}", e)
                    }
                }

                val linkMap = fetchedLinks.associateBy { it.linkId }

                for (stub in stubs) {
                    if (!seenLinkIds.add(stub.linkId)) continue
                    val link = linkMap[stub.linkId]
                    var decryptedName: String? = null
                    if (link != null) {
                        val nodeKey = link.nodeKey
                        val nodePassphrase = link.nodePassphrase
                        val encName = link.name
                        if (nodeKey != null && nodePassphrase != null && encName != null) {
                            try {
                                // Album Name is encrypted to the PARENT (root link) key; the backend substitutes
                                // the PKESK to one the share holder can open. A null ParentLinkID marks the link
                                // as the share root — which every shared album is — so the substitution landed at
                                // the share key and trying it first saves a node-key unlock. Both keys stay in
                                // play either way: the substitution can also land at link level.
                                decryptedName = if (link.parentLinkId == null) {
                                    cryptoHelper.decryptLinkName(encName, shareKeyBytes)
                                        ?: cryptoHelper.decryptLinkName(
                                            encName,
                                            cryptoHelper.decryptNodeKey(nodeKey, nodePassphrase, shareKeyBytes),
                                        )
                                } else {
                                    cryptoHelper.decryptLinkName(
                                        encName,
                                        cryptoHelper.decryptNodeKey(nodeKey, nodePassphrase, shareKeyBytes),
                                    ) ?: cryptoHelper.decryptLinkName(encName, shareKeyBytes)
                                }
                            } catch (e: Exception) {
                                if (e is kotlinx.coroutines.CancellationException) throw e
                                Log.w(TAG, "loadSharedWithMeAlbums: name decrypt failed linkId=${stub.linkId}: ${e.message}")
                            }
                        }
                    }
                    result.add(Album(
                        linkId = stub.linkId,
                        name = resolveSharedAlbumName(decryptedName, cachedSharedNames[stub.linkId], stub.linkId),
                        photoCount = stub.photoCount,
                        coverLinkId = stub.coverLinkId,
                        lastActivityTimeMs = stub.lastActivityTime?.let { it * 1000L },
                        coverThumbnailUrl = resolveOfflineCoverUrl(stub.coverLinkId, stub.linkId),
                        sharingShareId = shareId,
                        sharedByEmail = shareDetails.creator,
                        volumeId = stub.volumeId,
                        permissions = ownPermissionsIn(shareDetails, ownAddressIds),
                    ))
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "loadSharedWithMeAlbums: failed for shareId=$shareId: ${e.message}", e)
                failures += SharedListingFailure("share $shareId", e, stubLinkIds)
            }
        }

        val resultsAfterPhotosEndpoint = result.size
        Log.d(TAG, "loadSharedWithMeAlbums: after photos endpoint decryption — albums=$resultsAfterPhotosEndpoint")

        // Backup: drive/v2/sharedwithme — catches album shares the Photos endpoint missed
        // (e.g. backend race after accept). Merged with primary results.
        val sharedLinks = mutableListOf<SharedWithMeLinkDto>()
        var swmAnchor: String? = null
        var v2EndpointPages = 0
        var v2RawTotal = 0
        try {
            do {
                val resp = semaphore.withPermit {
                    manager.invoke { getSharedWithMe(swmAnchor) }.valueOrThrow
                }
                v2EndpointPages++
                v2RawTotal += resp.links.size
                val typeHistogram = resp.links.groupingBy { it.shareTargetType }.eachCount()
                Log.d(TAG, "loadSharedWithMeAlbums: v2 page=$v2EndpointPages total=${resp.links.size} types=$typeHistogram more=${resp.more}")
                // ShareTargetType: 1=File 2=Folder 3=Album 4=Photo. Cross-account sharing rewrites
                // a Photos album to type 2 (Folder), so a type-3-only filter loses albums shared
                // from outside this app. Accept 2 and 3 and let the downstream decrypt decide:
                // unlockable NodePassphrase+Name = a real album, otherwise dropped.
                val acceptedTargetTypes = setOf(2, 3)
                sharedLinks.addAll(
                    resp.links.filter {
                        it.shareTargetType in acceptedTargetTypes && it.linkId !in seenLinkIds
                    },
                )
                swmAnchor = nextAlbumPageAnchor(resp.more, resp.anchorId)
            } while (swmAnchor != null)
            feedsAnswered++
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "loadSharedWithMeAlbums: drive/v2/sharedwithme backup failed: ${e.message}", e)
            failures += SharedListingFailure("shared-with-me feed", e)
        }
        Log.d(TAG, "loadSharedWithMeAlbums: v2 backup raw=$v2RawTotal filteredAlbumOnly=${sharedLinks.size}")

        for (link in sharedLinks) {
            if (!seenLinkIds.add(link.linkId)) continue
            try {
                // v1 bootstrap — album sub-shares 404 on v2 (see above).
                val shareDetails = semaphore.withPermit {
                    manager.invoke { getShareBootstrap(link.shareId) }.valueOrThrow
                }
                val shareKeyArmored = shareDetails.key
                val sharePassphraseArmored = shareDetails.passphrase
                if (shareKeyArmored == null || sharePassphraseArmored == null) {
                    failures += SharedListingFailure("share ${link.shareId}", IllegalStateException("share returned without its key"), setOf(link.linkId))
                    continue
                }
                val shareKeyBytes = try {
                    cryptoHelper.decryptExternalShareKey(userId, shareKeyArmored, sharePassphraseArmored)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "loadSharedWithMeAlbums: v2 share key decrypt failed: ${e.message}")
                    failures += SharedListingFailure("share ${link.shareId} key", e, setOf(link.linkId))
                    continue
                }
                val linkDetails = try {
                    semaphore.withPermit {
                        manager.invoke { getFullLinkDetails(link.shareId, link.linkId) }.valueOrThrow
                    }.link
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "loadSharedWithMeAlbums: v2 link fetch failed: ${e.message}")
                    failures += SharedListingFailure("link ${link.linkId}", e, setOf(link.linkId))
                    null
                }
                var decryptedName: String? = null
                if (linkDetails != null) {
                    val nodeKey = linkDetails.nodeKey
                    val nodePassphrase = linkDetails.nodePassphrase
                    val encName = linkDetails.name
                    if (nodeKey != null && nodePassphrase != null && encName != null) {
                        try {
                            val nodeKeyBytes = cryptoHelper.decryptNodeKey(nodeKey, nodePassphrase, shareKeyBytes)
                            decryptedName = cryptoHelper.decryptLinkName(encName, nodeKeyBytes)
                            Log.d(TAG, "loadSharedWithMeAlbums: linkId=${link.linkId.take(12)} decrypt OK name='${(decryptedName ?: "").take(40)}'")
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "loadSharedWithMeAlbums: v2 name decrypt failed for ${link.linkId.take(12)}: ${e.message}")
                        }
                    }
                }
                // A name that won't decrypt is how a regular folder share is recognised here, so it
                // still drops the entry — unless a shared-album row is already cached for this
                // linkId, which is this device's own record that the entry IS an album whose name
                // merely failed today.
                val name = resolveBackupFeedAlbumName(decryptedName, cachedSharedNames[link.linkId])
                if (name == null) {
                    Log.d(TAG, "loadSharedWithMeAlbums: dropping ${link.linkId.take(12)} — decrypt failed or non-album share")
                    continue
                }
                result.add(Album(
                    linkId = link.linkId,
                    name = name,
                    photoCount = 0,
                    coverLinkId = null,
                    lastActivityTimeMs = null,
                    sharingShareId = link.shareId,
                    sharedByEmail = shareDetails.creator,
                    volumeId = link.volumeId,
                    permissions = ownPermissionsIn(shareDetails, ownAddressIds),
                ))
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "loadSharedWithMeAlbums: v2 failed for ${link.linkId}: ${e.message}")
                failures += SharedListingFailure("link ${link.linkId}", e, setOf(link.linkId))
            }
        }

        Log.d(TAG, "loadSharedWithMeAlbums: DONE: photosStubs=${albumStubs.size} afterPhotosDecrypt=$resultsAfterPhotosEndpoint v2AlbumRaw=${sharedLinks.size} finalTotal=${result.size} failures=${failures.size}")
        return sharedAlbumListingOf(result, feedsAnswered, failures)
    }

    /**
     * Albums this process has already run a cover fetch to an answer for. A cover that never resolves
     * — a link the share will not hand over, a photo carrying no thumbnail — would otherwise be
     * re-fetched on every open of the tab, against the owner's limits, for the same nothing. An album
     * whose fetch was cancelled reached no answer and stays out, so the next pass picks it up. A
     * process restart is the reset.
     */
    private val coverPrefetchAttempted = ConcurrentHashMap.newKeySet<String>()

    /**
     * Fetches the cover thumbnail of the shared-with-me albums that have none cached yet.
     *
     * The shared listing carries no CDN thumbnail URL, so an album someone else shared draws a blank
     * tile until it is opened and its photos decrypt. This walks the chain an album open walks — the
     * share bootstrap, the album key, the cover's link details through the share, and its thumbnail
     * URL through the OWNER's volume — for the cover link alone, then writes the decrypted JPEG where
     * [resolveOfflineCoverUrl] and the cached album read look for it.
     *
     * Deliberately modest, because every request lands on another user's volume and counts against
     * their limits: capped at [MAX_COVER_PREFETCH] albums, one album at a time, in the background CDN
     * band so it waits out the shared 429 cooldown instead of competing with what is on screen, and
     * skipped outright on a low battery. Covers only — an album's photos stay untouched until it is
     * opened. Belongs to the Shared tab; nothing periodic calls it.
     *
     * Best-effort per album: one failure leaves that tile blank and the rest still fill in.
     */
    suspend fun prefetchSharedAlbumCovers(userId: UserId, albums: List<Album>): Unit = withContext(Dispatchers.IO) {
        val targets = sharedCoverPrefetchTargets(albums, MAX_COVER_PREFETCH, coverPrefetchAttempted)
        if (targets.isEmpty()) return@withContext
        if (context.isBatteryLow()) {
            Log.d(TAG, "prefetchSharedAlbumCovers: battery low — skipping ${targets.size} album(s)")
            return@withContext
        }
        val thumbnailCacheDir = File(context.cacheDir, "thumbnails").also { it.mkdirs() }
        val fetched = mutableListOf<String>()
        for (album in targets) {
            val coverLinkId = album.coverLinkId
            val volumeId = album.volumeId
            if (coverLinkId == null || volumeId == null) {
                coverPrefetchAttempted.add(album.linkId)
                continue
            }
            // `run` so a missing piece answers for this album alone and still reaches the budget gate
            // below, which a bare `continue` would jump over.
            val outcome = try {
                run {
                    // The store answers from memory once any reader has resolved this album, so a
                    // second pass — or an album the user has since opened — pays no bootstrap.
                    val sharing = sharedAlbumKeyStore.contextFor(userId, album.linkId)
                        ?: return@run PrefetchOutcome.FAILED
                    // The recipient is not a member of the owner's volume, so only the share endpoint
                    // returns this link's key material and thumbnail ids.
                    val detail = linkDetailHelpers
                        .batchFetchLinkDetailsViaShare(userId, sharing.sharingShareId, listOf(coverLinkId))[coverLinkId]
                        ?: return@run PrefetchOutcome.FAILED
                    val nodeKeyArmored = detail.link.nodeKey ?: return@run PrefetchOutcome.FAILED
                    val nodePassphraseArmored = detail.link.nodePassphrase ?: return@run PrefetchOutcome.FAILED
                    val thumbnails = detail.link.fileProperties?.activeRevision?.thumbnails
                        ?: detail.photo?.activeRevision?.thumbnails
                    // Type 2 (HD) ahead of Type 1, the same preference the owned covers take.
                    val thumbnailId = thumbnails?.firstOrNull { it.type == 2 }?.thumbnailId
                        ?: thumbnails?.firstOrNull { it.type == 1 }?.thumbnailId
                        ?: thumbnails?.firstOrNull()?.thumbnailId
                        ?: return@run PrefetchOutcome.FAILED
                    // A thumbnail URL is minted on the volume the photo lives in, which here is the
                    // album owner's rather than this user's.
                    val info = linkDetailHelpers
                        .batchFetchThumbnailUrls(userId, volumeId, listOf(thumbnailId))[thumbnailId]
                        ?: return@run PrefetchOutcome.FAILED
                    // Inside an album a photo's passphrase is wrapped to the ALBUM key, and the share
                    // chain is what hands the recipient that key.
                    val nodeKeyBytes = cryptoHelper.decryptNodeKey(
                        nodeKeyArmored,
                        nodePassphraseArmored,
                        sharing.albumKeyBytes,
                    )
                    val contentKeyPacket = linkDetailHelpers
                        .batchFetchContentKeyPackets(userId, sharing.sharingShareId, listOf(coverLinkId))[coverLinkId]
                        ?: detail.photo?.contentKeyPacket
                        ?: detail.link.fileProperties?.contentKeyPacket
                    val sessionKey = contentKeyPacket?.let { cryptoHelper.decryptSessionKey(it, nodeKeyBytes) }
                    thumbnailHelpers.downloadAndDecryptBinary(
                        info = info,
                        nodeKeyBytes = nodeKeyBytes,
                        sessionKey = sessionKey,
                        linkId = coverLinkId,
                        cacheDir = thumbnailCacheDir,
                        background = true,
                    ) ?: return@run PrefetchOutcome.FAILED
                    fetched += coverLinkId
                    PrefetchOutcome.COMPLETED
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                Log.w(TAG, "prefetchSharedAlbumCovers: ${album.linkId} failed (${e.message}) — continuing")
                PrefetchOutcome.FAILED
            }
            if (burnsPrefetchBudget(outcome)) coverPrefetchAttempted.add(album.linkId)
        }
        if (fetched.isNotEmpty()) {
            // Only the eviction exemption bites here: the warming half of this call wants a
            // photo-listing row, and an album the user has never opened has none for its cover. The
            // exemption reads the cached file's own name, so the cover just written survives the next
            // trim of a full cache — which is the half that matters for a tile that took a foreign
            // volume's bandwidth to fill.
            thumbnailDecryptScheduler.pinCovers(userId, fetched)
            Log.d(TAG, "prefetchSharedAlbumCovers: cached ${fetched.size}/${targets.size} shared album cover(s)")
        }
    }

    /**
     * Lists individual photos shared by public link (the photo-link counterpart to shared
     * albums). Read-only — walks the "shared by me" feed, drops album linkIds (surfaced
     * separately), and keeps only linkIds present in the local photo-listing DB, which both
     * confirms they're library photos and supplies the already-decrypted name/thumbnail/MIME
     * for free. Public URLs are resolved lazily by the manage-link sheet, not here.
     */
    suspend fun loadSharedByMePhotos(userId: UserId): List<SharedPhoto> = withContext(Dispatchers.IO) {
        val volumeId = shareService.getVolumeId(userId)

        // 1. Walk the shared-by-me feed. Null when the app's own walk failed: no feed, no shared photos.
        val feedStarted = System.nanoTime()
        val sharedLinkIds = sdkRouting.run(
            eu.akoos.photos.data.sdk.SdkRoute.SHARED_BY_ME,
            viaSdk = { sdkSharedOps.sharedByMeLinkIds(userId, volumeId) },
        ) { walkSharedByMeFeed(userId, volumeId) } ?: return@withContext emptyList()
        val feedMs = (System.nanoTime() - feedStarted) / 1_000_000
        if (sharedLinkIds.isEmpty()) return@withContext emptyList()

        // 2. Exclude albums already represented in the shared-albums section.
        val sharedAlbumLinkIds = runCatching {
            albumService.loadAlbums(userId).filter { it.isShared }.map { it.linkId }.toSet()
        }.getOrDefault(emptySet())
        val candidateLinkIds = sharedLinkIds.distinct().filter { it !in sharedAlbumLinkIds }
        if (candidateLinkIds.isEmpty()) return@withContext emptyList()

        // 3. Keep only library photos (present in the stream listing) and build the item
        //    straight from the already-decrypted row.
        // Chunked: the shared-by-me feed is paginated to exhaustion above, so the candidate list grows
        // with how much the user has shared and can exceed the statement's host-variable cap.
        val rows = runCatching { candidateLinkIds.flatMapSqlChunks { photoListingDao.getByLinkIds(it) } }
            .getOrDefault(emptyList())
            .associateBy { it.linkId }
        val result = candidateLinkIds.mapNotNull { linkId ->
            val row = rows[linkId] ?: return@mapNotNull null
            runCatching {
                SharedPhoto(
                    linkId = linkId,
                    displayName = row.displayName,
                    isVideo = row.mimeType.startsWith("video/"),
                    thumbnailUrl = row.thumbnailUrl,
                )
            }.getOrNull()
        }
        Log.d(TAG, "loadSharedByMePhotos: feedLinks=${sharedLinkIds.size} feedMs=$feedMs candidates=${candidateLinkIds.size} photos=${result.size}")
        result
    }

    /** The app's own walk of the shared-by-me feed, to its last page; null when a page failed. */
    private suspend fun walkSharedByMeFeed(userId: UserId, volumeId: String): List<String>? {
        val manager = apiProvider.get<DriveApiService>(userId)
        val sharedLinkIds = mutableListOf<String>()
        var anchorId: String? = null
        var page = 0
        try {
            do {
                val resp = semaphore.withPermit {
                    manager.invoke { getSharedByMeListings(volumeId, anchorId) }.valueOrThrow
                }
                page++
                sharedLinkIds.addAll(resp.links.map { it.linkId })
                anchorId = if (resp.more) resp.anchorId else null
                Log.d(TAG, "loadSharedByMePhotos: feed page=$page links=${resp.links.size} more=${resp.more}")
            } while (anchorId != null)
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            // No feed → no shared photos; don't fail the caller (shared-albums section renders).
            Log.w(TAG, "loadSharedByMePhotos: shares feed failed: ${e.message}", e)
            return null
        }
        return sharedLinkIds
    }

    suspend fun loadShareInvitations(userId: UserId, shareId: String): List<ShareInvitation> = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val resp = semaphore.withPermit {
            manager.invoke { listShareInvitations(shareId) }.valueOrThrow
        }
        resp.invitations.map { ShareInvitation(it.invitationId, it.inviteeEmail, it.permissions) }
    }

    suspend fun revokeShareInvitation(userId: UserId, shareId: String, invitationId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        semaphore.withPermit {
            manager.invoke { revokeInvitation(shareId, invitationId) }.valueOrThrow
        }
        Log.d(TAG, "revokeShareInvitation: revoked $invitationId from share $shareId")
    }

    // #54: external (non-Proton) invitations sent when a recipient has no Proton address. Listed and
    // revoked alongside the internal invitations in the album's "Who has access" list.
    suspend fun listExternalInvitations(userId: UserId, shareId: String): List<ShareExternalInvitation> = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val resp = semaphore.withPermit {
            manager.invoke { listExternalInvitations(shareId) }.valueOrThrow
        }
        resp.externalInvitations.map {
            ShareExternalInvitation(it.externalInvitationId, it.inviteeEmail, it.permissions, it.state)
        }
    }

    suspend fun revokeExternalInvitation(userId: UserId, shareId: String, invitationId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        semaphore.withPermit {
            manager.invoke { revokeExternalInvitation(shareId, invitationId) }.valueOrThrow
        }
        Log.d(TAG, "revokeExternalInvitation: revoked $invitationId from share $shareId")
    }

    suspend fun loadShareMembers(userId: UserId, shareId: String): List<ShareMember> = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val resp = semaphore.withPermit {
            manager.invoke { getShareMembers(shareId) }.valueOrThrow
        }
        resp.members.map { dto ->
            val email = dto.email ?: dto.inviteeEmail ?: dto.memberId
            ShareMember(dto.memberId, email, dto.permissions)
        }
    }

    suspend fun removeShareMember(userId: UserId, shareId: String, memberId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        semaphore.withPermit {
            manager.invoke { removeShareMember(shareId, memberId) }.valueOrThrow
        }
        Log.d(TAG, "removeShareMember: removed $memberId from share $shareId")
    }

    suspend fun loadPendingInvitations(userId: UserId): List<PendingInvitation> = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val stubs = mutableListOf<GlobalInvitationDto>()
        var anchorId: String? = null
        var page = 0
        var rawTotal = 0
        do {
            val resp = semaphore.withPermit {
                manager.invoke { getPendingInvitations(anchorId) }.valueOrThrow
            }
            page++
            rawTotal += resp.invitations.size
            val typeHistogram = resp.invitations.groupingBy { it.shareTargetType }.eachCount()
            Log.d(TAG, "loadPendingInvitations: page=$page total=${resp.invitations.size} types=$typeHistogram more=${resp.more}")
            stubs.addAll(resp.invitations.filter { it.shareTargetType == 3 })
            anchorId = if (resp.more) resp.anchorId else null
        } while (anchorId != null)
        Log.d(TAG, "loadPendingInvitations: raw=$rawTotal filteredAlbumOnly=${stubs.size}")

        val result = stubs.mapNotNull { stub ->
            try {
                val detail = semaphore.withPermit {
                    manager.invoke { getInvitationDetail(stub.invitationId) }.valueOrThrow
                }.invitation
                PendingInvitation(
                    invitationId = stub.invitationId,
                    shareId = stub.shareId,
                    inviterEmail = detail.inviterEmail,
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "loadPendingInvitations: detail fetch failed for ${stub.invitationId}: ${e.message}", e)
                null
            }
        }
        Log.d(TAG, "loadPendingInvitations: DONE — raw=$rawTotal albumStubs=${stubs.size} withDetail=${result.size}")
        result
    }

    suspend fun declineInvitation(userId: UserId, invitationId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        semaphore.withPermit {
            manager.invoke { declineInvitation(invitationId) }.valueOrThrow
        }
        Log.d(TAG, "declineInvitation: declined $invitationId")
    }

    suspend fun acceptInvitation(userId: UserId, invitationId: String): Unit = withContext(Dispatchers.IO) {
        val manager = apiProvider.get<DriveApiService>(userId)
        val detail = semaphore.withPermit {
            manager.invoke { getInvitationDetail(invitationId) }.valueOrThrow.invitation
        }
        val keyPacket = detail.keyPacket
            ?: error("Invitation $invitationId has no KeyPacket")
        val sessionKeySignature = cryptoHelper.signInvitationKeyPacket(
            userId = userId,
            keyPacketBase64 = keyPacket,
            inviteeEmail = detail.inviteeEmail,
        )
        semaphore.withPermit {
            manager.invoke {
                acceptInvitation(
                    invitationId,
                    AcceptInvitationRequest(sessionKeySignature = sessionKeySignature),
                )
            }.valueOrThrow
        }
        Log.d(TAG, "acceptInvitation: accepted $invitationId")
        // Pull the shared-with-me list straight away so the freshly accepted album is cached and
        // the add-to-album picker can offer it. Without this the cache only fills the next time the
        // Shared tab loads, so the album stays missing from the picker until the app restarts.
        runCatching { loadSharedWithMeAlbums(userId) }
            .onFailure { e -> Log.w(TAG, "acceptInvitation: shared album refresh failed (${e.message})") }
    }

    /**
     * Builds the album-shaped share material the create-share endpoint expects. The album
     * link's passphrase + name are both encrypted under the root link key (Photos hierarchy),
     * so this pulls the parent key via [PhotosShareService.getRootLinkKeyBytes].
     */
    private suspend fun buildAlbumShareMaterial(
        userId: UserId,
        albumLinkId: String,
        albumLinkDetails: eu.akoos.photos.data.api.dto.BatchLinkDto,
        signingKey: eu.akoos.photos.data.crypto.AddressSigningKey,
    ): eu.akoos.photos.data.crypto.DriveCryptoHelper.GeneratedAlbumShare {
        val nodeKey = albumLinkDetails.link.nodeKey
            ?: error("Album $albumLinkId is missing NodeKey — cannot create share")
        val nodePassphrase = albumLinkDetails.link.nodePassphrase
            ?: error("Album $albumLinkId is missing NodePassphrase — cannot create share")
        val nameArmored = albumLinkDetails.link.name
            ?: error("Album $albumLinkId is missing Name — cannot create share")
        val parentKeyBytes = shareService.getRootLinkKeyBytes(userId)
            ?: error("Root link key unavailable — cannot create share for $albumLinkId")
        return cryptoHelper.generateShareForAlbum(
            albumNodeKeyArmored = nodeKey,
            albumNodePassphraseArmored = nodePassphrase,
            albumNameArmored = nameArmored,
            parentLinkKeyBytes = parentKeyBytes,
            addressPublicKeyArmored = signingKey.publicKeyArmored,
            signerKeyBytes = signingKey.unlockedKeyBytes,
        )
    }

    /**
     * Singleton-scoped state for the in-flight Save-to-library job, exposed as a StateFlow so
     * any VM opening the same album sees live copy progress across navigations. The coroutine
     * is rooted in the singleton [saveToLibraryScope] so backing out mid-copy doesn't lose
     * progress or leave a half-populated album on the server.
     */
    sealed interface SaveToLibraryState {
        data object Idle : SaveToLibraryState
        data class Running(
            val sourceAlbumLinkId: String,
            val copied: Int,
            val total: Int,
        ) : SaveToLibraryState
        data class Done(
            val sourceAlbumLinkId: String,
            val newAlbumLinkId: String,
            val copiedCount: Int,
            val failedCount: Int,
            val totalRequested: Int,
        ) : SaveToLibraryState
        data class Failed(
            val sourceAlbumLinkId: String,
            val reason: String?,
        ) : SaveToLibraryState
        /** User aborted mid-flight; carries the copied/total snapshot at cancellation. */
        data class Cancelled(
            val sourceAlbumLinkId: String,
            val copied: Int,
            val total: Int,
        ) : SaveToLibraryState
    }

    private val saveToLibraryScope = CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + Dispatchers.IO,
    )
    private val _saveToLibraryState = kotlinx.coroutines.flow.MutableStateFlow<SaveToLibraryState>(SaveToLibraryState.Idle)
    val saveToLibraryState: kotlinx.coroutines.flow.StateFlow<SaveToLibraryState> = _saveToLibraryState

    /** Handle on the in-flight job so [cancelSaveToLibrary] can abort one copy without
     *  cancelling the whole [saveToLibraryScope]. */
    private var saveToLibraryJob: Job? = null

    /**
     * Fire-and-forget launcher; ignored while a copy is already running. Callers observe
     * [saveToLibraryState] for progress + outcome rather than awaiting a return.
     */
    fun startSaveSharedAlbumToOwnLibrary(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
        sourceAlbumDecryptedName: String,
        sourceVolumeId: String,
    ) {
        val current = _saveToLibraryState.value
        if (current is SaveToLibraryState.Running) return
        _saveToLibraryState.value = SaveToLibraryState.Running(sourceAlbumLinkId, 0, 0)
        saveToLibraryJob = saveToLibraryScope.launch {
            try {
                val r = saveSharedAlbumToOwnLibrary(
                    userId = userId,
                    sharingShareId = sharingShareId,
                    sourceAlbumLinkId = sourceAlbumLinkId,
                    sourceAlbumDecryptedName = sourceAlbumDecryptedName,
                    sourceVolumeId = sourceVolumeId,
                    onProgress = { copied, total ->
                        _saveToLibraryState.value =
                            SaveToLibraryState.Running(sourceAlbumLinkId, copied, total)
                    },
                )
                _saveToLibraryState.value = SaveToLibraryState.Done(
                    sourceAlbumLinkId = sourceAlbumLinkId,
                    newAlbumLinkId = r.newAlbumLinkId,
                    copiedCount = r.copiedCount,
                    failedCount = r.failedCount,
                    totalRequested = r.totalRequested,
                )
            } catch (ce: CancellationException) {
                // Capture the last running snapshot for the UI. Partial copies already on the
                // server stay — rolling them back here would race the user re-tapping Save.
                val last = _saveToLibraryState.value
                val (copied, total) = if (last is SaveToLibraryState.Running)
                    last.copied to last.total else 0 to 0
                _saveToLibraryState.value = SaveToLibraryState.Cancelled(
                    sourceAlbumLinkId = sourceAlbumLinkId,
                    copied = copied,
                    total = total,
                )
                throw ce
            } catch (e: Exception) {
                _saveToLibraryState.value = SaveToLibraryState.Failed(
                    sourceAlbumLinkId = sourceAlbumLinkId,
                    reason = e.message,
                )
            } finally {
                saveToLibraryJob = null
            }
        }
    }

    /** Cancels an in-flight save-to-library job; safe to call when none is running. */
    fun cancelSaveToLibrary() {
        saveToLibraryJob?.cancel()
        saveToLibraryJob = null
    }

    /** Resets to Idle after the VM consumes a terminal Done/Failed/Cancelled state. */
    fun acknowledgeSaveToLibraryResult() {
        val current = _saveToLibraryState.value
        if (current is SaveToLibraryState.Done ||
            current is SaveToLibraryState.Failed ||
            current is SaveToLibraryState.Cancelled
        ) {
            _saveToLibraryState.value = SaveToLibraryState.Idle
        }
    }

    suspend fun saveSharedAlbumToOwnLibrary(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
        sourceAlbumDecryptedName: String,
        sourceVolumeId: String,
        onProgress: (copied: Int, total: Int) -> Unit = { _, _ -> },
    ): SaveSharedAlbumResult = withContext(Dispatchers.IO) {
        val prep = prepareOwnLibraryCopy(userId, sharingShareId, sourceAlbumLinkId)

        // === Phase 3: create the new owned album =================================
        val sanitizedName = sourceAlbumDecryptedName.ifBlank { "Saved album" }
        val newAlbum = albumService.createDriveAlbum(userId, sanitizedName)
        val newAlbumLinkId = newAlbum.linkId

        // === Phase 5: walk the shared album's children + copy each ===============
        val children = albumService.listAlbumChildren(userId, sourceVolumeId, sourceAlbumLinkId).children.map { it.linkId }

        val photoDetailMap = linkDetailHelpers
            .batchFetchLinkDetailsViaShare(userId, sharingShareId, children.distinct())

        var copied = 0
        val failures = mutableListOf<String>()
        val copiedLinkIds = mutableListOf<String>()

        // Skip photos this library already holds, so contributing to a shared album and then saving
        // that album does not bring your own photo back as a second copy.
        //
        // Matching is on contentHash, which works here because the copy paths carry the source's
        // hash over rather than recomputing one for the target. A photo this user contributed
        // therefore still carries their own hash and is recognised. A photo the sharer uploaded
        // themselves carries theirs and is copied even if the same image exists here, which is the
        // conservative direction: a missed skip costs a duplicate, a wrong skip loses a photo.
        val skippable = runCatching {
            val candidateHashes = children.distinct().mapNotNull { linkId ->
                val d = photoDetailMap[linkId]
                d?.photo?.contentHash ?: d?.link?.fileProperties?.activeRevision?.photo?.contentHash
            }
            if (candidateHashes.isEmpty()) emptySet() else candidateHashes
                .chunked(500)
                .flatMap { photoListingDao.findExistingContentHashes(userId.id, it) }
                .toSet()
        }.getOrElse { e ->
            // A failed lookup must not block the save; it only means nothing gets skipped.
            Log.w(TAG, "saveSharedAlbumToOwnLibrary: duplicate lookup failed (${e.message}), copying everything")
            emptySet()
        }

        val toCopy = children.distinct().filter { linkId ->
            val d = photoDetailMap[linkId]
            val hash = d?.photo?.contentHash ?: d?.link?.fileProperties?.activeRevision?.photo?.contentHash
            hash == null || hash !in skippable
        }
        val skippedCount = children.distinct().size - toCopy.size
        if (skippedCount > 0) {
            Log.d(TAG, "saveSharedAlbumToOwnLibrary: skipping $skippedCount photo(s) already in this library")
        }

        val totalToCopy = toCopy.size
        // Initial emission so the UI shows "0 of N" instead of a generic spinner once the
        // children list is in hand.
        onProgress(0, totalToCopy)
        for (photoLinkId in toCopy) {
            val detail = photoDetailMap[photoLinkId]
            val photoLink = detail?.link
            if (photoLink?.nodePassphrase == null || photoLink.name == null) {
                failures.add(photoLinkId)
                continue
            }
            try {
                val newLinkId = copyPhotoToOwnLibrary(userId, sourceVolumeId, photoLinkId, detail, prep)
                newLinkId?.let { copiedLinkIds.add(it) }
                copied++
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "saveSharedAlbumToOwnLibrary: copy failed linkId=$photoLinkId msg=${e.message}", e)
                failures.add(photoLinkId)
            }
            // Emit on every iteration so the counter walks forward instead of jumping 0 → N.
            onProgress(copied, totalToCopy)
        }

        // === Phase 6: attach the freshly-copied photos to the new album ==========
        // The copies landed in the library root; this step attaches them to the album
        // (otherwise it stays empty despite the photos being in the library).
        if (copiedLinkIds.isNotEmpty()) {
            try {
                albumService.addPhotosToAlbum(userId, newAlbumLinkId, copiedLinkIds)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "saveSharedAlbumToOwnLibrary: addPhotosToAlbum failed " +
                    "(${copiedLinkIds.size} copies landed in library but didn't reach album): ${e.message}", e)
            }
        }

        SaveSharedAlbumResult(
            newAlbumLinkId = newAlbumLinkId,
            copiedCount = copied,
            failedCount = failures.size,
            totalRequested = children.distinct().size,
        )
    }

    /** What a copy into this user's own library needs, worked out once for a source album. */
    private class OwnLibraryCopyContext(
        val ownVolumeId: String,
        val signingKey: eu.akoos.photos.data.crypto.AddressSigningKey,
        val sourceAlbumKeyBytes: ByteArray,
        val ownPhotosRootLinkId: String,
        val ownRootPublicKey: String,
        val ownRootHashKeyBytes: ByteArray,
    )

    /**
     * The keys a copy out of a shared album into this library works with: this user's own volume, signing key
     * and Photos root, and the shared album's key decrypted through its share. The copies land in the library
     * root, where a normal photo lives; an album only references them.
     */
    private suspend fun prepareOwnLibraryCopy(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
    ): OwnLibraryCopyContext {
        val manager = apiProvider.get<DriveApiService>(userId)

        // === Phase 1: pin down the caller's own photos infrastructure ============
        val ownVolumeId = shareService.getVolumeId(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)

        // === Phase 2: decrypt the source album's keys ============================
        val sharedShareBootstrap = semaphore.withPermit {
            manager.invoke { getShareBootstrap(sharingShareId) }.valueOrThrow
        }
        val sharedShareKeyBytes = cryptoHelper.decryptExternalShareKey(
            userId,
            sharedShareBootstrap.key ?: error("Shared share bootstrap missing Key"),
            sharedShareBootstrap.passphrase ?: error("Shared share bootstrap missing Passphrase"),
        )
        val sourceAlbumDetail = linkDetailHelpers
            .batchFetchLinkDetailsViaShare(userId, sharingShareId, listOf(sourceAlbumLinkId))[sourceAlbumLinkId]
            ?.link ?: error("Could not fetch source album link metadata")
        val sourceAlbumKeyBytes = cryptoHelper.decryptNodeKey(
            sourceAlbumDetail.nodeKey ?: error("Source album has no NodeKey"),
            sourceAlbumDetail.nodePassphrase ?: error("Source album has no NodePassphrase"),
            sharedShareKeyBytes,
        )

        // === Phase 4: gather the Photos library root keys =========================
        // Drive Photos albums are memberships, not folder children: photos live under the
        // Photos root and albums reference them by linkId. So the copy lands in the root (a
        // normal library photo) and a follow-up addPhotosToAlbum attaches it — copying into the
        // album folder directly would keep the photos off the timeline.
        val ownPhotosRootLinkId = shareService.photosRootLinkId()
            ?: error("Photos root linkId unavailable")
        val ownRootArmoredKey = shareService.rootLinkArmoredKey()
            ?: error("Photos root armored key unavailable")
        val ownRootHashKeyBytes = shareService.rootNodeHashKeyBytes()
            ?: error("Photos root NodeHashKey unavailable")
        val ownRootPublicKey = cryptoHelper.withCryptoLock {
            cryptoContext.pgpCrypto.getPublicKey(ownRootArmoredKey)
        }

        return OwnLibraryCopyContext(
            ownVolumeId = ownVolumeId,
            signingKey = signingKey,
            sourceAlbumKeyBytes = sourceAlbumKeyBytes,
            ownPhotosRootLinkId = ownPhotosRootLinkId,
            ownRootPublicKey = ownRootPublicKey,
            ownRootHashKeyBytes = ownRootHashKeyBytes,
        )
    }

    /**
     * Copies one photo of a shared album into this user's Photos root and returns the new link id (null when
     * the server gave none). Throws when the photo cannot be copied; the caller counts that as a failure.
     */
    private suspend fun copyPhotoToOwnLibrary(
        userId: UserId,
        sourceVolumeId: String,
        photoLinkId: String,
        detail: eu.akoos.photos.data.api.dto.BatchLinkDto?,
        ctx: OwnLibraryCopyContext,
    ): String? {
        val manager = apiProvider.get<DriveApiService>(userId)
        val photoLink = detail?.link
        if (photoLink?.nodePassphrase == null || photoLink.name == null) error("photo link is missing its keys")
        val sourceAlbumKeyBytes = ctx.sourceAlbumKeyBytes
        val signingKey = ctx.signingKey
        val ownRootPublicKey = ctx.ownRootPublicKey
        val ownRootHashKeyBytes = ctx.ownRootHashKeyBytes
        val ownVolumeId = ctx.ownVolumeId
        val ownPhotosRootLinkId = ctx.ownPhotosRootLinkId
        val newNodePass = cryptoHelper.reencryptNodePassphraseForCopy(
            sourceNodePassphraseArmored = photoLink.nodePassphrase,
            sourceParentKeyBytes = sourceAlbumKeyBytes,
            targetParentPublicKeyArmored = ownRootPublicKey,
            signerKeyBytes = signingKey.unlockedKeyBytes,
        )
        val newName = cryptoHelper.reencryptLinkNameForCopy(
            sourceNameArmored = photoLink.name,
            sourceParentKeyBytes = sourceAlbumKeyBytes,
            targetParentPublicKeyArmored = ownRootPublicKey,
            signerKeyBytes = signingKey.unlockedKeyBytes,
        )
        val plainName = String(newName.plainBytes, Charsets.UTF_8)
        val newNameHash = cryptoHelper.computeNameHash(plainName, ownRootHashKeyBytes)

        // Reuse the source's existing contentHash. The share endpoint nests the Photo
        // block under FileProperties.ActiveRevision (the BatchLink wrapper is null for
        // shared-with-me fetches), so walk that first and fall back to the wrapper.
        val sourceContentHash = photoLink.fileProperties?.activeRevision?.photo?.contentHash
            ?: detail.photo?.contentHash
        val photosBlock = sourceContentHash?.let {
            eu.akoos.photos.data.api.dto.CopyLinkRequest.PhotosCopyData(
                contentHash = it,
                relatedPhotos = emptyList(),
            )
        }
        if (photosBlock == null) {
            Log.w(TAG, "saveSharedAlbumToOwnLibrary: no contentHash for $photoLinkId — will skip Photos block")
        }

        // The backend accepts NodePassphraseSignature + SignatureEmail ONLY when the
        // source link is anonymous (blank signatureEmail, e.g. public-folder uploads);
        // setting them on an owner-signed photo is rejected with code 2001.
        // NameSignatureEmail is always our address (we re-signed the Name above).
        val sourceSignatureEmail = photoLink.signatureEmail.orEmpty()
        val sourceIsAnonymous = sourceSignatureEmail.isEmpty()
        val nameSignatureEmail = signingKey.email
        val signatureEmailToSend = if (sourceIsAnonymous) signingKey.email else null
        val nodePassphraseSigToSend = if (sourceIsAnonymous) newNodePass.armoredSignature else null

        val request = eu.akoos.photos.data.api.dto.CopyLinkRequest(
            name = newName.armoredName,
            hash = newNameHash,
            targetVolumeId = ownVolumeId,
            targetParentLinkId = ownPhotosRootLinkId,
            nodePassphrase = newNodePass.armoredPassphrase,
            nameSignatureEmail = nameSignatureEmail,
            nodePassphraseSignature = nodePassphraseSigToSend,
            signatureEmail = signatureEmailToSend,
            photos = photosBlock,
        )
        val resp = semaphore.withPermit {
            manager.invoke { copyLink(sourceVolumeId, photoLinkId, request) }.valueOrThrow
        }
        return resp.linkId
    }

    data class SaveSharedPhotosResult(val copiedCount: Int, val failedCount: Int, val skippedCount: Int)

    /**
     * Copies the chosen photos of a shared-with-me album into this user's own library, without making an album
     * of them. A photo this library already holds (same content hash) is skipped rather than copied twice.
     */
    suspend fun saveSharedPhotosToOwnLibrary(
        userId: UserId,
        sharingShareId: String,
        sourceAlbumLinkId: String,
        sourceVolumeId: String,
        photoLinkIds: List<String>,
    ): SaveSharedPhotosResult = withContext(Dispatchers.IO) {
        val ids = photoLinkIds.distinct()
        if (ids.isEmpty()) return@withContext SaveSharedPhotosResult(0, 0, 0)
        val started = System.nanoTime()
        val sdkOn = sdkRouting.isOn(eu.akoos.photos.data.sdk.SdkRoute.SAVE_TO_LIBRARY)
        // The keys the app's own copy needs: worked out first, as always, when that copy does every photo,
        // and only once a photo needs it when the SDK goes first. A failure there is kept, so the SDK path
        // asks once and counts every photo left for the app's own copy as failed.
        var prep: OwnLibraryCopyContext? =
            if (sdkOn) null else prepareOwnLibraryCopy(userId, sharingShareId, sourceAlbumLinkId)
        var prepFailure: Exception? = null
        val details = linkDetailHelpers.batchFetchLinkDetailsViaShare(userId, sharingShareId, ids)
        val contentHashOf = { linkId: String ->
            val d = details[linkId]
            d?.photo?.contentHash ?: d?.link?.fileProperties?.activeRevision?.photo?.contentHash
        }
        val held = sharedPhotosAlreadyHeld(ids, contentHashOf) { photoListingDao.findExistingContentHashes(userId.id, it) }
        val toCopy = ids.filter { it !in held }
        val counts = eu.akoos.photos.data.sdk.saveSharedPhotosRouted(
            linkIds = toCopy,
            sdkOn = sdkOn,
            viaSdk = { linkIds, onOutcome -> sdkSharedOps.saveToTimeline(userId, sourceVolumeId, linkIds, onOutcome) },
        ) { linkId ->
            try {
                prepFailure?.let { throw it }
                val copyContext = prep ?: try {
                    prepareOwnLibraryCopy(userId, sharingShareId, sourceAlbumLinkId).also { prep = it }
                } catch (e: Exception) {
                    if (e !is kotlinx.coroutines.CancellationException) prepFailure = e
                    throw e
                }
                copyPhotoToOwnLibrary(userId, sourceVolumeId, linkId, details[linkId], copyContext)
                true
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "saveSharedPhotosToOwnLibrary: copy failed linkId=$linkId msg=${e.message}", e)
                false
            }
        }
        val skipped = ids.size - toCopy.size + counts.alreadyThere
        Log.d(
            TAG,
            "saveSharedPhotosToOwnLibrary: copied=${counts.copied} failed=${counts.failed} skipped=$skipped " +
                "sdk=$sdkOn ms=${(System.nanoTime() - started) / 1_000_000}",
        )
        SaveSharedPhotosResult(counts.copied, counts.failed, skipped)
    }

    data class SaveSharedAlbumResult(
        val newAlbumLinkId: String,
        val copiedCount: Int,
        val failedCount: Int,
        val totalRequested: Int,
    )

    /**
     * Adds this user's own photos to an album someone else shared with them, for a member the
     * sharer granted edit rights to.
     *
     * This is a COPY, not the add-to-album call the owned path uses, and that is not a shortcut.
     * An album membership is a reference inside one volume, so it cannot point at a photo sitting
     * on a different volume; the contributor's photo lives on theirs and the album on the sharer's.
     * The official client splits on exactly this and copies whenever the two volumes differ. The
     * copy lands on the sharer's volume, so it counts against the album owner's storage.
     *
     * Direction aside, this is the same operation [saveSharedAlbumToOwnLibrary] performs the other
     * way round, and it re-uses that path's crypto: passphrase and name are rewrapped from the
     * photo's current parent (this user's Photos root) to the album's key, preserving the original
     * session key, because Drive rejects a fresh-session-key rewrap.
     *
     * Per-photo failures are collected rather than thrown, so one undecryptable or server-refused
     * photo cannot sink the rest of the batch.
     */
    suspend fun addPhotosToSharedAlbum(
        userId: UserId,
        album: Album,
        photoLinkIds: List<String>,
    ): eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult = withContext(Dispatchers.IO) {
        if (photoLinkIds.isEmpty()) {
            return@withContext eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult(emptyList(), emptyList())
        }
        val sharingShareId = album.sharingShareId
            ?: error("addPhotosToSharedAlbum: album ${album.linkId} has no share id")
        val targetVolumeId = album.volumeId
            ?: error("addPhotosToSharedAlbum: album ${album.linkId} has no volume id")
        require(album.canAddPhotos) {
            "addPhotosToSharedAlbum: no edit rights on album ${album.linkId}"
        }
        val ownVolumeId = shareService.getVolumeId(userId)
        // Photos the SDK already copied before it failed; the app's own copy takes the rest.
        val doneBySdk = LinkedHashSet<String>()
        sdkRouting.run(
            eu.akoos.photos.data.sdk.SdkRoute.SHARED,
            viaSdk = {
                val refused = sdkAlbumOps.addPhotosToForeignAlbum(
                    userId, targetVolumeId, album.linkId, ownVolumeId, photoLinkIds,
                ) { doneBySdk += it }
                eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult(
                    photoLinkIds.filter { it !in refused },
                    photoLinkIds.filter { it in refused },
                )
            },
        ) {
            val rest = photoLinkIds.filterNot { it in doneBySdk }
            if (rest.isEmpty()) {
                eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult(doneBySdk.toList(), emptyList())
            } else {
                val own = addPhotosToSharedAlbumOwnPath(userId, album, rest, sharingShareId, targetVolumeId, ownVolumeId)
                eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult(
                    doneBySdk.toList() + own.succeededLinkIds,
                    own.failedLinkIds,
                )
            }
        }
    }

    /** The app's own copy of this user's photos into an album another user shared. */
    private suspend fun addPhotosToSharedAlbumOwnPath(
        userId: UserId,
        album: Album,
        photoLinkIds: List<String>,
        sharingShareId: String,
        targetVolumeId: String,
        ownVolumeId: String,
    ): eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult {
        val manager = apiProvider.get<DriveApiService>(userId)
        val signingKey = cryptoHelper.getAddressSigningKey(userId)

        // The source side: these photos belong to this user, so their passphrases and names are
        // wrapped to this user's own Photos-root key and they live on this user's own volume.
        val rootLinkKeyBytes = shareService.getRootLinkKeyBytes(userId)
            ?: error("addPhotosToSharedAlbum: cannot load root link key")

        // The target side, reached through the share rather than the user's own volume. This is the
        // part the owned path cannot do: a foreign album is absent from that volume, so its link
        // has to be fetched via the share and its key unwrapped with the share key.
        val bootstrap = semaphore.withPermit {
            manager.invoke { getShareBootstrap(sharingShareId) }.valueOrThrow
        }
        val shareKeyBytes = cryptoHelper.decryptExternalShareKey(
            userId,
            bootstrap.key ?: error("addPhotosToSharedAlbum: share bootstrap missing Key"),
            bootstrap.passphrase ?: error("addPhotosToSharedAlbum: share bootstrap missing Passphrase"),
        )
        val albumDetail = linkDetailHelpers
            .batchFetchLinkDetailsViaShare(userId, sharingShareId, listOf(album.linkId))[album.linkId]
            ?: error("addPhotosToSharedAlbum: album link not found via share: ${album.linkId}")
        val albumLink = albumDetail.link
        val albumNodeKeyArmored = albumLink.nodeKey
            ?: error("addPhotosToSharedAlbum: album has no NodeKey")
        val albumKeyBytes = cryptoHelper.decryptNodeKey(
            albumNodeKeyArmored,
            albumLink.nodePassphrase ?: error("addPhotosToSharedAlbum: album has no NodePassphrase"),
            shareKeyBytes,
        )
        val albumPublicKeyArmored = cryptoHelper.withCryptoLock {
            cryptoContext.pgpCrypto.getPublicKey(albumNodeKeyArmored)
        }
        // The album's name-hash key, so the copied photo's Hash is computed in the album's
        // namespace rather than the contributor's; a hash from the wrong key is rejected.
        //
        // Read from three shapes because the two endpoints disagree on where it lives: the volume
        // batch endpoint returns Album and Folder as siblings of Link, while the share endpoint
        // nests AlbumProperties inside Link. A fetch through a share only ever fills the nested
        // one, which is what made the first attempt fail on a missing key.
        val albumNodeHashKeyEncrypted = albumDetail.album?.nodeHashKey
            ?: albumLink.albumProperties?.nodeHashKey
            ?: albumLink.folderProperties?.nodeHashKey
            ?: albumDetail.folder?.nodeHashKey
            ?: error("addPhotosToSharedAlbum: album has no NodeHashKey in any known shape")
        val albumNodeHashKeyBytes = cryptoHelper.withCryptoLock {
            cryptoContext.pgpCrypto.decryptData(albumNodeHashKeyEncrypted, albumKeyBytes)
        }

        val photoDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, ownVolumeId, photoLinkIds)
        val succeeded = mutableListOf<String>()
        val failed = mutableListOf<String>()

        for (photoLinkId in photoLinkIds) {
            val photoDto = photoDetailMap[photoLinkId]
            val photoLink = photoDto?.link
            if (photoLink?.nodePassphrase == null || photoLink.name == null) {
                Log.w(TAG, "addPhotosToSharedAlbum: missing crypto fields for $photoLinkId")
                failed += photoLinkId
                continue
            }
            try {
                val newNodePass = cryptoHelper.reencryptNodePassphraseForCopy(
                    sourceNodePassphraseArmored = photoLink.nodePassphrase,
                    sourceParentKeyBytes = rootLinkKeyBytes,
                    targetParentPublicKeyArmored = albumPublicKeyArmored,
                    signerKeyBytes = signingKey.unlockedKeyBytes,
                )
                val newName = cryptoHelper.reencryptLinkNameForCopy(
                    sourceNameArmored = photoLink.name,
                    sourceParentKeyBytes = rootLinkKeyBytes,
                    targetParentPublicKeyArmored = albumPublicKeyArmored,
                    signerKeyBytes = signingKey.unlockedKeyBytes,
                )
                val plainName = String(newName.plainBytes, Charsets.UTF_8)
                val newNameHash = cryptoHelper.computeNameHash(plainName, albumNodeHashKeyBytes)

                val contentHash = photoDto.photo?.contentHash
                    ?: photoLink.fileProperties?.activeRevision?.photo?.contentHash
                val photosBlock = contentHash?.let {
                    eu.akoos.photos.data.api.dto.CopyLinkRequest.PhotosCopyData(
                        contentHash = it,
                        relatedPhotos = emptyList(),
                    )
                }

                // Same rule as the save-to-library direction: the backend accepts
                // NodePassphraseSignature + SignatureEmail only when the source link is anonymous,
                // and rejects them with code 2001 on an owner-signed photo. Ours are owner-signed,
                // so both stay null unless the source really carries no signature.
                val sourceIsAnonymous = photoLink.signatureEmail.orEmpty().isEmpty()

                val request = eu.akoos.photos.data.api.dto.CopyLinkRequest(
                    name = newName.armoredName,
                    hash = newNameHash,
                    targetVolumeId = targetVolumeId,
                    targetParentLinkId = album.linkId,
                    nodePassphrase = newNodePass.armoredPassphrase,
                    nameSignatureEmail = signingKey.email,
                    nodePassphraseSignature = if (sourceIsAnonymous) newNodePass.armoredSignature else null,
                    signatureEmail = if (sourceIsAnonymous) signingKey.email else null,
                    photos = photosBlock,
                )
                semaphore.withPermit {
                    manager.invoke { copyLink(ownVolumeId, photoLinkId, request) }.valueOrThrow
                }
                succeeded += photoLinkId
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "addPhotosToSharedAlbum: copy failed linkId=$photoLinkId msg=${e.message}", e)
                failed += photoLinkId
            }
        }

        Log.d(TAG, "addPhotosToSharedAlbum: album=${album.linkId} ok=${succeeded.size} failed=${failed.size}")
        return eu.akoos.photos.domain.repository.DrivePhotoRepository.AddPhotosToAlbumResult(succeeded, failed)
    }

    private companion object {
        // Wire Name is just a label for the share record; the album's real name reaches the
        // server via [GeneratedAlbumShare.nameKeyPacketBase64].
        private const val SHARE_DISPLAY_NAME = "New Share"
    }
}

/**
 * The photos among [ids] this library already holds, so saving them from a shared album skips them rather
 * than copying them twice: the ones whose content hash ([contentHashOf], null when the listing carries none)
 * [findExistingHashes] finds in the library, asked 500 hashes at a time. A failed lookup holds none, so
 * everything is copied rather than nothing.
 */
internal suspend fun sharedPhotosAlreadyHeld(
    ids: List<String>,
    contentHashOf: (String) -> String?,
    findExistingHashes: suspend (List<String>) -> List<String>,
): Set<String> {
    val held = runCatching {
        val hashes = ids.mapNotNull(contentHashOf)
        if (hashes.isEmpty()) emptySet() else hashes
            .chunked(500)
            .flatMap { findExistingHashes(it) }
            .toSet()
    }.getOrElse { e ->
        Log.w(TAG, "saveSharedPhotosToOwnLibrary: duplicate lookup failed (${e.message}), copying everything")
        emptySet()
    }
    return ids.filterTo(HashSet()) { id -> contentHashOf(id)?.let { it in held } == true }
}

/**
 * This user's own permission bitmask on a share, read out of the bootstrap the recipient already
 * fetches. Drive returns 4 for a viewer and 6 for an editor.
 *
 * Memberships are caller-scoped, so any row belongs to this user; [ownAddressIds] only picks the
 * right one when an invitation reached several of the user's addresses, and the first row is the
 * fallback when the address set could not be resolved. Returns null when the share carries no
 * membership at all, which is what an owner's own share looks like, and null is read everywhere as
 * "not an editor" so an unknown grant never unlocks an add.
 *
 * Pure and side-effect-free so the row-picking can be pinned by a plain JVM test.
 */
internal fun ownPermissionsIn(
    bootstrap: eu.akoos.photos.data.api.dto.ShareBootstrapResponse,
    ownAddressIds: Set<String>,
): Long? {
    val membership = bootstrap.memberships.firstOrNull { it.addressId in ownAddressIds }
        ?: bootstrap.memberships.firstOrNull()
    return membership?.permissions
}

/**
 * The name a shared-with-me album from the Photos album endpoint is listed under.
 *
 * A fresh decrypt wins. When there isn't one, the name already cached for this album stands in:
 * that row holds the last name that did decrypt, and the listing's REPLACE upsert would otherwise
 * burn an eight-character [linkId] stub over a correct name that only a later successful decrypt
 * could restore. An owner's rename is enough to make the decrypt fail for a recipient, so a name
 * that fails once is not evidence the cached one is wrong (#88).
 *
 * The stub is the last resort, for an album this device has never managed to name. A blank decrypt
 * counts as a failure, not as a name, since name decryption reports failure that way too.
 *
 * Pure strings → no DI, no DB, no crypto.
 */
internal fun resolveSharedAlbumName(
    decryptedName: String?,
    cachedName: String?,
    linkId: String,
): String = decryptedName?.takeIf { it.isNotBlank() }
    ?: cachedName?.takeIf { it.isNotBlank() }
    ?: linkId.take(8)

/**
 * The same question for the v2 `sharedwithme` backup feed, which also carries ordinary folder
 * shares: null means the entry is not listed at all.
 *
 * That feed has no album flag to read, so a name that will not decrypt is what identifies a
 * non-album share, and dropping such an entry is the only thing keeping folder shares out of the
 * gallery. It therefore still drops — unless [cachedName] is present, which is this device's own
 * record that the entry IS an album it has listed before. Without that exception a rename by the
 * owner makes the album disappear from the recipient's Shared tab entirely (#88).
 *
 * Never falls back to a linkId stub: a stub carries no evidence either way, so it cannot answer
 * the question this feed is being asked.
 */
internal fun resolveBackupFeedAlbumName(
    decryptedName: String?,
    cachedName: String?,
): String? = decryptedName?.takeIf { it.isNotBlank() }
    ?: cachedName?.takeIf { it.isNotBlank() }
