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
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.util.Base64
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.proton.core.crypto.common.context.CryptoContext
import me.proton.core.domain.entity.UserId
import me.proton.core.network.data.ApiProvider
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.first
import eu.akoos.photos.data.api.DriveApiService
import eu.akoos.photos.data.label.PhotoLabelRepository
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.util.PhotoTagDetector
import eu.akoos.photos.util.UploadPhotoTags
import eu.akoos.photos.util.UserPhotoTags
import eu.akoos.photos.data.api.dto.BlockUploadInfoDto
import eu.akoos.photos.data.api.dto.CommitBlockDto
import eu.akoos.photos.data.api.dto.CommitRevisionRequest
import eu.akoos.photos.data.api.dto.CommitRevisionV2Request
import eu.akoos.photos.data.api.dto.CommitThumbnailDto
import eu.akoos.photos.data.api.dto.CreateFileRequest
import eu.akoos.photos.data.api.dto.PhotoMetaDto
import eu.akoos.photos.data.api.dto.ThumbnailUploadInfoDto
import eu.akoos.photos.data.api.dto.UploadBlockRequest
import eu.akoos.photos.data.api.dto.VerifierDto
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.db.dao.LocalTagDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.util.retryWithBackoff
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import me.proton.core.crypto.common.pgp.SessionKey
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "PhotoUploadSvc"

/**
 * Phase reported via `uploadFile`'s `onProgress` callback. Each phase emits its own 0 →
 * totalBytes curve with a guaranteed final 100% tick so the bar settles cleanly.
 */
enum class UploadPhase { Encrypting, Uploading }

/**
 * Source-derived metadata for the photo xAttr Camera/Location blocks, resolved BEFORE any strip
 * pass and already gated against the user's [eu.akoos.photos.util.MetadataStripConfig] so the
 * encrypted xAttr can never re-leak a field the file itself had erased. All fields are nullable —
 * a null block is simply omitted from the xAttr JSON.
 *
 *  - [latitude]/[longitude]: present only when GPS is NOT stripped.
 *  - [cameraOrientation]: raw EXIF orientation int (1..8), always present when known (never stripped).
 *  - [cameraCaptureTimeIso]: ISO_INSTANT capture time — the floored upload time when timestamps
 *    are stripped, else the real EXIF/MediaStore capture time.
 *  - [cameraDevice]: EXIF model, present only when camera info is NOT stripped.
 *  - [subjectCoordinates]: [Top,Left,Bottom,Right] from EXIF SubjectArea, present only when camera
 *    info is NOT stripped.
 *  - [displayWidth]/[displayHeight]: rotation-corrected dimensions for xAttr Media — already
 *    W/H-swapped when the EXIF orientation or video rotation is 90/270. Null falls back to the
 *    MediaStore values on [eu.akoos.photos.domain.entity.LocalMediaItem].
 *  - [durationMillis]: video length for xAttr Media, read from the source container. Null falls back
 *    to the [eu.akoos.photos.domain.entity.LocalMediaItem] duration.
 */
/** A photo the Drive SDK committed, with the grid thumbnail it was sent with. */
internal class SdkUploadedPhoto(val linkId: String, val revisionId: String, val thumbnailBytes: ByteArray?)

data class UploadXAttrMetadata(
    val latitude: Double? = null,
    val longitude: Double? = null,
    val cameraOrientation: Int? = null,
    val cameraCaptureTimeIso: String? = null,
    val cameraDevice: String? = null,
    val subjectCoordinates: IntArray? = null,
    val displayWidth: Int? = null,
    val displayHeight: Int? = null,
    val durationMillis: Long? = null,
    /** The link id of the photo this upload takes the place of, written as the replaces mark; null for any other upload. */
    val replacesLinkId: String? = null,
)

/**
 * Concurrent block encrypt+sign+spill slots. Three keeps the CPU busy on PGP/AES without
 * thrashing on context switches, and at ~9 MB heap per in-flight block stays well under the
 * largeHeap ceiling even on a 2 GB device.
 */
private const val ENCRYPT_PARALLELISM = 3

/** Throttle window for [PhotoUploadService.uploadFile]'s onProgress callback (per phase). */
private const val PROGRESS_THROTTLE_MS = 250L

/**
 * Least time between two resume-manifest writes during the encrypt loop. Each write re-encodes every
 * block so far, so writing it per block grows quadratically on a long video. A crash in the window
 * only costs re-encrypting the blocks finished since the last write.
 */
private const val MANIFEST_PERSIST_INTERVAL_MS = 2_000L

/** How long a cancelled upload waits for its draft delete before queuing it for the next pass. */
private const val ORPHAN_DELETE_ON_CANCEL_TIMEOUT_MS = 10_000L

/**
 * Drive thumbnail types + max edges, matching ConfigurationProvider.thumbnailDefault/thumbnailPhoto.
 * DEFAULT (type 1) is the 512px grid preview; PHOTO (type 2) is the 1920px viewer preview. Drive
 * assigns thumbnail blocks the negative manifest indices [THUMBNAIL_DEFAULT_INDEX]/[THUMBNAIL_PHOTO_INDEX].
 */
private const val THUMBNAIL_TYPE_DEFAULT = 1
private const val THUMBNAIL_TYPE_PHOTO = 2
internal const val THUMBNAIL_DEFAULT_MAX_PX = 512
private const val THUMBNAIL_PHOTO_MAX_PX = 1920
private const val THUMBNAIL_DEFAULT_INDEX = -5
private const val THUMBNAIL_PHOTO_INDEX = -4
// Thumbnail size budget, matching the official client: the DEFAULT (grid) thumbnail caps at 64 KiB,
// the PHOTO (viewer) thumbnail at 1 MiB. We step JPEG quality down until the encoded bytes fit.
internal const val THUMBNAIL_DEFAULT_MAX_BYTES = 64 * 1024
private const val THUMBNAIL_PHOTO_MAX_BYTES = 1024 * 1024

/** Compresses [bitmap] to JPEG, stepping quality down a ladder until the result fits [maxBytes]
 *  (or the floor quality is hit). Mirrors the official client's thumbnail size budget instead of
 *  a fixed quality, so grid thumbnails don't bloat the encrypted block and its later download. */
internal fun compressJpegToBudget(bitmap: Bitmap, maxBytes: Int): ByteArray {
    var bytes = ByteArray(0)
    for (q in intArrayOf(90, 80, 70, 60, 50, 40, 30, 20, 10)) {
        bytes = ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.JPEG, q, out); out.toByteArray()
        }
        if (bytes.size <= maxBytes) break
    }
    return bytes
}

/**
 * Per-call retry for upload-side metadata endpoints. 5 attempts × 1500 ms base / 15 s cap
 * covers the typical 5–10 s DNS / mobile-radio reattach window. `shouldRetry` matches both
 * exception class names and message substrings so an IOException wrapped inside a ProtonCore
 * ApiException still retries.
 */
private suspend fun <T> retryUploadCall(block: suspend (attempt: Int) -> T): T =
    eu.akoos.photos.util.retryWithBackoff(
        maxAttempts = 5,
        baseMs = 1500,
        maxBackoffMs = 15_000,
        // Keep the upload path's honoured Retry-After clamped to its own backoff ceiling (unchanged),
        // rather than the wider default used by the CDN download path.
        maxServerRetryAfterMs = 15_000,
        shouldRetry = { e ->
            // Class names first (locale-independent, survives translated vendor JVM messages);
            // substring fallback for wrapper paths where Throwable.cause is dropped.
            val chain = generateSequence<Throwable>(e) { it.cause }.take(4).toList()
            val classMatches = chain.any { t ->
                val n = t.javaClass.name
                n.contains("UnknownHost") || n.contains("SocketTimeout") ||
                    n.contains("SocketException") || n.contains("SSLException") ||
                    n.contains("InterruptedIOException") || n.contains("ConnectException")
            }
            if (classMatches) return@retryWithBackoff true
            val msgs = chain.mapNotNull { it.message }.joinToString(" ").lowercase()
            msgs.contains("unable to resolve") ||
                msgs.contains("host") ||
                msgs.contains("dns") ||
                msgs.contains("timeout") ||
                msgs.contains("connection") ||
                msgs.contains("network") ||
                msgs.contains("ssl") ||
                msgs.contains("tls") ||
                msgs.contains("read error") ||
                msgs.contains("broken pipe") ||
                msgs.contains("reset by peer") ||
                msgs.contains("socket closed")
        },
        block = block,
    )

/**
 * True when [e] is a transient network/IO failure worth resuming from — the signal to KEEP
 * the encrypted-blocks tempDir for the next attempt. Non-retryable failures (auth, quota,
 * malformed content) return false so the finally block wipes the cache. Mirrors
 * [retryUploadCall]'s `shouldRetry` so the two decisions stay aligned.
 */
internal fun isRetryableUploadFailure(e: Throwable): Boolean {
    // A file unlike the one its caller measured and hashed is hashed again by the caller, never resumed.
    if (generateSequence(e) { it.cause }.take(4).any { it is UploadSourceChangedException }) return false
    // Local encrypted bytes never become a photo, however often they are tried.
    if (generateSequence(e) { it.cause }.take(4).any { it is eu.akoos.photos.data.localcrypto.EncryptedBytesException }) return false
    // Ask the shared predicate first: it reads the HTTP status off the error itself, which is the
    // only place it appears. The substring pass below never saw a 429 or a 503 raised through the
    // API layer, so a rate-limited upload took the permanent-failure branch and threw away every
    // block it had already encrypted.
    if (eu.akoos.photos.util.isTransientApiError(e)) return true
    if (e is IOException) return true
    val msgs = generateSequence<Throwable>(e) { it.cause }
        .take(4)
        .mapNotNull { it.message }
        .joinToString(" ")
        .lowercase()
    if (msgs.contains("429") || msgs.contains("502") ||
        msgs.contains("503") || msgs.contains("504")) return true
    return msgs.contains("unable to resolve") ||
        msgs.contains("host") ||
        msgs.contains("dns") ||
        msgs.contains("timeout") ||
        msgs.contains("connection") ||
        msgs.contains("network") ||
        msgs.contains("ssl") ||
        msgs.contains("tls") ||
        msgs.contains("read error") ||
        msgs.contains("broken pipe") ||
        msgs.contains("reset by peer") ||
        msgs.contains("socket closed")
}

/**
 * Per-file streaming upload pipeline.
 *
 * Memory profile: each 4 MB block is encrypted, signed, hashed, verifier-token-computed,
 * then spilled to `cacheDir/upload_$fileId/block_$idx.enc`. Per-block metadata
 * (file ref, signature, hash, verifier, encrypted size) lives in heap as O(N × ~256 B).
 * The CDN upload loop reads each block off disk just before the PUT and deletes it
 * after success. try/finally wipes tempDir on every exit path.
 */
@Singleton
class PhotoUploadService @Inject constructor(
    private val apiProvider: ApiProvider,
    private val cryptoHelper: DriveCryptoHelper,
    private val cryptoContext: CryptoContext,
    private val photoListingDao: PhotoListingDao,
    private val localTagDao: LocalTagDao,
    private val thumbnailUrlStore: ThumbnailUrlStore,
    private val shareService: PhotosShareService,
    private val recentUploadsTracker: RecentUploadsTracker,
    // Injected lazily because CloudTrashService itself depends on this service: the favourite is
    // carried by its setCloudFavorite, and a direct reference would close the graph into a cycle.
    private val cloudTrashService: dagger.Lazy<CloudTrashService>,
    private val sdkRouting: eu.akoos.photos.data.sdk.SdkRouting,
    private val sdkPhotoUploadOps: eu.akoos.photos.data.sdk.SdkPhotoUploadOps,
    private val photoLabels: PhotoLabelRepository,
    @ApplicationContext private val context: Context,
) {
    private val semaphore get() = shareService.networkSemaphore

    // Per-file CDN/encrypt semaphores are allocated INSIDE uploadFile() (not as instance
    // fields) so a single big video can't hold all the slots and starve sibling photo uploads
    // running in parallel. The global cryptoLock in DriveCryptoHelper still serialises PGP work.

    /**
     * Encrypts and uploads [requestedItem] to the Photos volume. [sha1HexContentDigest] MUST be the
     * lowercase SHA-1 hex of the plaintext bytes (see [DrivePhotoRepository.uploadFile]).
     *
     * Exactly the bytes [uploadUri] holds go up: the length is measured here, whatever
     * [LocalMediaItem.sizeBytes] says, and the upload is refused before its commit
     * ([UploadSourceChangedException]) when the bytes read are not that length or do not hash to
     * [sha1HexContentDigest]. So the SHA-1 a caller records for a returned link is the SHA-1 of what Drive holds.
     */
    suspend fun uploadFile(
        userId: UserId,
        requestedItem: LocalMediaItem,
        sha1HexContentDigest: String,
        uploadUri: String,
        xAttrMetadata: UploadXAttrMetadata = UploadXAttrMetadata(),
        // Set when this file is the video of a Live Photo: the link of the still it joins. Drive then keeps
        // the two as one photo, the way its own apps and the web client store a Live Photo.
        mainPhotoLinkId: String? = null,
        // Category tags committed on top of what the file proves and the user picked, for example the Live
        // Photo tag on the still of a pair.
        extraTags: Set<Int> = emptySet(),
        onProgress: ((phase: UploadPhase, doneBytes: Long, totalBytes: Long) -> Unit)? = null,
    ): String =
        withContext(Dispatchers.IO) {
            val hash = sha1HexContentDigest
            // The size a caller recorded can be older than the file: a write after it was measured (an
            // EXIF block put back, an in-place strip) would otherwise be cut off the end, or announced
            // longer than it is. Every step below, the SDK's declared size and the xAttr included, takes
            // the length the file has now.
            val measuredBytes = uploadLength(sourceSizeBytes(Uri.parse(uploadUri)), requestedItem.sizeBytes)
            if (measuredBytes != requestedItem.sizeBytes) {
                Log.w(TAG, "uploadFile: recorded size ${requestedItem.sizeBytes} differs from the file's $measuredBytes; sending $measuredBytes")
                eu.akoos.photos.util.SyncDiagnostics.log(
                    "upload ${eu.akoos.photos.util.uploadLogRef(requestedItem.uri)}: recorded size ${requestedItem.sizeBytes}, file $measuredBytes",
                )
            }
            val item = requestedItem.copy(sizeBytes = measuredBytes)
            // Setup timing (in-app log): the gap from here to the encrypt loop is the create-photo /
            // create-revision / verification-code API round-trips (and any rate-limit backoff inside
            // them) — the suspected real cost behind a "slow encryption".
            val setupT0 = System.currentTimeMillis()
            // Privacy: the diagnostics log must never contain a file name. A short, non-reversible
            // ref derived from the source URI lets the per-file log lines (sha1 / setup / CDN) be
            // correlated without revealing what the file is.
            val logRef = eu.akoos.photos.util.uploadLogRef(item.uri)
            // Per-file slot pools so every concurrent upload makes progress on its own budget.
            val cdnUploadSlots = Semaphore(2)
            val encryptSlots = Semaphore(ENCRYPT_PARALLELISM)

            // Stable tempDir name keyed on the ORIGINAL media URI + size, so a retry-eligible
            // failure leaves the encrypted blocks here for the next uploadFile() call to resume
            // from. Keyed on item.uri (the source content:// URI), NOT uploadUri — with
            // strip-on-upload the latter is a fresh temp file each run, which would defeat resume.
            val tempDir = File(
                context.cacheDir,
                UploadResumeManifest.stableTempDirName(item.uri, item.sizeBytes),
            ).also { it.mkdirs() }

            // Both upload routes read the source checked here first, before any draft exists on Drive: local
            // encrypted bytes are refused for good, with the source kept and any resume record dropped.
            try {
                eu.akoos.photos.data.localcrypto.PlainContent.requirePlain(context, uploadUri)
            } catch (e: eu.akoos.photos.data.localcrypto.EncryptedBytesException) {
                Log.w(TAG, "uploadFile: $logRef refused, its bytes are a local encrypted file")
                eu.akoos.photos.util.SyncDiagnostics.log("upload $logRef refused: local encrypted bytes")
                runCatching { tempDir.deleteRecursively() }
                throw e
            }

            // Proton photo category tags (Motion Photo, Panorama, Video, Raw, Screenshot) sent
            // on the commit; without them the web can't file the photo or play a Live Photo. The
            // categories the user picked for this device file join them here, so a choice made
            // before the photo was backed up rides along with the backup. The size handed to the
            // detector is the SOURCE file's, not item.sizeBytes: the latter measures the bytes being
            // sent, which on the compress path is a temp copy, and the detector reads the source, so
            // a shrunk photo would fall under its panorama XMP floor and lose its panorama tag.
            val sourceUri = Uri.parse(item.uri)
            val detectedTags = PhotoTagDetector.detectTags(
                context,
                sourceUri,
                item.mimeType,
                item.displayName,
                sourceSizeBytes(sourceUri) ?: item.sizeBytes,
            )
            val chosenTags = try {
                UserPhotoTags.decode(localTagDao.getUserTagsCsv(item.uri))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "uploadFile: chosen categories unreadable for $logRef: ${e.message}")
                emptySet()
            }
            val photoTags = UploadPhotoTags.mergeForCommit(detectedTags, chosenTags + extraTags)

            // The Drive SDK route. A committed SDK upload goes through the same steps the app's own
            // upload ends with; an SDK failure that left nothing on Drive runs the app's own upload.
            // A resume record from an interrupted upload of the app's own names a draft already on
            // Drive, which only that path can finish, so the SDK steps aside rather than orphan it.
            // A photo with no capture date, or one before 1970, stays on that path too: the SDK files
            // a missing time under the upload moment, which would lift the photo to today.
            val ownDraftPending = UploadResumeManifest.load(tempDir) != null
            if (sdkMayUpload(item.dateTaken, ownDraftPending) && sdkRouting.isOn(eu.akoos.photos.data.sdk.SdkRoute.UPLOAD)) {
                val sdkVolumeId = shareService.getVolumeId(userId)
                val sdkShareId = shareService.getShareId(userId, sdkVolumeId)
                val viaSdk = sdkRouting.run(
                    eu.akoos.photos.data.sdk.SdkRoute.UPLOAD,
                    viaSdk = {
                        uploadViaSdk(userId, item, uploadUri, hash, xAttrMetadata, photoTags, sdkVolumeId, mainPhotoLinkId, onProgress)
                    },
                ) { null }
                if (viaSdk != null) {
                    recordCommittedUpload(
                        userId, item, viaSdk.linkId, sdkShareId, sdkVolumeId, viaSdk.revisionId,
                        viaSdk.thumbnailBytes, photoTags, mainPhotoLinkId,
                    )
                    onProgress?.invoke(UploadPhase.Uploading, item.sizeBytes, item.sizeBytes)
                    runCatching { tempDir.deleteRecursively() }
                    return@withContext viaSdk.linkId
                }
            }

            // The finally block inspects the failure category (wipe vs preserve-for-resume), so
            // catch, categorise, then rethrow.
            // Tracks the created (uncommitted) node so a non-retryable failure can best-effort delete
            // it instead of leaving an orphan link on Drive.
            var orphanFileId: String? = null
            var orphanShareId: String? = null
            // Set just before the commit request goes out. From then on a cancel cannot tell whether the
            // photo landed, so the draft is no longer a cleanup target.
            var commitStarted = false
            // The SHA-1 of the file read once more, start to end, alongside the encryption and the CDN
            // upload, and checked against the caller's before the commit.
            var contentCheck: kotlinx.coroutines.Deferred<Result<String?>>? = null
            try {
            val volumeId = shareService.getVolumeId(userId)
            val shareId = shareService.getShareId(userId, volumeId)
            val rootLinkId = shareService.photosRootLinkId() ?: error("Root link ID not loaded")

            val signingKey = cryptoHelper.getAddressSigningKey(userId)
            val manager = apiProvider.get<DriveApiService>(userId)

            // Must match the value used to produce any cached blocks; the manifest persists it
            // so a future change invalidates stale manifests automatically.
            val blockSize = 4 * 1024 * 1024
            val totalBytes = item.sizeBytes
            val numBlocks = if (totalBytes <= 0L) 1
                else ((totalBytes + blockSize - 1L) / blockSize).toInt().coerceAtLeast(1)

            // Resume when a manifest agrees with the current source (same block count, blockSize,
            // sizeBytes) — skips the create-photo + getVerificationData calls. Else wipe + restart.
            val priorManifest = UploadResumeManifest.load(tempDir)?.takeIf { m ->
                m.totalBlocks == numBlocks &&
                    m.blockSize == blockSize &&
                    m.sizeBytes == totalBytes &&
                    // Blocks encrypted from other bytes of the same length are never sent with these.
                    m.contentSha1.equals(hash, ignoreCase = true)
            }
            if (priorManifest == null && tempDir.listFiles()?.isNotEmpty() == true) {
                // Tempdir present but no usable manifest (older format or changed source) — wipe
                // rather than trust mystery files.
                Log.d(TAG, "uploadFile: tempDir ${tempDir.name} present without valid manifest — wiping")
                tempDir.deleteRecursively()
                tempDir.mkdirs()
            }
            val resuming = priorManifest != null
            if (resuming) {
                Log.d(TAG, "uploadFile: resuming from manifest — ${priorManifest!!.completedBlocks}/$numBlocks blocks already encrypted")
            }

            // Per-file crypto state — restored from the manifest (resume) or freshly generated.
            // Resume reuses the SAME session key so cached blocks decrypt server-side.
            val sessionKey: SessionKey
            val verificationCodeBase64: String
            val verificationCodeBytes: ByteArray
            val fileId: String
            val revisionId: String
            var useVolumeEndpoints: Boolean
            val contentKeyPacketBase64: String
            val contentKeyPacketSignature: String
            val nodePublicKeyArmored: String

            if (resuming) {
                val m = priorManifest!!
                sessionKey = SessionKey(UploadResumeManifest.decodeB64(m.sessionKeyB64))
                verificationCodeBase64 = m.verificationCodeB64
                verificationCodeBytes = UploadResumeManifest.decodeB64(verificationCodeBase64)
                fileId = m.fileId
                revisionId = m.revisionId
                useVolumeEndpoints = m.useVolumeEndpoints
                contentKeyPacketBase64 = m.contentKeyPacketB64
                contentKeyPacketSignature = m.contentKeyPacketSignature
                nodePublicKeyArmored = m.nodePublicKeyArmored
            } else {
                // NodePassphrase is encrypted to the PARENT link's public key — the parent is
                // the photos root, so use the root link's armored key. Each native libgojni call
                // below is NonCancellable so a cancel can't tear down the Go runtime mid-call; the
                // shareService key lookups between them stay cancellable.
                val nodeKey = withContext(NonCancellable) { cryptoHelper.generateNodeKey() }
                val rootLinkArmoredKey = shareService.rootLinkArmoredKey()
                    ?: run { shareService.getRootLinkKeyBytes(userId); shareService.rootLinkArmoredKey() }
                    ?: error("Root link armored key not available")
                val rootLinkPublicKey = withContext(NonCancellable) {
                    cryptoHelper.withCryptoLock {
                        cryptoContext.pgpCrypto.getPublicKey(rootLinkArmoredKey)
                    }
                }
                val nodePassphraseEncrypted = withContext(NonCancellable) {
                    cryptoHelper.encryptDataToPgpMessage(nodeKey.passphraseBytes, rootLinkPublicKey)
                }
                val nodePassphraseSignature = withContext(NonCancellable) {
                    cryptoHelper.signData(nodeKey.passphraseBytes, signingKey.unlockedKeyBytes)
                }

                // Name encrypted to the PARENT (root link) key, not the file's node key, and
                // signed so the web client can verify nameAuthor.
                val encryptedName = withContext(NonCancellable) {
                    cryptoHelper.encryptName(item.displayName, rootLinkPublicKey, signingKey.unlockedKeyBytes)
                }

                // Hash = HMAC-SHA256(plaintextName, rootNodeHashKey) for collision detection.
                // Abort if the key is missing rather than fall back to the SHA-1 content hex,
                // which the server rejects and which leaves a half-completed zombie upload.
                val nameHashForCreate = shareService.rootNodeHashKeyBytes()?.let {
                    cryptoHelper.computeNameHash(item.displayName, it)
                } ?: error("uploadFile: rootNodeHashKey not cached — refusing to upload with a garbage name hash")

                sessionKey = withContext(NonCancellable) { cryptoHelper.generateSessionKey() }
                nodePublicKeyArmored = nodeKey.publicKeyArmored
                val contentKeyPacketBytes = withContext(NonCancellable) {
                    cryptoHelper.encryptSessionKeyToNode(sessionKey, nodePublicKeyArmored)
                }
                contentKeyPacketBase64 = cryptoHelper.base64Encode(contentKeyPacketBytes)
                // Sign the RAW session-key bytes, not the PKESK: the web client decrypts the CKP
                // first then verifies against the plaintext key, so signing the packet yields
                // "Signed digest did not match".
                contentKeyPacketSignature = withContext(NonCancellable) {
                    cryptoHelper.signData(sessionKey.key, signingKey.unlockedKeyBytes)
                }

                // Create the upload file via the volume files endpoint (see the create call below).
                val fileRequest = CreateFileRequest(
                    name = encryptedName,
                    hash = nameHashForCreate,
                    parentLinkId = rootLinkId,
                    mimeType = item.mimeType,
                    nodeKey = nodeKey.armoredPrivateKey,
                    nodePassphrase = nodePassphraseEncrypted,
                    nodePassphraseSignature = nodePassphraseSignature,
                    signatureAddress = signingKey.email,
                    contentKeyPacket = contentKeyPacketBase64,
                    contentKeyPacketSignature = contentKeyPacketSignature,
                )

                // Create the upload file via the volume files endpoint (drive/v2/volumes/{id}/files),
                // the path the official client uses. The old photos-stream endpoint
                // (drive/photos/volumes/{id}/photos) is not a real Drive route — it returns 404, and
                // that non-retryable 404 was still being retried, burning ~25s of backoff per file
                // before the fallback ran. Going straight here removes that waste.
                useVolumeEndpoints = true
                val createResp = retryUploadCall { _ ->
                    semaphore.withPermit {
                        manager.invoke { createFileByVolume(volumeId, fileRequest) }.valueOrThrow
                    }
                }
                Log.d(TAG, "uploadFile: created via v2/volumes fileId=${createResp.file.id}")
                fileId = createResp.file.id
                revisionId = createResp.file.revisionId

                // Fetch the verification code before the stream loop so per-block verifier tokens
                // (= base64(verificationCodeBytes XOR encBlock)) compute inline, no second pass.
                verificationCodeBase64 = retryUploadCall { _ ->
                    semaphore.withPermit {
                        manager.invoke {
                            getVerificationData(shareId, fileId, revisionId)
                        }.valueOrThrow
                    }
                }.verificationCode
                verificationCodeBytes = Base64.decode(verificationCodeBase64, Base64.DEFAULT)
            }

            // The node now exists on Drive (created this run, or carried over from a resume manifest);
            // record it so a non-retryable failure below can best-effort delete the orphan.
            orphanFileId = fileId
            orphanShareId = shareId

            data class BlockSpill(
                val file: File,
                val encSignature: String,
                val hashBytes: ByteArray,
                val verifierTokenBase64: String,
                val encSize: Long,
                /**
                 * Plaintext byte count before encryption. Goes into xAttr.BlockSizes, which Drive
                 * Web uses to split the ciphertext stream back into per-block PGP packets. Storing
                 * encSize instead would offset every boundary by the ~200B packet overhead and
                 * misalign the decoder → video downloads but won't play on Web.
                 */
                val plaintextSize: Long,
            )
            // Parallel encrypt pipeline. The source is opened once; FileChannel.read(buf, position)
            // is thread-safe for the position arg, so coroutines pread independently. Each permit:
            // pread → PGP encrypt+sign (serialized via withCryptoLock for the libgojni single-thread
            // invariant) → SHA-256 + verifier XOR → spill → throttled progress emit. The BlockSpill
            // array MUST stay index-ordered — the manifest signs hash concatenation in that order.
            val blockArr = arrayOfNulls<BlockSpill>(numBlocks)

            // On resume, reconstruct already-spilled BlockSpills from disk + manifest so the
            // encrypt loop skips them.
            if (resuming) {
                val m = priorManifest!!
                m.blocks.forEach { bm ->
                    val cachedFile = File(tempDir, "block_${bm.index}.enc")
                    blockArr[bm.index] = BlockSpill(
                        file = cachedFile,
                        encSignature = bm.encSignature,
                        hashBytes = UploadResumeManifest.decodeB64(bm.hashB64),
                        verifierTokenBase64 = bm.verifierTokenB64,
                        encSize = bm.encSize,
                        plaintextSize = bm.plaintextSize,
                    )
                }
            }

            // Atomically rewrite progress.json. The mutex keeps the encode-and-rename
            // indivisible so two concurrently-finished blocks can't trash the JSON.
            val manifestMutex = Mutex()
            suspend fun persistManifestSnapshot() {
                manifestMutex.withLock {
                    val completedList = blockArr.filterNotNull().sortedBy { spill ->
                        // index isn't stored directly; recover it from the filename.
                        spill.file.nameWithoutExtension.substringAfter("block_").toInt()
                    }
                    val perBlock = completedList.map { spill ->
                        val idx = spill.file.nameWithoutExtension.substringAfter("block_").toInt()
                        UploadResumeManifest.BlockManifest(
                            index = idx,
                            encSignature = spill.encSignature,
                            hashB64 = UploadResumeManifest.encodeB64(spill.hashBytes),
                            verifierTokenB64 = spill.verifierTokenBase64,
                            encSize = spill.encSize,
                            plaintextSize = spill.plaintextSize,
                        )
                    }
                    UploadResumeManifest.save(
                        tempDir,
                        UploadResumeManifest(
                            completedBlocks = perBlock.size,
                            totalBlocks = numBlocks,
                            blockSize = blockSize,
                            sizeBytes = totalBytes,
                            contentSha1 = hash,
                            fileId = fileId,
                            revisionId = revisionId,
                            useVolumeEndpoints = useVolumeEndpoints,
                            sessionKeyB64 = UploadResumeManifest.encodeB64(sessionKey.key),
                            verificationCodeB64 = verificationCodeBase64,
                            contentKeyPacketB64 = contentKeyPacketBase64,
                            contentKeyPacketSignature = contentKeyPacketSignature,
                            nodePublicKeyArmored = nodePublicKeyArmored,
                            blocks = perBlock,
                        ),
                    )
                }
            }

            // Fresh uploads write an empty manifest up front so an early failure (e.g. block 0)
            // still leaves the header metadata + fileId for a later resume.
            if (!resuming) {
                persistManifestSnapshot()
            }

            val doneEncryptedBytes = AtomicLong(
                blockArr.filterNotNull().sumOf { it.plaintextSize }
            )
            val lastEncryptEmitMs = AtomicLong(0L)
            val lastManifestPersistMs = AtomicLong(0L)
            // Open the source PFD once, shared across the parallel encrypt tasks. Skipped when
            // every block is already encrypted (only a later step failed last attempt).
            val remainingIndices = (0 until numBlocks).filter { blockArr[it] == null }
            // Upload timing diagnostics (in-app log): split the encrypt phase — and within it the
            // serial PGP encrypt vs per-block sign — from the CDN upload, so a slow upload can be
            // pinned to crypto vs network. Only the freshly-encrypted blocks count toward the crypto
            // timers, so a resumed upload shows ~0 here (confirming blocks aren't re-encrypted).
            val encStartMs = System.currentTimeMillis()
            val encryptOnlyMs = AtomicLong(0L)
            val signOnlyMs = AtomicLong(0L)
            if (remainingIndices.isNotEmpty()) {
                val sourcePfd: ParcelFileDescriptor = context.contentResolver
                    .openFileDescriptor(Uri.parse(uploadUri), "r")
                    ?: error("Cannot openFileDescriptor: $uploadUri")
                try {
                    FileInputStream(sourcePfd.fileDescriptor).use { fis ->
                        val sourceChannel: FileChannel = fis.channel
                        // Never uploads a local encrypted file's bytes as the photo.
                        val head = java.nio.ByteBuffer.allocate(5)
                        while (head.hasRemaining() && sourceChannel.read(head, head.position().toLong()) > 0) Unit
                        if (eu.akoos.photos.data.localcrypto.LocalCryptoFormat.looksEncrypted(head.array(), head.position())) {
                            throw eu.akoos.photos.data.localcrypto.EncryptedBytesException()
                        }
                        coroutineScope {
                            remainingIndices.map { idx ->
                                async(Dispatchers.IO) {
                                    encryptSlots.withPermit {
                                        // No cancellation check here on purpose. Once a photo is in
                                        // flight its encrypt/sign must run to completion: interrupting
                                        // an in-progress native PGP call (libgojni on Dispatchers.Default)
                                        // tears down the Go runtime mid-call and crashes the process with
                                        // a native SIGSEGV. A "stop" only prevents the NEXT queued item
                                        // from starting (see UploadPendingUseCase.requestStop); it never
                                        // reaches an already-running block.
                                        val offset = idx.toLong() * blockSize
                                        // Size the buffer to the remaining bytes (final block may be
                                        // short). totalBytes is the file's length measured at the start.
                                        val want = minOf(blockSize.toLong(), totalBytes - offset).toInt()
                                            .coerceAtLeast(0)
                                        if (want == 0) {
                                            // Zero-length tail block; filterNotNull() drops this slot.
                                            return@withPermit
                                        }
                                        val buf = ByteBuffer.allocate(want)
                                        var totalRead = 0
                                        while (totalRead < want) {
                                            val n = sourceChannel.read(buf, offset + totalRead)
                                            if (n <= 0) break
                                            totalRead += n
                                        }
                                        // A file that ends early changed after it was measured; nothing
                                        // short of the whole block goes up.
                                        if (totalRead < want) {
                                            throw UploadSourceChangedException(
                                                "block $idx read $totalRead of $want bytes; the file changed during the upload",
                                            )
                                        }
                                        val chunk = if (totalRead == buf.array().size) buf.array()
                                            else buf.array().copyOf(totalRead)

                                        // PGP encrypt + sign serialize through the global cryptoLock;
                                        // pread/sha256/verifier/spill stay parallel. The native
                                        // libgojni region is NonCancellable so a coroutine cancel can
                                        // never land mid-encrypt and tear down the Go runtime (SIGSEGV);
                                        // everything around it (block read, spill, CDN upload) stays
                                        // cancellable so Stop still interrupts promptly.
                                        val (encBlock, encSig) = withContext(NonCancellable) {
                                            cryptoHelper.withCryptoLock {
                                                val ls = System.currentTimeMillis()
                                                val eb = cryptoHelper.encryptBlock(chunk, sessionKey)
                                                val em = System.currentTimeMillis()
                                                val es = cryptoHelper.signBlockEncrypted(
                                                    chunk, signingKey.unlockedKeyBytes, nodePublicKeyArmored,
                                                )
                                                encryptOnlyMs.addAndGet(em - ls)
                                                signOnlyMs.addAndGet(System.currentTimeMillis() - em)
                                                eb to es
                                            }
                                        }
                                        val hashBytes = cryptoHelper.sha256(encBlock)
                                        val xorLen = minOf(verificationCodeBytes.size, encBlock.size)
                                        val tokenBytes = ByteArray(verificationCodeBytes.size) { i ->
                                            if (i < xorLen) (verificationCodeBytes[i].toInt() xor encBlock[i].toInt()).toByte()
                                            else verificationCodeBytes[i]
                                        }
                                        val tokenBase64 = Base64.encodeToString(tokenBytes, Base64.NO_WRAP)
                                        val blockFile = File(tempDir, "block_$idx.enc")
                                        // Write the bytes FIRST, then the manifest — load() discards
                                        // a manifest whose claimed blocks aren't backed on disk.
                                        blockFile.writeBytes(encBlock)
                                        blockArr[idx] = BlockSpill(
                                            file = blockFile,
                                            encSignature = encSig,
                                            hashBytes = hashBytes,
                                            verifierTokenBase64 = tokenBase64,
                                            encSize = encBlock.size.toLong(),
                                            plaintextSize = chunk.size.toLong(),
                                        )
                                        // Non-fatal if this fails — the bytes are on disk; worst case
                                        // the next resume re-encrypts a few blocks. Throttled; the
                                        // finally below writes the last snapshot.
                                        val persistNowMs = System.currentTimeMillis()
                                        val prevPersist = lastManifestPersistMs.get()
                                        if (persistNowMs - prevPersist >= MANIFEST_PERSIST_INTERVAL_MS &&
                                            lastManifestPersistMs.compareAndSet(prevPersist, persistNowMs)
                                        ) {
                                            runCatching { persistManifestSnapshot() }
                                        }
                                        if (onProgress != null) {
                                            val done = doneEncryptedBytes.addAndGet(chunk.size.toLong())
                                            val denom = if (totalBytes > 0L) totalBytes else done
                                            val nowMs = System.currentTimeMillis()
                                            val prev = lastEncryptEmitMs.get()
                                            if (nowMs - prev >= PROGRESS_THROTTLE_MS &&
                                                lastEncryptEmitMs.compareAndSet(prev, nowMs)
                                            ) {
                                                onProgress(UploadPhase.Encrypting, done, denom)
                                            }
                                        }
                                    }
                                }
                            }.awaitAll()
                        }
                    }
                } finally {
                    runCatching { sourcePfd.close() }
                    // Every block encrypted this run, success or failure, so a retry after a failed
                    // CDN upload or commit resumes without re-encrypting any of them.
                    runCatching { persistManifestSnapshot() }
                }
            }
            // Final 100% Encrypting tick so the bar lands cleanly at the phase boundary.
            if (onProgress != null) {
                val finalDone = doneEncryptedBytes.get()
                val denom = if (totalBytes > 0L) totalBytes else finalDone
                onProgress(UploadPhase.Encrypting, denom, denom)
            }
            val blockInfos: List<BlockSpill> = blockArr.filterNotNull()
            // Every byte of the measured length is in a block, and the file still has that length.
            requireAllBytesRead(blockInfos.sumOf { it.plaintextSize }, totalBytes)
            requireAllBytesRead(sourceSizeBytes(Uri.parse(uploadUri)) ?: totalBytes, totalBytes)
            contentCheck = async(Dispatchers.IO) { runCatching { sha1HexCancellable(uploadUri) } }
            Log.d(TAG, "uploadFile: spilled ${blockInfos.size} block(s) to ${tempDir.absolutePath}")
            eu.akoos.photos.util.SyncDiagnostics.log(
                "upload $logRef ${totalBytes / 1024}KB: ${blockInfos.size} blocks, " +
                    "setup ${encStartMs - setupT0}ms, " +
                    "encrypt-phase ${System.currentTimeMillis() - encStartMs}ms " +
                    "(encrypt ${encryptOnlyMs.get()}ms, sign ${signOnlyMs.get()}ms)"
            )

            // Generate + encrypt the JPEG thumbnails. Drive uses two types: DEFAULT (type=1, ≤512px,
            // the grid preview) and PHOTO (type=2, ≤1920px, the viewer preview). Both encrypt with
            // the same session key. The PHOTO thumbnail is image-only and skipped when the source is
            // already at or below 1920px (mirrors Drive Android's isBiggerThenPhotoThumbnail gate),
            // so a small image doesn't ship a redundant second copy.
            // Any image (incl. RAW/DNG — decodeFileDescriptor reaches their embedded preview) or
            // video. A format the decoder can't handle just yields no thumbnail (the generator is
            // null-safe), so being inclusive here costs nothing and matches the official client's
            // "any Image category" gate — without it a RAW upload ships with no preview at all.
            val supportedThumbnailMime = item.mimeType.startsWith("image/") ||
                item.mimeType.startsWith("video/")
            val isImagePhoto = item.mimeType.startsWith("image/")
            val wantPhotoThumbnail = isImagePhoto &&
                (item.width > THUMBNAIL_PHOTO_MAX_PX || item.height > THUMBNAIL_PHOTO_MAX_PX ||
                    (item.width == 0 && item.height == 0)) // unknown dims → generate; scaler is a no-op if small

            // One encrypted thumbnail awaiting upload. [token] is filled after the CDN PUT.
            data class ThumbSpill(
                val type: Int,
                val plain: ByteArray,
                val enc: ByteArray,
                val hash: ByteArray,
                var token: String? = null,
            )
            val thumbSpills = mutableListOf<ThumbSpill>()
            if (supportedThumbnailMime) {
                // DEFAULT (512px) for every supported source.
                runCatching { generateThumbnailBytes(uploadUri, item.mimeType, THUMBNAIL_DEFAULT_MAX_PX) }
                    .getOrNull()?.let { plain ->
                        runCatching { withContext(NonCancellable) { cryptoHelper.encryptBlock(plain, sessionKey) } }.getOrNull()?.let { enc ->
                            runCatching { cryptoHelper.sha256(enc) }.getOrNull()?.let { h ->
                                thumbSpills.add(ThumbSpill(THUMBNAIL_TYPE_DEFAULT, plain, enc, h))
                            }
                        }
                    }
                // PHOTO (1920px), image-only.
                if (wantPhotoThumbnail) {
                    runCatching { generateImageThumbnailBytes(uploadUri, item.mimeType, THUMBNAIL_PHOTO_MAX_PX, THUMBNAIL_PHOTO_MAX_BYTES) }
                        .getOrNull()?.let { plain ->
                            runCatching { withContext(NonCancellable) { cryptoHelper.encryptBlock(plain, sessionKey) } }.getOrNull()?.let { enc ->
                                runCatching { cryptoHelper.sha256(enc) }.getOrNull()?.let { h ->
                                    thumbSpills.add(ThumbSpill(THUMBNAIL_TYPE_PHOTO, plain, enc, h))
                                }
                            }
                        }
                }
            }
            // DEFAULT bytes power the immediate local gallery thumbnail cache after commit.
            val thumbnailBytes: ByteArray? = thumbSpills.firstOrNull { it.type == THUMBNAIL_TYPE_DEFAULT }?.plain
            Log.d(TAG, "uploadFile: thumbnails generated=${thumbSpills.map { it.type }}")

            // POST drive/blocks — all context in the body. Thumbnail blocks sort at negative indices
            // (-5 DEFAULT, -4 PHOTO), so their hashes lead the manifest below.
            val blockUploadRequest = UploadBlockRequest(
                blockList = blockInfos.mapIndexed { idx, info ->
                    BlockUploadInfoDto(
                        index = idx + 1,
                        hash = cryptoHelper.base64Encode(info.hashBytes),
                        encSignature = info.encSignature,
                        size = info.encSize,
                        verifier = VerifierDto(info.verifierTokenBase64),
                    )
                },
                addressId = signingKey.addressId,
                shareId = shareId,
                linkId = fileId,
                revisionId = revisionId,
                thumbnailList = thumbSpills.map { ThumbnailUploadInfoDto(type = it.type) },
            )
            // Fall back to a thumbnail-free request if the server rejects this one, so the content
            // upload always succeeds.
            val uploadLinksResp = try {
                semaphore.withPermit {
                    manager.invoke { requestUploadLinks(blockUploadRequest) }.valueOrThrow
                }
            } catch (e: Exception) {
                if (thumbSpills.isNotEmpty()) {
                    Log.w(TAG, "uploadFile: requestUploadLinks with thumbnails failed (${e.message}), retrying without thumbnails")
                    thumbSpills.clear()
                    semaphore.withPermit {
                        manager.invoke {
                            requestUploadLinks(blockUploadRequest.copy(thumbnailList = emptyList()))
                        }.valueOrThrow
                    }
                } else throw e
            }

            // Upload each block to its CDN bare URL via the Proton API layer (which adds the
            // Authorization + x-pm-appversion headers the CDN requires). sortedUploadLinks is
            // index-ordered so idx aligns with blockInfos. Bounded to 2 in flight; any failure
            // cancels the rest via coroutineScope.
            val cdnStartMs = System.currentTimeMillis()
            val sortedUploadLinks = uploadLinksResp.uploadLinks.sortedBy { it.index }
            val doneUploadedBytes = AtomicLong(0L)
            val lastUploadEmitMs = AtomicLong(0L)
            coroutineScope {
                sortedUploadLinks.mapIndexed { idx, uploadLink ->
                    async {
                        // No cancellation check here: an in-flight photo's CDN PUTs run to completion so
                        // the block encrypted just above is committed rather than abandoned. A "stop"
                        // only keeps the NEXT queued item from starting (UploadPendingUseCase.requestStop).
                        val info = blockInfos[idx]
                        if (!info.file.exists()) error("upload temp block evicted: ${info.file.absolutePath}")
                        // Same retry envelope as the metadata calls so mid-block SSL/DNS flakes
                        // are covered from one tuning point.
                        retryUploadCall { _ ->
                            val blockPart = MultipartBody.Part.createFormData(
                                "Block", "blob",
                                info.file.asRequestBody("application/octet-stream".toMediaType()),
                            )
                            cdnUploadSlots.withPermit {
                                manager.invoke {
                                    uploadBlockCdn(
                                        url = uploadLink.bareUrl,
                                        block = blockPart,
                                        storageToken = uploadLink.token,
                                    )
                                }.valueOrThrow
                            }
                        }
                        info.file.delete()  // free disk eagerly; the data is now in the CDN
                        // Count plaintext bytes so the denominator matches the Encrypting phase.
                        if (onProgress != null) {
                            val done = doneUploadedBytes.addAndGet(info.plaintextSize)
                            val denom = if (totalBytes > 0L) totalBytes else done
                            val nowMs = System.currentTimeMillis()
                            val prev = lastUploadEmitMs.get()
                            if (nowMs - prev >= PROGRESS_THROTTLE_MS &&
                                lastUploadEmitMs.compareAndSet(prev, nowMs)
                            ) {
                                onProgress(UploadPhase.Uploading, done, denom)
                            }
                        }
                    }
                }.awaitAll()
            }
            // Guarantee a final 100 % Uploading tick.
            if (onProgress != null) {
                val finalDone = doneUploadedBytes.get()
                val denom = if (totalBytes > 0L) totalBytes else finalDone
                onProgress(UploadPhase.Uploading, denom, denom)
            }
            eu.akoos.photos.util.SyncDiagnostics.log(
                "upload $logRef: CDN ${blockInfos.size} blocks in ${System.currentTimeMillis() - cdnStartMs}ms"
            )

            // Upload each generated thumbnail to its matching CDN link. ThumbnailLinks entries
            // identify the slot via ThumbnailType (1 = DEFAULT, 2 = PHOTO), not Index. A link whose
            // type matches no spill is ignored; a spill with no link is dropped from the commit.
            val thumbLinksByType = uploadLinksResp.thumbnailLinks.associateBy { it.thumbnailType }
            for (spill in thumbSpills) {
                val link = thumbLinksByType[spill.type]
                    // Single-thumbnail servers may return one untyped link — accept it for DEFAULT.
                    ?: uploadLinksResp.thumbnailLinks.firstOrNull()?.takeIf {
                        spill.type == THUMBNAIL_TYPE_DEFAULT && uploadLinksResp.thumbnailLinks.size == 1
                    }
                if (link == null) {
                    Log.w(TAG, "uploadFile: no ThumbnailLink for type=${spill.type} — omitting from commit")
                    continue
                }
                try {
                    retryUploadCall { _ ->
                        val thumbPart = MultipartBody.Part.createFormData(
                            "Block", "blob",
                            spill.enc.toRequestBody("application/octet-stream".toMediaType()),
                        )
                        cdnUploadSlots.withPermit {
                            manager.invoke {
                                uploadBlockCdn(
                                    url = link.bareUrl,
                                    block = thumbPart,
                                    storageToken = link.token,
                                )
                            }.valueOrThrow
                        }
                    }
                    spill.token = link.token
                    Log.d(TAG, "uploadFile: thumbnail CDN upload OK (${spill.enc.size}B type=${spill.type})")
                } catch (e: Exception) {
                    Log.w(TAG, "uploadFile: thumbnail CDN upload failed (type=${spill.type}): ${e.message}")
                }
            }
            // Only thumbnails whose CDN PUT succeeded go into the manifest + commit.
            val committedThumbs = thumbSpills.filter { it.token != null }.sortedBy { it.type }

            // Manifest = concat(sha256(encryptedBlock)) over all committed blocks, sorted by
            // index ascending. Thumbnail indices are negative (-5 DEFAULT, -4 PHOTO) so the
            // thumbnail hashes come first in type order, then content blocks in upload order.
            val manifestHashes = buildList {
                committedThumbs.forEach { add(it.hash) }
                addAll(blockInfos.map { it.hashBytes })
            }
            val manifestSignature = withContext(NonCancellable) {
                cryptoHelper.signManifest(manifestHashes, signingKey.unlockedKeyBytes)
            }
            val modTime = DateTimeFormatter.ISO_OFFSET_DATE_TIME.withZone(ZoneOffset.UTC)
                .format(Instant.ofEpochMilli(item.dateTaken))
            // xAttr.BlockSizes carries PLAINTEXT block boundaries so the Drive Web client
            // can split the ciphertext stream back into PGP packets. See BlockSpill's
            // plaintextSize doc-comment for why storing encrypted sizes corrupts video
            // playback on Drive Web.
            val plaintextBlockSizes = blockInfos.map { it.plaintextSize }
            // xAttr Media carries DISPLAY dimensions (W/H swapped for rotated media); fall back to
            // the unrotated MediaStore values only when the caller didn't resolve them.
            val xAttrWidth = xAttrMetadata.displayWidth ?: item.width
            val xAttrHeight = xAttrMetadata.displayHeight ?: item.height
            val xAttr = withContext(NonCancellable) {
                cryptoHelper.encryptXAttr(
                    modificationTimeIso  = modTime,
                    sizeBytes            = item.sizeBytes,
                    blockSizes           = plaintextBlockSizes,
                    width                = xAttrWidth,
                    height               = xAttrHeight,
                    durationMillis       = xAttrMetadata.durationMillis ?: item.duration,
                    nodePublicKeyArmored = nodePublicKeyArmored,
                    signerKeyBytes       = signingKey.unlockedKeyBytes,
                    sha1HexDigest        = hash,
                    latitude             = xAttrMetadata.latitude,
                    longitude            = xAttrMetadata.longitude,
                    cameraOrientation    = xAttrMetadata.cameraOrientation,
                    cameraCaptureTimeIso = xAttrMetadata.cameraCaptureTimeIso,
                    cameraDevice         = xAttrMetadata.cameraDevice,
                    subjectCoordinates   = xAttrMetadata.subjectCoordinates,
                    replacesLinkId       = xAttrMetadata.replacesLinkId,
                )
            }

            // Use the correct commit endpoint based on how the file was created:
            //   • createFileByVolume (useVolumeEndpoints=true) → commitRevisionByVolume (v2)
            //     The v2 endpoint implicitly commits all uploaded blocks/thumbnails via CDN.
            //     No BlockList or ThumbnailList needed in the request body.
            //   • stream path (useVolumeEndpoints=false) → legacy share-based commit
            //     Requires explicit BlockList, ThumbnailList, ContentKeyPacket in the request.
            // Drive's wire ContentHash on a photo upload is HMAC-SHA256(rootNodeHashKey, sha256-hex-of-content),
            // NOT the bare SHA-256 of the content. Drive web's `photosTransferPayloadBuilder` rejects
            // payloads whose ContentHash doesn't verify against the photos-root NodeHashKey with the
            // misleading error "Cannot build photo payload without a content hash". Fall back to the bare
            // SHA-256 only when the root NodeHashKey isn't available (cold start) — at that point the
            // upload was already going to fail other consistency checks anyway, so logging is fine.
            val photoContentHash = shareService.rootNodeHashKeyBytes()?.let { rootHashKey ->
                cryptoHelper.computeNameHash(hash, rootHashKey)
            } ?: hash.also {
                Log.w(TAG, "uploadFile: photos root NodeHashKey unavailable — falling back to bare SHA-256 for ContentHash; expect Drive web rejection")
            }
            // From here a cancel of this one photo lets it finish: once the commit is out, whether it
            // landed cannot be told. A cancel that came first stops it now, while the draft can still go.
            // The bytes encrypted above are the ones the caller hashed: the same length, and the file read
            // whole hashes to the SHA-1 Drive is told. Anything else is never committed.
            requireSameContent(hash, contentCheck.await().getOrElse { e ->
                if (e is CancellationException) throw e
                null
            })
            if (!eu.akoos.photos.data.transfer.ItemCommitPoint.reach()) {
                throw CancellationException("upload cancelled by the user before its commit")
            }
            commitStarted = true
            if (useVolumeEndpoints) {
                val v2Request = CommitRevisionV2Request(
                    manifestSignature = manifestSignature,
                    signatureAddress  = signingKey.email,
                    xAttr             = xAttr,
                    photo             = PhotoMetaDto(captureTime = item.dateTaken / 1000L, contentHash = photoContentHash, tags = photoTags.map { it.toLong() }, mainPhotoLinkId = mainPhotoLinkId),
                )
                retryUploadCall { _ ->
                    semaphore.withPermit {
                        manager.invoke {
                            commitRevisionByVolume(volumeId, fileId, revisionId, v2Request)
                        }.valueOrThrow
                    }
                }
            } else {
                val commitRequest = CommitRevisionRequest(
                    blockList = blockInfos.mapIndexed { idx, info ->
                        val uploadToken = sortedUploadLinks.getOrNull(idx)?.token
                        CommitBlockDto(index = idx + 1, hash = cryptoHelper.base64Encode(info.hashBytes), encSignature = info.encSignature, token = uploadToken)
                    },
                    manifestSignature = manifestSignature,
                    signatureAddress  = signingKey.email,
                    xAttr             = xAttr,
                    photo             = PhotoMetaDto(captureTime = item.dateTaken / 1000L, contentHash = photoContentHash, tags = photoTags.map { it.toLong() }, mainPhotoLinkId = mainPhotoLinkId),
                    contentKeyPacket  = contentKeyPacketBase64,
                    contentKeyPacketSignature = contentKeyPacketSignature,
                    // One CommitThumbnailDto per uploaded thumbnail. Index is the negative block
                    // index (-5 DEFAULT, -4 PHOTO) Drive assigns thumbnail blocks.
                    thumbnailList     = committedThumbs.map { spill ->
                        CommitThumbnailDto(
                            index = if (spill.type == THUMBNAIL_TYPE_PHOTO) THUMBNAIL_PHOTO_INDEX else THUMBNAIL_DEFAULT_INDEX,
                            hash  = cryptoHelper.base64Encode(spill.hash),
                            token = spill.token!!,
                            type  = spill.type,
                        )
                    },
                )
                retryUploadCall { _ ->
                    semaphore.withPermit {
                        manager.invoke {
                            commitRevision(shareId, fileId, revisionId, commitRequest)
                        }.valueOrThrow
                    }
                }
            }
            Log.d(TAG, "uploadFile: committed fileId=$fileId v2=$useVolumeEndpoints (thumbnails=${committedThumbs.map { it.type }})")

            // The node is committed and is the user's photo now, so it must never be a cleanup
            // target again. Everything below this line still writes (upload tracking, the DB row),
            // and a throw from any of it lands in the non-retryable branch further down, which
            // deletes whatever these two still point at. Clearing them here is what stops that
            // branch from reaching a live photo.
            orphanFileId = null
            orphanShareId = null

            recordCommittedUpload(userId, item, fileId, shareId, volumeId, revisionId, thumbnailBytes, photoTags, mainPhotoLinkId)
            Log.d(TAG, "uploadFile: completed fileId=$fileId, persisted to DB")
            // Success: wipe tempDir now that the bytes are committed to the CDN. Done
            // INSIDE the success branch (not a finally) so the failure branches below
            // can hold the wipe back when the failure is retry-eligible.
            runCatching { tempDir.deleteRecursively() }
                .onFailure { Log.w(TAG, "uploadFile: success cleanup of ${tempDir.absolutePath} failed: ${it.message}") }
            fileId
            } catch (e: CancellationException) {
                contentCheck?.cancel()
                // User-initiated cancel (back-out of the editor, app being closed, parent
                // batch being torn down). No point hoarding a partial upload's blocks
                // since the user explicitly walked away. Wipe and rethrow so structured
                // concurrency tears down cleanly.
                runCatching { tempDir.deleteRecursively() }
                    .onFailure { Log.w(TAG, "uploadFile: cancel cleanup of ${tempDir.absolutePath} failed: ${it.message}") }
                // The resume record went with tempDir, so the uncommitted draft can never be finished:
                // drop it now, or queue the delete for the next pass when Drive cannot be reached.
                val orphan = orphanFileId
                val orphanShare = orphanShareId
                if (orphan != null && orphanShare != null && !commitStarted) {
                    withContext(NonCancellable) {
                        val dropped = deleteDraftTracked(
                            record = { enqueuePendingOrphanDelete(orphanShare, orphan) },
                            forget = { removePendingOrphanDelete("$orphanShare|$orphan") },
                            delete = {
                                apiProvider.get<DriveApiService>(userId).invoke {
                                    deleteLinks(orphanShare, eu.akoos.photos.data.api.dto.DeleteLinksRequest(listOf(orphan)))
                                }.valueOrThrow
                            },
                            timeoutMs = ORPHAN_DELETE_ON_CANCEL_TIMEOUT_MS,
                        )
                        if (dropped) {
                            Log.d(TAG, "uploadFile: cancelled upload's draft $orphan deleted")
                        } else {
                            Log.w(TAG, "uploadFile: cancelled upload's draft $orphan not deleted now; queued for retry")
                        }
                    }
                }
                throw e
            } catch (e: Throwable) {
                contentCheck?.cancel()
                // Non-cancel failure. Split by retry-eligibility:
                //  - retryable (network / IO / transient) → KEEP tempDir so the caller's
                //    next batch run resumes from the manifest instead of restarting from
                //    block 0. For a 100 MB photo at 4 MB blocks this saves up to 25
                //    redundant Go-runtime encrypt + SHA-256 + verifier-XOR passes.
                //  - non-retryable (auth, quota, malformed input, anything we won't redo)
                //    → wipe, since no future attempt will benefit from the cached state.
                if (isRetryableUploadFailure(e)) {
                    Log.d(TAG, "uploadFile: retryable failure (${e.javaClass.simpleName}: ${e.message}) — preserving tempDir ${tempDir.name} for resume")
                } else {
                    Log.d(TAG, "uploadFile: non-retryable failure (${e.javaClass.simpleName}: ${e.message}) — wiping tempDir ${tempDir.name}")
                    runCatching { tempDir.deleteRecursively() }
                        .onFailure { Log.w(TAG, "uploadFile: failure cleanup of ${tempDir.absolutePath} failed: ${it.message}") }
                    // Best-effort: drop the uncommitted node so a non-retryable failure doesn't leave
                    // an orphan link on Drive (repeated failures would otherwise accumulate them).
                    val orphan = orphanFileId
                    val orphanShare = orphanShareId
                    if (orphan != null && orphanShare != null) {
                        runCatching {
                            apiProvider.get<DriveApiService>(userId).invoke {
                                deleteLinks(orphanShare, eu.akoos.photos.data.api.dto.DeleteLinksRequest(listOf(orphan)))
                            }.valueOrThrow
                        }.onFailure {
                            // The cleanup delete itself failed (auth blip, quota, network). Persist the
                            // node so the next upload pass retries it instead of leaving an invisible
                            // orphan on Drive forever.
                            Log.w(TAG, "uploadFile: orphan node cleanup (deleteLinks $orphan) failed: ${it.message}; queuing for retry")
                            runCatching { enqueuePendingOrphanDelete(orphanShare, orphan) }
                        }
                    }
                }
                throw e
            }
        }

    /**
     * Everything an upload does once Drive holds the committed photo, whichever path committed it: the
     * photo is guarded against a refresh that runs before the stream lists it, its thumbnail and listing
     * row are seeded so the gallery shows it at once, a heart it had on the device follows it, and its
     * labels move to its Drive identity.
     */
    private suspend fun recordCommittedUpload(
        userId: UserId,
        item: LocalMediaItem,
        fileId: String,
        shareId: String,
        volumeId: String,
        revisionId: String,
        thumbnailBytes: ByteArray?,
        photoTags: Collection<Int>,
        mainPhotoLinkId: String?,
    ) {
        // Track this upload so refreshCloudPhotos doesn't delete it if the photo
        // stream is temporarily unavailable. Persisted so a process restart between this
        // upload and the next refresh can't drop it either.
        recentUploadsTracker.record(fileId)

        // Cache thumbnail locally so the gallery shows it immediately after upload —
        // without waiting for the next full cloud refresh to decrypt it from the server.
        val localThumbnailUrl: String? = if (thumbnailBytes != null) {
            runCatching {
                val thumbCacheDir = File(context.cacheDir, "thumbnails").also { it.mkdirs() }
                val thumbFile = File(thumbCacheDir, "thumb_${safeFileId(fileId)}.jpg")
                eu.akoos.photos.data.localcrypto.CacheFiles.write(thumbFile, thumbnailBytes, tempPrefix = "thumb_dec_")
                "file://${thumbFile.absolutePath}"
            }.getOrElse { e ->
                Log.w(TAG, "uploadFile: failed to cache thumbnail: ${e.message}")
                null
            }
        } else null

        // Persist the newly uploaded photo to the local DB immediately so the
        // gallery (which observes the DB via Room Flow) shows it right away —
        // without waiting for the next full cloud refresh. The video of a Live Photo is not a
        // photo of its own: Drive lists it only under its still, so it gets no row here.
        if (mainPhotoLinkId == null) photoListingDao.upsertAll(listOf(
            PhotoListingEntity(
                linkId       = fileId,
                shareId      = shareId,
                volumeId     = volumeId,
                userId       = userId.id,
                captureTime  = item.dateTaken / 1000L,
                displayName  = item.displayName,
                mimeType     = item.mimeType,
                sizeBytes    = item.sizeBytes,
                revisionId   = revisionId,
                thumbnailUrl = localThumbnailUrl,
                // Both upload paths file the photo under the photos root.
                parentLinkId = shareService.photosRootLinkId(),
                // Seed the committed categories so the photo keeps them the moment it turns
                // Synced. A backed-up photo reads its categories from this row, not from the
                // device-side choice, so leaving the column empty until the next cloud refresh
                // would blank the very categories this upload just carried up.
                tagsCsv      = photoTags.sorted().joinToString(","),
                // Seed the video length straight from MediaStore (already milliseconds) so our own
                // uploads show a duration pill immediately, without waiting for the xAttr backfill.
                durationMs   = item.duration.takeIf { item.mimeType.startsWith("video/") && it > 0 },
            )
        ))
        // Also seed the in-memory thumbnail store so a CloudOnly cell paints the just-uploaded
        // thumbnail immediately (e.g. after the device copy is deleted, turning a Synced photo
        // cloud-only), without waiting for a decrypt or an app relaunch to seed it from the DB.
        localThumbnailUrl?.let { thumbnailUrlStore.put(fileId, it) }
        // The photo now has a Drive link, so a heart it was given while it lived only on the
        // device has somewhere to go. Tag 0 travels on the favourite endpoint of its own and
        // never inside the commit payload, so it is applied here instead of being merged into
        // photoTags. NonCancellable, and swallowing its own failures, because the bytes are
        // already committed: a heart that does not land is a missing heart on one photo, never a
        // failed upload and never a second attempt at one.
        withContext(NonCancellable) {
            carryFavoriteToCloud(
                userId = userId,
                localUri = item.uri,
                item = item,
                fileId = fileId,
                shareId = shareId,
                volumeId = volumeId,
                revisionId = revisionId,
            )
            // Labels put on the device photo follow it to its Drive identity, the key its Synced
            // item carries from now on.
            runCatching { photoLabels.rekeyFor(userId, item.uri, fileId) }
                .onFailure { Log.w(TAG, "uploadFile: moving labels to fileId=$fileId failed: ${it.message}") }
        }
    }

    /**
     * [item] through the Drive SDK, with the same thumbnails, SHA-1, times, tags and metadata sections
     * the app's own upload commits. When the SDK fails, a photo it may still have committed is looked for
     * on Drive first: found, it is the result; not found, an upload the SDK aborted starts once more through
     * the SDK ([eu.akoos.photos.data.sdk.uploadRetryingAbort]), and otherwise the failure stands and the
     * app's own upload runs.
     */
    private suspend fun uploadViaSdk(
        userId: UserId,
        item: LocalMediaItem,
        uploadUri: String,
        sha1Hex: String,
        xAttrMetadata: UploadXAttrMetadata,
        photoTags: Collection<Int>,
        volumeId: String,
        mainPhotoLinkId: String?,
        onProgress: ((phase: UploadPhase, doneBytes: Long, totalBytes: Long) -> Unit)?,
    ): SdkUploadedPhoto {
        val isImage = item.mimeType.startsWith("image/")
        val thumbnails = LinkedHashMap<me.proton.drive.sdk.entity.ThumbnailType, ByteArray>()
        if (isImage || item.mimeType.startsWith("video/")) {
            runCatching { generateThumbnailBytes(uploadUri, item.mimeType, THUMBNAIL_DEFAULT_MAX_PX) }.getOrNull()
                ?.let { thumbnails[me.proton.drive.sdk.entity.ThumbnailType.THUMBNAIL] = it }
        }
        val wantPhotoThumbnail = isImage &&
            (item.width > THUMBNAIL_PHOTO_MAX_PX || item.height > THUMBNAIL_PHOTO_MAX_PX || (item.width == 0 && item.height == 0))
        if (wantPhotoThumbnail) {
            runCatching { generateImageThumbnailBytes(uploadUri, item.mimeType, THUMBNAIL_PHOTO_MAX_PX, THUMBNAIL_PHOTO_MAX_BYTES) }
                .getOrNull()?.let { thumbnails[me.proton.drive.sdk.entity.ThumbnailType.PREVIEW] = it }
        }
        val sha1 = eu.akoos.photos.data.sdk.hexToBytes(sha1Hex)
        // The matching photos already on Drive, so a failure can tell a photo this upload made from
        // one that was there before (a metadata correction re-uploads under the original's name and bytes).
        val before = findUploadedOrNull(userId, item.displayName, sha1)
        val upload = eu.akoos.photos.data.sdk.SdkPhotoUpload(
            uploadUri = uploadUri,
            name = item.displayName,
            mediaType = item.mimeType,
            fileSize = item.sizeBytes,
            time = item.dateTaken.takeIf { it > 0 }?.let { Instant.ofEpochMilli(it) },
            mainPhotoUid = mainPhotoLinkId?.let { me.proton.drive.sdk.entity.LegacyNodeUid(volumeId = volumeId, linkId = it).value },
            tags = photoTags.mapNotNull { me.proton.drive.sdk.entity.PhotoTag.fromLong(it.toLong()) },
            additionalMetadata = eu.akoos.photos.data.sdk.sdkAdditionalMetadata(
                width = xAttrMetadata.displayWidth ?: item.width,
                height = xAttrMetadata.displayHeight ?: item.height,
                durationMillis = xAttrMetadata.durationMillis ?: item.duration,
                latitude = xAttrMetadata.latitude,
                longitude = xAttrMetadata.longitude,
                cameraCaptureTimeIso = xAttrMetadata.cameraCaptureTimeIso,
                cameraDevice = xAttrMetadata.cameraDevice,
                cameraOrientation = xAttrMetadata.cameraOrientation,
                subjectCoordinates = xAttrMetadata.subjectCoordinates,
                replacesLinkId = xAttrMetadata.replacesLinkId,
            ),
            thumbnails = thumbnails,
            sha1 = sha1,
            onProgress = onProgress?.let { report -> { done, total -> report(UploadPhase.Uploading, done, total) } },
            onRead = onProgress?.let { report -> { read, total -> report(UploadPhase.Encrypting, read, total) } },
            matchingBefore = before,
        )
        val result = eu.akoos.photos.data.sdk.uploadRetryingAbort(
            upload = { sdkPhotoUploadOps.upload(userId, upload) },
            afterFailure = {
                eu.akoos.photos.data.sdk.sdkUploadAfterFailure(before, findUploadedOrNull(userId, item.displayName, sha1))
            },
        )
        // Drive was told the SHA-1 of the bytes the SDK read. A photo whose bytes are not the ones the caller
        // measured and hashed is moved to Drive's trash (it is committed, so only the trash takes it), and no
        // caller records it as the copy of its file.
        val sentCount = upload.sent.count
        val sentSha1 = upload.sent.sha1
        if (sentSha1 != null && sdkSentBytesDiffer(sentCount, sentSha1, item.sizeBytes, sha1)) {
            Log.w(TAG, "uploadViaSdk: sent $sentCount bytes unlike the ${item.sizeBytes}-byte file it was given; trashing ${result.linkId}")
            withContext(NonCancellable) {
                runCatching {
                    apiProvider.get<DriveApiService>(userId).invoke {
                        trashPhotos(volumeId, eu.akoos.photos.data.api.dto.DeleteLinksRequest(listOf(result.linkId)))
                    }.valueOrThrow
                }.onFailure { Log.w(TAG, "uploadViaSdk: trashing ${result.linkId} failed: ${it.message}") }
            }
            throw UploadSourceChangedException("the SDK read other bytes than the file it was given")
        }
        return SdkUploadedPhoto(result.linkId, result.revisionId, thumbnails[me.proton.drive.sdk.entity.ThumbnailType.THUMBNAIL])
    }

    /**
     * A live photo of the library named exactly [name] whose bytes have SHA-1 [sha1Hex]: one listing lookup by
     * name and [driveContentHash] (Drive's form of the SHA-1, null when it cannot be made), then, with the SDK
     * upload route on, Drive's own duplicate lookup, which also finds a photo the listing has not caught up
     * with. Null when neither finds one or a lookup fails.
     */
    suspend fun findUploadedPhoto(userId: UserId, name: String, sha1Hex: String, driveContentHash: String?): String? {
        if (name.isEmpty() || sha1Hex.isEmpty()) return null
        if (driveContentHash != null) {
            try {
                photoListingDao.ownStreamLinkByNameAndHash(userId.id, name, driveContentHash)?.let { return it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                Log.w(TAG, "findUploadedPhoto: listing lookup failed: ${e.message}")
            }
        }
        if (!sdkRouting.isOn(eu.akoos.photos.data.sdk.SdkRoute.UPLOAD)) return null
        val sha1 = runCatching { eu.akoos.photos.data.sdk.hexToBytes(sha1Hex) }.getOrNull() ?: return null
        return findUploadedOrNull(userId, name, sha1)?.firstOrNull()?.linkId
    }

    /**
     * What an upload carries to its Drive photo, for device file [item] linked to photo [linkId] already on
     * Drive instead: the heart it had on the device, when the photo is listed, and its labels. Never throws.
     */
    suspend fun carryToExistingPhoto(userId: UserId, item: LocalMediaItem, linkId: String) = withContext(NonCancellable) {
        val listed = runCatching { photoListingDao.getByLinkId(linkId) }.getOrNull()
        if (listed != null) {
            carryFavoriteToCloud(userId, item.uri, item, linkId, listed.shareId, listed.volumeId, listed.revisionId)
        }
        runCatching { photoLabels.rekeyFor(userId, item.uri, linkId) }
            .onFailure { Log.w(TAG, "carryToExistingPhoto: moving labels to fileId=$linkId failed: ${it.message}") }
        Unit
    }

    private suspend fun findUploadedOrNull(userId: UserId, name: String, sha1: ByteArray) = try {
        sdkPhotoUploadOps.findUploaded(userId, name, sha1)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Throwable) {
        null
    }

    /**
     * Byte count of the file [uri] points at, taken straight off its descriptor.
     * [android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH] is -1, so the > 0 filter drops it
     * along with an empty descriptor. Null when the source cannot be sized at all, which leaves the
     * caller on the item's own figure.
     */
    // UNKNOWN_LENGTH (-1) is no measurement; zero is one, so an empty file is told apart from an unreadable one.
    private fun sourceSizeBytes(uri: Uri): Long? = runCatching {
        context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
    }.getOrNull()?.takeIf { it >= 0L }

    /** Hex SHA-1 of every byte [uri] holds, read start to end; stops when its coroutine is cancelled. */
    private suspend fun sha1HexCancellable(uri: String): String? {
        val input = context.contentResolver.openInputStream(Uri.parse(uri)) ?: return null
        val digest = java.security.MessageDigest.getInstance("SHA-1")
        input.use { stream ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                kotlin.coroutines.coroutineContext.ensureActive()
                val read = stream.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Applies the favourite the user gave [localUri] to the photo it was just uploaded as, through
     * the same endpoint every other favourite goes through. A no-op when the file was never
     * favourited, which is one DataStore read and no network.
     *
     * Runs after the commit and after the listing row exists, so the favourite lands on a photo that
     * is already the user's and the local row it mirrors into is there to receive it. Every failure
     * is logged and dropped: nothing here may disturb an upload that has already succeeded.
     *
     * The device-side entry comes out once the tag is on Drive, and only then. The photo is backed up
     * now, so its heart is read off the tag alone and the entry answers for nothing; holding on to it
     * until the tag is really there is what keeps a rejected write from losing the favourite outright.
     */
    private suspend fun carryFavoriteToCloud(
        userId: UserId,
        localUri: String,
        item: LocalMediaItem,
        fileId: String,
        shareId: String,
        volumeId: String,
        revisionId: String,
    ) {
        try {
            val favorites = context.settingsDataStore.data.first()[SettingsKeys.FAVORITE_IDS]
                ?: emptySet()
            if (localUri !in favorites) return
            val ok = cloudTrashService.get().setCloudFavorite(
                userId,
                CloudPhoto(
                    linkId       = fileId,
                    shareId      = shareId,
                    volumeId     = volumeId,
                    captureTime  = item.dateTaken / 1000L,
                    displayName  = item.displayName,
                    mimeType     = item.mimeType,
                    sizeBytes    = item.sizeBytes,
                    thumbnailUrl = null,
                    revisionId   = revisionId,
                ),
                favorite = true,
            )
            if (ok) {
                context.settingsDataStore.edit { prefs ->
                    val current = prefs[SettingsKeys.FAVORITE_IDS] ?: emptySet()
                    if (localUri in current) prefs[SettingsKeys.FAVORITE_IDS] = current - localUri
                }
            }
            Log.d(TAG, "uploadFile: favourite carried to fileId=$fileId ok=$ok")
        } catch (e: Throwable) {
            Log.w(TAG, "uploadFile: carrying the favourite to fileId=$fileId failed: ${e.message}")
        }
    }

    /** Serialises read-modify-write on the PENDING_ORPHAN_DELETES set so a concurrent enqueue
     *  (a second failed upload) and the retry-drain don't clobber each other's edits. */
    private val orphanQueueMutex = Mutex()

    /**
     * Records a "shareId|linkId" pair whose best-effort orphan delete just failed, so a later pass
     * can retry it. Capped at [SettingsKeys.PENDING_ORPHAN_DELETES_MAX]: once full, the new entry is
     * dropped rather than growing the set unbounded on a persistent failure.
     */
    private suspend fun enqueuePendingOrphanDelete(shareId: String, linkId: String) {
        orphanQueueMutex.withLock {
            context.settingsDataStore.edit { p ->
                val existing = p[SettingsKeys.PENDING_ORPHAN_DELETES] ?: emptySet()
                val entry = "$shareId|$linkId"
                if (entry in existing || existing.size < SettingsKeys.PENDING_ORPHAN_DELETES_MAX) {
                    p[SettingsKeys.PENDING_ORPHAN_DELETES] = existing + entry
                }
            }
        }
    }

    /**
     * Drains [SettingsKeys.PENDING_ORPHAN_DELETES], retrying the share-scoped delete for each queued
     * node. An entry is removed only once the server confirms the delete; a still-failing one is left
     * for the next pass. Cheap when the set is empty (one DataStore read, no network). Called at the
     * start of an upload pass so a cleanup that failed earlier eventually completes without stranding
     * an invisible orphan node on Drive.
     */
    suspend fun retryPendingOrphanDeletes(userId: UserId) {
        val queued = context.settingsDataStore.data.first()[SettingsKeys.PENDING_ORPHAN_DELETES]
            ?: emptySet()
        if (queued.isEmpty()) return
        Log.d(TAG, "retryPendingOrphanDeletes: draining ${queued.size} queued orphan delete(s)")
        val manager = apiProvider.get<DriveApiService>(userId)
        for (entry in queued) {
            val sep = entry.indexOf('|')
            if (sep <= 0 || sep == entry.length - 1) {
                // Malformed entry (should not happen); drop it so it can't wedge the drain.
                removePendingOrphanDelete(entry)
                continue
            }
            val shareId = entry.substring(0, sep)
            val linkId = entry.substring(sep + 1)
            runCatching {
                manager.invoke {
                    deleteLinks(shareId, eu.akoos.photos.data.api.dto.DeleteLinksRequest(listOf(linkId)))
                }.valueOrThrow
            }.onSuccess {
                removePendingOrphanDelete(entry)
                Log.d(TAG, "retryPendingOrphanDeletes: cleaned orphan $linkId")
            }.onFailure { Log.w(TAG, "retryPendingOrphanDeletes: retry for $linkId failed: ${it.message}") }
        }
    }

    /** Removes a single "shareId|linkId" entry from PENDING_ORPHAN_DELETES after its delete lands. */
    private suspend fun removePendingOrphanDelete(entry: String) {
        orphanQueueMutex.withLock {
            context.settingsDataStore.edit { p ->
                val existing = p[SettingsKeys.PENDING_ORPHAN_DELETES] ?: emptySet()
                p[SettingsKeys.PENDING_ORPHAN_DELETES] = existing - entry
            }
        }
    }

    /**
     * Generates a JPEG thumbnail from the given media URI. Downscales the image so the
     * longest edge is at most [maxPx] pixels (default 512), then compresses to JPEG at 80 %.
     * Returns null for non-image/video MIME types, when the content resolver cannot open
     * the stream, or when decoding fails.
     */
    private fun generateThumbnailBytes(uri: String, mimeType: String, maxPx: Int = 512): ByteArray? {
        val maxBytes = if (maxPx <= THUMBNAIL_DEFAULT_MAX_PX) THUMBNAIL_DEFAULT_MAX_BYTES else THUMBNAIL_PHOTO_MAX_BYTES
        return when {
            mimeType.startsWith("video/") -> generateVideoThumbnailBytes(uri, maxPx, maxBytes)
            mimeType.startsWith("image/") -> generateImageThumbnailBytes(uri, mimeType, maxPx, maxBytes)
            else -> null
        }
    }

    private fun generateVideoThumbnailBytes(uri: String, maxPx: Int, maxBytes: Int): ByteArray? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            val androidUri = Uri.parse(uri)
            if (androidUri.scheme == "file") {
                retriever.setDataSource(androidUri.path ?: return@runCatching null)
            } else {
                retriever.setDataSource(context, androidUri)
            }
            // Grab the first decodable frame. Try a sync frame near 1s, then frame 0, then ANY frame
            // (OPTION_CLOSEST, not just a keyframe) at 0 and near the middle — a clip with no early
            // keyframe, an unusual codec, or a very short duration still yields a thumbnail instead
            // of silently producing none.
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L
            val rawFrame = retriever.getFrameAtTime(1_000_000 /* 1s */, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: retriever.getFrameAtTime(0)
                ?: retriever.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)
                ?: (if (durationMs > 0) retriever.getFrameAtTime(durationMs * 500L, MediaMetadataRetriever.OPTION_CLOSEST) else null)
            if (rawFrame == null) {
                Log.w(TAG, "generateVideoThumbnailBytes: no decodable frame for $uri (durationMs=$durationMs)")
                return@runCatching null
            }
            // Upload the RAW frame in storage orientation — do NOT rotate it. Drive web rotates the
            // thumbnail by the container's rotation tag at display time (the same way it rotates the
            // video itself), so pre-rotating here double-rotates it and shows it sideways on the web.
            // Matches the official client (ThumbnailUtils.createVideoThumbnail keeps the raw frame).
            val frame = rawFrame
            val scaled = if (frame.width > maxPx || frame.height > maxPx) {
                val scale = maxPx.toFloat() / maxOf(frame.width, frame.height)
                val sw = (frame.width * scale).toInt().coerceAtLeast(1)
                val sh = (frame.height * scale).toInt().coerceAtLeast(1)
                Bitmap.createScaledBitmap(frame, sw, sh, true).also {
                    if (it !== frame) frame.recycle()
                }
            } else frame
            compressJpegToBudget(scaled, maxBytes).also { scaled.recycle() }
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrElse { e ->
        Log.w(TAG, "generateVideoThumbnailBytes failed for $uri: ${e.message}")
        null
    }

    private fun generateImageThumbnailBytes(uri: String, mimeType: String, maxPx: Int, maxBytes: Int): ByteArray? {
        return runCatching {
            val androidUri = Uri.parse(uri)
            // Decode through a SEEKABLE file descriptor, not an InputStream. RAW/DNG decoding needs
            // random access to reach the embedded preview, so decodeStream returns null for them while
            // decodeFileDescriptor succeeds — this is what lets a RAW image get a thumbnail at all (the
            // official client decodes the same way). The fd path is a strict superset for JPEG/PNG/HEIC.
            context.contentResolver.openFileDescriptor(androidUri, "r")?.use { pfd ->
                val fd = pfd.fileDescriptor
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFileDescriptor(fd, null, opts)
                if (opts.outMimeType == null) return extraFormatThumbnailBytes(androidUri, maxPx, maxBytes)
                val w = opts.outWidth.coerceAtLeast(1)
                val h = opts.outHeight.coerceAtLeast(1)
                var sample = 1
                var tw = w; var th = h
                while (tw / 2 >= maxPx || th / 2 >= maxPx) { sample *= 2; tw = w / sample; th = h / sample }

                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
                val sampled = BitmapFactory.decodeFileDescriptor(fd, null, decodeOpts)
                    ?: return extraFormatThumbnailBytes(androidUri, maxPx, maxBytes)

                val scaledBitmap = if (sampled.width > maxPx || sampled.height > maxPx) {
                    val scale = maxPx.toFloat() / maxOf(sampled.width, sampled.height)
                    val scaled = Bitmap.createScaledBitmap(
                        sampled,
                        (sampled.width * scale).toInt().coerceAtLeast(1),
                        (sampled.height * scale).toInt().coerceAtLeast(1),
                        true,
                    )
                    if (scaled !== sampled) sampled.recycle()
                    scaled
                } else sampled

                // EXIF orientation rebake — BitmapFactory.decodeFileDescriptor returns raw sensor
                // pixels and never auto-rotates, so bake the orientation into EVERY image (incl. RAW,
                // whose embedded preview is also in sensor orientation). The saved thumbnail JPEG
                // carries no EXIF tag, so without this a portrait phone photo with EXIF 90° renders
                // sideways on Drive Web (which shows the thumbnail pixels as-is). ExifInterface reads
                // the orientation tag for JPEG / HEIC / RAW alike.
                val orientation = runCatching {
                    context.contentResolver.openInputStream(androidUri)?.use {
                        androidx.exifinterface.media.ExifInterface(it).getAttributeInt(
                            androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                            androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL,
                        )
                    } ?: androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL
                }.getOrDefault(androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL)

                val bitmap = applyExifRotationToBitmap(scaledBitmap, orientation)
                compressJpegToBudget(bitmap, maxBytes).also { bitmap.recycle() }
            }
        }.getOrElse { e ->
            Log.w(TAG, "generateThumbnailBytes: failed for $uri — ${e.message}")
            null
        }
    }

    /** The thumbnail of a still only the app's own decoders read (JPEG XL, a RAW Android cannot decode), already upright. */
    private fun extraFormatThumbnailBytes(uri: Uri, maxPx: Int, maxBytes: Int): ByteArray? {
        val bitmap = eu.akoos.photos.data.image.ExtraStillDecode.decodeUri(context, uri, maxPx) ?: return null
        return compressJpegToBudget(bitmap, maxBytes).also { bitmap.recycle() }
    }

    /** Returns [bitmap] rotated/mirrored to its display orientation. Recycles the input
     *  when a new bitmap is allocated. Covers the 8 standard EXIF orientation tags. */
    private fun applyExifRotationToBitmap(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = android.graphics.Matrix()
        when (orientation) {
            androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL -> return bitmap
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f); matrix.preScale(-1f, 1f)
            }
            androidx.exifinterface.media.ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f); matrix.preScale(-1f, 1f)
            }
            else -> return bitmap
        }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

}

/**
 * Deletes a cancelled upload's draft through [delete], tracked so nothing is lost to a process death on the
 * way: [record] queues the retry entry first and [forget] drops it only once the delete landed. Waits at
 * most [timeoutMs] for the delete; on a timeout or a failure the entry stays for the next upload pass.
 * True when the draft was deleted.
 */
internal suspend fun deleteDraftTracked(
    record: suspend () -> Unit,
    forget: suspend () -> Unit,
    delete: suspend () -> Unit,
    timeoutMs: Long,
): Boolean {
    runCatching { record() }
    val dropped = withTimeoutOrNull(timeoutMs) { runCatching { delete() }.isSuccess } == true
    if (dropped) runCatching { forget() }
    return dropped
}

/**
 * Whether an SDK upload read other bytes than its file: [sentCount] bytes hashing to [sentSha1], against the
 * [expectedBytes] measured and the [expectedSha1] the caller recorded. Pure.
 */
internal fun sdkSentBytesDiffer(sentCount: Long, sentSha1: ByteArray, expectedBytes: Long, expectedSha1: ByteArray): Boolean =
    sentCount != expectedBytes || !sentSha1.contentEquals(expectedSha1)

/**
 * Whether an upload may go through the Drive SDK at all: not while a draft of the app's own upload waits on
 * Drive ([ownDraftPending]), which only that path can finish, and not for a photo with no capture date or one
 * before 1970 ([dateTakenMs] not above zero), which the SDK would file under the upload moment instead.
 */
internal fun sdkMayUpload(dateTakenMs: Long, ownDraftPending: Boolean): Boolean = !ownDraftPending && dateTakenMs > 0
