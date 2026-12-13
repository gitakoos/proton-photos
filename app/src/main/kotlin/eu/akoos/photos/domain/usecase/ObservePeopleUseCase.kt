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

package eu.akoos.photos.domain.usecase

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.transform
import kotlinx.coroutines.withContext
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.dao.FaceDao
import eu.akoos.photos.data.db.dao.FaceOnPhoto
import eu.akoos.photos.data.db.dao.PersonDao
import eu.akoos.photos.data.db.dao.PersonManualPhotoDao
import eu.akoos.photos.data.db.entity.FaceEntity
import eu.akoos.photos.data.db.entity.PersonEntity
import eu.akoos.photos.data.db.entity.PersonManualPhotoEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.model.FaceBoxNorm
import eu.akoos.photos.domain.model.PersonSummary
import eu.akoos.photos.util.FaceDiagnostics
import eu.akoos.photos.util.retryOnDbTear
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/** Mirrors the face indexer's power-of-two downsample so a stored box maps back to fractions. MUST
 *  equal `FaceIndexingScheduler.SOURCE_MAX_EDGE`: the detector runs on the bitmap bounded to that edge
 *  and stores the box in its pixel space, so reconstructing the bounded size with a different bound
 *  scales the box fractions wrong (up to 2x for a range of photo sizes) and misplaces the face crop. */
private const val FACE_SOURCE_MAX_EDGE = 1600

/**
 * Observes the account's clustered people and resolves each to a [PersonSummary]: cover face, display
 * name, face count and a normalised cover-face box. People arrive most-photographed first from
 * [PersonDao]; a person whose cover face no longer resolves, or whose cover photo has left the
 * library, takes another live face, else (a named person) a photo added to it by hand, else is dropped, so the list matches the People rail the gallery has always shown. Reusable by
 * every people surface (the rail, an album picker, a person-detail screen) so the resolution and
 * ordering live in one place.
 *
 * The cover-face box is normalised against the cover photo's own dimensions, which the face and person
 * tables do not carry. The caller passes its already-loaded feed as [items] so the lookup reads
 * dimensions it already holds rather than re-decoding an image; a cover photo absent from that feed (a
 * cloud-only photo off the device) keeps a null box and its tile shows the whole cover. Recombined
 * with the feed, so a box appears once its cover photo loads and does not rebuild on a thumbnail
 * decrypt, since the feed changes only when photos are added or removed.
 *
 * Each list is built to the end before the next input is taken ([mapCompleting]): while a sync keeps the
 * feed and the person table changing faster than one build takes, a build cancelled by every new input
 * would never deliver a list at all. After each build it rests in proportion to what the build cost, so a
 * library that keeps changing (a sync, a grouping under way) never has the list rebuilt back to back.
 */
class ObservePeopleUseCase @Inject constructor(
    private val personDao: PersonDao,
    private val faceDao: FaceDao,
    private val personManualPhotoDao: PersonManualPhotoDao,
) {

    /**
     * The account's people as summaries; [namedOnly] reads only the people carrying a name
     * ([PersonDao.observeNamedPeopleForUser]), for a surface that keeps no other, with the same people in the
     * same order once the caller has dropped the blank names; [hiddenOnly] reads only the hidden people
     * ([PersonDao.observeHiddenPeopleForUser]), a never-named one carrying its reserved name. The copied
     * diagnostics time the full builds only.
     */
    operator fun invoke(
        userId: UserId?,
        items: Flow<List<GalleryItem>>,
        namedOnly: Boolean = false,
        hiddenOnly: Boolean = false,
    ): Flow<List<PersonSummary>> {
        val account = userId?.id ?: PhotoLocationEntity.LOCAL_USER
        val keysMemo = AtomicReference<Pair<List<GalleryItem>, Set<String>>?>(null)
        val idsMemo = AtomicReference<Pair<List<GalleryItem>, Set<String>>?>(null)
        val rows = when {
            hiddenOnly -> personDao.observeHiddenPeopleForUser(account)
            namedOnly -> personDao.observeNamedPeopleForUser(account)
            else -> personDao.observePeopleForUser(account)
        }
        return combine(rows.retryOnDbTear(TEAR_TAG, onRetry = { FaceDiagnostics.recordDbTear(TEAR_TAG, it) }), items) { people, feed ->
            people to feed
        }
            .mapCompleting { (people, feed) ->
                if (!namedOnly && !hiddenOnly) FaceDiagnostics.recordPeopleBuildStarted()
                val startNs = System.nanoTime()
                val build = buildSummaries(account, people, feed, keysMemo, idsMemo)
                if (!namedOnly && !hiddenOnly) {
                    FaceDiagnostics.recordPeopleBuildCompleted(
                        durationMs = (System.nanoTime() - startNs) / NANOS_PER_MS,
                        people = build.summaries.size,
                        fallbacks = build.fallbacks,
                        storedReadMs = build.storedReadNs / NANOS_PER_MS,
                        fallbackMs = build.fallbackNs / NANOS_PER_MS,
                    )
                }
                build.summaries
            }
            .distinctUntilChanged()
    }

    /** Resolve each person's cover face to a [PersonSummary], normalising the cover face box against
     *  the cover photo's dimensions when they are known (a device or backed-up-on-device photo); a
     *  cloud-only cover with no local dimensions keeps a null box and its tile shows the whole cover. */
    private suspend fun buildSummaries(
        account: String,
        people: List<PersonEntity>,
        items: List<GalleryItem>,
        keysMemo: AtomicReference<Pair<List<GalleryItem>, Set<String>>?>,
        idsMemo: AtomicReference<Pair<List<GalleryItem>, Set<String>>?> = AtomicReference(null),
    ): PeopleBuild {
        if (people.isEmpty()) return PeopleBuild(emptyList())
        val feedEmpty = items.isEmpty()
        // A set of the feed's own stableId strings (references, not copies) for liveness checks, kept while
        // the same feed list comes round again (a person-table write alone). Off the main thread since the
        // feed can hold tens of thousands of items. A backed-up photo's device uri counts too: faces scanned
        // under the uri keep it once the photo pairs with its cloud copy.
        val feedKeys: Set<String> = if (feedEmpty) emptySet()
        else keysMemo.get()?.takeIf { it.first === items }?.second
            ?: withContext(Dispatchers.Default) { liveKeys(items) }.also { keysMemo.set(items to it) }
        // Resolve each person to a cover face whose photo is still in the library: the stored cover when
        // it is live, else the person's next available face. Losing the cover photo (hidden, vaulted,
        // deleted, reaped) then reshuffles the cover instead of hiding the whole person; only a person
        // with no live face left, and none of its hand-added photos in the library, is dropped. While the
        // feed is still loading, keep the stored cover and drop nobody. The stored covers are read together in a few bounded statements, with no vectors;
        // the per-person fallback runs only where the stored cover is missing or off the feed.
        var storedReadNs = 0L
        var fallbackNs = 0L
        var fallbacks = 0
        val faceCovers = withContext(Dispatchers.Default) {
            val readStart = System.nanoTime()
            val storedById = runCatching { faceDao.facesByIds(account, people.mapNotNull { it.coverFaceId }) }
                .getOrNull()?.associateBy { it.id } ?: emptyMap()
            storedReadNs = System.nanoTime() - readStart
            people.map { person ->
                val stored = person.coverFaceId?.let { storedById[it] }
                val fallback: suspend () -> FaceOnPhoto? = {
                    fallbacks++
                    val fallbackStart = System.nanoTime()
                    runCatching { faceDao.facesForPersonLite(account, person.id) }.getOrNull()
                        ?.firstOrNull { it.photoKey in feedKeys }
                        .also { fallbackNs += System.nanoTime() - fallbackStart }
                }
                person to chooseLiveCoverFace(stored, feedKeys, feedEmpty, { it.photoKey }, fallback)
            }
        }
        // A named person with no live face stands for the photos added to it by hand: one of those in the library
        // is its cover, shown whole. The hand-added rows read for it serve the counts below too.
        var manualRows: List<PersonManualPhotoEntity>? = null
        val facelessNames = faceCovers.mapNotNull { (person, face) ->
            person.displayName?.takeIf { face == null && it.isNotBlank() }
        }
        val handCovers = if (facelessNames.isEmpty()) emptyMap() else {
            val rows = runCatching { personManualPhotoDao.allForUser(account) }.getOrNull().also { manualRows = it }
            if (rows.isNullOrEmpty()) emptyMap() else withContext(Dispatchers.Default) {
                handAddedCovers(facelessNames, rows.groupBy({ it.personName }, { it.photoKey }), items)
            }
        }
        val covers = faceCovers.mapNotNull { (person, face) ->
            when {
                face != null -> PersonCover(person, face.photoKey, face)
                else -> person.displayName?.let { handCovers[it] }?.let { PersonCover(person, it, null) }
            }
        }
        if (covers.isEmpty()) return PeopleBuild(emptyList(), fallbacks, storedReadNs, fallbackNs)
        // A tile counts what its page shows: the photos of its faces and, for a named person, the ones added by
        // hand that are in the library now, by the same item match the page uses, so a photo in the trash,
        // hidden or vaulted is not counted. While the feed is still loading the stored count stands.
        val counted = covers.mapNotNull { cover -> countedLive(cover.person) }
        val liveCounts: Map<Long, Int> = if (feedEmpty || counted.isEmpty()) {
            emptyMap()
        } else {
            val feedIds: Set<String> = idsMemo.get()?.takeIf { it.first === items }?.second
                ?: withContext(Dispatchers.Default) { items.mapTo(HashSet(items.size)) { it.stableId } }
                    .also { idsMemo.set(items to it) }
            // Two reads for every counted person at once rather than two per person, which on a library with
            // hundreds of named people would add seconds to every build.
            val anyNamed = counted.any { it.second != null }
            val reads = runCatching {
                faceDao.distinctPhotoKeysForPeople(account, counted.map { it.first }) to
                    (if (anyNamed) manualRows ?: personManualPhotoDao.allForUser(account) else emptyList())
            }.getOrNull()
            if (reads == null) emptyMap() else withContext(Dispatchers.Default) {
                livePhotoCounts(counted, reads.first.map { it.personId to it.photoKey }, reads.second.map { it.personName to it.photoKey }, feedIds)
            }
        }
        // One light pass for the chosen covers' dimensions (early-continue on every other item), only when a
        // cover holds an older pixel box: a fraction box needs none. A backed-up photo answers to its uri too.
        val neededKeys = covers.mapNotNullTo(HashSet()) { cover -> cover.face?.takeIf { !isFractionBox(it) }?.photoKey }
        val coverDims = if (neededKeys.isEmpty()) emptyMap() else withContext(Dispatchers.Default) {
            val dims = HashMap<String, Pair<Int, Int>>()
            for (item in items) {
                val d = when (item) {
                    is GalleryItem.LocalOnly -> item.local.width to item.local.height
                    is GalleryItem.Synced -> item.local.width to item.local.height
                    is GalleryItem.CloudOnly -> null
                }
                if (d == null || d.first <= 0 || d.second <= 0) continue
                val key = item.stableId
                if (key in neededKeys && key !in dims) dims[key] = d
                if (item is GalleryItem.Synced) {
                    val uri = item.local.uri
                    if (uri in neededKeys && uri !in dims) dims[uri] = d
                }
            }
            dims
        }
        val summaries = covers.map { (person, coverKey, face) ->
            PersonSummary(
                personId = person.id,
                displayName = person.displayName,
                coverPhotoKey = coverKey,
                faceBox = face?.let { normalizedFaceBox(it.boxLeft, it.boxTop, it.boxRight, it.boxBottom, coverDims[coverKey]) },
                faceCount = liveCounts[person.id] ?: person.faceCount,
                isOther = person.isOther,
            )
        }
        return PeopleBuild(summaries, fallbacks, storedReadNs, fallbackNs)
    }

    /** The keys a cover photo is live under: every item's stableId, and a backed-up photo's device uri. */
    private fun liveKeys(items: List<GalleryItem>): Set<String> {
        val keys = HashSet<String>(items.size + items.size / 4)
        for (item in items) {
            keys.add(item.stableId)
            if (item is GalleryItem.Synced) keys.add(item.local.uri)
        }
        return keys
    }

    private fun isFractionBox(face: FaceOnPhoto): Boolean =
        face.boxLeft <= 1f && face.boxTop <= 1f && face.boxRight <= 1f && face.boxBottom <= 1f

    /** The stored face box as a 0..1 fraction of the cover image. The current indexer already stores
     *  the box as a fraction, usable directly and even for a cloud-only cover whose pixel size is
     *  unknown (which is why a cloud cover used to show the whole group photo). An older face stored
     *  detector pixels of the bounded decode (a coordinate exceeds 1); those are reconstructed from the
     *  cover photo's dimensions, when the feed knows them, by mirroring the indexer's downsample. */
    private fun normalizedFaceBox(
        faceLeft: Float,
        faceTop: Float,
        faceRight: Float,
        faceBottom: Float,
        dims: Pair<Int, Int>?,
    ): FaceBoxNorm? {
        val isFraction = faceLeft <= 1f && faceTop <= 1f && faceRight <= 1f && faceBottom <= 1f
        if (isFraction) {
            if (faceRight <= faceLeft || faceBottom <= faceTop) return null
            return FaceBoxNorm(
                faceLeft.coerceIn(0f, 1f), faceTop.coerceIn(0f, 1f),
                faceRight.coerceIn(0f, 1f), faceBottom.coerceIn(0f, 1f),
            )
        }
        val (originalWidth, originalHeight) = dims ?: return null
        val sample = faceSampleSize(originalWidth, originalHeight)
        val boundedW = (originalWidth / sample).toFloat()
        val boundedH = (originalHeight / sample).toFloat()
        if (boundedW <= 0f || boundedH <= 0f) return null
        val left = (faceLeft / boundedW).coerceIn(0f, 1f)
        val top = (faceTop / boundedH).coerceIn(0f, 1f)
        val right = (faceRight / boundedW).coerceIn(0f, 1f)
        val bottom = (faceBottom / boundedH).coerceIn(0f, 1f)
        if (right <= left || bottom <= top) return null
        return FaceBoxNorm(left, top, right, bottom)
    }

    /** Mirrors the indexer's power-of-two downsample so a stored box maps back to fractions. */
    private fun faceSampleSize(width: Int, height: Int): Int {
        val longEdge = maxOf(width, height)
        var sample = 1
        while (longEdge / (sample * 2) >= FACE_SOURCE_MAX_EDGE) sample *= 2
        return sample
    }
}

/** A person of the list with the photo its tile shows: the photo of [face], or, for a named person with no live
 *  face, a photo added to it by hand, with no face to centre on. */
private data class PersonCover(val person: PersonEntity, val photoKey: String, val face: FaceOnPhoto?)

/**
 * The cover photo for each of [names] (people with no live face) out of the photos added to it by hand
 * ([manualKeys], name to photo keys): the first of them in the order of [items], the library feed, so a photo
 * in the trash, hidden or vaulted is never one. While the feed is still loading, the first hand-added photo
 * stands. A name with none of its photos in the library gets none.
 */
internal fun handAddedCovers(
    names: Collection<String>,
    manualKeys: Map<String, List<String>>,
    items: List<GalleryItem>,
): Map<String, String> {
    if (items.isEmpty()) return names.mapNotNull { name -> manualKeys[name]?.firstOrNull()?.let { name to it } }.toMap()
    val namesByKey = HashMap<String, MutableList<String>>()
    for (name in names) for (key in manualKeys[name].orEmpty()) namesByKey.getOrPut(key) { ArrayList() }.add(name)
    if (namesByKey.isEmpty()) return emptyMap()
    val out = HashMap<String, String>()
    for (item in items) {
        val waiting = namesByKey[item.stableId] ?: continue
        for (name in waiting) out.putIfAbsent(name, item.stableId)
        if (out.size == names.size) break
    }
    return out
}

/** One build of the people list and what it cost: how many people needed the per-person fallback, and the
 *  nanoseconds spent reading the stored covers and in the fallbacks. */
private class PeopleBuild(
    val summaries: List<PersonSummary>,
    val fallbacks: Int = 0,
    val storedReadNs: Long = 0L,
    val fallbackNs: Long = 0L,
)

private const val NANOS_PER_MS = 1_000_000L

/** The people stream's label in the logs and the copied diagnostics. */
private const val TEAR_TAG = "ObservePeople"

/** The least and the most a people-list build rests after it, and how many times its own run time it rests
 *  in between. The least also caps a list that keeps changing at four builds a second. */
internal const val PEOPLE_BUILD_REST_MIN_MS = 250L
internal const val PEOPLE_BUILD_REST_MAX_MS = 10_000L
internal const val PEOPLE_BUILD_REST_FACTOR = 3L

/** How long a people-list build that ran [elapsedMs] rests before the next one: [PEOPLE_BUILD_REST_FACTOR]
 *  times its run time, within [PEOPLE_BUILD_REST_MIN_MS] and [PEOPLE_BUILD_REST_MAX_MS], so the builds take
 *  at most about a quarter of the time however often the library changes. */
internal fun peopleBuildRestMs(elapsedMs: Long): Long =
    (PEOPLE_BUILD_REST_FACTOR * elapsedMs).coerceIn(PEOPLE_BUILD_REST_MIN_MS, PEOPLE_BUILD_REST_MAX_MS)

/**
 * [build] over each value, each run to its end before the next value is taken, the values that arrived
 * meanwhile collapsed to the latest. Unlike `mapLatest`, a source that changes faster than [build] takes
 * still delivers: a run is never cancelled by the value after it. Each result is emitted first, and then
 * the next run waits [restAfter] the run's own time, read off [nowMs] (a monotonic clock), so a source that
 * never settles cannot keep [build] running back to back; the newest value is taken once the rest is over.
 */
internal fun <A, B> Flow<A>.mapCompleting(
    nowMs: () -> Long = { System.nanoTime() / NANOS_PER_MS },
    restAfter: (elapsedMs: Long) -> Long = ::peopleBuildRestMs,
    build: suspend (A) -> B,
): Flow<B> = conflate().transform { value ->
    val startMs = nowMs()
    val result = build(value)
    val elapsedMs = nowMs() - startMs
    emit(result)
    delay(restAfter(elapsedMs))
}

/**
 * The cover face to show for a person: the stored cover when its photo is still in the library, else
 * the [fallback] (the person's next live face), else null so the caller drops a person with no live
 * face. While the feed is still loading ([feedEmpty]) the stored cover is kept as-is so people are not
 * reshuffled or hidden mid-load. [photoKeyOf] reads a face's photo.
 */
internal suspend fun <F : Any> chooseLiveCoverFace(
    stored: F?,
    feedKeys: Set<String>,
    feedEmpty: Boolean,
    photoKeyOf: (F) -> String,
    fallback: suspend () -> F?,
): F? {
    if (feedEmpty) return stored
    if (stored != null && photoKeyOf(stored) in feedKeys) return stored
    return fallback()
}

/** [chooseLiveCoverFace] over stored face rows. */
internal suspend fun chooseLiveCoverFace(
    stored: FaceEntity?,
    feedKeys: Set<String>,
    feedEmpty: Boolean,
    fallback: suspend () -> FaceEntity?,
): FaceEntity? = chooseLiveCoverFace(stored, feedKeys, feedEmpty, { it.photoKey }, fallback)

/** The photos of [keys] (a person's face and hand-added photo keys) that are items of the library now,
 *  each once: the count a person's page shows. */
internal fun livePhotoCount(keys: Collection<String>, feedIds: Set<String>): Int =
    keys.filterTo(HashSet()) { it in feedIds }.size

/** Null for an unnamed group under [MIN_FACES_TO_SHOW_PERSON] stored photos: nothing shows it, so it is not counted. */
internal fun countedLive(person: PersonEntity): Pair<Long, String?>? {
    val name = person.displayName?.takeIf { it.isNotBlank() }
    return when {
        name != null -> person.id to name
        person.isOther || person.faceCount >= MIN_FACES_TO_SHOW_PERSON -> person.id to null
        else -> null
    }
}

/** [livePhotoCount] for every person of [people] (id to name, null when unnamed) from two account-wide reads: the photos their
 *  faces sit on ([faceKeys], person id to photo key) and the photos added to a name by hand ([manualKeys],
 *  name to photo key, matched on the exact name as the per-person read does). */
internal fun livePhotoCounts(
    people: List<Pair<Long, String?>>,
    faceKeys: List<Pair<Long, String>>,
    manualKeys: List<Pair<String, String>>,
    feedIds: Set<String>,
): Map<Long, Int> {
    val byPerson = HashMap<Long, MutableList<String>>()
    for ((id, key) in faceKeys) byPerson.getOrPut(id) { ArrayList() }.add(key)
    val byName = HashMap<String, MutableList<String>>()
    for ((name, key) in manualKeys) byName.getOrPut(name) { ArrayList() }.add(key)
    return people.associate { (id, name) ->
        id to livePhotoCount(byPerson[id].orEmpty() + name?.let { byName[it] }.orEmpty(), feedIds)
    }
}
