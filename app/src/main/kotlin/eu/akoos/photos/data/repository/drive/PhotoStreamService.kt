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

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.work.WorkManager
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import me.proton.core.domain.entity.UserId
import me.proton.core.network.data.ApiProvider
import me.proton.core.network.domain.ApiManager
import eu.akoos.photos.data.api.DriveApiService
import eu.akoos.photos.data.api.dto.PhotoLinkDto
import eu.akoos.photos.data.api.dto.PhotoLinksResponse
import eu.akoos.photos.data.crypto.DriveCryptoHelper
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.dao.AlbumPhotoMembershipDao
import eu.akoos.photos.data.db.dao.CloudAlbumDao
import eu.akoos.photos.data.db.dao.ListingSweepSnapshotDao
import eu.akoos.photos.data.db.dao.PhotoListingDao
import eu.akoos.photos.data.db.entity.AlbumPhotoMembershipEntity
import eu.akoos.photos.data.db.entity.PhotoListingDisplayRow
import eu.akoos.photos.data.db.entity.keepingGpsCheckOf
import eu.akoos.photos.data.db.entity.toCloudPhotos
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.sdk.toListedPhotoFacts
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.DriveNotFoundException
import eu.akoos.photos.util.FreshQueryGate
import eu.akoos.photos.util.combineSqlChunks
import eu.akoos.photos.util.flatMapSqlChunks
import eu.akoos.photos.util.forEachSqlChunk
import eu.akoos.photos.util.retryBackoffMs
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "PhotoStreamSvc"

private const val PHOTO_LISTING_TABLE = "photo_listing"

/** Wait after a change before the listing is read again, so the several writes one step of a refresh
 *  or a backup makes land in one read. The sync-row copy waits as long. */
internal const val CLOUD_LISTING_SETTLE_MS = 250L

/**
 * Shortest pause between the end of one change-driven read of the listing and the start of the next.
 * A read of a large library can take longer than this, so the pause runs from the end of the read
 * rather than its start: however fast the table is written, there is an idle gap between two
 * whole-library reads.
 */
internal const val CLOUD_LISTING_MIN_INTERVAL_MS = 1_000L

/** How long the listing outlives its last collector, so moving between screens reuses it instead of
 *  reading again. After that it is dropped. The gallery feed keeps the same window. */
internal const val CLOUD_LISTING_STOP_TIMEOUT_MS = 5_000L

/**
 * Window in which a just-recorded upload (in [RecentUploadsTracker]) is protected from the
 * delete-missing cleanup of [PhotoStreamService.refreshCloudPhotos], even though the photo stream
 * API responded successfully without listing it.
 *
 * Why the window has to be this large: after this app uploads a photo it exists on Drive at once,
 * but the photo-stream LISTING is eventually consistent — the new linkId takes a few seconds
 * (sometimes longer on a busy backend or a large library) to appear in the index. A refresh that
 * runs inside that gap wouldn't find the fresh upload in the listing and would prune it as
 * "deleted", flickering its green cloud badge off until the next refresh re-added it. 90s
 * comfortably clears the worst observed indexing lag: too SHORT flickers every fresh upload; too
 * long only delays the rare "upload then immediately delete on Drive" case — deleting any older
 * photo still prunes on the very next refresh, since it isn't a recent upload.
 */
private const val UPLOAD_PROTECTION_WINDOW_MS: Long = 90L * 1000L

/**
 * How long a just-trashed photo is kept out of the refresh upsert. Covers the server-side
 * eventual-consistency window where the photo stream still lists a photo the user already
 * trashed; comfortably longer than [UPLOAD_PROTECTION_WINDOW_MS] since trash propagation is the
 * slower of the two. After this, a still-listed linkId is assumed to be a genuine re-add (e.g.
 * restored from Drive web) and is allowed back in.
 */
private const val TRASH_PROTECTION_WINDOW_MS: Long = 3L * 60L * 1000L

/**
 * Number of link stubs processed per metadata/thumbnail/CKP/build/upsert pass inside the
 * full-refresh loop. The listing pagination still pulls 500 small stubs per page, but the
 * heavy per-link work runs in sub-batches of this size so the transient maps (link details,
 * thumbnail URLs, content-key packets, built entities) only ever hold one batch at a time
 * and are released before the next. Bounding the live set this way is what keeps a
 * thousands-of-photos library from inflating tens of MB of simultaneous transient heap and
 * pushing the device into OutOfMemoryError on a fresh-login full refresh.
 *
 * 100 keeps the network round-trips coarse enough (the batch endpoints already chunk to 50
 * internally) while staying an order of magnitude below the heap pressure that triggered the
 * crash, and stays a clean multiple of the per-batch crypto-pacing chunk (10) below.
 */
private const val REFRESH_BATCH = 100

/**
 * Per-page retry budget for the full listing walk. A single photo-stream page that fails
 * transiently (a network blip, a brief 5xx) is retried this many times with a short backoff
 * before the walk pauses — so a momentary hiccup mid-library doesn't truncate the listing and
 * leave older photos unfetched until the next launch. A persistent failure still falls through,
 * and the saved cursor lets the next run resume from the same page.
 */
private const val PHOTO_PAGE_MAX_ATTEMPTS = 3
private const val PHOTO_PAGE_RETRY_BASE_MS: Long = 800L
// When a listing page still throws after fetchPhotoPageWithRetry's short per-page backoff (a
// sustained rate-limit), the walk waits the page out on this slower OUTER backoff — honouring the
// server's Retry-After when present — and resumes the SAME page from the saved cursor. The counter
// resets after every page that succeeds, so a large library completes however many pages need a
// wait; only one page that keeps failing past MAX_LISTING_PAGE_RETRIES retries (server truly down) gives
// up for this pass, with the cursor preserved so a later run continues.
private const val MAX_LISTING_PAGE_RETRIES = 6
private const val STREAM_RESUME_BASE_MS: Long = 30_000L
private const val STREAM_RESUME_MAX_MS: Long = 180_000L
// Gap between successful listing pages. The listing only fetches light link ids, so a modest pace
// keeps it fast while easing the burst that trips Proton's rate-limit on large libraries.
private const val LISTING_PAGE_DELAY_MS: Long = 400L

private const val SERIALIZATION_PATH_MARKER = "at path: "
private const val SERIALIZATION_INPUT_MARKER = "JSON input:"
private const val SERIALIZATION_PATH_MAX = 80

/**
 * The two parts of a serialization failure that name code rather than data: the exception type and
 * the `at path: $.Field` trailer kotlinx.serialization appends, which is built from DTO field names
 * and array indices and so pinpoints which photo field tripped the parse.
 *
 * Nothing else survives, because the rest of the message is not safe for a dump a tester pastes into
 * a public issue: a decoding failure appends a raw `JSON input:` excerpt of the body that failed,
 * and a Drive listing page carries link ids, share ids and encrypted names. The excerpt is cut off
 * before the trailer is looked for, so a body that happens to contain the trailer's own text cannot
 * supply the path either.
 */
internal fun serializationFailureDetail(cause: Throwable): String {
    val type = cause.javaClass.simpleName
    val head = cause.message.orEmpty().substringBefore(SERIALIZATION_INPUT_MARKER)
    val markerAt = head.indexOf(SERIALIZATION_PATH_MARKER)
    if (markerAt < 0) return type
    val path = head.substring(markerAt + SERIALIZATION_PATH_MARKER.length)
        .takeWhile { !it.isWhitespace() }
        .take(SERIALIZATION_PATH_MAX)
    // Only kotlinx's own path expression is kept; anything else after the marker is free text.
    return if (path.startsWith('$')) "$type at $path" else type
}

/** Privacy-safe one-line description of a listing error for the diagnostics buffer: exception type,
 *  the ProtonCore error variant, the HTTP status, and the Retry-After (seconds) when present. Never
 *  the message body, ids, or any account data. */
private fun listingErrorDetail(e: Throwable): String {
    val apiError = (e as? me.proton.core.network.domain.ApiException)?.error
    val http = apiError as? me.proton.core.network.domain.ApiResult.Error.Http
    return buildString {
        append(e.javaClass.simpleName)
        if (apiError != null) append('/').append(apiError.javaClass.simpleName)
        if (http != null) append("/http=").append(http.httpCode)
        // A Parse error's cause (a SerializationException) names the DTO field that didn't match, so
        // a tester log pinpoints which photo field tripped the listing parse. Only the exception type
        // and that field path go in; the rest of the message carries an excerpt of the page body.
        (apiError as? me.proton.core.network.domain.ApiResult.Error.Parse)?.cause?.let {
            append("/cause=").append(serializationFailureDetail(it))
        }
        val ra = http?.retryAfter?.inWholeSeconds
        if (ra != null && ra > 0) append("/retryAfter=").append(ra).append('s')
    }
}

/** Only a clearly-permanent auth failure (401/403) is worth abandoning the listing for — a retry
 *  can't fix those. Every other error is waited out and resumed, since completing the listing is
 *  what makes the whole library load and the saved cursor makes a retry safe. */
private fun isPermanentListingError(e: Throwable): Boolean {
    val http = (e as? me.proton.core.network.domain.ApiException)?.error
        as? me.proton.core.network.domain.ApiResult.Error.Http ?: return false
    return http.httpCode == 401 || http.httpCode == 403
}

// The two Proton body codes the events endpoint uses to refuse an anchor outright rather than fail
// to answer: the request cannot be satisfied at all (2000), or the anchor names something the
// server no longer holds (2501). The official Drive client stops its event loop and refreshes the
// volume on exactly these two, since no number of retries turns either into a working feed.
private const val EVENT_ANCHOR_INVALID_REQUIREMENTS = 2000
private const val EVENT_ANCHOR_NOT_EXISTS = 2501

/**
 * Whether [e] carries one of the body codes that names an unusable anchor, so a log can separate a
 * refusal the server spelled out from one taken on the safe default below.
 *
 * Read from Proton's own code rather than the HTTP status, which is an ordinary 4xx that a dozen
 * unrelated validation failures also produce.
 */
internal fun isKnownFatalEventAnchorCode(e: Throwable): Boolean {
    val http = (e as? me.proton.core.network.domain.ApiException)?.error
        as? me.proton.core.network.domain.ApiResult.Error.Http ?: return false
    return http.proton?.code == EVENT_ANCHOR_INVALID_REQUIREMENTS ||
        http.proton?.code == EVENT_ANCHOR_NOT_EXISTS
}

/**
 * Whether an event-feed failure means the stored anchor has to go, so the next pass re-arms from a
 * full refresh instead of replaying a call that can only fail the same way.
 *
 * The default follows the asymmetry rather than the list of known codes. Clearing an anchor that
 * was in fact fine costs one extra full walk, once. Keeping one the server has stopped accepting
 * costs the incremental feed permanently: every pass re-sends it, fails, re-walks the whole
 * library, and the cheap path never runs again. So any API failure that is not recognisably
 * temporary resets, whether or not its code is one of the two named above.
 *
 * Two failures keep the anchor. A transient one (no connectivity, a 429, a 5xx) is the server
 * saying "not now", not "not this anchor", and turning a blip into a full re-walk is the outcome
 * least worth risking. A throwable that is not an API failure at all (a local write, a decode)
 * never reached the endpoint, so it carries no evidence about the anchor and must not be read as
 * though it did.
 */
internal fun shouldResetEventAnchor(e: Throwable): Boolean {
    if (eu.akoos.photos.util.isTransientApiError(e)) return false
    // Being offline is evidence about the connection, not the anchor. It reads as non-transient so a
    // retry loop stops, but here it must still keep the anchor rather than force a full re-walk once
    // the network returns.
    if (eu.akoos.photos.util.isOfflineError(e)) return false
    return e is me.proton.core.network.domain.ApiException
}

/**
 * Whether a failure is the connection's rather than an answer about the request: no route (offline, a
 * DNS lookup that found nothing), a dropped or timed-out connection, a rate limit or a 5xx. The whole
 * cause chain is read, since the event feed's own path, its SDK route and the volume lookup before them
 * each wrap the network error in their own way.
 */
internal fun isConnectionFailure(e: Throwable): Boolean =
    generateSequence(e) { it.cause?.takeIf { cause -> cause !== it } }.take(6).any { cause ->
        eu.akoos.photos.util.isTransientApiError(cause) ||
            eu.akoos.photos.util.isOfflineError(cause) ||
            cause is java.io.IOException ||
            cause is me.proton.drive.sdk.SdkHttpClientException.Connection ||
            cause is me.proton.drive.sdk.SdkHttpClientException.Timeout
    }

/** What an incremental refresh does once its pass failed, decided by [eventFeedFailureAction]. */
internal enum class EventFeedFailureAction {
    /** Keep the anchor and read the feed again on the next pass, with no full refresh. */
    RETRY_INCREMENTAL,

    /** Drop the anchor the server refused and recover through a full refresh. */
    RESET_ANCHOR_AND_REFRESH,

    /** Keep the anchor and catch up through a full refresh. */
    FULL_REFRESH,
}

/**
 * A connection failure ([isConnectionFailure]) keeps the anchor and retries the feed: being offline or
 * rate-limited says nothing about the anchor or the library, and a full walk of a large library over a
 * flaky connection is the costliest answer there is. A refusal of the anchor ([shouldResetEventAnchor])
 * resets it; anything else falls back to a full refresh with the anchor kept.
 */
internal fun eventFeedFailureAction(e: Throwable): EventFeedFailureAction = when {
    isConnectionFailure(e) -> EventFeedFailureAction.RETRY_INCREMENTAL
    shouldResetEventAnchor(e) -> EventFeedFailureAction.RESET_ANCHOR_AND_REFRESH
    else -> EventFeedFailureAction.FULL_REFRESH
}

/** Whether a fallback full refresh may start at [nowMs]: none started yet ([lastMs] 0), or the last one at
 *  least [cooldownMs] before. */
internal fun fallbackRefreshDue(nowMs: Long, lastMs: Long, cooldownMs: Long): Boolean =
    lastMs <= 0L || nowMs - lastMs >= cooldownMs

/**
 * Whether a full refresh can keep [row] as stored for the listed [stub] without fetching its link
 * details, thumbnail address and content key packet again: the row is fully built, the listing still
 * names the same content (hash), capture second and tags, its name digest is recorded, and its thumbnail
 * is either decrypted on disk ([thumbnailCached]) or ready for the lazy decrypt. A decrypted thumbnail
 * whose file is gone is not current, so the row goes through the pass that clears it.
 *
 * The listing carries no name, so a rename made on another client is not seen here: the event feed
 * delivers it, and a full refresh with no armed feed or a forced one fetches every row.
 */
internal fun listingRowUpToDate(
    stub: PhotoLinkDto,
    row: eu.akoos.photos.data.db.dao.ListingRefreshStamp?,
    thumbnailCached: (String?) -> Boolean,
): Boolean {
    if (row == null || row.revisionId.isEmpty() || row.nameFingerprint == null) return false
    if (stub.contentHash.isNullOrEmpty() || stub.contentHash != row.contentHash) return false
    if ((stub.captureTime ?: 0L) != row.captureTime) return false
    if (sortedTagsCsv(stub.tags.orEmpty()) != sortedTagsCsv(row.tagsCsv.split(',').mapNotNull { it.toIntOrNull() })) {
        return false
    }
    val thumbnailOnDisk = row.thumbnailUrl != null && thumbnailCached(row.thumbnailUrl)
    if (row.thumbnailUrl != null && !thumbnailOnDisk) return false
    return thumbnailOnDisk || row.lazyThumbnailReady
}

private fun sortedTagsCsv(tags: List<Int>): String = tags.sorted().joinToString(",")

/**
 * The Link.State the Proton API reports for a photo in the trash, as opposed to STATE_ACTIVE = 1.
 * Values match the official Drive client (LinkDto.STATE_ACTIVE / STATE_TRASHED).
 */
internal const val LINK_STATE_TRASHED = 2

/**
 * Whether a volume event means the photo has left this user's active stream. A hard delete arrives
 * as [eventType] 0; a "delete" on any Proton client only trashes first (emptying the trash later is
 * the hard delete), and a trash arrives as an ordinary update carrying [LINK_STATE_TRASHED]. Both
 * take the photo out of the listing the full walk reconciles against, so the feed removes it rather
 * than re-adding it from the update that announced the trash.
 */
internal fun isStreamRemovalEvent(eventType: Int, linkState: Int?): Boolean =
    eventType == 0 || linkState == LINK_STATE_TRASHED

/** How long to wait before re-trying a failed listing page: the server's Retry-After when it sent
 *  one (so we back off exactly as asked), otherwise an escalating, capped backoff. */
private fun listingRetryWaitMs(e: Throwable, attempt: Int): Long {
    val serverWait = ((e as? me.proton.core.network.domain.ApiException)?.error
        as? me.proton.core.network.domain.ApiResult.Error.Http)
        ?.retryAfter?.inWholeMilliseconds?.takeIf { it > 0 }
    val backoff = minOf(STREAM_RESUME_BASE_MS shl (attempt - 1), STREAM_RESUME_MAX_MS)
    return (serverWait ?: backoff).coerceAtMost(STREAM_RESUME_MAX_MS)
}

/**
 * Which of [candidateIds] the refresh sweep may delete: those no protection set claims.
 *
 * Shared by both sweep sites so they can never drift apart on what counts as protected. A row
 * survives if ANY of [protectedIdSets] holds it, which is what lets each site name its own
 * reasons (the server listing, in-flight uploads, un-detailed stubs) without restating the rule.
 *
 * [candidateIds] must already be scoped to the user's own volume: a row on another volume can
 * never appear in a keep-set built from the own-volume stream walk, so offering it here would
 * mark it removable every single pass.
 */
internal fun removableListingIds(
    candidateIds: Collection<String>,
    vararg protectedIdSets: Set<String>,
): List<String> = candidateIds.filterNot { id -> protectedIdSets.any { id in it } }

/**
 * Where one listing page leaves the walk.
 *
 * Only [Exhausted] means the server has nothing after this point, and only [Exhausted] may credit
 * the pass as having listed the whole library. The distinction is the difference between pruning
 * photos the server really dropped and pruning every photo past the point a walk happened to stop.
 */
internal sealed interface ListingPageVerdict {
    /** Links came back ending on a cursor the walk has not queried yet, so it continues. */
    data class Advance(val nextCursor: String) : ListingPageVerdict

    /** An empty page: the one answer that proves there is nothing further to list. */
    data object Exhausted : ListingPageVerdict

    /**
     * The page ends on the very cursor it was queried with, which would walk the same page forever.
     * The walk stops, but it stopped SHORT of the library's end with every older photo still
     * unlisted, so this is a failure that happens to be survivable, never a completed listing.
     */
    data object CursorStalled : ListingPageVerdict
}

/**
 * Classify a page by its link ids and the cursor that fetched it.
 *
 * A short page is deliberately [Advance], not [Exhausted]: the photos timeline endpoint carries no
 * More/AnchorID and can answer with fewer links than asked while more still follow, so treating a
 * short page as the end is what truncated large libraries mid-listing.
 */
internal fun listingPageVerdict(
    pageLinkIds: List<String>,
    queriedCursor: String?,
): ListingPageVerdict {
    val nextCursor = pageLinkIds.lastOrNull() ?: return ListingPageVerdict.Exhausted
    return if (nextCursor == queriedCursor) ListingPageVerdict.CursorStalled
    else ListingPageVerdict.Advance(nextCursor)
}

/**
 * The two answers one refresh pass gives about its own completeness. They are kept apart because
 * they fail for different reasons and are trusted for different things.
 */
internal data class RefreshPassOutcome(
    /**
     * The listing walk reached its end during this pass — whether it started from the newest photo
     * or resumed a saved cursor.
     *
     * Gates clearing the resume cursor (nothing is left to resume), running the sweep, and arming
     * the event anchor. All three turn on which links the LISTING named. The sweep needs no more
     * than this because the candidate set it consumes was materialised before the walk began and
     * only ever shrinks by what the SERVER returned, so pagination ending is precisely the moment
     * its remainder means "absent from the library", and nothing done to a row afterwards can
     * change which links the listing named.
     */
    val paginationComplete: Boolean,
    /**
     * Additionally, every detail batch processed.
     *
     * Gates the stored complete flag, which promises the DB holds the whole library in full. A
     * failed batch breaks that promise even though the listing itself was whole, since it left a
     * region of rows as bare stubs.
     */
    val detailComplete: Boolean,
)

/**
 * Sets the sticky "listed at least once" flag [key] and returns whether it was not set before: the first
 * complete listing since the account was signed in on this install.
 */
internal fun MutablePreferences.markListingEverComplete(key: Preferences.Key<Boolean>): Boolean {
    val first = this[key] != true
    this[key] = true
    return first
}

/**
 * Whether a complete listing queues the one-off display pair repair: the first complete listing, or any
 * complete listing in an app version ([versionCode]) the repair has not started in yet, as after an update.
 */
internal fun Preferences.pairRepairDue(firstComplete: Boolean, versionCode: Int): Boolean =
    firstComplete || this[SettingsKeys.PAIR_REPAIR_RAN_FOR_VERSION] != versionCode

internal fun refreshPassOutcome(paginationComplete: Boolean, failedBatches: Int) = RefreshPassOutcome(
    paginationComplete = paginationComplete,
    detailComplete = paginationComplete && failedBatches == 0,
)

/**
 * The listing copies behind [PhotoStreamService.observeCloudPhotos], one per user, each shared by
 * every collector of that user through one StateFlow.
 *
 * [changes] signals a write to the table and also emits once as soon as it listens, the way Room's
 * invalidation flow does; [read] loads one user's listing. The first read runs as soon as the
 * listener is in place. After that a burst of writes settles into one read, a change-driven read
 * starts [CLOUD_LISTING_MIN_INTERVAL_MS] after the previous read ended at the earliest, and a write
 * landing during a read is always read afterwards. Reads never overlap, a re-read equal to the held
 * copy does not reach collectors again, and a failed read keeps the held copy and is retried after a
 * pause. The copy is dropped [CLOUD_LISTING_STOP_TIMEOUT_MS] after the last collector leaves.
 */
internal class CloudListingSource<T : Any>(
    private val scope: CoroutineScope,
    private val changes: () -> Flow<Unit>,
    private val read: suspend (userId: String) -> T,
    private val onReadFailure: (Throwable) -> Unit = {},
) {
    private val users = ConcurrentHashMap<String, UserListing>()

    /** [userId]'s listing, kept current as the table changes. A new collector gets the copy already
     *  held at once, which can trail a write still settling. */
    fun observe(userId: String): Flow<T> = users.computeIfAbsent(userId) { UserListing(it) }.shared

    private inner class UserListing(userId: String) {
        private val gate = FreshQueryGate(scope) { read(userId) }

        private val latest: StateFlow<T?> = channelFlow<T> {
            // Subscribed before the first read can finish, so no result is missed.
            launch(start = CoroutineStart.UNDISPATCHED) { gate.results.collect { send(it) } }
            val pending = Channel<Unit>(Channel.CONFLATED)
            launch {
                flow { emitAll(changes()) }
                    .retryWhen { cause, attempt ->
                        // A write made while nothing listens goes unsignalled, so read what the
                        // table holds now and listen again after a pause.
                        onReadFailure(cause)
                        pending.trySend(Unit)
                        delay(retryBackoffMs(attempt))
                        true
                    }
                    .collect { pending.trySend(Unit) }
            }
            // Runs from the end of each read for the minimum interval; null until the first.
            var interval: Job? = null
            var failedReads = 0L
            while (true) {
                pending.receive()
                // The first signal means the listener is in place, so the first read runs at once.
                if (interval != null) {
                    delay(CLOUD_LISTING_SETTLE_MS)
                    interval.join()
                    // A write signalled before the read begins is in what the read sees.
                    pending.tryReceive()
                }
                try {
                    gate.fresh()
                    failedReads = 0L
                } catch (e: Throwable) {
                    // Out of memory is no failure to retry: the next whole read would run out again.
                    if (e is VirtualMachineError || e is kotlinx.coroutines.CancellationException) throw e
                    ensureActive()
                    onReadFailure(e)
                    val pauseMs = retryBackoffMs(failedReads++)
                    launch {
                        delay(pauseMs)
                        pending.trySend(Unit)
                    }
                }
                interval = launch { delay(CLOUD_LISTING_MIN_INTERVAL_MS) }
            }
        }.stateIn(
            scope,
            SharingStarted.WhileSubscribed(CLOUD_LISTING_STOP_TIMEOUT_MS, replayExpirationMillis = 0L),
            null,
        )

        val shared: Flow<T> = latest.filterNotNull()
    }
}

/**
 * Cloud photo stream: paginated full refresh + event-based incremental refresh +
 * observe-from-DB flows.
 *
 * Deletion safety: consult [RecentUploadsTracker] before pruning DB entries the stream
 * didn't return — protects fresh uploads from a temporarily-empty stream response.
 */
@Singleton
class PhotoStreamService @Inject constructor(
    private val apiProvider: ApiProvider,
    private val cryptoHelper: DriveCryptoHelper,
    private val photoListingDao: PhotoListingDao,
    private val listingSweepSnapshotDao: ListingSweepSnapshotDao,
    private val cloudAlbumDao: CloudAlbumDao,
    private val albumPhotoMembershipDao: AlbumPhotoMembershipDao,
    private val shareService: PhotosShareService,
    private val linkDetailHelpers: LinkDetailHelpers,
    private val photoEntityBuilder: PhotoEntityBuilder,
    private val thumbnailHelpers: ThumbnailHelpers,
    private val recentUploadsTracker: RecentUploadsTracker,
    private val thumbnailDecryptScheduler: ThumbnailDecryptScheduler,
    private val sdkRouting: eu.akoos.photos.data.sdk.SdkRouting,
    private val sdkEventOps: eu.akoos.photos.data.sdk.SdkEventOps,
    private val sdkListingOps: eu.akoos.photos.data.sdk.SdkListingOps,
    @ApplicationContext private val context: Context,
    @eu.akoos.photos.di.AppScope appScope: CoroutineScope,
    db: AppDatabase,
    readHold: eu.akoos.photos.util.StartupReadHold,
) {
    private val semaphore get() = shareService.networkSemaphore

    /** The own-stream listing per user, read once per settled change and shared by every collector;
     *  see [observeCloudPhotos]. */
    private val cloudListing = CloudListingSource(
        scope = appScope,
        changes = { db.invalidationTracker.createFlow(PHOTO_LISTING_TABLE, emitInitialState = true).map { } },
        read = { userId ->
            readHold.await()
            photoListingDao.getOwnStreamLite(userId).toCloudPhotos()
        },
        onReadFailure = { Log.w(TAG, "cloud photo listing read failed: ${it.message}") },
    )

    /**
     * Single-flight guard AND owner of the walk's lifetime.
     *
     * Single-flight, because cold-start fires up to three concurrent refreshes (SyncWorker
     * boot kick, MainHostActivity.onResume silent refresh, GalleryViewModel.doSync) and each
     * one previously ran the full crypto loop in parallel. With 315 photos × 3 callers ×
     * sequential per-photo decrypt, the system would queue ~945 Go OpenPGP calls within a
     * couple of seconds on Android 16 beta firmware, and the runtime would eventually trip the
     * `slice bounds out of range [:-1]` panic in libgojni.so. Coalescing all callers onto
     * one in-flight refresh both eliminates the duplicate work AND keeps Go-runtime
     * concurrency well-bounded — the second / third caller just waits for the first to
     * finish and returns immediately (they get the same DB state anyway).
     *
     * Detached, because a walk of a large library outlasts every UI scope that starts one.
     * Left in the caller's job it was cancelled by leaving Settings, leaving the Photos tab or
     * backgrounding the Activity, so the listing never reached its end — and the stale-entry
     * sweep, which only runs on a pass that reaches the end, therefore never ran at all.
     * That is why deletions made elsewhere took so long to show up here.
     *
     * A consequence worth stating: a CancellationException seen anywhere inside the walk now
     * means the walk itself was stopped (sign-out, or process teardown), never that a caller
     * lost interest. The rethrows that carry it are load-bearing on that reading.
     */
    private val fullWalk = DetachedWalk(appScope)
    private val refreshIncrementalMutex = Mutex()

    /**
     * Live, per-chunk-read pacing signal for [doRefreshCloudPhotos]. When true the full
     * refresh runs on the gentle knobs (smaller effective batch, smaller crypto chunk,
     * longer inter-chunk delay); when false it runs on the normal knobs.
     *
     * Read fresh on every chunk rather than captured once, so flipping it mid-refresh
     * takes effect on the very next chunk — the refresh starts gentle while a heavy
     * first-screen surface is on display, then speeds up the instant that surface signals
     * it no longer needs the slack.
     *
     * The gentle cadence stretches the gopenpgp decrypt calls further apart in wall-clock
     * time. That widens the window the CMC GC has to interleave with the Go runtime's
     * memory layout instead of colliding with it, lowering the chance of the libgojni
     * SIGABRT that a tight cold-cache decrypt burst can trip.
     */
    @Volatile
    private var gentleSyncActive: Boolean = false

    /** Set the live pacing signal read per chunk by [doRefreshCloudPhotos]. */
    fun setGentleSync(active: Boolean) {
        gentleSyncActive = active
    }

    /**
     * Set by [doRefreshCloudPhotos] to report whether the most recent full refresh walked the
     * listing all the way to the server's empty page.
     *
     * [doRefreshCloudPhotosIncremental] consults it before persisting the initial event anchor.
     * What that anchor claims is that the local SET of photos matches the server's as of a point in
     * time, and set membership is decided by the listing pages alone — so pagination reaching the
     * end is the whole precondition. A failed detail batch is deliberately NOT part of it: it
     * leaves the row present under the right linkId with only its detail columns unfilled, and the
     * events feed treats such a stub exactly as it treats a photo with no row at all (a delete
     * event removes it by id; an update event refetches detail from the server and replaces it).
     * Requiring clean batches instead meant one failure among the hundreds a large library needs
     * kept the anchor unarmed for good, so the incremental path never ran for the accounts it helps
     * most. The stubs are healed by [backfillIncompleteRows] on the next full refresh, which every
     * launch and every pull-to-refresh still performs regardless of the anchor.
     */
    @Volatile
    private var lastFullRefreshComplete: Boolean = false

    /**
     * Cooldown to break a known refresh-loop: when [getLatestEventAnchor]
     * returns "Invalid ID" (some accounts simply don't have an event anchor available),
     * [doRefreshCloudPhotosIncremental] never persists an anchor, so EVERY subsequent
     * call falls through to a full refresh. With three callers (gallery init, onResume,
     * SyncWorker) firing in close succession that turned into a back-to-back loop that
     * hammered the Drive API at ~1/sec — observed in logcat as continuous
     * "incremental: could not get event anchor … will full-refresh next time" lines.
     *
     * Rate-limiting the fallback path to once per minute keeps the user's data fresh
     * without thrashing the network. Pull-to-refresh bypasses this entirely because it
     * goes through [refreshCloudPhotos] directly, not the incremental path.
     *
     * AtomicLong (not @Volatile var) so the read-then-write CAS below is one atomic op —
     * without CAS, two callers racing on the same stale value can both pass the cooldown
     * gate and fire parallel full refreshes (the Mutex would then serialize them but the
     * extra network round-trip already went out).
     */
    private val lastFallbackFullRefreshMs = java.util.concurrent.atomic.AtomicLong(0L)
    // While still backfilling an interrupted/partial listing, retry the fallback full refresh on
    // this short floor so it finishes. Once the whole library has been listed, the only reason to
    // re-walk is to poll for photos the (unavailable) event anchor can't deliver as deltas — gate
    // THAT far more loosely so an account whose event anchor never resolves doesn't re-walk the
    // entire stream on every screen unlock, which was draining the battery on large libraries.
    // Pull-to-refresh bypasses both (it calls refreshCloudPhotos directly).
    private val fallbackFullRefreshCooldownMs: Long = 5L * 60_000L
    private val completedListingPollCooldownMs: Long = 2L * 60L * 60_000L
    // Coalesce window for full refreshes: launch, resume, tab-switch and the incremental fallback can
    // pile several onto the walk, which then drains them one whole library walk at a time —
    // minutes of needless re-listing + re-decrypt. A non-forced refresh that finds one already
    // completed this recently just returns; explicit user actions (pull-to-refresh, Sync now) pass
    // force = true so they always fetch.
    private val lastFullRefreshCompletedMs = java.util.concurrent.atomic.AtomicLong(0L)
    private val minFullRefreshIntervalMs: Long = 90_000L

    /**
     * LinkIds the user trashed within [TRASH_PROTECTION_WINDOW_MS]. The refresh skips re-adding
     * these so a server stream that hasn't caught up to the trash can't flash the photo (and its
     * green-cloud badge) back. In-memory only: a process death before the next refresh is harmless
     * because the trash is already committed server-side, so the post-restart refresh sees it gone.
     */
    private val recentlyTrashed = java.util.concurrent.ConcurrentHashMap<String, Long>()

    /** Mark [linkIds] as just-trashed so the next refresh keeps them out (see [isRecentlyTrashed]). */
    fun markRecentlyTrashed(linkIds: Collection<String>) {
        val now = System.currentTimeMillis()
        // Sweep entries past the protection window while marking, so a large trash with no later
        // isRecentlyTrashed lookups does not keep them in the map until the next reset().
        recentlyTrashed.entries.removeAll { now - it.value > TRASH_PROTECTION_WINDOW_MS }
        linkIds.forEach { recentlyTrashed[it] = now }
    }

    /**
     * Clear the just-trashed mark for [linkIds] — call this when a photo is RESTORED from trash
     * within the protection window. Otherwise the refresh would keep treating it as trashed and
     * skip re-adding it (leaving it invisible until the window expires).
     */
    fun forgetRecentlyTrashed(linkIds: Collection<String>) {
        linkIds.forEach { recentlyTrashed.remove(it) }
    }

    private fun isRecentlyTrashed(linkId: String): Boolean {
        val at = recentlyTrashed[linkId] ?: return false
        if (System.currentTimeMillis() - at > TRASH_PROTECTION_WINDOW_MS) {
            recentlyTrashed.remove(linkId)
            return false
        }
        return true
    }

    /**
     * LinkIds of every album this device has cached, which is how a row is recognised as living
     * only inside an album rather than in the user's photo stream. Read once per pass, since a
     * photo's parent is either the photos root (a stream photo) or an album.
     *
     * An empty answer degrades in one direction only: a contributed photo stays a timeline row
     * until the album list is cached, which is cosmetic. Guessing the other way would hide the
     * user's own photos.
     */
    private suspend fun cachedAlbumLinkIds(): Set<String> =
        runCatching { cloudAlbumDao.getAllLinkIds().toSet() }
            .getOrElse {
                Log.w(TAG, "cached album ids unavailable this pass: ${it.message}")
                emptySet()
            }

    /**
     * The user's own photo stream, newest first: one copy per user that every collector shares, read
     * after a write to the table has settled and at most once per [CLOUD_LISTING_MIN_INTERVAL_MS]
     * after the previous read ended. Every thumbnail decrypt, upload and backfill page writes the
     * table, and a whole-library read per write and per collector would hold several copies of a
     * large library at once.
     *
     * The own stream, not every row: rows that live only inside an album sit in the same table,
     * whether the album was shared with this user or a guest contributed into one of theirs, and
     * neither kind belongs in the user's own timeline. The LITE projection selects only the display
     * columns, never the per-row crypto material (encNodeKey / contentKeyPacket / encNodePassphrase /
     * encXAttr, kilobytes each), and the mapping holds each repeated value once across the rows.
     *
     * The read and the mapping run on the app scope, off every collector's thread. A read that fails,
     * such as one torn by a concurrent write refilling its CursorWindow, keeps the held copy and is
     * retried after a pause, so the stream itself never fails.
     */
    fun observeCloudPhotos(userId: UserId): Flow<List<CloudPhoto>> = cloudListing.observe(userId.id)

    suspend fun cloudPhotosCaptured(userId: UserId, fromSec: Long, untilSec: Long): List<CloudPhoto> =
        photoListingDao.getOwnStreamLiteCaptured(userId.id, fromSec, untilSec).toCloudPhotos()

    suspend fun cloudPhotosByLinkIds(userId: UserId, linkIds: Collection<String>): List<CloudPhoto> =
        linkIds.distinct().chunked(eu.akoos.photos.util.SQL_CHUNK_SIZE)
            .flatMap { photoListingDao.getOwnStreamLiteByLinkIds(userId.id, it) }
            .toCloudPhotos()

    /** Chunked at the one layer every caller (album detail, album download, hidden album) shares, so
     *  an album larger than SQLite's host-variable cap resolves instead of failing the statement. The
     *  comparator restates observeDisplayRowsByLinkIds' own ORDER BY: a merged read is otherwise
     *  chunk-major. */
    fun observePhotosByLinkIds(linkIds: List<String>): Flow<List<CloudPhoto>> =
        linkIds.combineSqlChunks(compareByDescending<PhotoListingDisplayRow> { it.captureTime }) { chunk ->
            photoListingDao.observeDisplayRowsByLinkIds(chunk)
        }.map { list -> list.map { it.toDomain() } }

    suspend fun refreshCloudPhotos(userId: UserId, force: Boolean = false) {
        val sinceLast = System.currentTimeMillis() - lastFullRefreshCompletedMs.get()
        if (!force && lastFullRefreshCompletedMs.get() > 0L && sinceLast < minFullRefreshIntervalMs) {
            Log.d(TAG, "refreshCloudPhotos: coalesced — a full refresh completed ${sinceLast}ms ago")
            return
        }
        // The walk runs on the app scope; only this await belongs to the caller. Whatever the walk
        // throws surfaces here, which is what lets the free-up sweep refuse to run on a refresh it
        // could not complete.
        fullWalk.run(userId, force) { passForced ->
            withContext(Dispatchers.IO) {
                doRefreshCloudPhotos(userId, passForced)
                lastFullRefreshCompletedMs.set(System.currentTimeMillis())
            }
        }
    }

    /**
     * Stops the detached full walk for [userId] and waits for it to unwind.
     *
     * Called from the converged sign-out teardown before that account's rows and key material are
     * wiped: a walk that outlives the UI must not outlive the account it belongs to, or it would
     * re-populate the very table the wipe just emptied, using keys that are no longer there.
     */
    suspend fun cancelRefreshFor(userId: UserId) {
        fullWalk.cancelFor(userId)
        // Singleton state that would otherwise be inherited by whoever signs in next: a stale
        // completion stamp would coalesce away their first refresh, a stale "fully listed" would
        // put their backfill on the two-hour poll floor instead of the five-minute one, and gentle
        // pacing would persist with no first screen to pace for.
        lastFullRefreshCompletedMs.set(0L)
        lastFallbackFullRefreshMs.set(0L)
        lastFullRefreshComplete = false
        gentleSyncActive = false
        recentlyTrashed.clear()
    }

    /**
     * Fetch one photo-stream page, retrying a few times on transient failure with a short
     * backoff. Rethrows CancellationException immediately; rethrows the last error once the
     * attempts are exhausted so the caller's pagination loop stops and leaves the saved cursor
     * in place for the next run to resume from.
     */
    private suspend fun fetchPhotoPageWithRetry(
        manager: ApiManager<out DriveApiService>,
        volumeId: String,
        previousPageLastLinkId: String?,
    ): PhotoLinksResponse =
        // Route through the shared 429 / 5xx-aware helper (jittered exponential backoff) rather
        // than a bespoke linear retry, so a rate-limited large-library listing backs off properly
        // and stops retrying permanent (non-transient) errors that a retry can't fix.
        eu.akoos.photos.util.retryWithBackoff(
            maxAttempts = PHOTO_PAGE_MAX_ATTEMPTS,
            baseMs = PHOTO_PAGE_RETRY_BASE_MS,
        ) {
            semaphore.withPermit {
                manager.invoke { getPhotoLinks(volumeId, previousPageLastLinkId) }.valueOrThrow
            }
        }

    /**
     * The whole timeline through the Drive SDK ([eu.akoos.photos.data.sdk.SdkRoute.TIMELINE]), as the stubs the
     * app's own walk collects. The ids, their order and the capture times come from the SDK. The name hash,
     * content hash and tags, which the SDK's timeline does not carry, come from each photo's link through the
     * app's own batch read, and a link that names another capture time fails the call. RelatedPhotos stays
     * empty, as nothing reads it. The app's own page after the SDK's last photo must come back empty, so an
     * SDK walk that stopped short fails instead of passing for the whole library. Any failure or gap fails
     * the call, and the app's own walk lists the timeline instead.
     */
    internal suspend fun timelineViaSdk(userId: UserId, volumeId: String): List<PhotoLinkDto> {
        val listed = sdkListingOps.timeline(userId, volumeId)
        val facts = HashMap<String, eu.akoos.photos.data.sdk.ListedPhotoFacts>(listed.size)
        for (chunk in listed.chunked(REFRESH_BATCH)) {
            linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, chunk.map { it.linkId })
                .forEach { (linkId, detail) -> facts[linkId] = detail.toListedPhotoFacts() }
        }
        val manager = apiProvider.get<DriveApiService>(userId)
        val after = fetchPhotoPageWithRetry(manager, volumeId, listed.lastOrNull()?.linkId)
        if (after.links.isNotEmpty()) {
            throw eu.akoos.photos.data.sdk.SdkListingException("the SDK timeline ended before the app's own listing")
        }
        return eu.akoos.photos.data.sdk.timelineStubsOf(listed, facts)
    }

    private suspend fun doRefreshCloudPhotos(userId: UserId, force: Boolean = false) {
        // Default to "incomplete" until the loop below proves the listing finished cleanly;
        // any early return or thrown error then correctly leaves the event anchor unsaved.
        lastFullRefreshComplete = false
        // Links the walk listed this pass, for the closing phase marker.
        var listedLinks = 0
        eu.akoos.photos.util.PerfDiagnostics.mark("cloudrefresh:start", 0)
        try {
            val volumeId = shareService.getVolumeId(userId)
            val shareId = shareService.getShareId(userId, volumeId)

            // 1. Ensure Photos volume is properly initialized. Goes through
            //    PhotosShareService.ensurePhotosVolumeReady which carries the full
            //    materialise-or-recover flow (createOrGetPhotosVolume → on ALREADY_EXISTS
            //    fall back to getVolumes() → adopt the existing Photos volume's root
            //    linkId). Calling this in-line ensures the stream refresh ALWAYS has a
            //    populated rootLinkId before it tries to paginate links — otherwise the
            //    refresh swallows the createOrGetPhotosVolume error and proceeds with a
            //    NULL root key, fetching nothing useful.
            shareService.ensurePhotosVolumeReady(userId)

            val rootLinkKeyBytes = shareService.getRootLinkKeyBytes(userId)
            Log.d(TAG, "refreshCloudPhotos: rootLinkKey=${if (rootLinkKeyBytes != null) "OK" else "NULL"}")
            val manager = apiProvider.get<DriveApiService>(userId)
            val thumbnailCacheDir = File(context.cacheDir, "thumbnails").also { it.mkdirs() }
            val activeVolumeId  = shareService.volumeId() ?: volumeId
            val effectiveShareId = shareService.shareId() ?: shareId

            // Resume support for large libraries. The full listing walk persists its page cursor
            // (and a "walked to the end" flag) so a page that throws partway through a
            // multi-thousand-photo library no longer restarts the whole walk from the newest
            // photo every launch — leaving older photos perpetually unfetched. A finished walk
            // clears the cursor; an interrupted one keeps it pointing at the last good page so the
            // next run continues from there until the entire library has been listed. A
            // previously-complete listing (or a first-ever run) walks fresh from the newest photo
            // so the stale-entry cleanup below gets a complete picture.
            val cursorKey = SettingsKeys.photoListingCursorKey(userId.id, activeVolumeId)
            val completeKey = SettingsKeys.photoListingCompleteKey(userId.id, activeVolumeId)
            val everCompleteKey = SettingsKeys.photoListingEverCompleteKey(userId.id, activeVolumeId)
            val listingPrefs = context.settingsDataStore.data.first()
            val previouslyComplete = listingPrefs[completeKey] ?: false
            // Once the library has been fully listed, a forced refresh (pull-to-refresh) walks fresh
            // from the newest photo so the stale-entry prune sees the complete server set and a
            // deletion made elsewhere on Drive disappears immediately. While a large library is still
            // being backfilled, even a forced refresh RESUMES the saved cursor — otherwise
            // pull-to-refresh would restart at the newest photo and re-hit the same rate-limit wall,
            // never advancing the backfill (older photos would stay unfetched). A resumed walk only
            // sees its tail, so it suppresses the prune, which is the right call mid-backfill.
            val resumeCursor = if (previouslyComplete) null else listingPrefs[cursorKey]
            val startedFresh = resumeCursor == null
            eu.akoos.photos.util.SyncDiagnostics.log("refresh start (force=$force, resume=${!startedFresh})")
            // A forced refresh mid-backfill resumes the saved cursor, so it only re-walks the older
            // tail and would miss photos added at the TOP of the library since (e.g. uploaded from
            // Drive web) until the backfill finally completes. Pull the newest page first — insert-
            // only, one cheap page — so new uploads appear right away without abandoning the backfill.
            if (force && !startedFresh) {
                try {
                    refreshNewestPage(userId)
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "refreshCloudPhotos: newest-page pre-fetch failed: ${e.message}")
                }
            }
            // This walk is not complete until the loop below reaches the final short page; reset
            // up front so a crash/abort midway correctly leaves the listing marked incomplete.
            context.settingsDataStore.edit { it[completeKey] = false }

            // The sweep's candidate set is materialised HERE — before the first page is asked for,
            // and ONLY on a pass that starts fresh. That timing is the whole safety argument: every
            // later step removes from this set and none adds to it, so what survives to the end of
            // pagination is a subset of what the library held before the walk began, and a photo
            // another client uploads while the walk runs can never be in it. A resumed pass must
            // therefore never refill it, or it would re-offer the very rows the earlier pages of the
            // same walk already accounted for, and those pages are not fetched again.
            //
            // A failure leaves nothing behind rather than the previous pass's generation: an empty
            // set can only under-delete, while a stale one could name a row that has since stopped
            // being a candidate at all (it moved into an album, say) and delete it.
            if (startedFresh) {
                runCatching {
                    val candidates = photoListingDao.getSweepCandidateLinkIds(userId.id, activeVolumeId)
                    listingSweepSnapshotDao.replaceGeneration(userId.id, activeVolumeId, candidates)
                }.onFailure { e ->
                    Log.w(TAG, "refreshCloudPhotos: sweep snapshot failed, this pass prunes nothing: ${e.message}")
                    runCatching { listingSweepSnapshotDao.clearGeneration(userId.id, activeVolumeId) }
                }
            }

            // 2. Paginated photo stream — matches the official Drive SDK: the photos timeline
            // endpoint takes no Limit/PageSize param. Pass the last LinkID as PreviousPageLastLinkID
            // and walk until the server returns an empty page.
            val streamLinks = mutableListOf<PhotoLinkDto>()
            // Whether the walk reached the end of the listing during this pass. Set only after the
            // loop below runs out of pages, so a walk that paused on a rate limit leaves it false.
            var paginationComplete = false
            // A walk that starts fresh may list the whole timeline through the Drive SDK instead. Null means
            // the app's own walk below runs, which is all that happens while the route is off.
            val listingStarted = System.nanoTime()
            val sdkTimeline: List<PhotoLinkDto>? = sdkRouting.run(
                eu.akoos.photos.data.sdk.SdkRoute.TIMELINE,
                viaSdk = { timelineViaSdk(userId, activeVolumeId) },
                on = startedFresh,
            ) { null }
            if (sdkTimeline != null) {
                try {
                    streamLinks.addAll(sdkTimeline)
                    // Unguarded like the per-page removal below: a failed write must leave the pass incomplete.
                    sdkTimeline.map { it.linkId }.forEachSqlChunk {
                        listingSweepSnapshotDao.deleteListed(userId.id, activeVolumeId, it)
                    }
                    paginationComplete = true
                    eu.akoos.photos.util.SyncDiagnostics.log("listing done through the SDK: ${streamLinks.size} links")
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    eu.akoos.photos.util.SyncDiagnostics.log("listing PAUSED (${listingErrorDetail(e)}) at ${streamLinks.size} links")
                    Log.w(TAG, "refreshCloudPhotos: SDK listing not applied (${e.javaClass.simpleName}: ${e.message})")
                }
            } else try {
                var lastLinkId: String? = resumeCursor
                // Raised only where the server answered with an empty page. A null lastLinkId is how
                // the loop exits, but it is also how the stall exit bails out, so the two would be
                // indistinguishable to anything reading the loop condition alone.
                var reachedListingEnd = false
                if (resumeCursor != null) {
                    Log.d(TAG, "refreshCloudPhotos: resuming stream listing from saved cursor")
                }
                // Per-page failure counter. Reset to zero after every page that succeeds, so the
                // patience is "this one page failed N times in a row", not "the whole walk failed N
                // times". A large library that needs a rate-limit wait on many pages still completes;
                // only a page that keeps failing with no progress (server truly down) gives up for
                // this pass — the saved cursor lets a later run resume.
                var consecutiveFailures = 0
                do {
                    // fetchPhotoPageWithRetry already absorbs brief blips with a short jittered
                    // backoff. If a page still throws, completing the listing is what makes the whole
                    // library load, and the per-page cursor saved below makes resuming safe — so wait
                    // the page out (honouring the server's Retry-After) and retry the SAME page rather
                    // than abandoning the walk. Only a clearly-permanent auth failure rethrows
                    // immediately; every other error (a rate-limit the shared classifier doesn't
                    // recognise, a 5xx, a parse blip, a dropped connection) is waited out. Every wait
                    // is a delay(), never a spin.
                    var fetched: PhotoLinksResponse? = null
                    while (fetched == null) {
                        try {
                            fetched = fetchPhotoPageWithRetry(manager, activeVolumeId, lastLinkId)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            if (isPermanentListingError(e)) throw e
                            consecutiveFailures++
                            if (consecutiveFailures > MAX_LISTING_PAGE_RETRIES) {
                                eu.akoos.photos.util.SyncDiagnostics.log("listing give up: page stuck after $consecutiveFailures tries (${listingErrorDetail(e)})")
                                throw e
                            }
                            val waitMs = listingRetryWaitMs(e, consecutiveFailures)
                            eu.akoos.photos.util.SyncDiagnostics.log("listing rate-limited (${listingErrorDetail(e)}), wait ${waitMs}ms, try $consecutiveFailures")
                            Log.w(TAG, "refreshCloudPhotos: listing rate-limited, pausing ${waitMs}ms then resuming from cursor (try $consecutiveFailures)")
                            delay(waitMs)
                        }
                    }
                    consecutiveFailures = 0
                    val page = checkNotNull(fetched)
                    streamLinks.addAll(page.links)
                    // Account for this page against the sweep set from the LISTING, the one step that
                    // knows what the server still holds. Per-row processing further down only adds
                    // detail to a row, it never learns that a photo is gone, so a detail batch that
                    // fails must not be able to turn a present photo into a missing one.
                    //
                    // Deliberately unguarded: a write that fails here would leave a still-present
                    // photo in the set and let the sweep delete it, so the throw must reach the
                    // catch below, which leaves this pass incomplete and the cursor pointing at the
                    // page before this one. The retry re-applies the same removals, which is a no-op
                    // for any this page already made.
                    val pageLinkIds = page.links.map { it.linkId }
                    pageLinkIds.forEachSqlChunk {
                        listingSweepSnapshotDao.deleteListed(userId.id, activeVolumeId, it)
                    }
                    eu.akoos.photos.util.SyncDiagnostics.log("listing page: +${page.links.size} (total ${streamLinks.size})")
                    when (val verdict = listingPageVerdict(pageLinkIds, lastLinkId)) {
                        is ListingPageVerdict.Advance -> {
                            // Persist the cursor before fetching the next page so a crash, process
                            // kill, or thrown page resumes from here rather than the newest photo.
                            context.settingsDataStore.edit { it[cursorKey] = verdict.nextCursor }
                            lastLinkId = verdict.nextCursor
                            delay(LISTING_PAGE_DELAY_MS)
                        }
                        ListingPageVerdict.Exhausted -> {
                            reachedListingEnd = true
                            lastLinkId = null
                        }
                        ListingPageVerdict.CursorStalled -> {
                            // Stop rather than hammer the API, but leave the walk uncredited: the
                            // photos after this page were never listed, and the saved cursor still
                            // points here so a later pass retries the same page.
                            Log.w(TAG, "refreshCloudPhotos: cursor did not advance ($lastLinkId), stopping the walk short of the end")
                            lastLinkId = null
                        }
                    }
                } while (lastLinkId != null)
                // Credited by the natural end alone. Every other way out of this loop — the stall
                // above, or any throw into the catch below — stopped somewhere the server never
                // said was the end, and the sweep would read that silence as "these are deleted".
                paginationComplete = reachedListingEnd
                if (reachedListingEnd) {
                    eu.akoos.photos.util.SyncDiagnostics.log("listing done: ${streamLinks.size} links")
                    Log.d(TAG, "refreshCloudPhotos: stream walk reached the end, ${streamLinks.size} photos this pass")
                } else {
                    eu.akoos.photos.util.SyncDiagnostics.log("listing STALLED at ${streamLinks.size} links")
                    Log.w(TAG, "refreshCloudPhotos: stream stopped without reaching the end, ${streamLinks.size} photos this pass")
                }
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                // The cursor saved per page above stays pointing at the last good page, so the
                // next run resumes from there instead of restarting from the newest photo.
                eu.akoos.photos.util.SyncDiagnostics.log("listing PAUSED (${listingErrorDetail(e)}) at ${streamLinks.size} links")
                Log.w(TAG, "refreshCloudPhotos: stream paused at saved cursor (${e.javaClass.simpleName}: ${e.message})")
            }
            Log.d(TAG, "refreshCloudPhotos: listing ${streamLinks.size} links through " +
                "${if (sdkTimeline != null) "the SDK" else "the app"} in ${(System.nanoTime() - listingStarted) / 1_000_000} ms")
            listedLinks = streamLinks.size

            // The one sweep site. It runs the moment pagination ends, rather than after the much
            // slower (~30s) per-batch detail/crypto processing below, so a photo deleted on Drive
            // disappears within about a second of a pull-to-refresh.
            //
            // Pagination ending is the only condition, because the set being consumed answers the
            // question on its own: it was read before this walk's first page, it has since lost
            // every link any page of the walk returned, and nothing has been added to it. What is
            // left is exactly the candidates the server stopped listing. Whether this pass started
            // fresh or resumed does not enter into it — a walk spread over several passes accounts
            // for its pages across all of them and the remainder is the same set either way, which
            // is what lets a library too large to list in one pass ever prune at all.
            if (paginationComplete) {
                val recentUploads = recentUploadsTracker.snapshotWithinMs(UPLOAD_PROTECTION_WINDOW_MS)
                // What a completed walk left unaccounted for: rows the server stopped listing. Those
                // photos are gone from Drive, so their local rows are stale and are removed here. The
                // one row that must survive is one still mid-upload from this device, whose cloud copy
                // exists but a page may not list it yet, which is what the recent-uploads window
                // protects. A stub (detail not fetched) is NOT protected: a photo the server no longer
                // lists is not on Drive, so the dedup reason to hold its contentHash does not apply to
                // it, and a photo deleted elsewhere must leave whether or not its detail ever loaded
                // here.
                // Guarded: if the set read fails (e.g. a CursorWindow hiccup from a concurrent delete),
                // skip the sweep this pass rather than sweep against a half-read set.
                val unaccountedFor = runCatching { listingSweepSnapshotDao.getGeneration(userId.id, activeVolumeId) }
                    .getOrElse {
                        Log.w(TAG, "refreshCloudPhotos: sweep set read failed, skipping stale-entry cleanup this pass: ${it.message}")
                        // Redacted for the diagnostics buffer: a SQLite failure message commonly
                        // quotes the statement and its bound arguments, which here are the user id
                        // and the volume id.
                        eu.akoos.photos.util.SyncDiagnostics.log(
                            "sweep skipped: candidate set read failed " +
                                "(${it.javaClass.simpleName}: ${eu.akoos.photos.util.sanitizeErrorMessage(it.message)})"
                        )
                        null
                    }
                if (unaccountedFor != null) {
                    val toDelete = removableListingIds(unaccountedFor, recentUploads)
                        // The debug large-library simulator's synthetic rows aren't in the server
                        // listing, so a refresh must not prune them out from under an active test.
                        .let { ids ->
                            if (eu.akoos.photos.BuildConfig.DEBUG)
                                ids.filterNot { it.startsWith(LargeLibrarySim.LINK_ID_PREFIX) } else ids
                        }
                    if (toDelete.isNotEmpty()) {
                        // Chunk to stay under SQLite's bound-variable limit on a big server-side deletion.
                        toDelete.forEachSqlChunk { photoListingDao.deleteByLinkIds(userId.id, it) }
                        // Forget them in the tracker too: they're confirmed gone from server, so
                        // they should never be "protected" again on a subsequent refresh.
                        recentUploadsTracker.forget(toDelete)
                        Log.d(TAG, "refreshCloudPhotos: removed ${toDelete.size} stale entries " +
                            "(protected ${recentUploads.size} recent uploads within ${UPLOAD_PROTECTION_WINDOW_MS}ms window)")
                    }
                    // Surfaced in the shared diagnostics (not just logcat) so a tester's dump shows
                    // whether the sweep ran and what it accounted for.
                    eu.akoos.photos.util.SyncDiagnostics.log(
                        "sweep: ${unaccountedFor.size} server-absent, removed ${toDelete.size}, " +
                            "kept ${recentUploads.size} recent upload(s)"
                    )
                    // The generation has answered the one question it existed for; the next fresh
                    // pass reads its own.
                    runCatching { listingSweepSnapshotDao.clearGeneration(userId.id, activeVolumeId) }
                }
            }

            // 3. Order the stream stubs for processing.
            // Album children are intentionally excluded here: all backed-up photos are in the
            // Photos stream, so albums add no new photos that belong in the main timeline.
            // Including album children would cause shared-album photos (from other users) to
            // appear in the owner's main gallery as if they were backed up.
            // Album photos are fetched on demand by loadAlbumPhotos() and cached in the DB.
            //
            // Sort by captureTime DESC so the processing loop handles newest-first — matches
            // the gallery's display order (GetGalleryItemsUseCase sortedByDescending captureTime).
            // Without this, batches land in linkId order from the server, and a photo from the
            // middle of the timeline can show up before the most-recent shot at the top of the
            // gallery, so the load order looks random instead of top-down.
            //
            // Only these light stubs are retained for the whole library; all the heavy maps
            // (link details, thumbnail URLs, content-key packets, built entities) live one
            // REFRESH_BATCH at a time inside the loop below and are released before the next
            // batch — that bound is the fix for the fresh-login OutOfMemoryError on big
            // libraries, where fetching every link's metadata into one map blew the heap.
            val allPhotoLinks = streamLinks.sortedByDescending { it.captureTime ?: 0L }
            Log.d(TAG, "refreshCloudPhotos: ${allPhotoLinks.size} photos in stream")

            // Persist a minimal stub per streamed link up front, so a photo is in the dedup index
            // (keyed on its content hash) the moment pagination saw it — even if its detail batch
            // below later fails. INSERT OR IGNORE never clobbers a fully-built row from a prior run;
            // the per-chunk upsert in the detail loop then REPLACES each stub with the full row.
            // Chunked so the gallery Flow isn't churned by one huge insert.
            if (paginationComplete && allPhotoLinks.isNotEmpty()) {
                val stubRows = allPhotoLinks.map { link ->
                    eu.akoos.photos.data.db.entity.PhotoListingEntity(
                        linkId = link.linkId,
                        shareId = effectiveShareId,
                        volumeId = activeVolumeId,
                        userId = userId.id,
                        captureTime = link.captureTime ?: 0L,
                        displayName = "",
                        mimeType = "",
                        sizeBytes = 0L,
                        revisionId = "",
                        thumbnailUrl = null,
                        contentHash = link.contentHash,
                        tagsCsv = (link.tags ?: emptyList()).sorted().joinToString(","),
                    )
                }
                stubRows.chunked(500).forEach { photoListingDao.insertStubsIgnore(it) }
                eu.akoos.photos.util.SyncDiagnostics.log("stubs inserted: ${allPhotoLinks.size}")
            }

            val rootLinkId = shareService.photosRootLinkId()
            val ownPublicKeys = cryptoHelper.getOwnPublicKeysArmored(userId)
            val albumLinkIds = cachedAlbumLinkIds()
            // With the event feed armed, a rename or move made elsewhere reaches the rows through it, so a
            // non-forced walk fetches details only for rows the listing shows new or changed. A forced walk
            // and one with no feed to rely on fetch every row.
            val detailEveryRow = force || listingPrefs[SettingsKeys.eventAnchorKey(userId.id, volumeId)] == null
            var unchangedRows = 0

            // Parent keys decrypted across ALL batches, used once after the loop to seed the
            // lazy thumbnail scheduler. Keyed material only (linkId → key bytes) — small and
            // de-duplicated, so accumulating it for the whole library is not a heap concern.
            val accumulatedParentKeys = mutableMapOf<String, ByteArray>()
            if (rootLinkId != null && rootLinkKeyBytes != null) accumulatedParentKeys[rootLinkId] = rootLinkKeyBytes
            // Batches that threw partway: one bad batch is logged and skipped so the rest of the
            // refresh still lands. It leaves a region of rows as bare stubs, so it suppresses the
            // stored complete flag — but neither the sweep nor the event anchor, both of which turn
            // on membership, which the listing alone already settled.
            var failedBatches = 0
            // Running tally of detail rows whose batch completed, for the diagnostics buffer only.
            var processed = 0
            // Fire the first-screen thumbnail pre-warm exactly once, after the first batch's
            // rows have been persisted. prefetch dedupes + bounds, so a re-fire would be
            // harmless, but the flag keeps it to the one batch whose rows the gallery shows first.
            var firstScreenPrewarmed = false

            // Per-chunk crypto pacing. Two cadences, selected live per chunk off
            // [gentleSyncActive] (see its field doc):
            //   • normal (chunk 10 + 100ms delay): empirically the smallest chunks-per-second
            //     that don't trip the Go OpenPGP panic during a cold-cache full refresh. The
            //     first chunk lands in the gallery within ~1 sec; the remainder streams in.
            //     Lowering the chunk further didn't measurably reduce crash rate but made
            //     perceived progress noticeably slower, so 10 is the floor.
            //   • gentle (chunk 5 + 300ms delay): a slower cadence used while a heavy
            //     first-screen surface is on display, halving the per-tick decrypt count and
            //     tripling the gap so the decrypt burst spreads further across wall-clock time.
            // Read fresh inside the inner loop so a mid-refresh flip applies on the next chunk.

            // 4. Process the library in REFRESH_BATCH-sized passes. Everything heavy — link
            //    details, parent-key decrypt, thumbnail URLs, content-key packets, entity
            //    build, and the DB upsert — happens INSIDE each pass so the transient maps are
            //    scoped to one batch and garbage-collected before the next one starts.
            for (listedBatch in allPhotoLinks.chunked(REFRESH_BATCH)) {
                try {
                    // An empty read keeps every row of the batch on the detail pass.
                    val current = if (detailEveryRow) emptySet() else runCatching {
                        photoListingDao.getRefreshStamps(listedBatch.map { it.linkId })
                            .associateBy { it.linkId }
                            .let { stamps ->
                                listedBatch.filter { stub ->
                                    listingRowUpToDate(stub, stamps[stub.linkId], thumbnailHelpers::isCachedValid)
                                }.mapTo(HashSet()) { it.linkId }
                            }
                    }.getOrElse { emptySet() }
                    unchangedRows += current.size
                    val batch = if (current.isEmpty()) listedBatch else listedBatch.filterNot { it.linkId in current }
                    // Retry the heavy per-batch work on a transient rate-limit/5xx (jittered
                    // backoff) rather than letting one 429 fail the batch — a failed batch would
                    // block the sticky "listed at least once" marker and stall the upload gate. The
                    // stubs above already keep the photos in the dedup index, so this is purely to
                    // complete the detail rows gently.
                    if (batch.isNotEmpty()) eu.akoos.photos.util.retryWithBackoff(maxAttempts = 4, baseMs = 1_000L, maxBackoffMs = 30_000L) {
                    val batchLinkIds = batch.map { it.linkId }
                    val linkDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, batchLinkIds)

                    // Parent-key cache for THIS batch: root key plus any album parents whose
                    // photos appear in the batch. Decrypted album keys are also copied into
                    // accumulatedParentKeys so the post-loop scheduler seed sees the union.
                    val parentKeyCache = mutableMapOf<String?, ByteArray?>()
                    parentKeyCache[rootLinkId] = rootLinkKeyBytes
                    val albumParentIds = linkDetailMap.values
                        .mapNotNull { it.link.parentLinkId }
                        .filter { it != rootLinkId }
                        .toSet()
                    if (albumParentIds.isNotEmpty() && rootLinkKeyBytes != null) {
                        val albumDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, albumParentIds.toList())
                        for ((albumId, albumDetail) in albumDetailMap) {
                            val aLink = albumDetail.link
                            if (aLink.nodeKey != null && aLink.nodePassphrase != null) {
                                parentKeyCache[albumId] = try {
                                    cryptoHelper.decryptNodeKey(aLink.nodeKey, aLink.nodePassphrase, rootLinkKeyBytes)
                                } catch (e: Exception) {
                                    Log.w(TAG, "refreshCloudPhotos: albumKey failed for $albumId: ${e.message}")
                                    rootLinkKeyBytes
                                }
                            }
                        }
                    }
                    for ((k, v) in parentKeyCache) {
                        if (k != null && v != null) accumulatedParentKeys[k] = v
                    }

                    // Thumbnail URLs for the batch's photos that carry a ThumbnailID.
                    //   Drive offers two sizes per photo: Type 1 (small ~200px) and Type 2 (HD
                    //   ~512px+). The grid renders at ~1/3 screen width which is well above
                    //   200px on modern phones, so the Type 1 thumb was visibly blurry. Prefer
                    //   Type 2 with Type 1 fallback for older revisions that only have the small
                    //   variant.
                    val thumbnailIdToLinkId = mutableMapOf<String, String>()
                    for ((linkId, detail) in linkDetailMap) {
                        val thumbnailList = detail.link.fileProperties?.activeRevision?.thumbnails
                            ?: detail.photo?.activeRevision?.thumbnails
                        // Grid uses the small 512px (type 1) thumbnail to keep the adaptive cache
                        // small across a large library; the 1920px PHOTO thumbnail is for album
                        // cells / web, not the timeline grid.
                        val tid = thumbnailList?.firstOrNull { it.type == 1 }?.thumbnailId
                            ?: thumbnailList?.firstOrNull { it.type == 2 }?.thumbnailId
                            ?: thumbnailList?.firstOrNull()?.thumbnailId
                        if (tid != null) thumbnailIdToLinkId[tid] = linkId
                    }
                    val thumbnailUrlMap: Map<String, ThumbnailUrlInfo> =
                        if (thumbnailIdToLinkId.isNotEmpty())
                            linkDetailHelpers.batchFetchThumbnailUrls(userId, activeVolumeId, thumbnailIdToLinkId.keys.toList())
                        else emptyMap()
                    // Invert thumbnailId→linkId into linkId→ThumbnailUrlInfo once, so the per-stub
                    // lookup below is O(1) instead of an O(n) reverse scan inside the batch loop.
                    val thumbnailInfoByLinkId: Map<String, ThumbnailUrlInfo> =
                        thumbnailIdToLinkId.entries.mapNotNull { (tid, linkId) ->
                            thumbnailUrlMap[tid]?.let { linkId to it }
                        }.toMap()

                    // ContentKeyPackets via regular Drive API (Photos batch API omits them).
                    // CKPs are needed to decrypt thumbnail blocks (SEIPD format, same as content
                    // blocks).
                    val ckpMap = linkDetailHelpers.batchFetchContentKeyPackets(userId, effectiveShareId, batchLinkIds)

                    // Build + upsert the batch in crypto-paced chunks. Building all rows in a
                    // single sequential pass monopolised one IO-dispatcher thread for a long
                    // run of consecutive crypto calls and raced Android's CMC GC against the Go
                    // OpenPGP runtime memory layout; the chunk-and-delay cadence keeps the JNI
                    // pressure bounded and lets the first rows reach the gallery quickly.
                    //
                    // The window is stepped by an index (not a one-shot `.chunked()`) so the
                    // chunk size + delay can be re-read from [gentleSyncActive] on every chunk —
                    // a flip to non-gentle mid-batch speeds the remaining chunks up immediately.
                    // Accumulate every built/merged row for the WHOLE REFRESH_BATCH and upsert
                    // once after the chunk loop, instead of an upsert per 5-to-10-row crypto chunk.
                    // Each upsert makes Room re-emit the entire photo_listing table; collapsing
                    // ~10-20 per-chunk writes into one per batch cuts the gallery's full
                    // merge+sort+regroup re-runs by the same factor during the cold listing. The
                    // crypto-paced yield/delay cadence stays PER CHUNK so JNI/GC pressure is
                    // unchanged — only the DB write frequency drops.
                    val batchToSave = mutableListOf<eu.akoos.photos.data.db.entity.PhotoListingEntity>()
                    var chunkStart = 0
                    while (chunkStart < batch.size) {
                        val gentle = gentleSyncActive
                        val chunkSize = if (gentle) 5 else 10
                        val interChunkDelayMs = if (gentle) 300L else 100L
                        val chunk = batch.subList(chunkStart, minOf(chunkStart + chunkSize, batch.size))
                        chunkStart += chunkSize
                        val chunkLinkIds = chunk.map { it.linkId }
                        // True once this chunk ran the heavy decrypt/build path (a cache miss). A
                        // pure cache-hit chunk leaves it false and skips the yield/delay, so the
                        // steady-state refresh stays snappy exactly as before.
                        var chunkDidCryptoWork = false
                        // Fast path: photos already in DB with a still-on-disk cached thumbnail
                        // get re-used as-is. This avoids re-running the per-photo decrypt +
                        // thumbnail-decrypt pipeline on every cold start, which is what pushes
                        // the Go OpenPGP library into "slice bounds out of range" territory once
                        // enough crypto ops pile up. Cache-cleared installs still walk the full
                        // path (no cache hits possible), but the steady-state app launch with
                        // existing local cache touches almost no Go code at all.
                        // Empty on a read failure: the chunk's rows are then treated as new and
                        // rebuilt, never aborting the refresh over one unreadable batch.
                        val existingByLinkId = runCatching {
                            photoListingDao.getByLinkIds(chunkLinkIds).associateBy { it.linkId }
                        }.getOrElse { emptyMap() }
                        for (stub in chunk) {
                            val cached = existingByLinkId[stub.linkId]
                            // Reuse an existing row when its decrypted thumbnail is still on disk OR it's a
                            // lazy row that already carries its encrypted thumbnail material (the scheduler
                            // decrypts those on scroll). Rebuilding + re-saving such rows every refresh only
                            // churns the DB — which re-emits the whole gallery list and re-runs Go crypto for
                            // nothing. The recently-trashed guard keeps a just-deleted photo from being re-added
                            // by the fast path before the server stops returning it.
                            val lazyReady = cached != null &&
                                cached.serverThumbnailUrl != null &&
                                cached.contentKeyPacket != null &&
                                cached.encNodeKey != null
                            if (cached != null && !isRecentlyTrashed(stub.linkId) &&
                                (thumbnailHelpers.isCachedValid(cached.thumbnailUrl) || lazyReady)) {
                                // Fast path reuses the cached row to skip a crypto rebuild, BUT
                                // the server-side tags (PhotoTag IDs — 0=Favorite) on the freshly
                                // fetched stub can have changed since the last cache write (e.g.
                                // user favorited the photo on Drive Web). Reusing `cached` as-is
                                // dropped those updates silently, so the heart icon never appeared
                                // even after a forced pull-to-refresh. Merge the stub's tags into
                                // the cached row when they differ, otherwise leave it alone.
                                val stubTagsCsv = (stub.tags ?: emptyList()).sorted().joinToString(",")
                                val cachedTagsCsv = cached.tagsCsv
                                    .split(',')
                                    .mapNotNull { it.toIntOrNull() }
                                    .sorted()
                                    .joinToString(",")
                                // If the decrypted thumbnail file is gone (e.g. the user cleared the
                                // app cache) but the row still points at it, null the URL so the lazy
                                // scheduler re-decrypts it on scroll — PhotoCell only requests a decrypt
                                // when thumbnailUrl is null. Without this the fast path keeps a dead path
                                // and the cloud tile stays blank until a row rebuild.
                                val staleThumb = cached.thumbnailUrl != null &&
                                    !thumbnailHelpers.isCachedValid(cached.thumbnailUrl)
                                // Same class of miss as the tags above: a rename made on another
                                // client reaches this batch's link details and the fast path drops
                                // it, so the old caption sticks for good. The encrypted name is
                                // already in hand and so is the key that opens it, but decrypting
                                // every cached row here is exactly the JNI pressure this path
                                // exists to avoid, so compare digests of the ciphertext and only
                                // spend a decrypt on a row whose name actually moved.
                                val cachedDetail = linkDetailMap[stub.linkId]
                                val freshEncName = cachedDetail?.link?.name
                                val nameRefresh = resolveNameRefresh(
                                    storedFingerprint = cached.nameFingerprint,
                                    freshFingerprint = nameFingerprint(freshEncName),
                                ) {
                                    // Reaching here is a real Go-crypto call on a chunk that would
                                    // otherwise report none, so it has to count towards the pacing
                                    // below. The pass that follows adding the digest column has
                                    // every row unanswered at once, and an unpaced burst of those
                                    // is the shape that panics libgojni.
                                    chunkDidCryptoWork = true
                                    val nameKey = parentKeyCache[cachedDetail?.link?.parentLinkId]
                                        ?: rootLinkKeyBytes
                                    if (freshEncName == null || nameKey == null) null else try {
                                        cryptoHelper.decryptAndVerifyData(freshEncName, nameKey, ownPublicKeys)
                                            ?.let { String(it.data, Charsets.UTF_8) }
                                    } catch (e: Exception) {
                                        if (e is kotlinx.coroutines.CancellationException) throw e
                                        Log.w(TAG, "refreshCloudPhotos: name decrypt failed for ${stub.linkId}: ${e.message}")
                                        null
                                    }
                                }
                                if (stubTagsCsv != cachedTagsCsv || staleThumb || nameRefresh != null) {
                                    batchToSave += cached.copy(
                                        tagsCsv = if (stubTagsCsv != cachedTagsCsv) stubTagsCsv else cached.tagsCsv,
                                        thumbnailUrl = if (staleThumb) null else cached.thumbnailUrl,
                                        displayName = nameRefresh?.displayName ?: cached.displayName,
                                        nameFingerprint = nameRefresh?.fingerprint ?: cached.nameFingerprint,
                                    )
                                }
                                continue
                            }
                            // Cache miss: the build() below runs the Go-crypto path.
                            chunkDidCryptoWork = true
                            val detail = linkDetailMap[stub.linkId]
                            val parentId = detail?.link?.parentLinkId
                            val parentKeyBytes = parentKeyCache[parentId] ?: rootLinkKeyBytes
                            val thumbnailInfo = thumbnailInfoByLinkId[stub.linkId]
                            // Lazy-thumbnail: skip the eager thumbnail download+decrypt for
                            // cache-miss items. We persist the encrypted material into the row;
                            // [ThumbnailDecryptScheduler] consumes it when the cell scrolls into
                            // view. This trades cold-start "minutes-of-libgojni-burn" for "snappy
                            // grid populates immediately, thumbnails materialise as you scroll".
                            val built = photoEntityBuilder.build(
                                stub, detail, userId, effectiveShareId, activeVolumeId, parentKeyBytes,
                                thumbnailCacheDir, thumbnailInfo, ckpMap[stub.linkId], ownPublicKeys,
                                decryptThumbnail = false,
                                albumLinkIds = albumLinkIds,
                                photosRootLinkId = shareService.photosRootLinkId(),
                            )
                            // Preserve a previously-cached thumbnail URL when the new build came
                            // back without one (e.g. v2/volumes uploads have no server-side
                            // thumbnail); otherwise the gallery tile would blank out on refresh.
                            //
                            // BUT only when the cached URL STILL points at a real file. After
                            // "Clear app cache" the DB rows survive (Room is in /databases) while
                            // every thumbnail file under /cache/thumbnails/ is gone — leaving the
                            // URL field populated but the file missing means PhotoCell skips the
                            // lazy-decrypt request (it only fires when thumbnailUrl == null) and
                            // the grid sticks on broken placeholders until a future full refresh
                            // happens to walk the slow path for that row. Clearing the stale URL
                            // lets the scheduler rebuild the cache file on demand as cells scroll
                            // into view.
                            val cachedThumb = cached?.thumbnailUrl
                                ?.takeIf { thumbnailHelpers.isCachedValid(it) }
                            val merged = (if (built.thumbnailUrl == null) built.copy(thumbnailUrl = cachedThumb) else built)
                                .keepingGpsCheckOf(cached)
                            // Skip photos the user just trashed. The server photo stream can keep
                            // returning a trashed photo for up to ~a minute (eventual consistency);
                            // without this guard the refresh re-adds the row we already removed on
                            // delete, flashing the green-cloud badge back on until a later refresh
                            // finally sees it gone.
                            if (!isRecentlyTrashed(stub.linkId)) {
                                batchToSave += merged
                            }
                        }
                        // Pace only when this chunk actually did Go-crypto work; a pure cache-hit
                        // chunk skips both so the steady-state refresh stays snappy. The DB write
                        // itself is deferred to one upsert after the loop (below).
                        if (chunkDidCryptoWork) {
                            yield()
                            delay(interChunkDelayMs)
                        }
                    }
                    // Single write for the whole batch — one Room re-emission instead of one per chunk.
                    if (batchToSave.isNotEmpty()) {
                        photoListingDao.upsertAll(batchToSave)
                    }
                    }

                    // First-screen pre-warm: as soon as the first batch's rows are in the DB,
                    // kick the lazy scheduler on the newest ~30 of them so the gallery binds real
                    // thumbnails on arrival instead of blank cells. The keys these rows need are
                    // already decrypted (this batch merged them into accumulatedParentKeys above);
                    // seed the scheduler with them first so the prefetch doesn't fall back to a
                    // per-photo key round-trip. populateParentKeys uses putIfAbsent and prefetch
                    // dedupes/bounds (WORKER_COUNT), so this can't burst and the later post-loop
                    // seed + on-scroll requests stay correct.
                    if (!firstScreenPrewarmed) {
                        firstScreenPrewarmed = true
                        val warmKeys = accumulatedParentKeys.toMap()
                        if (warmKeys.isNotEmpty()) thumbnailDecryptScheduler.populateParentKeys(warmKeys)
                        val firstScreenIds = listedBatch.take(30).map { it.linkId }
                        val firstScreenRows = photoListingDao.getByLinkIds(firstScreenIds)
                        if (firstScreenRows.isNotEmpty()) {
                            thumbnailDecryptScheduler.prefetch(userId, firstScreenRows)
                        }
                    }
                    processed += listedBatch.size
                    eu.akoos.photos.util.SyncDiagnostics.log("detail: ${processed}/${allPhotoLinks.size}")
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    // One batch failing (a decode error, transient OOM on a single oversized batch,
                    // or a rate-limit that even the per-batch retry above couldn't outlast) must not
                    // abort the whole refresh: the chunks that already upserted stay in the DB and we
                    // press on to the next batch. But it DID leave a detail region unfetched, so it
                    // counts as a failed batch — that keeps the listing marked incomplete (below), so
                    // the next run re-walks fresh and re-fetches the gap once the limit clears. The
                    // stubs still hold every photo in the dedup index, so a failed batch never causes
                    // a re-upload; it only defers the "listing complete" declaration.
                    failedBatches++
                    eu.akoos.photos.util.SyncDiagnostics.log("detail batch FAILED (${e.javaClass.simpleName})")
                    Log.w(TAG, "refreshCloudPhotos: batch failed (${e.javaClass.simpleName}: ${e.message}), continuing")
                }
            }
            eu.akoos.photos.util.SyncDiagnostics.log(
                "detail complete: processed $processed, $unchangedRows unchanged, $failedBatches failed batches",
            )

            // Backfill any rows still left as stubs by a failed detail batch (rare, since the
            // per-batch retry above absorbs ordinary rate limits). One bounded pass over just the
            // gap — never a full re-walk — so a permanently-undecryptable photo can't loop.
            try {
                backfillIncompleteRows(
                    userId, activeVolumeId, effectiveShareId, rootLinkId, rootLinkKeyBytes,
                    ownPublicKeys, thumbnailCacheDir, accumulatedParentKeys, albumLinkIds,
                )
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                Log.w(TAG, "refreshCloudPhotos: incomplete-row backfill failed: ${e.message}")
            }

            // Seed the lazy scheduler with the parent keys decrypted across every batch.
            // Without this, each cell that scrolls into view would trigger a per-photo
            // batchFetchLinkDetails + decrypt round trip to resolve its parent's node key.
            // Pre-seeding makes the scheduler's per-cell work just a network blob fetch plus a
            // few cryptoLock-serialized JNI calls.
            thumbnailDecryptScheduler.populateParentKeys(accumulatedParentKeys)

            val outcome = refreshPassOutcome(paginationComplete, failedBatches)
            // Pagination reaching the end is enough to clear the resume cursor (nothing left to
            // resume) and to open the sticky upload-dedup gate — every streamed link already has a
            // stub row in the dedup index, so a pass with a failed detail batch still can't cause a
            // re-upload (the backfill fills the row, the next fresh walk completes it).
            if (outcome.paginationComplete) {
                var repairDue = false
                context.settingsDataStore.edit {
                    // The stored flag promises the DB holds the whole library, which a failed detail
                    // batch breaks, so this one keeps the batch condition. Left false, the next pass
                    // finds no cursor either and walks fresh, re-fetching the gap.
                    it[completeKey] = outcome.detailComplete
                    // Sticky "listed at least once" marker — keyed on pagination success (not
                    // failedBatches) so a transient 429 on a detail batch can't strand the upload on
                    // "Preparing backup"; never cleared at a later walk start (only on sign-out).
                    val firstComplete = it.markListingEverComplete(everCompleteKey)
                    repairDue = it.pairRepairDue(firstComplete, eu.akoos.photos.BuildConfig.VERSION_CODE)
                    it.remove(cursorKey)
                }
                // The first complete listing, as after a reinstall, or the first in a new app version: pair
                // the device files with the Drive photos now rather than at the next periodic repair, up to
                // 30 minutes away. One unique job, so repeated listings never stack runs.
                if (repairDue) {
                    runCatching { eu.akoos.photos.worker.DisplayPairRepairWorker.enqueueOnce(WorkManager.getInstance(context)) }
                        .onFailure { e -> Log.w(TAG, "refreshCloudPhotos: pair repair not queued: ${e.message}") }
                }
            } else {
                Log.d(TAG, "refreshCloudPhotos: pass ended mid-listing (fresh=$startedFresh, failedBatches=$failedBatches) — cursor kept, sweep deferred to whichever pass reaches the end")
            }
            // Report completeness so the incremental fallback knows whether the event anchor may be
            // persisted (see [lastFullRefreshComplete]). Membership is what the anchor speaks for and
            // the listing is what settles membership, so this tracks pagination, not the batches.
            lastFullRefreshComplete = outcome.paginationComplete
        } catch (e: DriveNotFoundException) {
            Log.w(TAG, "refreshCloudPhotos: DriveNotFoundException: ${e.message}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e(TAG, "refreshCloudPhotos failed", e)
        } catch (t: Throwable) {
            // Catch OutOfMemoryError (and any other Error) so a heap exhaustion that slips past
            // the per-batch guard — e.g. while a single batch's maps are live — doesn't crash
            // the app. Whatever batches already upserted remain in the DB by construction (each
            // chunk is committed inside the loop). lastFullRefreshComplete is already false from
            // the entry reset, so the event anchor stays unsaved and the next launch retries a
            // full refresh. Swallow rather than rethrow: a degraded gallery beats a crash loop.
            Log.e(TAG, "refreshCloudPhotos aborted (${t.javaClass.simpleName}: ${t.message})", t)
        } finally {
            eu.akoos.photos.util.PerfDiagnostics.mark("cloudrefresh:end", listedLinks)
        }
    }

    /**
     * Fills the detail (name, mime, size, revision, thumbnail material) on rows the full-walk left
     * as bare stubs because their detail batch failed. ONE bounded pass over [getIncompleteRowsLite]
     * only — never a re-walk of the whole listing — and it just upserts the completed rows, so a
     * photo that stays undecryptable is left as a stub (still dedup-safe via its content hash) and
     * not retried in a loop. Mirrors the per-photo build in [doRefreshCloudPhotos].
     */
    private suspend fun backfillIncompleteRows(
        userId: UserId,
        activeVolumeId: String,
        effectiveShareId: String,
        rootLinkId: String?,
        rootLinkKeyBytes: ByteArray?,
        ownPublicKeys: List<String>,
        thumbnailCacheDir: File,
        accumulatedParentKeys: MutableMap<String, ByteArray>,
        albumLinkIds: Set<String>,
    ) {
        val incomplete = runCatching { photoListingDao.getIncompleteRowsLite(userId.id) }
            .getOrElse {
                Log.w(TAG, "refreshCloudPhotos: incomplete-rows read failed, skipping backfill this pass: ${it.message}")
                emptyList()
            }
        if (incomplete.isEmpty()) return
        Log.d(TAG, "refreshCloudPhotos: backfilling ${incomplete.size} incomplete row(s)")

        for (rows in incomplete.chunked(REFRESH_BATCH)) {
            val linkIds = rows.map { it.linkId }
            val linkDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, linkIds)

            // Parent keys: reuse what the main loop already decrypted, plus any album parents that
            // only appear among these rows. Same shape as the detail loop above.
            val parentKeyCache = mutableMapOf<String?, ByteArray?>()
            parentKeyCache[rootLinkId] = rootLinkKeyBytes
            for ((k, v) in accumulatedParentKeys) parentKeyCache[k] = v
            val albumParentIds = linkDetailMap.values
                .mapNotNull { it.link.parentLinkId }
                .filter { it != rootLinkId && parentKeyCache[it] == null }
                .toSet()
            if (albumParentIds.isNotEmpty() && rootLinkKeyBytes != null) {
                val albumDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, albumParentIds.toList())
                for ((albumId, albumDetail) in albumDetailMap) {
                    val aLink = albumDetail.link
                    if (aLink.nodeKey != null && aLink.nodePassphrase != null) {
                        parentKeyCache[albumId] = try {
                            cryptoHelper.decryptNodeKey(aLink.nodeKey, aLink.nodePassphrase, rootLinkKeyBytes)
                        } catch (e: Exception) {
                            if (e is kotlinx.coroutines.CancellationException) throw e
                            Log.w(TAG, "refreshCloudPhotos: backfill albumKey failed for $albumId: ${e.message}")
                            rootLinkKeyBytes
                        }
                    }
                }
            }
            for ((k, v) in parentKeyCache) {
                if (k != null && v != null) accumulatedParentKeys[k] = v
            }

            val thumbnailIdToLinkId = mutableMapOf<String, String>()
            for ((linkId, detail) in linkDetailMap) {
                val thumbnailList = detail.link.fileProperties?.activeRevision?.thumbnails
                    ?: detail.photo?.activeRevision?.thumbnails
                val tid = thumbnailList?.firstOrNull { it.type == 1 }?.thumbnailId
                    ?: thumbnailList?.firstOrNull { it.type == 2 }?.thumbnailId
                    ?: thumbnailList?.firstOrNull()?.thumbnailId
                if (tid != null) thumbnailIdToLinkId[tid] = linkId
            }
            val thumbnailUrlMap: Map<String, ThumbnailUrlInfo> =
                if (thumbnailIdToLinkId.isNotEmpty())
                    linkDetailHelpers.batchFetchThumbnailUrls(userId, activeVolumeId, thumbnailIdToLinkId.keys.toList())
                else emptyMap()
            val thumbnailInfoByLinkId: Map<String, ThumbnailUrlInfo> =
                thumbnailIdToLinkId.entries.mapNotNull { (tid, linkId) ->
                    thumbnailUrlMap[tid]?.let { linkId to it }
                }.toMap()

            val ckpMap = linkDetailHelpers.batchFetchContentKeyPackets(userId, effectiveShareId, linkIds)

            val toSave = mutableListOf<eu.akoos.photos.data.db.entity.PhotoListingEntity>()
            for (row in rows) {
                val detail = linkDetailMap[row.linkId] ?: continue
                // Rebuild the stub the builder expects from the persisted row (it carries the wire
                // fields the dedup keys on: capture time, content hash, tags).
                val stub = PhotoLinkDto(
                    linkId = row.linkId,
                    captureTime = row.captureTime,
                    contentHash = row.contentHash,
                    tags = if (row.tagsCsv.isEmpty()) emptyList()
                           else row.tagsCsv.split(',').mapNotNull { it.toIntOrNull() },
                )
                val parentId = detail.link.parentLinkId
                val parentKeyBytes = parentKeyCache[parentId] ?: rootLinkKeyBytes
                val thumbnailInfo = thumbnailInfoByLinkId[row.linkId]
                if (!isRecentlyTrashed(row.linkId)) {
                    toSave += photoEntityBuilder.build(
                        stub, detail, userId, effectiveShareId, activeVolumeId, parentKeyBytes,
                        thumbnailCacheDir, thumbnailInfo, ckpMap[row.linkId], ownPublicKeys,
                        decryptThumbnail = false,
                        albumLinkIds = albumLinkIds,
                        photosRootLinkId = shareService.photosRootLinkId(),
                    )
                }
            }
            if (toSave.isNotEmpty()) {
                photoListingDao.upsertAll(toSave)
                yield()
                delay(100)
            }
        }
    }

    /**
     * Resume-time poll for a fully-listed account that can't arm an event anchor (its events
     * endpoint returns "Invalid ID"). Fetches ONLY the newest listing page and inserts any photo not
     * already in the DB — a new Drive upload (this app's or another client's) is the newest, so it
     * shows up within one cheap page instead of forcing a full re-walk of the whole library on every
     * resume. Strictly insert-only: it never prunes, never touches the listing cursor or completion
     * flag, so it can't drop a row the full refresh owns. Mirrors the per-photo build in
     * [doRefreshCloudPhotos] for the handful of genuinely new links.
     */
    private suspend fun refreshNewestPage(userId: UserId) {
        try {
            val volumeId = shareService.getVolumeId(userId)
            val shareId = shareService.getShareId(userId, volumeId)
            shareService.ensurePhotosVolumeReady(userId)
            val rootLinkKeyBytes = shareService.getRootLinkKeyBytes(userId) ?: return
            val manager = apiProvider.get<DriveApiService>(userId)
            val thumbnailCacheDir = File(context.cacheDir, "thumbnails").also { it.mkdirs() }
            val activeVolumeId = shareService.volumeId() ?: volumeId
            val effectiveShareId = shareService.shareId() ?: shareId
            val rootLinkId = shareService.photosRootLinkId()
            val ownPublicKeys = cryptoHelper.getOwnPublicKeysArmored(userId)

            val page = fetchPhotoPageWithRetry(manager, activeVolumeId, null)
            if (page.links.isEmpty()) return

            // Only photos we don't already have are interesting — new uploads. Tag changes and
            // deletes stay the full refresh's job; this path is purely additive.
            val existing = runCatching {
                photoListingDao.getByLinkIds(page.links.map { it.linkId }).associateBy { it.linkId }
            }.getOrElse { emptyMap() }
            val newStubs = page.links.filter { existing[it.linkId] == null && !isRecentlyTrashed(it.linkId) }
            if (newStubs.isEmpty()) return
            Log.d(TAG, "refreshNewestPage: ${newStubs.size} new photo(s) on the newest page")

            val newLinkIds = newStubs.map { it.linkId }
            val linkDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, newLinkIds)

            // Parent keys: root plus any album parents among the new photos (mirrors doRefreshCloudPhotos).
            val parentKeyCache = mutableMapOf<String?, ByteArray?>()
            parentKeyCache[rootLinkId] = rootLinkKeyBytes
            val albumParentIds = linkDetailMap.values
                .mapNotNull { it.link.parentLinkId }
                .filter { it != rootLinkId }
                .toSet()
            if (albumParentIds.isNotEmpty()) {
                val albumDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, activeVolumeId, albumParentIds.toList())
                for ((albumId, albumDetail) in albumDetailMap) {
                    val aLink = albumDetail.link
                    if (aLink.nodeKey != null && aLink.nodePassphrase != null) {
                        parentKeyCache[albumId] = try {
                            cryptoHelper.decryptNodeKey(aLink.nodeKey, aLink.nodePassphrase, rootLinkKeyBytes)
                        } catch (e: Exception) {
                            Log.w(TAG, "refreshNewestPage: albumKey failed for $albumId: ${e.message}")
                            rootLinkKeyBytes
                        }
                    }
                }
            }

            // Thumbnail URLs (prefer the small 512px type-1, same as the grid).
            val thumbnailIdToLinkId = mutableMapOf<String, String>()
            for ((linkId, detail) in linkDetailMap) {
                val thumbnailList = detail.link.fileProperties?.activeRevision?.thumbnails
                    ?: detail.photo?.activeRevision?.thumbnails
                val tid = thumbnailList?.firstOrNull { it.type == 1 }?.thumbnailId
                    ?: thumbnailList?.firstOrNull { it.type == 2 }?.thumbnailId
                    ?: thumbnailList?.firstOrNull()?.thumbnailId
                if (tid != null) thumbnailIdToLinkId[tid] = linkId
            }
            val thumbnailUrlMap: Map<String, ThumbnailUrlInfo> =
                if (thumbnailIdToLinkId.isNotEmpty())
                    linkDetailHelpers.batchFetchThumbnailUrls(userId, activeVolumeId, thumbnailIdToLinkId.keys.toList())
                else emptyMap()
            val thumbnailInfoByLinkId: Map<String, ThumbnailUrlInfo> =
                thumbnailIdToLinkId.entries.mapNotNull { (tid, linkId) ->
                    thumbnailUrlMap[tid]?.let { linkId to it }
                }.toMap()

            val ckpMap = linkDetailHelpers.batchFetchContentKeyPackets(userId, effectiveShareId, newLinkIds)

            val albumLinkIds = cachedAlbumLinkIds()
            val toSave = mutableListOf<eu.akoos.photos.data.db.entity.PhotoListingEntity>()
            for (stub in newStubs) {
                val detail = linkDetailMap[stub.linkId]
                val parentId = detail?.link?.parentLinkId
                val parentKeyBytes = parentKeyCache[parentId] ?: rootLinkKeyBytes
                val thumbnailInfo = thumbnailInfoByLinkId[stub.linkId]
                toSave += photoEntityBuilder.build(
                    stub, detail, userId, effectiveShareId, activeVolumeId, parentKeyBytes,
                    thumbnailCacheDir, thumbnailInfo, ckpMap[stub.linkId], ownPublicKeys,
                    decryptThumbnail = false,
                    albumLinkIds = albumLinkIds,
                    photosRootLinkId = shareService.photosRootLinkId(),
                )
            }
            if (toSave.isEmpty()) return
            photoListingDao.upsertAll(toSave)

            // Seed the lazy scheduler with these parents, then prefetch the new rows so the freshly
            // inserted photo binds a real thumbnail at the top of the gallery instead of a blank.
            val parentKeys = parentKeyCache.entries
                .mapNotNull { (k, v) -> if (k != null && v != null) k to v else null }
                .toMap()
            if (parentKeys.isNotEmpty()) thumbnailDecryptScheduler.populateParentKeys(parentKeys)
            thumbnailDecryptScheduler.prefetch(userId, toSave)

            context.settingsDataStore.edit { it[SettingsKeys.LAST_SYNC_MS] = System.currentTimeMillis() }
            Log.d(TAG, "refreshNewestPage: inserted ${toSave.size} new photo(s)")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "refreshNewestPage failed: ${e.message}")
        }
    }

    /** When the favourites last matched the volume's favourite listing; see [syncFavoriteTags]. */
    private val lastFavoriteSyncMs = java.util.concurrent.atomic.AtomicLong(0L)

    /**
     * Brings the stored favourites in step with the volume's favourite-filtered listing ([favoriteTagWrites]):
     * Drive's change feed sends nothing when another device (un)favourites an existing photo. One small paged
     * request, at most once a minute; a failure only waits for the next pass.
     */
    private suspend fun syncFavoriteTags(userId: UserId, volumeId: String) {
        val now = System.currentTimeMillis()
        val prev = lastFavoriteSyncMs.get()
        if (prev > 0L && now - prev < FAVORITE_SYNC_MIN_GAP_MS) return
        if (!lastFavoriteSyncMs.compareAndSet(prev, now)) return
        try {
            val manager = apiProvider.get<DriveApiService>(userId)
            val favorites = LinkedHashSet<String>()
            var anchor: String? = null
            for (page in 0 until FAVORITE_SYNC_MAX_PAGES) {
                val links = semaphore.withPermit {
                    manager.invoke { getPhotoLinks(volumeId, anchor, tag = FAVORITE_TAG) }.valueOrThrow
                }.links
                if (links.isEmpty()) break
                val before = favorites.size
                links.forEach { favorites += it.linkId }
                // A page that adds nothing new would only repeat: stop rather than loop.
                if (favorites.size == before) break
                anchor = links.last().linkId
                if (page == FAVORITE_SYNC_MAX_PAGES - 1) return
            }
            val listedRows = favorites.toList().flatMapSqlChunks { photoListingDao.getTags(it) }
            val rowsWithTag = photoListingDao.getListedRowsWithTag(userId.id, volumeId, FAVORITE_TAG)
            val writes = favoriteTagWrites(favorites, listedRows, rowsWithTag)
            for ((linkId, csv) in writes) photoListingDao.setTagsCsv(linkId, csv)
            Log.d(TAG, "incremental: favourite sync, ${favorites.size} listed, ${writes.size} changed")
            if (writes.isNotEmpty()) {
                eu.akoos.photos.util.SyncDiagnostics.log("incremental: ${writes.size} favourite(s) changed elsewhere")
            }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            lastFavoriteSyncMs.set(0L)
            Log.w(TAG, "incremental: favourite sync failed: ${e.message}")
        }
    }

    suspend fun refreshCloudPhotosIncremental(userId: UserId): Unit = withContext(Dispatchers.IO) {
        refreshIncrementalMutex.withLock { doRefreshCloudPhotosIncremental(userId) }
    }

    /**
     * Claims the fallback full-refresh window when [cooldownMs] has passed since the last fallback
     * started. A compare-and-set, so two callers racing on the same stale value cannot both pass: the
     * loser sees the winner's fresh stamp.
     */
    private fun claimFallbackWindow(cooldownMs: Long): Boolean {
        val now = System.currentTimeMillis()
        val prev = lastFallbackFullRefreshMs.get()
        return fallbackRefreshDue(now, prev, cooldownMs) && lastFallbackFullRefreshMs.compareAndSet(prev, now)
    }

    /**
     * Saves the server's latest event anchor as the feed's starting point. Called only right after a full
     * refresh that listed the whole library, since the feed delivers changes from here on and never a
     * backfill.
     */
    private suspend fun armEventAnchor(userId: UserId, volumeId: String, anchorKey: Preferences.Key<String>) {
        try {
            val latestAnchor = sdkRouting.run(
                eu.akoos.photos.data.sdk.SdkRoute.EVENTS,
                viaSdk = { sdkEventOps.latestCursor(userId, volumeId) },
            ) {
                val manager = apiProvider.get<DriveApiService>(userId)
                semaphore.withPermit {
                    manager.invoke { getLatestEventAnchor(volumeId) }.valueOrThrow
                }.eventId
            }
            context.settingsDataStore.edit { it[anchorKey] = latestAnchor }
            Log.d(TAG, "incremental: initial anchor saved $latestAnchor")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            if (shouldResetEventAnchor(e)) {
                // The endpoint refused the anchor rather than failed to answer, so there is
                // nothing here worth keeping. Clearing covers the case where a concurrent
                // pass armed one between this branch's read and now: that value came from
                // the same call this one just proved unusable, and inheriting it would put
                // the next pass straight onto the doomed events walk. The full refresh
                // before this already brought the library current, so nothing is lost by leaving
                // the feed unarmed until a later pass retries.
                val known = if (isKnownFatalEventAnchorCode(e)) "refused" else "unrecognised"
                clearEventAnchor(anchorKey)
                Log.w(TAG, "incremental: event anchor $known (${listingErrorDetail(e)}), cleared, staying on full refresh")
            } else {
                Log.w(TAG, "incremental: could not get event anchor (${e.message}), will retry after cooldown")
            }
        }
    }

    /**
     * The full refresh an incremental pass falls back to when its feed cannot carry on, held to one per
     * [fallbackFullRefreshCooldownMs]. Once the walk listed the whole library, a feed left with no anchor
     * is armed again straight away, so the next pass is incremental.
     */
    private suspend fun fullRefreshAfterFeedFailure(
        userId: UserId,
        volumeId: String?,
        anchorKey: Preferences.Key<String>?,
        reason: String,
    ) {
        if (!claimFallbackWindow(fallbackFullRefreshCooldownMs)) {
            eu.akoos.photos.util.SyncDiagnostics.log("incremental: $reason, full refresh held by the cool-down")
            return
        }
        eu.akoos.photos.util.SyncDiagnostics.log("incremental: $reason, full refresh")
        refreshCloudPhotos(userId)
        lastFallbackFullRefreshMs.set(System.currentTimeMillis())
        if (volumeId == null || anchorKey == null || !lastFullRefreshComplete) return
        if (context.settingsDataStore.data.first()[anchorKey] == null) armEventAnchor(userId, volumeId, anchorKey)
    }

    /**
     * Drops a stored event anchor. A failure to write is logged rather than raised, so clearing
     * never takes down the error path that asked for it, but cancellation propagates: a cancelled
     * scope must not swallow the signal and carry on into a full refresh.
     */
    private suspend fun clearEventAnchor(key: Preferences.Key<String>) {
        try {
            context.settingsDataStore.edit { it.remove(key) }
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.w(TAG, "incremental: event anchor clear failed: ${e.message}")
        }
    }

    private suspend fun doRefreshCloudPhotosIncremental(userId: UserId) {
        // Held outside the try so the catch can still reach the anchor it needs to clear: the key is
        // derived from a volume lookup that is itself inside the try and can throw.
        var resettableAnchorKey: Preferences.Key<String>? = null
        var feedVolumeId: String? = null
        // Links the event feed named this pass, for the closing phase marker. Its own phase label, so
        // a full refresh the pass falls back to keeps its own start and end.
        var eventLinks = 0
        eu.akoos.photos.util.PerfDiagnostics.mark("cloudrefresh-incremental:start", 0)
        try {
            val volumeId = shareService.getVolumeId(userId)
            feedVolumeId = volumeId
            val anchorKey = SettingsKeys.eventAnchorKey(userId.id, volumeId)
            resettableAnchorKey = anchorKey
            val prefs = context.settingsDataStore.data.first()
            val storedAnchor: String? = prefs[anchorKey]

            if (storedAnchor == null) {
                // A fully-listed account that still can't arm an event anchor (its events endpoint
                // returns "Invalid ID") would otherwise re-walk the whole library on every resume
                // just to notice one new photo. Poll only the newest listing page instead — a new
                // upload (this app's or another client's) is the newest, so it lands within one cheap
                // page. The rate-limited full refresh below still runs (far less often) to catch
                // deletes, backfill the rest, and retry arming the anchor.
                val newestPageCompleteKey = SettingsKeys.photoListingCompleteKey(userId.id, volumeId)
                if (prefs[newestPageCompleteKey] == true) refreshNewestPage(userId)

                // Rate-limit the fallback full-refresh — if getLatestEventAnchor keeps
                // returning "Invalid ID" every call would otherwise re-trigger a full
                // refresh, looping forever (see lastFallbackFullRefreshMs comment above).
                // Backfilling (lastFullRefreshComplete == false) → short floor so an interrupted
                // listing finishes; fully listed → long poll interval so a missing-anchor account
                // doesn't re-walk the whole stream on every unlock.
                val cooldown = if (lastFullRefreshComplete) completedListingPollCooldownMs
                               else fallbackFullRefreshCooldownMs
                if (!claimFallbackWindow(cooldown)) {
                    Log.d(TAG, "incremental: skipping fallback full-refresh, within the ${cooldown}ms cooldown or claimed by another caller")
                    return
                }

                refreshCloudPhotos(userId)
                // Re-arm the cooldown from when the walk FINISHED, not when it started: with the
                // mid-walk resume-after-backoff a single pass can run for minutes, so arming only up
                // front would let a partial backfill keep re-claiming the floor and stall. (The CAS
                // above still atomically claims the window so two racing callers can't double-walk.)
                lastFallbackFullRefreshMs.set(System.currentTimeMillis())
                // Only arm the incremental event feed when the full refresh actually wrote the
                // WHOLE library. The events endpoint delivers future deltas, never a backfill,
                // so saving the "caught up to now" anchor on top of a partially-populated DB
                // (a crashed/aborted/incomplete refresh) would strand the rows that never
                // landed. Leaving the anchor unsaved makes the next launch full-refresh again
                // and retry them.
                if (!lastFullRefreshComplete) {
                    Log.w(TAG, "incremental: full refresh incomplete, leaving anchor unsaved to retry next launch")
                    return
                }
                armEventAnchor(userId, volumeId, anchorKey)
                return
            }

            val shareId = shareService.getShareId(userId, volumeId)
            val rootLinkKeyBytes = shareService.getRootLinkKeyBytes(userId)
            val thumbnailCacheDir = File(context.cacheDir, "thumbnails").also { it.mkdirs() }
            val manager = apiProvider.get<DriveApiService>(userId)

            val batch = sdkRouting.run(
                eu.akoos.photos.data.sdk.SdkRoute.EVENTS,
                viaSdk = { sdkEventOps.changesSince(userId, volumeId, storedAnchor) },
            ) {
                var anchor: String = storedAnchor
                var hasMore = true
                val upserts = mutableListOf<String>()
                val deletes = mutableListOf<String>()
                while (hasMore) {
                    val eventsResp = semaphore.withPermit {
                        manager.invoke { getEvents(volumeId, anchor) }.valueOrThrow
                    }
                    for (event in eventsResp.events) {
                        val linkId = event.link?.linkId ?: event.linkId ?: continue
                        if (isStreamRemovalEvent(event.eventType, event.link?.state)) {
                            deletes += linkId
                        } else {
                            upserts += linkId
                        }
                    }
                    anchor = eventsResp.eventId
                    hasMore = eventsResp.more != 0
                }
                eu.akoos.photos.data.sdk.EventBatch(upserts, deletes, anchor)
            }
            if (batch.continuityLost) {
                // The server could not hand over the changes since the stored anchor: the same reset an
                // anchor the feed refuses gets, so a fresh one is armed after a full listing.
                clearEventAnchor(anchorKey)
                fullRefreshAfterFeedFailure(userId, volumeId, anchorKey, "change feed lost continuity")
                return
            }
            val currentAnchor: String = batch.cursor
            var upsertLinkIds = batch.upserts.toMutableList()
            val deleteLinkIds = batch.deletes.toMutableList()
            eventLinks = upsertLinkIds.size + deleteLinkIds.size

            if (deleteLinkIds.isNotEmpty()) {
                // One event batch is however many deletes happened since the last pass, so the id
                // list is unbounded and gets sliced under the per-statement host-variable cap.
                deleteLinkIds.forEachSqlChunk { photoListingDao.deleteByLinkIds(userId.id, it) }
                // The edges are a separate table and outlive the rows they name, so an album screen
                // (which enumerates through them) would keep painting a photo that no longer
                // exists. Logged rather than thrown: the photo rows are already gone, and losing
                // the whole incremental pass over a stale edge is the worse trade.
                try {
                    deleteLinkIds.forEachSqlChunk { albumPhotoMembershipDao.deleteForPhotos(it) }
                } catch (e: Exception) {
                    if (e is kotlinx.coroutines.CancellationException) throw e
                    Log.w(TAG, "incremental: album membership cleanup failed: ${e.message}")
                }
                Log.d(TAG, "incremental: deleted ${deleteLinkIds.size} links")
            }

            upsertLinkIds = upsertLinkIds.filter { it !in deleteLinkIds }.toMutableList()
            if (upsertLinkIds.isNotEmpty()) {
                val linkDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, upsertLinkIds)

                // A trash can reach the feed as an update whose event payload does not carry the new
                // state, but the link endpoint always does. Any candidate the fetch reports trashed is
                // removed like a delete rather than upserted, or the full listing (which already
                // dropped it) and this feed would take turns removing and re-adding it.
                val trashedNow = upsertLinkIds.filter { linkDetailMap[it]?.link?.state == LINK_STATE_TRASHED }
                if (trashedNow.isNotEmpty()) {
                    trashedNow.forEachSqlChunk { photoListingDao.deleteByLinkIds(userId.id, it) }
                    try {
                        trashedNow.forEachSqlChunk { albumPhotoMembershipDao.deleteForPhotos(it) }
                    } catch (e: Exception) {
                        if (e is kotlinx.coroutines.CancellationException) throw e
                        Log.w(TAG, "incremental: album membership cleanup failed for trashed: ${e.message}")
                    }
                    upsertLinkIds = upsertLinkIds.filterNot { it in trashedNow }.toMutableList()
                    eu.akoos.photos.util.SyncDiagnostics.log("incremental: ${trashedNow.size} trashed elsewhere, removed locally")
                    Log.d(TAG, "incremental: removed ${trashedNow.size} trashed links")
                }

                val rootLinkId = shareService.photosRootLinkId()
                val parentKeyCache = mutableMapOf<String?, ByteArray?>()
                parentKeyCache[rootLinkId] = rootLinkKeyBytes
                val albumParentIds = linkDetailMap.values
                    .mapNotNull { it.link.parentLinkId }
                    .filter { it != rootLinkId }
                    .toSet()
                if (albumParentIds.isNotEmpty() && rootLinkKeyBytes != null) {
                    val albumDetailMap = linkDetailHelpers.batchFetchLinkDetails(userId, volumeId, albumParentIds.toList())
                    for ((albumId, albumDetail) in albumDetailMap) {
                        val aLink = albumDetail.link
                        if (aLink.nodeKey != null && aLink.nodePassphrase != null) {
                            parentKeyCache[albumId] = try {
                                cryptoHelper.decryptNodeKey(aLink.nodeKey, aLink.nodePassphrase, rootLinkKeyBytes)
                            } catch (e: Exception) {
                                // Falling back to root key means photos under this album will
                                // decrypt with the wrong parent key — they'll show garbage names
                                // or fail thumbnail decrypt. Most common cause is a shared
                                // album whose access was revoked mid-sync. Worth a WARN log so
                                // it doesn't disappear silently.
                                Log.w(TAG, "stream: album $albumId key decrypt failed (${e.message}) — falling back to root key, expect cosmetic glitches on its photos")
                                rootLinkKeyBytes
                            }
                        }
                    }
                }

                val thumbnailIdToLinkId = mutableMapOf<String, String>()
                for ((linkId, detail) in linkDetailMap) {
                    val thumbnailList = detail.link.fileProperties?.activeRevision?.thumbnails
                        ?: detail.photo?.activeRevision?.thumbnails
                    val tid = thumbnailList?.firstOrNull { it.type == 1 }?.thumbnailId
                        ?: thumbnailList?.firstOrNull()?.thumbnailId
                    if (tid != null) thumbnailIdToLinkId[tid] = linkId
                }
                val thumbnailUrlMap = if (thumbnailIdToLinkId.isNotEmpty())
                    linkDetailHelpers.batchFetchThumbnailUrls(userId, volumeId, thumbnailIdToLinkId.keys.toList())
                else emptyMap()
                val thumbnailInfoByLinkId: Map<String, ThumbnailUrlInfo> =
                    thumbnailIdToLinkId.entries.mapNotNull { (tid, lId) ->
                        thumbnailUrlMap[tid]?.let { lId to it }
                    }.toMap()

                val ckpMap = linkDetailHelpers.batchFetchContentKeyPackets(userId, shareId, upsertLinkIds)
                val ownPublicKeys = cryptoHelper.getOwnPublicKeysArmored(userId)
                val albumLinkIds = cachedAlbumLinkIds()

                val entities = upsertLinkIds.mapNotNull { linkId ->
                    val detail = linkDetailMap[linkId] ?: return@mapNotNull null
                    detail.photo ?: return@mapNotNull null.also { Log.w(TAG, "incremental: skip non-photo $linkId") }
                    val stub = PhotoLinkDto(
                        linkId = linkId,
                        captureTime = detail.photo.captureTime ?: 0L,
                    )
                    val parentId = detail.link.parentLinkId
                    val parentKeyBytes = parentKeyCache[parentId] ?: rootLinkKeyBytes
                    val thumbnailInfo = thumbnailInfoByLinkId[linkId]
                    // Same lazy-thumbnail rationale as the full refresh — incremental
                    // updates also defer the per-photo thumbnail decrypt to scroll time.
                    photoEntityBuilder.build(
                        stub, detail, userId, shareId, volumeId, parentKeyBytes,
                        thumbnailCacheDir, thumbnailInfo, ckpMap[linkId], ownPublicKeys,
                        decryptThumbnail = false,
                        albumLinkIds = albumLinkIds,
                        photosRootLinkId = shareService.photosRootLinkId(),
                    )
                }
                // Validate cached file:// URLs against the on-disk file too, not just the
                // DB value: after "Clear app cache" the rows survive but the underlying
                // files don't, and preserving the stale URL would suppress the lazy-decrypt
                // request in PhotoCell (it only fires for thumbnailUrl == null). See the
                // longer comment in [doRefreshCloudPhotos] for the full story.
                // Chunked: one event batch is unbounded, and an oversized IN list fails the whole
                // read, which would drop every carried thumbnail rather than just the excess.
                val existingByLinkId = entities.map { it.linkId }
                    .flatMapSqlChunks { photoListingDao.getByLinkIds(it) }
                    .associateBy { it.linkId }
                val entitiesToSave = entities.map { entity ->
                    val existing = existingByLinkId[entity.linkId]
                    val withThumb = if (entity.thumbnailUrl == null) {
                        val carry = existing?.thumbnailUrl
                            ?.takeIf { thumbnailHelpers.isCachedValid(it) }
                        entity.copy(thumbnailUrl = carry)
                    } else entity
                    // The link details an event is rebuilt from mostly carry no tags, so an event (a favourite
                    // given elsewhere, a rename) would wipe the stored ones; they stay, and the favourite
                    // listing below settles the favourite itself.
                    val carried = if (withThumb.tagsCsv.isEmpty() && !existing?.tagsCsv.isNullOrEmpty()) {
                        withThumb.copy(tagsCsv = existing!!.tagsCsv)
                    } else withThumb
                    // A guard against an unproven path, not a fix for anything observed. A photo
                    // inside an album another user shared has its parent and album flag pinned when
                    // the album loads, because the server reports no parent for such a row and the
                    // recipient holds no key for the owner's photos root. Those albums sit on a
                    // foreign volume and this feed subscribes only to the user's own photos volume,
                    // so an event for one most likely cannot arrive at all. If one ever did, the
                    // server's raw values would clear the pin and land someone else's photo on this
                    // user's timeline, so an existing pin outranks whatever the event carries.
                    val pinned = if (existing != null && existing.isChildOfAlbum && !carried.isChildOfAlbum) {
                        carried.copy(isChildOfAlbum = true, parentLinkId = existing.parentLinkId)
                    } else carried
                    pinned.keepingGpsCheckOf(existing)
                }
                photoListingDao.upsertAll(entitiesToSave)
                Log.d(TAG, "incremental: upserted ${entities.size} photos")

                // A photo that reaches this feed as an album child is one somebody contributed to a
                // shared album, and the photo row alone leaves it invisible: the album screen's
                // instant paint enumerates an album through the membership edges, so without an edge
                // the contribution only appears after a full album load. IGNORE on conflict, so this
                // adds the missing edge and never disturbs one the album load already wrote.
                val newEdges = entitiesToSave.mapNotNull { entity ->
                    entity.parentLinkId
                        ?.takeIf { entity.isChildOfAlbum }
                        ?.let { AlbumPhotoMembershipEntity(it, entity.linkId) }
                }
                if (newEdges.isNotEmpty()) {
                    runCatching { albumPhotoMembershipDao.upsertAll(newEdges) }
                        .onFailure { Log.w(TAG, "incremental: album membership upsert failed: ${it.message}") }
                }

                // Seed lazy-thumbnail scheduler with parent keys (root + albums) we already
                // decrypted in this incremental pass — same rationale as the full refresh.
                thumbnailDecryptScheduler.populateParentKeys(
                    parentKeyCache.entries.mapNotNull { (k, v) ->
                        if (k != null && v != null) k to v else null
                    }.toMap(),
                )
            }

            context.settingsDataStore.edit { it[anchorKey] = currentAnchor }
            Log.d(TAG, "incremental: anchor updated to $currentAnchor")
            syncFavoriteTags(userId, volumeId)
        } catch (e: DriveNotFoundException) {
            Log.w(TAG, "refreshCloudPhotosIncremental: DriveNotFoundException: ${e.message}")
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            when (eventFeedFailureAction(e)) {
                EventFeedFailureAction.RETRY_INCREMENTAL -> {
                    // The anchor isn't advanced on this path, so the next incremental pass reads the
                    // same events once the connection is back instead of re-listing everything.
                    Log.w(TAG, "refreshCloudPhotosIncremental: connection failure, retrying incrementally next pass: ${e.message}")
                    eu.akoos.photos.util.SyncDiagnostics.log(
                        "incremental: connection failure (${listingErrorDetail(e)}), anchor kept, no full refresh",
                    )
                }
                EventFeedFailureAction.RESET_ANCHOR_AND_REFRESH -> {
                    // Without this the stored anchor survives its own rejection: every later pass
                    // re-sends the same value, fails the same way, and pays a full re-walk for it, so
                    // the incremental path never runs again. Dropping it costs one full refresh.
                    resettableAnchorKey?.let { key -> clearEventAnchor(key) }
                    Log.w(TAG, "refreshCloudPhotosIncremental: anchor cleared (${listingErrorDetail(e)}), falling back to full refresh")
                    fullRefreshAfterFeedFailure(
                        userId, feedVolumeId, resettableAnchorKey, "event anchor refused (${listingErrorDetail(e)})",
                    )
                }
                EventFeedFailureAction.FULL_REFRESH -> {
                    Log.e(TAG, "refreshCloudPhotosIncremental failed, falling back to full refresh", e)
                    fullRefreshAfterFeedFailure(
                        userId, feedVolumeId, resettableAnchorKey, "incremental failed (${e.javaClass.simpleName})",
                    )
                }
            }
        } finally {
            eu.akoos.photos.util.PerfDiagnostics.mark("cloudrefresh-incremental:end", eventLinks)
        }
    }
}

/** The least time between two favourite syncs in [PhotoStreamService.syncFavoriteTags]. */
private const val FAVORITE_SYNC_MIN_GAP_MS = 20_000L

/** A favourite listing longer than this many pages is left to the full listing. */
private const val FAVORITE_SYNC_MAX_PAGES = 50
