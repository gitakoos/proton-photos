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

package eu.akoos.photos.data.offline

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.core.edit
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.di.AppScope
import eu.akoos.photos.domain.entity.CloudPhoto
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import me.proton.core.domain.entity.UserId
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "ReplaceFollower"

/** Followed replacements remembered at most; the oldest go first. */
internal const val MAX_FOLLOWED = 2000

/** Replaces marks remembered at most; the oldest go first. */
internal const val MAX_MARKS = 2000

/** Pinned photos missing from the listing looked up in one run, at most; the rest wait for the next. */
private const val MAX_LOOKUPS_PER_RUN = 50

/** How long a trashed pinned photo found with no replacement waits before it is looked up again. */
private const val NOT_FOUND_RETRY_MS = 15 * 60_000L

/** What the follower reads of Drive and of the timeline listing. */
interface ReplaceFollowSource {
    /** Fresh facts of those of [linkIds] Drive still knows, trashed ones included. Throws when Drive cannot be asked. */
    suspend fun facts(userId: UserId, linkIds: Collection<String>): Map<String, ReplaceLinkFacts>

    /** Of [linkIds], the ones the timeline listing holds. */
    suspend fun listed(userId: UserId, linkIds: Collection<String>): Set<String>

    /** The photos in the timeline listing named exactly one of [names]. */
    suspend fun sameNamed(userId: UserId, names: Collection<String>): List<String>

    /** At most [limit] photos in the timeline listing captured in the second [captureTime]. */
    suspend fun sameCaptured(userId: UserId, captureTime: Long, limit: Int): List<String>

    /** The photo [facts] describes, as the offline fetch needs it. */
    suspend fun photoOf(userId: UserId, facts: ReplaceLinkFacts): CloudPhoto
}

/**
 * Follows a photo replaced on another device: when a photo pinned for offline is in the Drive trash, the photo
 * that took its place is found by the replaces mark it carries (looked for under the old photo's names, its
 * capture time and the marks seen before, through copies replaced in turn), or, for one made without the mark,
 * by the same name, capture time and other bytes, uploaded within minutes of the original going to the trash.
 * The pin then moves to it ([OfflinePinMover]). Each followed replacement is noted, so it is acted on once; a
 * lookup that fails does nothing and is asked again after the next refresh.
 *
 * Pins exist only for Drive photos, so this runs for a signed-in account only: a guest has no pins and no
 * account to ask Drive with, and nothing here starts without a user id.
 */
@Singleton
class ReplaceFollower @Inject constructor(
    @ApplicationContext private val context: Context,
    private val source: ReplaceFollowSource,
    private val pins: OfflinePinMover,
    @AppScope private val appScope: CoroutineScope,
) {
    private val running = Mutex()
    private val notFoundAt = ConcurrentHashMap<String, Long>()

    /** Runs a follow pass on the app's scope after a listing refresh; a pass already running takes this one's place. */
    fun afterRefresh(userId: UserId) {
        appScope.launch {
            if (!running.tryLock()) return@launch
            try {
                follow(userId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "replacement lookup failed; asked again after the next refresh: ${e.message}")
            } finally {
                running.unlock()
            }
        }
    }

    /** One pass: the pinned photos gone from the listing, the trashed ones among them, and the pins moved. Returns how many moved. */
    internal suspend fun follow(userId: UserId): Int {
        val pinned = pins.pinnedLinkIds()
        if (pinned.isEmpty()) return 0
        val now = System.currentTimeMillis()
        val missing = (pinned - source.listed(userId, pinned))
            .filter { (notFoundAt[it] ?: 0L) + NOT_FOUND_RETRY_MS <= now }
            .take(MAX_LOOKUPS_PER_RUN)
        if (missing.isEmpty()) return 0
        val olds = source.facts(userId, missing).values.filter { it.trashed }
        if (olds.isEmpty()) return 0
        val nodes = chainNodes(userId, olds)
        noteMarks(nodes.values, now)
        val indexed = marks()
        val followed = followedPairs()
        var moved = 0
        for (old in olds) {
            val found = replacementOf(old, nodes.values, indexed)
            if (found == null) {
                notFoundAt[old.linkId] = now
                continue
            }
            if ((found.oldLinkId to found.newLinkId) in followed) continue
            val replacement = nodes[found.newLinkId] ?: continue
            if (pins.move(userId, found.oldLinkId, source.photoOf(userId, replacement))) {
                noteFollowed(found, System.currentTimeMillis())
                moved++
                Log.d(TAG, "offline pin followed a replacement made elsewhere (${if (found.byMark) "mark" else "name"})")
            }
        }
        return moved
    }

    /**
     * Every link that may stand in a replacement chain of the trashed [olds]: the listed photos of their names
     * and capture times, the photos the mark index names as their replacements, and the links those marks lead
     * through, trashed middles included.
     */
    private suspend fun chainNodes(userId: UserId, olds: List<ReplaceLinkFacts>): Map<String, ReplaceLinkFacts> {
        val indexed = marks()
        val nodes = LinkedHashMap<String, ReplaceLinkFacts>()
        olds.forEach { nodes[it.linkId] = it }
        val wanted = LinkedHashSet<String>()
        val names = olds.flatMap { old -> old.name?.takeIf { it.isNotEmpty() }?.let(::nameVariants).orEmpty() }.distinct()
        if (names.isNotEmpty()) wanted += source.sameNamed(userId, names)
        fun follow(node: ReplaceLinkFacts) {
            indexed[node.linkId]?.let { if (it !in nodes) wanted += it }
            node.mark?.let { if (it !in nodes) wanted += it }
        }
        olds.forEach(::follow)
        for (old in olds) {
            if (old.captureTime > 0) wanted += source.sameCaptured(userId, old.captureTime, SAME_CAPTURE_MAX)
        }
        for (round in 0..MAX_HOPS) {
            val batch = wanted.filter { it !in nodes }
            wanted.clear()
            if (batch.isEmpty()) break
            for ((linkId, node) in source.facts(userId, batch)) {
                nodes[linkId] = node
                follow(node)
            }
        }
        return nodes
    }

    private suspend fun marks(): Map<String, String> =
        ReplaceRecords.pairs(context.settingsDataStore.data.first()[SettingsKeys.REPLACE_MARKS].orEmpty()).toMap()

    private suspend fun followedPairs(): Set<Pair<String, String>> =
        ReplaceRecords.pairs(context.settingsDataStore.data.first()[SettingsKeys.REPLACE_FOLLOWED].orEmpty()).toSet()

    private suspend fun noteMarks(nodes: Collection<ReplaceLinkFacts>, nowMs: Long) {
        val seen = nodes.mapNotNull { node -> node.mark?.let { it to node.linkId } }
        if (seen.isEmpty()) return
        val known = marks()
        val fresh = seen.filter { (replaced, marked) -> known[replaced] != marked }
        if (fresh.isEmpty()) return
        context.settingsDataStore.edit { prefs ->
            var entries = prefs[SettingsKeys.REPLACE_MARKS].orEmpty()
            for ((replaced, marked) in fresh) {
                entries = ReplaceRecords.put(entries, replaced, marked, nowMs, MAX_MARKS, onePerFirst = true)
            }
            prefs[SettingsKeys.REPLACE_MARKS] = entries
        }
    }

    private suspend fun noteFollowed(found: FoundReplacement, nowMs: Long) {
        context.settingsDataStore.edit { prefs ->
            prefs[SettingsKeys.REPLACE_FOLLOWED] = ReplaceRecords.put(
                prefs[SettingsKeys.REPLACE_FOLLOWED].orEmpty(), found.oldLinkId, found.newLinkId, nowMs, MAX_FOLLOWED,
                onePerFirst = false,
            )
        }
    }
}
