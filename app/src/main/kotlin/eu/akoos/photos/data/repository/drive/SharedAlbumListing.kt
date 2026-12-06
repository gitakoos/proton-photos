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

import android.util.Log
import eu.akoos.photos.data.db.dao.CloudAlbumDao
import eu.akoos.photos.data.db.entity.CloudAlbumEntity
import eu.akoos.photos.domain.entity.Album

private const val TAG = "SharedAlbumListing"

/**
 * One step of the shared-with-me listing that failed: which feed or share, the error it gave, and the
 * album link ids it lost. [lostLinkIds] is null for a failure that cannot say what it lost (a feed).
 */
internal data class SharedListingFailure(
    val step: String,
    val error: Throwable,
    val lostLinkIds: Set<String>? = null,
)

/**
 * A run of the shared-with-me listing and how much of the server's answer it read. Only a [Complete]
 * listing is the whole answer; the others can be missing albums the user still has.
 */
internal sealed interface SharedAlbumListing {
    val albums: List<Album>

    /** Every feed was read to its last page and every album in it was read. Empty means none are shared. */
    data class Complete(override val albums: List<Album>) : SharedAlbumListing

    /** A feed answered, but another feed or a share failed, so [albums] may be missing some. */
    data class Partial(
        override val albums: List<Album>,
        val failures: List<SharedListingFailure>,
    ) : SharedAlbumListing {
        /**
         * The albums a prune must keep: every one a failure lost, when each failure names them. Null when
         * a failure cannot say what it lost, and then nothing may be pruned.
         */
        val keptLinkIds: Set<String>?
            get() = if (failures.all { it.lostLinkIds != null }) failures.flatMapTo(HashSet()) { it.lostLinkIds!! } else null
    }

    /** No feed answered. */
    data class Failed(val failures: List<SharedListingFailure>) : SharedAlbumListing {
        override val albums: List<Album> get() = emptyList()
    }
}

/** The listing of [albums] read from [feedsAnswered] feeds, the steps in [failures] having failed. */
internal fun sharedAlbumListingOf(
    albums: List<Album>,
    feedsAnswered: Int,
    failures: List<SharedListingFailure>,
): SharedAlbumListing = when {
    feedsAnswered == 0 -> SharedAlbumListing.Failed(failures)
    failures.isEmpty() -> SharedAlbumListing.Complete(albums)
    else -> SharedAlbumListing.Partial(albums, failures)
}

/**
 * Runs the shared-with-me [listing] and makes the shared rows of the album cache match it.
 *
 * A failed listing throws its first feed error and leaves the cache as it was. A complete one, empty
 * included, is the whole answer: every other shared row goes through [dropAlbum], except a row written
 * since [listingStartedMs]. A partial one whose failures each name the albums they lost prunes the same
 * way but keeps those albums; one with a failure that cannot say what it lost drops nothing. Owned rows
 * are never touched.
 */
internal suspend fun refreshSharedAlbumCache(
    dao: CloudAlbumDao,
    listingStartedMs: Long,
    nowMs: () -> Long = System::currentTimeMillis,
    dropAlbum: suspend (linkId: String) -> Unit,
    listing: suspend () -> SharedAlbumListing,
): List<Album> {
    val listed = listing()
    if (listed is SharedAlbumListing.Failed) {
        Log.w(TAG, "shared-with-me listing failed: ${describe(listed.failures)}")
        throw listed.failures.firstOrNull()?.error ?: IllegalStateException("the shared-with-me listing read no feed")
    }
    try {
        val now = nowMs()
        dao.upsertAll(listed.albums.map { CloudAlbumEntity.fromDomain(it, now) })
        val kept: Set<String>? = when (listed) {
            is SharedAlbumListing.Complete -> emptySet()
            is SharedAlbumListing.Partial -> listed.keptLinkIds
            is SharedAlbumListing.Failed -> null
        }
        if (listed is SharedAlbumListing.Partial) {
            val outcome = if (kept == null) "cache not pruned" else "pruned except ${kept.size} album(s)"
            Log.w(TAG, "shared-with-me listing partial, $outcome: ${describe(listed.failures)}")
        }
        if (kept != null) {
            dao.getSharedLinkIdsFetchedBefore(minOf(listingStartedMs, now))
                .filterNot { it in kept }
                .forEach { dropAlbum(it) }
        }
    } catch (e: Exception) {
        if (e is kotlinx.coroutines.CancellationException) throw e
        Log.w(TAG, "shared-with-me cache persist failed (${e.message}), in-memory result still returned")
    }
    return listed.albums
}

private fun describe(failures: List<SharedListingFailure>): String =
    failures.joinToString("; ") { "${it.step}: ${it.error::class.simpleName} ${it.error.message}" }
