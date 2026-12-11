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

/** How close to the original going to the trash a photo of its name must have gone up, with no mark, in seconds. */
internal const val UNMARKED_WINDOW_SEC = 10 * 60L

/** How long after a photo marked as replacing another went up that other may go to the trash, for the mark to count, in seconds. */
internal const val REPLACE_WINDOW_SEC = 12 * 3600L

/** Clocks of the device that uploaded and of Drive may differ by this much, in seconds. */
private const val CLOCK_SLACK_SEC = 5 * 60L

/** How many replacements in a row are followed, a copy replaced again in turn. */
internal const val MAX_HOPS = 8

/** Photos of one capture time read as possible replacements, at most. */
internal const val SAME_CAPTURE_MAX = 50

/**
 * What a replacement lookup knows of one Drive photo link, read fresh from Drive. Times are epoch seconds,
 * 0 when unknown. [live] is a link out of the trash; [trashed] one in it. [mark] is the link id its replaces
 * mark names, [sha1] the file digest its extended attributes record.
 */
data class ReplaceLinkFacts(
    val linkId: String,
    val live: Boolean,
    val trashed: Boolean,
    val createTime: Long,
    val trashTime: Long,
    val name: String?,
    val captureTime: Long,
    val mark: String?,
    val sha1: String?,
    val mimeType: String,
)

/** The photo [newLinkId] took the place of [oldLinkId], found by its mark ([byMark]) or by name, capture time and bytes. */
data class FoundReplacement(val oldLinkId: String, val newLinkId: String, val byMark: Boolean)

/** The names a replacement of [name] may go up under: its own, and its stem with each format a replacement is written in. */
internal fun nameVariants(name: String): List<String> {
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    return (listOf(name) + listOf("jpg", "jpeg", "png", "webp", "mp4").map { "$stem.$it" }).distinct()
}

/**
 * Whether [next], marked as replacing [prev], took its place: [prev] went to the trash after [next] went up,
 * within [REPLACE_WINDOW_SEC]. A copy left beside a photo it could not replace keeps its mark, and that photo
 * trashed later is not followed to it.
 */
internal fun tookPlaceOf(prev: ReplaceLinkFacts, next: ReplaceLinkFacts): Boolean {
    val trashed = prev.trashTime
    val created = next.createTime
    return trashed > 0 && created > 0 && trashed >= created - CLOCK_SLACK_SEC && trashed - created <= REPLACE_WINDOW_SEC
}

/**
 * The photo that took the place of the trashed [old], among [candidates] (every link read for it, trashed ones
 * too) and the marks indexed from the library ([indexed], replaced link to the link marked as replacing it):
 * the photo marked as replacing it that is out of the trash, through copies replaced in turn. Else, for a
 * replacement made without the mark, the one live unmarked photo of its exact name and capture time whose
 * bytes differ from it, uploaded within [UNMARKED_WINDOW_SEC] of it going to the trash: the same file put back
 * is not a replacement. Null when there is none, or more than one.
 */
internal fun replacementOf(
    old: ReplaceLinkFacts,
    candidates: Collection<ReplaceLinkFacts>,
    indexed: Map<String, String> = emptyMap(),
): FoundReplacement? {
    if (!old.trashed) return null
    val byId = candidates.associateBy { it.linkId }
    var prev = old
    for (hop in 0 until MAX_HOPS) {
        val link = prev.linkId
        val marked = candidates.filter { it.linkId != prev.linkId && it.linkId != old.linkId && it.mark == link }
        val next = when (marked.size) {
            1 -> marked[0]
            0 -> indexed[link]?.let { byId[it] }
            else -> null
        }
        if (next == null || next.mark != link || !tookPlaceOf(prev, next)) break
        if (next.live) return FoundReplacement(old.linkId, next.linkId, byMark = true)
        if (!next.trashed) break
        prev = next
    }
    val name = old.name
    val digest = old.sha1
    if (old.trashTime <= 0 || name.isNullOrEmpty() || old.captureTime <= 0 || digest == null) return null
    val unmarked = candidates.filter {
        it.linkId != old.linkId &&
            it.live &&
            it.mark == null &&
            it.name == name &&
            it.captureTime == old.captureTime &&
            it.sha1 != null &&
            it.sha1 != digest &&
            kotlin.math.abs(it.createTime - old.trashTime) <= UNMARKED_WINDOW_SEC
    }
    return unmarked.singleOrNull()?.let { FoundReplacement(old.linkId, it.linkId, byMark = false) }
}

/**
 * A capped record of `<ms>|<a>|<b>` entries, oldest dropped first, kept in one string set. [put] keeps one
 * entry per [a] when [onePerFirst], else one per (a, b) pair.
 */
internal object ReplaceRecords {
    fun pairs(entries: Set<String>): List<Pair<String, String>> = parsed(entries).map { it.second to it.third }

    fun put(entries: Set<String>, a: String, b: String, nowMs: Long, cap: Int, onePerFirst: Boolean): Set<String> {
        val kept = parsed(entries).filterNot { (_, first, second) -> first == a && (onePerFirst || second == b) }
        val all = (kept + Triple(nowMs, a, b)).sortedBy { it.first }
        return all.takeLast(cap).mapTo(LinkedHashSet()) { (ms, first, second) -> "$ms|$first|$second" }
    }

    private fun parsed(entries: Set<String>): List<Triple<Long, String, String>> = entries.mapNotNull { entry ->
        val parts = entry.split('|')
        val ms = parts.getOrNull(0)?.toLongOrNull()
        if (parts.size != 3 || ms == null || parts[1].isEmpty() || parts[2].isEmpty()) null else Triple(ms, parts[1], parts[2])
    }
}
