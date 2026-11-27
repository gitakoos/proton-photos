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

package eu.akoos.photos.data.db.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import eu.akoos.photos.data.db.entity.CloudPlaceCounts
import eu.akoos.photos.data.db.entity.GpsCheck
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.db.entity.PhotoLocationEntity
import eu.akoos.photos.data.db.entity.toCloudPhotos
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoListingDaoTest {

    private lateinit var db: TestDatabase
    private lateinit var dao: PhotoListingDao
    private lateinit var membershipDao: AlbumPhotoMembershipDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        dao = db.photoListingDao()
        membershipDao = db.albumPhotoMembershipDao()
    }

    @After
    fun tearDown() = db.close()

    private fun entity(
        linkId: String,
        userId: String = "user1",
        captureTime: Long = 1000L,
        volumeId: String = OWN_VOLUME,
        parentLinkId: String? = null,
        isChildOfAlbum: Boolean = false,
    ) = PhotoListingEntity(
        linkId = linkId,
        shareId = "share1",
        volumeId = volumeId,
        userId = userId,
        captureTime = captureTime,
        displayName = "$linkId.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        revisionId = "rev1",
        thumbnailUrl = null,
        parentLinkId = parentLinkId,
        isChildOfAlbum = isChildOfAlbum,
    )

    /**
     * A photo in an album another user shared: stored under this user's own userId, but on the
     * OWNER's volume and parented to the album rather than to this user's photos root.
     */
    private fun sharedAlbumEntity(linkId: String, userId: String = "user1") =
        entity(linkId, userId = userId, volumeId = OTHER_VOLUME, parentLinkId = ALBUM, isChildOfAlbum = true)

    /**
     * A photo someone contributed to an album this user shared out. The copy is on this user's OWN
     * volume, parented to the album, and the volume's photo listing never returns it.
     */
    private fun contributedEntity(linkId: String, captureTime: Long = 1000L) =
        entity(linkId, captureTime = captureTime, parentLinkId = ALBUM, isChildOfAlbum = true)

    /**
     * A photo the user backed up and then added to an album of their own. Adding rewraps the
     * passphrase but leaves the photo parented to the photos root, so it is still a stream photo.
     */
    private fun ownAlbumEntity(linkId: String, captureTime: Long = 1000L) =
        entity(linkId, captureTime = captureTime, parentLinkId = PHOTOS_ROOT)

    /** An own-volume video with no duration recovered yet, the duration walk's input shape. */
    private fun video(linkId: String) = entity(linkId).copy(mimeType = "video/mp4")

    @Test
    fun `a refresh stamp says whether a row carries everything the lazy thumbnail decrypt needs`() = runTest {
        dao.upsertAll(
            listOf(
                entity("ready").copy(
                    contentHash = "h1", tagsCsv = "0", nameFingerprint = "f1",
                    serverThumbnailUrl = "https://t", contentKeyPacket = "ckp", encNodeKey = "key",
                ),
                entity("bare").copy(serverThumbnailUrl = "https://t", contentKeyPacket = null, encNodeKey = "key"),
            ),
        )

        val stamps = dao.getRefreshStamps(listOf("ready", "bare", "absent")).associateBy { it.linkId }

        assertEquals(
            ListingRefreshStamp("ready", "rev1", "h1", 1000L, "0", null, "f1", lazyThumbnailReady = true),
            stamps["ready"],
        )
        assertEquals(false, stamps["bare"]?.lazyThumbnailReady)
        assertNull(stamps["absent"])
    }

    @Test
    fun `the favourite rows a tag listing speaks for are the own stream photos holding that tag`() = runTest {
        dao.upsertAll(
            listOf(
                entity("fav").copy(tagsCsv = "0,3"),
                entity("ten").copy(tagsCsv = "10"),
                entity("plain"),
                contributedEntity("child").copy(tagsCsv = "0"),
                sharedAlbumEntity("foreign").copy(tagsCsv = "0"),
            ),
        )

        assertEquals(listOf(LinkTags("fav", "0,3")), dao.getListedRowsWithTag("user1", OWN_VOLUME, 0))

        dao.setTagsCsv("fav", "3")
        assertEquals(listOf(LinkTags("fav", "3")), dao.getTags(listOf("fav")))
        assertEquals(emptyList<LinkTags>(), dao.getListedRowsWithTag("user1", OWN_VOLUME, 0))
    }

    @Test
    fun `upsertAll and observeAll returns inserted entities for user`() = runTest {
        dao.upsertAll(listOf(entity("link1"), entity("link2")))

        val result = dao.observeAll("user1").first()

        assertEquals(2, result.size)
        assertTrue(result.any { it.linkId == "link1" })
        assertTrue(result.any { it.linkId == "link2" })
    }

    @Test
    fun `observeAll filters by userId`() = runTest {
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        val forUser1 = dao.observeAll("user1").first()
        val forUser2 = dao.observeAll("user2").first()

        assertEquals(1, forUser1.size)
        assertEquals("link1", forUser1.first().linkId)
        assertEquals(1, forUser2.size)
        assertEquals("link2", forUser2.first().linkId)
    }

    @Test
    fun `observeAll returns entities sorted by captureTime descending`() = runTest {
        dao.upsertAll(listOf(
            entity("old", captureTime = 100L),
            entity("new", captureTime = 900L),
            entity("mid", captureTime = 500L),
        ))

        val result = dao.observeAll("user1").first()

        assertEquals("new", result[0].linkId)
        assertEquals("mid", result[1].linkId)
        assertEquals("old", result[2].linkId)
    }

    @Test
    fun `upsert replaces existing entity with same linkId`() = runTest {
        dao.upsertAll(listOf(entity("link1").copy(displayName = "old.jpg")))
        dao.upsertAll(listOf(entity("link1").copy(displayName = "new.jpg")))

        val result = dao.observeAll("user1").first()

        assertEquals(1, result.size)
        assertEquals("new.jpg", result.first().displayName)
    }

    @Test
    fun `getByLinkId returns entity when present`() = runTest {
        dao.upsertAll(listOf(entity("link1")))

        val result = dao.getByLinkId("link1")

        assertEquals("link1", result?.linkId)
    }

    @Test
    fun `getByLinkId returns null when absent`() = runTest {
        val result = dao.getByLinkId("nonexistent")
        assertNull(result)
    }

    @Test
    fun `deleteByLinkIds removes specified entries`() = runTest {
        dao.upsertAll(listOf(entity("link1"), entity("link2"), entity("link3")))

        dao.deleteByLinkIds("user1", listOf("link1", "link3"))

        val result = dao.observeAll("user1").first()
        assertEquals(1, result.size)
        assertEquals("link2", result.first().linkId)
    }

    @Test
    fun `deleteByLinkIds never reaches a row belonging to another account`() = runTest {
        // An account switch leaves the previous account's rows in place, so a delete driven by one
        // account's server response can name a linkId that now belongs to the other. Unscoped, it
        // would evict that row from a library its own account never asked to change.
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        dao.deleteByLinkIds("user1", listOf("link1", "link2"))

        assertTrue(dao.observeAll("user1").first().isEmpty())
        assertEquals(listOf("link2"), dao.observeAll("user2").first().map { it.linkId })
    }

    @Test
    fun `deleteAll removes only entries for that user`() = runTest {
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        dao.deleteAll("user1")

        assertTrue(dao.observeAll("user1").first().isEmpty())
        assertEquals(1, dao.observeAll("user2").first().size)
    }

    @Test
    fun `getAllLinkIds returns all linkIds for user`() = runTest {
        dao.upsertAll(listOf(entity("link1"), entity("link2"), entity("link3")))

        val ids = dao.getAllLinkIds("user1")

        assertEquals(setOf("link1", "link2", "link3"), ids.toSet())
    }

    @Test
    fun `observeOwnStream returns stream photos and skips a direct album child`() = runTest {
        // The three shapes that share this table. Only the last one lives inside the album; the
        // own-album photo is still parented to the photos root and belongs on the timeline.
        dao.upsertAll(listOf(
            entity("ordinary", captureTime = 300L),
            ownAlbumEntity("in-my-album", captureTime = 200L),
            contributedEntity("contributed", captureTime = 100L),
        ))
        membershipDao.replaceAllForAlbum(ALBUM, listOf("in-my-album", "contributed"))

        val stream = dao.observeOwnStream("user1").first()

        assertEquals(listOf("ordinary", "in-my-album"), stream.map { it.linkId })
    }

    @Test
    fun `observeOwnStreamLite skips a direct album child too`() = runTest {
        // The projection the timeline actually binds, held to the same rule as the full read.
        dao.upsertAll(listOf(
            entity("ordinary", captureTime = 300L),
            ownAlbumEntity("in-my-album", captureTime = 200L),
            contributedEntity("contributed", captureTime = 100L),
        ))

        val stream = dao.observeOwnStreamLite("user1").first()

        assertEquals(listOf("ordinary", "in-my-album"), stream.map { it.linkId })
    }

    @Test
    fun `getOwnStreamLite reads the stream's rows in the stream's order, ties included`() = runTest {
        // The timeline copy is read through the one-shot and must hold exactly what the stream flow
        // holds, row for row. Equal capture times are common (bursts, imports), and the gallery's
        // content-hash lookup keeps the last of the rows sharing a hash, so a reordered tie could
        // change which twin a device photo pairs with.
        val random = Random(17)
        val entities = List(500) { i ->
            entity(
                linkId = "link$i",
                userId = if (random.nextInt(10) == 0) "user2" else "user1",
                captureTime = random.nextInt(0, 8).toLong() * 100L,
                isChildOfAlbum = random.nextInt(8) == 0,
            ).copy(
                mimeType = listOf("image/jpeg", "image/heic", "video/mp4", "")[random.nextInt(4)],
                tagsCsv = listOf("", "0", "2", "0,3")[random.nextInt(4)],
            )
        }
        for (chunk in entities.shuffled(random).chunked(41)) dao.insertAll(chunk)
        // A replace deletes and re-inserts, so a rewritten row lands at a new place among its ties.
        dao.insertAll(entities.shuffled(random).take(80).map { it.copy(sizeBytes = it.sizeBytes + 1) })

        val rows = dao.getOwnStreamLite("user1")
        val stream = dao.observeOwnStreamLite("user1").first()

        assertTrue("the fixture must hold a large stream", rows.size > 300)
        assertEquals(stream, rows)
        assertEquals(
            "the timeline copy maps to what the stream's rows map to",
            stream.map { it.toDomain() },
            rows.toCloudPhotos(),
        )
    }

    @Test
    fun `observeOwnStreamPickerRows returns stream photos newest first and skips a direct album child`() = runTest {
        // The widget picker's pool, held to the same own-stream rule: a photo that lives only inside
        // an album someone shared is never offered as widget content, and the order is the query's.
        dao.upsertAll(listOf(
            entity("ordinary", captureTime = 300L),
            ownAlbumEntity("in-my-album", captureTime = 200L),
            contributedEntity("contributed", captureTime = 100L),
            sharedAlbumEntity("shared"),
        ))

        val rows = dao.observeOwnStreamPickerRows("user1").first()

        assertEquals(listOf("ordinary", "in-my-album"), rows.map { it.linkId })
    }

    @Test
    fun `observeOwnStreamPickerRows carries the decrypted thumbnail url`() = runTest {
        // The one column the timeline projection drops and this one must not: the picker has no primed
        // in-memory store to read an already-decrypted thumbnail from.
        dao.upsertAll(listOf(
            entity("warm").copy(thumbnailUrl = "file:///cache/thumb_warm.jpg"),
            entity("cold", captureTime = 100L),
        ))

        val rows = dao.observeOwnStreamPickerRows("user1").first()

        assertEquals("file:///cache/thumb_warm.jpg", rows.first { it.linkId == "warm" }.thumbnailUrl)
        assertNull(rows.first { it.linkId == "cold" }.thumbnailUrl)
    }

    @Test
    fun `observeTagsCsv follows a tag written after the stream opened`() = runTest {
        // The viewer reads the heart of the photo on screen from this, so a heart set on a corrected
        // copy a moment after it appears still shows.
        dao.upsertAll(listOf(entity("copy")))
        assertEquals("", dao.observeTagsCsv("copy").first())

        dao.upsertAll(listOf(entity("copy").copy(tagsCsv = "0")))

        assertEquals("0", dao.observeTagsCsv("copy").first())
        assertNull(dao.observeTagsCsv("gone").first())
    }

    @Test
    fun `observeOwnStreamPickerRows filters by userId`() = runTest {
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        assertEquals(listOf("link1"), dao.observeOwnStreamPickerRows("user1").first().map { it.linkId })
        assertEquals(listOf("link2"), dao.observeOwnStreamPickerRows("user2").first().map { it.linkId })
    }

    @Test
    fun `observeOwnStream is unchanged when the album membership edges are gone`() = runTest {
        // The regression this column exists for. While the rule was "parent is an album that has at
        // least one membership edge", an album with no cached edges named no album at all, and every
        // photo inside it surfaced on the owner's timeline.
        dao.upsertAll(listOf(
            entity("ordinary", captureTime = 300L),
            ownAlbumEntity("in-my-album", captureTime = 200L),
            contributedEntity("contributed", captureTime = 100L),
        ))
        membershipDao.replaceAllForAlbum(ALBUM, listOf("in-my-album", "contributed"))
        val withEdges = dao.observeOwnStream("user1").first().map { it.linkId }

        membershipDao.clearAll()

        assertEquals(withEdges, dao.observeOwnStream("user1").first().map { it.linkId })
        assertEquals(listOf("ordinary", "in-my-album"), withEdges)
    }

    @Test
    fun `observeOwnStream filters by userId`() = runTest {
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        assertEquals(listOf("link1"), dao.observeOwnStream("user1").first().map { it.linkId })
        assertEquals(listOf("link2"), dao.observeOwnStream("user2").first().map { it.linkId })
    }

    @Test
    fun `getSweepCandidateLinkIds returns the user's stream rows on that volume`() = runTest {
        dao.upsertAll(listOf(entity("link1"), entity("link2")))

        val ids = dao.getSweepCandidateLinkIds("user1", OWN_VOLUME)

        assertEquals(setOf("link1", "link2"), ids.toSet())
    }

    @Test
    fun `getSweepCandidateLinkIds excludes a shared-album row on another volume`() = runTest {
        // A shared-album row carries this user's userId, so a userId-only scope would offer it up;
        // the keep-set is built from the own-volume stream walk and can never contain it, so it
        // would be deleted on every clean pass.
        dao.upsertAll(listOf(entity("own1"), sharedAlbumEntity("shared1")))

        val ids = dao.getSweepCandidateLinkIds("user1", OWN_VOLUME)

        assertEquals(listOf("own1"), ids)
    }

    @Test
    fun `getSweepCandidateLinkIds excludes a direct album child on the user's own volume`() = runTest {
        // The volume scope alone cannot save this one: a photo contributed to an album this user
        // shared out is copied onto their OWN volume. The volume listing that builds the keep-set
        // returns stream photos only, so as a candidate it would be swept on every full refresh.
        dao.upsertAll(listOf(entity("own1"), ownAlbumEntity("in-my-album"), contributedEntity("contributed")))

        val ids = dao.getSweepCandidateLinkIds("user1", OWN_VOLUME)

        assertEquals(setOf("own1", "in-my-album"), ids.toSet())
    }

    @Test
    fun `getSweepCandidateLinkIds filters by userId as well as volume`() = runTest {
        dao.upsertAll(listOf(entity("link1", "user1"), entity("link2", "user2")))

        assertEquals(listOf("link1"), dao.getSweepCandidateLinkIds("user1", OWN_VOLUME))
        assertEquals(listOf("link2"), dao.getSweepCandidateLinkIds("user2", OWN_VOLUME))
    }

    @Test
    fun `getUngeocoded returns the user's un-checked rows on their own volume`() = runTest {
        dao.upsertAll(listOf(entity("link1"), entity("link2").copy(gpsChecked = GpsCheck.XATTR_READ)))

        val rows = dao.getUngeocoded("user1", OWN_VOLUME, 10)

        assertEquals(listOf("link1"), rows.map { it.linkId })
    }

    @Test
    fun `getXAttrReadWithoutLocation returns read rows the map has no place for, in linkId order`() = runTest {
        dao.upsertAll(listOf(
            entity("c").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("a").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("located").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("unchecked"),
            entity("done").copy(gpsChecked = GpsCheck.CONTENT_READ),
            sharedAlbumEntity("shared").copy(gpsChecked = GpsCheck.XATTR_READ),
        ))
        db.photoLocationDao().upsert(listOf(PhotoLocationEntity("located", "user1", 38.9, 1.4)))

        val rows = dao.getXAttrReadWithoutLocation("user1", OWN_VOLUME, "", 10)

        assertEquals(listOf("a", "c"), rows.map { it.linkId })
    }

    @Test
    fun `getXAttrReadWithoutLocation keeps offering a photo with failed reads counted until it is given up`() = runTest {
        dao.upsertAll(listOf(
            entity("once").copy(gpsChecked = GpsCheck.CONTENT_FAILED_ONCE),
            entity("twice").copy(gpsChecked = GpsCheck.CONTENT_FAILED_TWICE),
            entity("gaveUp").copy(gpsChecked = GpsCheck.CONTENT_GAVE_UP),
        ))

        val rows = dao.getXAttrReadWithoutLocation("user1", OWN_VOLUME, "", 10)

        assertEquals(listOf("once", "twice"), rows.map { it.linkId })
    }

    @Test
    fun `getXAttrReadWithoutLocation continues after the given linkId`() = runTest {
        dao.upsertAll(listOf(
            entity("a").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("b").copy(gpsChecked = GpsCheck.XATTR_READ),
        ))

        val rows = dao.getXAttrReadWithoutLocation("user1", OWN_VOLUME, "a", 10)

        assertEquals(listOf("b"), rows.map { it.linkId })
    }

    @Test
    fun `cloudPlaceCounts counts built rows, located rows and rows checked without a place`() = runTest {
        dao.upsertAll(listOf(
            entity("located").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("read").copy(gpsChecked = GpsCheck.CONTENT_READ),
            entity("skipped").copy(gpsChecked = GpsCheck.CONTENT_SKIPPED),
            entity("waiting").copy(gpsChecked = GpsCheck.XATTR_READ),
            entity("hidden").copy(gpsChecked = GpsCheck.SKIPPED_HIDDEN),
            entity("unchecked"),
            entity("stub").copy(revisionId = ""),
        ))
        db.photoLocationDao().upsert(listOf(PhotoLocationEntity("located", "user1", 38.9, 1.4)))

        val counts = dao.cloudPlaceCounts("user1")

        assertEquals(CloudPlaceCounts(total = 6, located = 1, checkedWithout = 3), counts)
    }

    @Test
    fun `cloudPlaceCounts is all zero for a user with no rows`() = runTest {
        assertEquals(CloudPlaceCounts(0, 0, 0), dao.cloudPlaceCounts("nobody"))
    }

    @Test
    fun `a row passed over while hidden is listed and can be set back to unchecked`() = runTest {
        dao.upsertAll(listOf(entity("hidden"), entity("other")))
        dao.setGpsCheck(listOf("hidden"), GpsCheck.SKIPPED_HIDDEN)

        assertEquals(listOf("hidden"), dao.gpsSkippedHiddenLinkIds("user1"))
        dao.setGpsCheck(listOf("hidden"), GpsCheck.UNCHECKED)
        assertEquals(listOf("hidden", "other"), dao.getUngeocoded("user1", OWN_VOLUME, 10).map { it.linkId }.sorted())
    }

    @Test
    fun `getUngeocoded skips a shared-album row on another volume`() = runTest {
        // A shared-album row's revision lives on the owner's volume and never resolves for this
        // user, so it can never be marked checked: unscoped, the walk would re-offer it forever.
        dao.upsertAll(listOf(entity("own1"), sharedAlbumEntity("shared1")))

        val rows = dao.getUngeocoded("user1", OWN_VOLUME, 10)

        assertEquals(listOf("own1"), rows.map { it.linkId })
    }

    @Test
    fun `getVideosMissingDuration returns the user's duration-less videos on their own volume`() = runTest {
        dao.upsertAll(listOf(
            video("video1"),
            video("video2").copy(durationMs = 5_000L),
            entity("photo1"),
        ))

        val rows = dao.getVideosMissingDuration("user1", OWN_VOLUME, 10)

        assertEquals(listOf("video1"), rows.map { it.linkId })
    }

    @Test
    fun `getVideosMissingDuration skips a shared-album video on another volume`() = runTest {
        // Same trap as the geocode walk: durationMs can never be written for a row whose revision
        // this user cannot fetch, and durationMs IS NULL is the query's own bound.
        dao.upsertAll(listOf(
            video("own-video"),
            sharedAlbumEntity("shared-video").copy(mimeType = "video/mp4"),
        ))

        val rows = dao.getVideosMissingDuration("user1", OWN_VOLUME, 10)

        assertEquals(listOf("own-video"), rows.map { it.linkId })
    }

    // ── observeOwnStreamTotals: the Settings backup figures, summed in SQL ─────────────────────

    @Test
    fun `the own-stream totals equal what a pass over the listed rows counts`() = runTest {
        // Every row shape the listing leaves out or the video test could misread: another account's
        // rows, album children, and mime types that read as video only to a case-folding or a
        // substring test.
        val random = Random(23)
        val mimeTypes = listOf(
            "image/jpeg", "image/heic", "video/mp4", "video/quicktime", "video/",
            "VIDEO/MP4", "Video/mp4", "videos/mp4", "image/video", "",
        )
        val entities = List(400) { i ->
            entity(
                linkId = "link$i",
                userId = if (random.nextInt(10) == 0) "user2" else "user1",
                captureTime = random.nextInt(0, 8).toLong() * 100L,
                isChildOfAlbum = random.nextInt(8) == 0,
            ).copy(
                mimeType = mimeTypes[random.nextInt(mimeTypes.size)],
                sizeBytes = random.nextLong(0L, 40_000_000L),
            )
        }
        dao.insertAll(entities)

        // The rows the timeline lists, mapped as its shared copy maps them, counted the way the
        // Settings page counts them.
        val listed = dao.getOwnStreamLite("user1").toCloudPhotos()
        val videos = listed.count { it.mimeType.startsWith("video/") }

        assertTrue("the fixture must hold both photos and videos", videos > 0 && listed.size > videos)
        assertEquals(
            OwnStreamTotals(photos = listed.size - videos, videos = videos, bytes = listed.sumOf { it.sizeBytes }),
            dao.observeOwnStreamTotals("user1").first(),
        )
    }

    @Test
    fun `the totals take a video to be a case-sensitive video prefix`() = runTest {
        // A case-folding test would count VIDEO/MP4 as a video, which the listing's readers never do.
        dao.upsertAll(listOf(
            entity("lower").copy(mimeType = "video/mp4"),
            entity("bare").copy(mimeType = "video/"),
            entity("upper").copy(mimeType = "VIDEO/MP4"),
            entity("inner").copy(mimeType = "image/video"),
            entity("empty").copy(mimeType = ""),
        ))

        val totals = dao.observeOwnStreamTotals("user1").first()

        assertEquals(2, totals.videos)
        assertEquals(3, totals.photos)
    }

    @Test
    fun `the totals of a stream with no rows are zero`() = runTest {
        // The user holds only an album child here, and another account holds the rest.
        dao.upsertAll(listOf(contributedEntity("contributed"), entity("theirs", userId = "user2")))

        assertEquals(
            OwnStreamTotals(photos = 0, videos = 0, bytes = 0L),
            dao.observeOwnStreamTotals("user1").first(),
        )
    }

    @Test
    fun `the observed listed link ids are the user's asked ids the listing still holds`() = runTest {
        dao.insertAll(listOf(entity("L1"), entity("L2"), entity("L3", userId = "user2")))
        dao.deleteByLinkIds("user1", listOf("L1"))

        val listed = dao.observeListedLinkIds("user1", listOf("L1", "L2", "L3", "gone")).first()

        assertEquals(setOf("L2"), listed.toSet())
    }

    private companion object {
        const val OWN_VOLUME = "vol1"
        const val OTHER_VOLUME = "vol-owner"
        const val ALBUM = "album1"
        const val PHOTOS_ROOT = "photos-root"
    }
}
