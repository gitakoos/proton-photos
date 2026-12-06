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

package eu.akoos.photos.presentation.search

import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.presentation.gallery.ContentFilter
import eu.akoos.photos.presentation.gallery.GalleryFilter
import eu.akoos.photos.presentation.gallery.MediaType
import eu.akoos.photos.presentation.gallery.SyncStatusFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.util.Calendar
import java.util.Locale

/**
 * Everything the Search screen narrows the library down to, pinned as list-in / list-out.
 *
 * The screen is the only place a photo can be found by something other than scrolling, so each of
 * these decisions is the difference between a photo existing and not. The folding matters most on a
 * Hungarian library, where every second filename carries an accent and a query typed without one
 * would otherwise find nothing. The date filter matters because it is what the "jump to month" grid
 * hands over. And the category chips matter because the same chip row drives the timeline, so a
 * disagreement between the two surfaces reads as a missing photo.
 */
class SearchFilterTest {

    // ── fixtures ────────────────────────────────────────────────────────────────────────────────

    /** Local wall-clock instants, built through Calendar so the filter's own zone is the test's. */
    private fun at(year: Int, month: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            clear()
            set(year, month - 1, day, hour, 0, 0)
        }.timeInMillis

    private val juneDay = at(2024, 6, 15)
    private val julyDay = at(2024, 7, 4)
    private val lastJune = at(2023, 6, 15)

    private val englishMonths = SearchFilter.foldedMonthNames(Locale.ENGLISH)
    private val hungarianMonths = SearchFilter.foldedMonthNames(Locale.forLanguageTag("hu"))

    /** The pre-folded category names the view model resolves from resources. */
    private val categoryNames = mapOf(
        0 to "favourites", 1 to "screenshots", 2 to "videos", 3 to "live photos",
        4 to "motion photos", 5 to "selfies", 6 to "portraits", 7 to "bursts",
        8 to "panoramas", 9 to "raw",
    )

    private fun local(
        name: String,
        mime: String = "image/jpeg",
        at: Long = juneDay,
        uri: String = "content://media/$name",
        bucket: String? = null,
        tags: Set<Int> = emptySet(),
        userTags: Set<Int> = emptySet(),
    ) = GalleryItem.LocalOnly(
        LocalMediaItem(
            uri = uri, dateTaken = at, displayName = name, mimeType = mime,
            sizeBytes = 1_000L, bucketName = bucket, tags = tags, userTags = userTags,
        ),
    )

    private fun cloudPhoto(
        name: String,
        mime: String = "image/jpeg",
        at: Long = juneDay,
        linkId: String = "link-$name",
        tags: Set<Int> = emptySet(),
    ) = CloudPhoto(
        linkId = linkId, shareId = "share", volumeId = "vol", captureTime = at / 1000L,
        displayName = name, mimeType = mime, sizeBytes = 1_000L, thumbnailUrl = null,
        revisionId = "rev", tags = tags,
    )

    private fun cloud(
        name: String,
        mime: String = "image/jpeg",
        at: Long = juneDay,
        linkId: String = "link-$name",
        tags: Set<Int> = emptySet(),
    ) = GalleryItem.CloudOnly(cloudPhoto(name, mime, at, linkId, tags))

    private fun synced(
        name: String,
        mime: String = "image/jpeg",
        at: Long = juneDay,
        linkId: String = "link-$name",
        tags: Set<Int> = emptySet(),
    ) = GalleryItem.Synced(
        cloud = cloudPhoto(name, mime, at, linkId, tags),
        local = LocalMediaItem(
            uri = "content://media/$name", dateTaken = at, displayName = name,
            mimeType = mime, sizeBytes = 1_000L, bucketName = null,
        ),
    )

    private fun search(
        items: List<GalleryItem>,
        q: String = "",
        filter: ContentFilter = ContentFilter(),
        category: GalleryFilter = GalleryFilter.All,
        offlinePinIds: Set<String> = emptySet(),
        favoriteIds: Set<String> = emptySet(),
        personPhotoKeys: Set<String>? = null,
        months: List<String> = englishMonths,
    ): List<GalleryItem> = SearchFilter.apply(
        items = items, q = q, filter = filter, category = category, offlinePinIds = offlinePinIds,
        favoriteIds = favoriteIds, personPhotoKeys = personPhotoKeys, foldedMonths = months,
        foldedCategoryNames = categoryNames,
    )

    private fun namesFrom(items: List<GalleryItem>): List<String> = items.map { SearchFilter.displayNameOf(it) }

    // ── nothing asked for ───────────────────────────────────────────────────────────────────────

    @Test
    fun `an untouched search page shows nothing rather than the whole library`() {
        assertTrue(search(listOf(local("a.jpg"), cloud("b.jpg"))).isEmpty())
    }

    @Test
    fun `a query of nothing but spaces is the same as no query`() {
        assertTrue(search(listOf(local("a.jpg")), q = "   ").isEmpty())
    }

    // ── people filter ─────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a selected person narrows to their photos even with nothing else asked`() {
        val a = cloud("a.jpg"); val b = cloud("b.jpg"); val c = cloud("c.jpg")
        val out = search(listOf(a, b, c), personPhotoKeys = setOf(a.stableId, c.stableId))
        assertEquals(listOf("a.jpg", "c.jpg"), namesFrom(out))
    }

    @Test
    fun `a null person set does not filter by person`() {
        assertTrue(search(listOf(cloud("a.jpg")), personPhotoKeys = null).isEmpty())
    }

    @Test
    fun `a person filter intersects with a query`() {
        val a = cloud("beach.jpg"); val b = cloud("beach2.jpg"); val c = cloud("forest.jpg")
        val out = search(listOf(a, b, c), q = "beach", personPhotoKeys = setOf(a.stableId, c.stableId))
        // "beach" drops forest; the person set drops beach2; only beach.jpg is in both.
        assertEquals(listOf("beach.jpg"), namesFrom(out))
    }

    @Test
    fun `a filter on its own is enough to produce results without a query`() {
        val items = listOf(local("a.jpg"), local("clip.mp4", mime = "video/mp4"))
        assertEquals(
            listOf("clip.mp4"),
            namesFrom(search(items, filter = ContentFilter(mediaType = MediaType.VideosOnly))),
        )
    }

    @Test
    fun `a category chip on its own is enough to produce results without a query`() {
        val items = listOf(local("a.jpg"), cloud("shot.png", tags = setOf(1)))
        assertEquals(listOf("shot.png"), namesFrom(search(items, category = GalleryFilter.Screenshots)))
    }

    // ── diacritic folding ───────────────────────────────────────────────────────────────────────

    @Test
    fun `an accented name is found by a query typed without the accents`() {
        val items = listOf(local("Nyári vakáció.jpg"), local("winter.jpg"))
        assertEquals(listOf("Nyári vakáció.jpg"), namesFrom(search(items, q = "nyari")))
        assertEquals(listOf("Nyári vakáció.jpg"), namesFrom(search(items, q = "vakacio")))
    }

    @Test
    fun `an unaccented name is found by a query typed with the accents`() {
        val items = listOf(local("Tukor.jpg"), local("other.jpg"))
        assertEquals(listOf("Tukor.jpg"), namesFrom(search(items, q = "tükör")))
    }

    @Test
    fun `the two Hungarian long vowels fold to their bare letters`() {
        assertEquals("oszi kepek", SearchFilter.fold("Őszi Képek"))
        assertEquals("udvozlet", SearchFilter.fold("Üdvözlet"))
        assertEquals("arvizturo tukorfurogep", SearchFilter.fold("Árvíztűrő tükörfúrógép"))
    }

    @Test
    fun `the Turkish letters fold to their bare letters, the dotless i included`() {
        assertEquals("kizilay", SearchFilter.fold("Kızılay"))
        assertEquals("istanbul", SearchFilter.fold("İstanbul"))
        assertEquals("isik", SearchFilter.fold("Işık"))
        assertEquals("cigkofte sogus gulsun", SearchFilter.fold("Çiğköfte Söğüş Gülşün"))
    }

    @Test
    fun `folding does not depend on the device language, a Turkish device included`() {
        val previous = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr"))
        try {
            assertEquals("instagram", SearchFilter.fold("INSTAGRAM"))
            assertEquals("isik", SearchFilter.fold("IŞIK"))
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `a name with the dotless i is found by the plain-letter query and the other way round`() {
        val items = listOf(local("Kızılay.jpg"), local("other.jpg"))
        assertEquals(listOf("Kızılay.jpg"), namesFrom(search(items, q = "kizilay")))
        assertEquals(listOf("Kızılay.jpg"), namesFrom(search(items, q = "KIZILAY")))
        assertEquals(listOf("kizilay.jpg"), namesFrom(search(listOf(local("kizilay.jpg")), q = "Kızılay")))
    }

    @Test
    fun `folding is case-insensitive in both directions`() {
        assertEquals(listOf("BEACH.JPG"), namesFrom(search(listOf(local("BEACH.JPG")), q = "beach")))
        assertEquals(listOf("beach.jpg"), namesFrom(search(listOf(local("beach.jpg")), q = "BEACH")))
    }

    // ── every word has to match, name or haystack ───────────────────────────────────────────────

    @Test
    fun `a multi-word query needs every word, but they may come from different places`() {
        val items = listOf(
            local("beach.mp4", mime = "video/mp4"),
            local("beach.jpg"),
            local("forest.mp4", mime = "video/mp4"),
        )
        // "beach" comes off the name, "video" off the media-type word in the haystack.
        assertEquals(listOf("beach.mp4"), namesFrom(search(items, q = "beach video")))
    }

    @Test
    fun `a word that matches nothing removes the item however well the others match`() {
        assertTrue(search(listOf(local("beach.jpg")), q = "beach mountain").isEmpty())
    }

    @Test
    fun `a query is matched anywhere in the name, not only at its start`() {
        assertEquals(listOf("IMG_20240615_beach.jpg"), namesFrom(search(listOf(local("IMG_20240615_beach.jpg")), q = "beach")))
    }

    @Test
    fun `runs of spaces in a query do not become empty words that match everything`() {
        val items = listOf(local("beach.jpg"), local("forest.jpg"))
        assertEquals(listOf("beach.jpg"), namesFrom(search(items, q = "  beach   ")))
    }

    // ── what the haystack makes findable ────────────────────────────────────────────────────────

    @Test
    fun `a photo is findable by the year it was taken`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = lastJune))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "2024")))
    }

    @Test
    fun `a photo is findable by its month name in the language the app is running in`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "june")))
        assertEquals(listOf("b.jpg"), namesFrom(search(items, q = "july")))
    }

    @Test
    fun `a Hungarian month name is found with or without its accents`() {
        assertEquals("junius", hungarianMonths[5])
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "június", months = hungarianMonths)))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "junius", months = hungarianMonths)))
    }

    @Test
    fun `a month and a year narrow together`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = lastJune))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "june 2024")))
    }

    @Test
    fun `every video answers to the word video and every photo to the word photo`() {
        val items = listOf(local("a.jpg"), local("clip.mp4", mime = "video/mp4"))
        assertEquals(listOf("clip.mp4"), namesFrom(search(items, q = "video")))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "photo")))
    }

    @Test
    fun `a photo is findable by the mime subtype, which is not always its file extension`() {
        val items = listOf(local("a.jpg", mime = "image/jpeg"), local("b.png", mime = "image/png"))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "jpeg")))
        // "jpg" only reaches this photo through its name; the haystack carries "jpeg".
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "jpg")))
        assertTrue(namesFrom(search(listOf(local("holiday", mime = "image/jpeg")), q = "jpg")).isEmpty())
    }

    @Test
    fun `a backed-up photo is findable by the name of a category the server gave it`() {
        val items = listOf(cloud("a.jpg", tags = setOf(8)), cloud("b.jpg"))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "panoramas")))
    }

    @Test
    fun `a device-only photo is findable by the category the device detected`() {
        val items = listOf(local("a.jpg", tags = setOf(8)), local("b.jpg"))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "panoramas")))
    }

    @Test
    fun `a device-only photo is findable by a category the user picked for it`() {
        val items = listOf(local("a.jpg", userTags = setOf(5)), local("b.jpg"))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "selfies")))
    }

    @Test
    fun `a user-picked category set replaces the detected one in the words, as on the rail`() {
        val item = local("a.jpg", tags = setOf(8), userTags = setOf(1))
        assertTrue(search(listOf(item), q = "panoramas").isEmpty())
        assertEquals(listOf("a.jpg"), namesFrom(search(listOf(item), q = "screenshots")))
    }

    @Test
    fun `a category the rail derives from the folder is findable by name`() {
        val items = listOf(local("IMG_1.jpg", bucket = "Burst"), local("IMG_2.jpg"))
        assertEquals(listOf("IMG_1.jpg"), namesFrom(search(items, q = "bursts")))
    }

    @Test
    fun `a typed category name matches with accents folded and as a part of the word`() {
        val names = categoryNames + (5 to SearchFilter.fold("Szelfik"))
        val items = listOf(local("a.jpg", userTags = setOf(5)), local("b.jpg"))
        val out = SearchFilter.apply(
            items = items, q = "SZÉLF", filter = ContentFilter(), category = GalleryFilter.All,
            foldedMonths = englishMonths, foldedCategoryNames = names,
        )
        assertEquals(listOf("a.jpg"), namesFrom(out))
    }

    // ── the media-type filter ───────────────────────────────────────────────────────────────────

    @Test
    fun `the photos filter keeps everything that is not a video`() {
        val items = listOf(local("a.jpg"), local("clip.mp4", mime = "video/mp4"), local("odd", mime = ""))
        assertEquals(
            listOf("a.jpg", "odd"),
            namesFrom(search(items, filter = ContentFilter(mediaType = MediaType.PhotosOnly))),
        )
    }

    @Test
    fun `the videos filter keeps only the video mime`() {
        val items = listOf(local("a.jpg"), local("clip.mp4", mime = "video/mp4"), cloud("c.mov", mime = "video/quicktime"))
        assertEquals(
            listOf("clip.mp4", "c.mov"),
            namesFrom(search(items, filter = ContentFilter(mediaType = MediaType.VideosOnly))),
        )
    }

    @Test
    fun `a backed-up video is judged by its device copy's mime`() {
        // The Synced branch reads the LOCAL mime, so a blank one there hides the item from the chip.
        val blankLocal = GalleryItem.Synced(
            cloud = cloudPhoto("clip.mp4", mime = "video/mp4"),
            local = LocalMediaItem(
                uri = "content://media/clip.mp4", dateTaken = juneDay, displayName = "clip.mp4",
                mimeType = "", sizeBytes = 1L, bucketName = null,
            ),
        )
        assertTrue(search(listOf(blankLocal), filter = ContentFilter(mediaType = MediaType.VideosOnly)).isEmpty())
        assertEquals(
            listOf("clip.mp4"),
            namesFrom(search(listOf(blankLocal), filter = ContentFilter(mediaType = MediaType.PhotosOnly))),
        )
    }

    // ── the sync-status filter ──────────────────────────────────────────────────────────────────

    @Test
    fun `the not-backed-up filter keeps only what lives on the device alone`() {
        val items = listOf(local("a.jpg"), synced("b.jpg"), cloud("c.jpg"))
        assertEquals(
            listOf("a.jpg"),
            namesFrom(search(items, filter = ContentFilter(syncStatus = SyncStatusFilter.LocalOnly))),
        )
    }

    @Test
    fun `the backed-up filter keeps only what is on the device and backed up`() {
        val items = listOf(local("a.jpg"), synced("b.jpg"), cloud("c.jpg"))
        assertEquals(
            listOf("b.jpg"),
            namesFrom(search(items, filter = ContentFilter(syncStatus = SyncStatusFilter.BackedUp))),
        )
    }

    @Test
    fun `the cloud-only filter keeps only what lives in the cloud alone`() {
        val items = listOf(local("a.jpg"), synced("b.jpg"), cloud("c.jpg"))
        assertEquals(
            listOf("c.jpg"),
            namesFrom(search(items, filter = ContentFilter(syncStatus = SyncStatusFilter.CloudOnly))),
        )
    }

    @Test
    fun `the media type and the sync status narrow together`() {
        val items = listOf(
            local("a.jpg"), local("clip.mp4", mime = "video/mp4"),
            cloud("c.mp4", mime = "video/mp4"),
        )
        assertEquals(
            listOf("clip.mp4"),
            namesFrom(
                search(
                    items,
                    filter = ContentFilter(mediaType = MediaType.VideosOnly, syncStatus = SyncStatusFilter.LocalOnly),
                ),
            ),
        )
    }

    // ── the year / month / day filter ───────────────────────────────────────────────────────────

    @Test
    fun `a year on its own keeps every photo from that year`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay), local("c.jpg", at = lastJune))
        assertEquals(listOf("a.jpg", "b.jpg"), namesFrom(search(items, filter = ContentFilter(year = 2024))))
    }

    @Test
    fun `a month narrows within its year and is counted from one`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, filter = ContentFilter(year = 2024, month = 6))))
        assertEquals(listOf("b.jpg"), namesFrom(search(items, filter = ContentFilter(year = 2024, month = 7))))
    }

    @Test
    fun `a day narrows within its month`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = at(2024, 6, 16)))
        assertEquals(
            listOf("a.jpg"),
            namesFrom(search(items, filter = ContentFilter(year = 2024, month = 6, day = 15))),
        )
    }

    @Test
    fun `a date range keeps every hour of its days across a month and a year, and nothing outside`() {
        val items = listOf(
            local("before.jpg", at = at(2025, 12, 28, hour = 23)),
            local("first.jpg", at = at(2025, 12, 29, hour = 0)),
            local("newyear.jpg", at = at(2026, 1, 1)),
            local("last.jpg", at = at(2026, 1, 4, hour = 23)),
            local("after.jpg", at = at(2026, 1, 5, hour = 0)),
        )
        val range = ContentFilter(dateFrom = LocalDate.of(2025, 12, 29), dateTo = LocalDate.of(2026, 1, 4))
        assertEquals(listOf("first.jpg", "newyear.jpg", "last.jpg"), namesFrom(search(items, filter = range)))
        assertFalse(SearchFilter.nothingAsked("", range, GalleryFilter.All, personSelected = false))
    }

    @Test
    fun `a month without a year keeps that month in every year`() {
        // Each date part narrows on its own, the way the timeline's own filter has always read them.
        // A month that narrowed nothing while still counting as "something was asked for" made the
        // page answer with the whole library.
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay), local("c.jpg", at = lastJune))
        assertEquals(listOf("a.jpg", "c.jpg"), namesFrom(search(items, filter = ContentFilter(month = 6))))
    }

    @Test
    fun `a day without a year or a month keeps that day number across the library`() {
        val items = listOf(
            local("a.jpg", at = juneDay),
            local("b.jpg", at = at(2024, 6, 16)),
            local("c.jpg", at = lastJune),
        )
        assertEquals(listOf("a.jpg", "c.jpg"), namesFrom(search(items, filter = ContentFilter(day = 15))))
    }

    @Test
    fun `a month and a day without a year keep that date in every year`() {
        val items = listOf(
            local("a.jpg", at = juneDay),
            local("b.jpg", at = at(2024, 7, 15)),
            local("c.jpg", at = lastJune),
        )
        assertEquals(listOf("a.jpg", "c.jpg"), namesFrom(search(items, filter = ContentFilter(month = 6, day = 15))))
    }

    @Test
    fun `a date filter that matches nothing answers with nothing, not with everything`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay))
        assertTrue(search(items, filter = ContentFilter(month = 2)).isEmpty())
    }

    @Test
    fun `a day without a month still narrows to that day number in every month of the year`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = at(2024, 7, 15)), local("c.jpg", at = julyDay))
        assertEquals(listOf("a.jpg", "b.jpg"), namesFrom(search(items, filter = ContentFilter(year = 2024, day = 15))))
    }

    @Test
    fun `a backed-up photo is dated by the effective capture time, not the raw cloud one`() {
        // A cloud captureTime below the sanity floor falls back to the device copy's date, and the
        // date filter has to see the same day the timeline shows.
        val item = GalleryItem.Synced(
            cloud = cloudPhoto("a.jpg").copy(captureTime = 0L),
            local = LocalMediaItem(
                uri = "content://media/a.jpg", dateTaken = juneDay, displayName = "a.jpg",
                mimeType = "image/jpeg", sizeBytes = 1L, bucketName = null,
            ),
        )
        assertEquals(
            listOf("a.jpg"),
            namesFrom(search(listOf(item), filter = ContentFilter(year = 2024, month = 6, day = 15))),
        )
    }

    // ── the category chips ──────────────────────────────────────────────────────────────────────

    @Test
    fun `the live photos chip accepts either the iOS tag or the Android one`() {
        val livePhoto = cloud("live.heic", tags = setOf(3))
        val motionPhoto = cloud("motion.jpg", tags = setOf(4))
        val plain = cloud("plain.jpg")
        val items = listOf(livePhoto, motionPhoto, plain)
        assertEquals(listOf("live.heic", "motion.jpg"), namesFrom(search(items, category = GalleryFilter.LivePhotos)))
        assertEquals(listOf("live.heic", "motion.jpg"), namesFrom(search(items, category = GalleryFilter.MotionPhotos)))
    }

    @Test
    fun `the two motion chips agree with each other exactly`() {
        val items = listOf(cloud("a.jpg", tags = setOf(3)), local("MVIMG_1.jpg"), local("b.jpg", bucket = "Live Photos"))
        assertEquals(
            namesFrom(search(items, category = GalleryFilter.LivePhotos)),
            namesFrom(search(items, category = GalleryFilter.MotionPhotos)),
        )
    }

    @Test
    fun `a tag chip falls back to the local heuristics for a photo the server has not seen`() {
        val items = listOf(local("Screenshot_1.png", mime = "image/png"), local("IMG_1.jpg"))
        assertEquals(listOf("Screenshot_1.png"), namesFrom(search(items, category = GalleryFilter.Screenshots)))
    }

    @Test
    fun `the offline chip only ever matches a photo that lives in the cloud alone`() {
        val cloudPinned = cloud("c.jpg", linkId = "pinned")
        val syncedPinned = synced("s.jpg", linkId = "pinned-too")
        val items = listOf(cloudPinned, syncedPinned)
        assertEquals(
            listOf("c.jpg"),
            namesFrom(search(items, category = GalleryFilter.Offline, offlinePinIds = setOf("pinned", "pinned-too"))),
        )
    }

    @Test
    fun `the offline chip with nothing pinned finds nothing`() {
        assertTrue(search(listOf(cloud("c.jpg")), category = GalleryFilter.Offline).isEmpty())
    }

    @Test
    fun `the favourites chip counts both stores a heart can live in`() {
        // A backed-up photo's heart is Drive PhotoTag 0; a device-only photo's is its MediaStore uri
        // in the local set. The chip has to answer for both, or a photo hearted here on this very
        // page is then not findable by it.
        val cloudFavourite = cloud("c.jpg", tags = setOf(0))
        val deviceFavourite = local("d.jpg", uri = "content://media/d")
        val plainCloud = cloud("e.jpg")
        val plainDevice = local("f.jpg", uri = "content://media/f")
        val items = listOf(cloudFavourite, deviceFavourite, plainCloud, plainDevice)
        assertEquals(
            listOf("c.jpg", "d.jpg"),
            namesFrom(search(items, category = GalleryFilter.Favorites, favoriteIds = setOf("content://media/d"))),
        )
    }

    @Test
    fun `the device-side heart never speaks for a backed-up photo`() {
        // A backed-up photo's heart is the server's alone, so a stale local id for one changes
        // nothing: another client can drop the Drive tag and the page has to follow.
        val synced = synced("s.jpg")
        assertTrue(
            search(
                listOf(synced),
                category = GalleryFilter.Favorites,
                favoriteIds = setOf("content://media/s.jpg"),
            ).isEmpty(),
        )
    }

    @Test
    fun `the favourites chip with nothing hearted finds nothing`() {
        val items = listOf(local("a.jpg"), cloud("b.jpg"), synced("c.jpg"))
        assertTrue(search(items, category = GalleryFilter.Favorites).isEmpty())
    }

    @Test
    fun `the selfies and portraits chips are answered by the server alone`() {
        val items = listOf(local("selfie.jpg"), cloud("c.jpg", tags = setOf(5)))
        assertEquals(listOf("c.jpg"), namesFrom(search(items, category = GalleryFilter.Selfies)))
        assertTrue(search(listOf(local("portrait.jpg")), category = GalleryFilter.Portraits).isEmpty())
    }

    // ── the whole chain together ────────────────────────────────────────────────────────────────

    @Test
    fun `a query, a filter and a chip all narrow the same list`() {
        val items = listOf(
            cloud("beach.mp4", mime = "video/mp4", at = juneDay, tags = setOf(2)),
            cloud("beach.jpg", at = juneDay, tags = setOf(2)),
            cloud("forest.mp4", mime = "video/mp4", at = juneDay, tags = setOf(2)),
            cloud("beach.mp4", mime = "video/mp4", at = lastJune, linkId = "old", tags = setOf(2)),
        )
        val out = search(
            items,
            q = "beach",
            filter = ContentFilter(mediaType = MediaType.VideosOnly, year = 2024),
            category = GalleryFilter.Videos,
        )
        assertEquals(1, out.size)
        assertEquals("beach.mp4", SearchFilter.displayNameOf(out.first()))
    }

    @Test
    fun `the results keep the order the library handed them over in`() {
        val items = listOf(local("c.jpg"), local("a.jpg"), local("b.jpg"))
        assertEquals(listOf("c.jpg", "a.jpg", "b.jpg"), namesFrom(search(items, q = "jpg")))
    }

    @Test
    fun `an empty library survives every filter`() {
        assertTrue(search(emptyList(), q = "beach").isEmpty())
        assertTrue(search(emptyList(), filter = ContentFilter(year = 2024)).isEmpty())
        assertTrue(search(emptyList(), category = GalleryFilter.Videos).isEmpty())
    }

    // ── the facets alone, what the content-search matches pass through ──────────────────────────

    private fun facets(
        items: List<GalleryItem>,
        filter: ContentFilter = ContentFilter(),
        category: GalleryFilter = GalleryFilter.All,
        offlinePinIds: Set<String> = emptySet(),
        favoriteIds: Set<String> = emptySet(),
        personPhotoKeys: Set<String>? = null,
    ): List<String> = namesFrom(
        SearchFilter.applyFacets(items, filter, category, offlinePinIds, favoriteIds, personPhotoKeys),
    )

    @Test
    fun `with no facet set every content match passes through in rank order`() {
        val items = listOf(local("c.jpg"), cloud("a.jpg"), synced("b.jpg"))
        assertEquals(listOf("c.jpg", "a.jpg", "b.jpg"), facets(items))
    }

    @Test
    fun `the media type facet narrows content matches`() {
        val items = listOf(local("a.jpg"), local("clip.mp4", mime = "video/mp4"))
        assertEquals(listOf("clip.mp4"), facets(items, filter = ContentFilter(mediaType = MediaType.VideosOnly)))
        assertEquals(listOf("a.jpg"), facets(items, filter = ContentFilter(mediaType = MediaType.PhotosOnly)))
    }

    @Test
    fun `the sync status facet narrows content matches`() {
        val items = listOf(local("a.jpg"), synced("b.jpg"), cloud("c.jpg"))
        assertEquals(listOf("a.jpg"), facets(items, filter = ContentFilter(syncStatus = SyncStatusFilter.LocalOnly)))
        assertEquals(listOf("b.jpg"), facets(items, filter = ContentFilter(syncStatus = SyncStatusFilter.BackedUp)))
        assertEquals(listOf("c.jpg"), facets(items, filter = ContentFilter(syncStatus = SyncStatusFilter.CloudOnly)))
    }

    @Test
    fun `the date facet narrows content matches by year and by month`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = julyDay), local("c.jpg", at = lastJune))
        assertEquals(listOf("a.jpg", "b.jpg"), facets(items, filter = ContentFilter(year = 2024)))
        assertEquals(listOf("a.jpg", "c.jpg"), facets(items, filter = ContentFilter(month = 6)))
        assertEquals(listOf("a.jpg"), facets(items, filter = ContentFilter(year = 2024, month = 6)))
    }

    @Test
    fun `the category facet narrows content matches through every category source`() {
        val items = listOf(
            cloud("server.jpg", tags = setOf(1)),
            local("detected.jpg", tags = setOf(1)),
            local("picked.jpg", userTags = setOf(1)),
            local("Screenshot_1.png", mime = "image/png"),
            local("plain.jpg"),
        )
        assertEquals(
            listOf("server.jpg", "detected.jpg", "picked.jpg", "Screenshot_1.png"),
            facets(items, category = GalleryFilter.Screenshots),
        )
    }

    @Test
    fun `the offline and favourites facets read their local sets for content matches`() {
        val pinned = cloud("p.jpg", linkId = "pin")
        val hearted = local("h.jpg", uri = "content://media/h")
        val plain = local("x.jpg")
        val items = listOf(pinned, hearted, plain)
        assertEquals(listOf("p.jpg"), facets(items, category = GalleryFilter.Offline, offlinePinIds = setOf("pin")))
        assertEquals(
            listOf("h.jpg"),
            facets(items, category = GalleryFilter.Favorites, favoriteIds = setOf("content://media/h")),
        )
    }

    @Test
    fun `the person facet keeps only the selected person's content matches`() {
        val a = cloud("a.jpg"); val b = local("b.jpg"); val c = synced("c.jpg")
        assertEquals(listOf("a.jpg", "c.jpg"), facets(listOf(a, b, c), personPhotoKeys = setOf(a.stableId, c.stableId)))
        assertTrue(facets(listOf(a, b, c), personPhotoKeys = emptySet()).isEmpty())
    }

    @Test
    fun `every facet narrows content matches together`() {
        val stranger = local("stranger.mp4", mime = "video/mp4", at = juneDay)
        val items = listOf(
            local("keep.mp4", mime = "video/mp4", at = juneDay),
            local("photo.jpg", at = juneDay),
            local("old.mp4", mime = "video/mp4", at = lastJune),
            cloud("cloud.mp4", mime = "video/mp4", at = juneDay),
            stranger,
        )
        val out = facets(
            items,
            filter = ContentFilter(mediaType = MediaType.VideosOnly, syncStatus = SyncStatusFilter.LocalOnly, year = 2024),
            category = GalleryFilter.Videos,
            personPhotoKeys = (items - stranger).map { it.stableId }.toSet(),
        )
        assertEquals(listOf("keep.mp4"), out)
    }

    @Test
    fun `the keyword path and the facets agree once the query has matched`() {
        val items = listOf(local("beach.mp4", mime = "video/mp4"), local("beach.jpg"), cloud("beach2.mp4", mime = "video/mp4"))
        val filter = ContentFilter(mediaType = MediaType.VideosOnly, syncStatus = SyncStatusFilter.LocalOnly)
        assertEquals(namesFrom(search(items, q = "beach", filter = filter)), facets(items, filter = filter))
    }

    // ── whether the page asks for anything ──────────────────────────────────────────────────────

    @Test
    fun `an untouched page asks for nothing`() {
        assertTrue(SearchFilter.nothingAsked("", ContentFilter(), GalleryFilter.All, personSelected = false))
        assertTrue(SearchFilter.nothingAsked("   ", ContentFilter(), GalleryFilter.All, personSelected = false))
    }

    @Test
    fun `a selected person alone means the page asks for something`() {
        assertFalse(SearchFilter.nothingAsked("", ContentFilter(), GalleryFilter.All, personSelected = true))
    }

    @Test
    fun `a search narrowed to an album asks for its photos even with nothing typed`() {
        assertFalse(SearchFilter.nothingAsked("", ContentFilter(), GalleryFilter.All, personSelected = false, scoped = true))
        val photo = local("a.jpg")
        assertEquals(
            listOf(photo),
            SearchFilter.apply(
                items = listOf(photo), q = "", filter = ContentFilter(), category = GalleryFilter.All,
                foldedMonths = emptyList(), foldedCategoryNames = emptyMap(), scoped = true,
            ),
        )
    }

    @Test
    fun `a query, a filter or a chip each mean the page asks for something`() {
        assertFalse(SearchFilter.nothingAsked("a", ContentFilter(), GalleryFilter.All, personSelected = false))
        assertFalse(SearchFilter.nothingAsked("", ContentFilter(year = 2024), GalleryFilter.All, personSelected = false))
        assertFalse(SearchFilter.nothingAsked("", ContentFilter(), GalleryFilter.Videos, personSelected = false))
    }

    // ── the month names the view model hands over ───────────────────────────────────────────────

    @Test
    fun `the Offline storage state keeps the cloud photos pinned for offline`() {
        val pinned = cloud("a.jpg")
        val notPinned = cloud("b.jpg")
        val device = local("c.jpg")
        val out = SearchFilter.applyContentFilter(
            listOf(pinned, notPinned, device),
            ContentFilter(syncStatus = SyncStatusFilter.Offline),
            offlinePinIds = setOf(pinned.cloud.linkId),
        )
        assertEquals(listOf("a.jpg"), namesFrom(out))
    }

    @Test
    fun `the Offline storage state with nothing pinned shows nothing`() {
        val out = SearchFilter.applyContentFilter(
            listOf(cloud("a.jpg"), local("b.jpg")),
            ContentFilter(syncStatus = SyncStatusFilter.Offline),
        )
        assertTrue(out.isEmpty())
    }

    @Test
    fun `the month names are twelve, folded, and in calendar order`() {
        assertEquals(12, englishMonths.size)
        assertEquals("january", englishMonths.first())
        assertEquals("december", englishMonths.last())
        assertFalse("a folded name never keeps an accent", hungarianMonths.any { it.any { c -> c.code > 127 } })
    }

    // ── quoted text ───────────────────────────────────────────────────────────────────────────────

    private val phraseLibrary = listOf(
        local("summer beach party.jpg"), local("beach summer.jpg"), local("forest.jpg"),
    )

    @Test
    fun `a quoted phrase finds only that exact text, spaces included`() {
        assertEquals(
            listOf("summer beach party.jpg", "beach summer.jpg"),
            namesFrom(search(phraseLibrary, q = "summer beach")),
        )
        assertEquals(listOf("summer beach party.jpg"), namesFrom(search(phraseLibrary, q = "\"summer beach\"")))
    }

    @Test
    fun `curly and angle quote marks quote like straight ones`() {
        for (q in listOf("“summer beach”", "„summer beach“", "«summer beach»")) {
            assertEquals(q, listOf("summer beach party.jpg"), namesFrom(search(phraseLibrary, q = q)))
        }
    }

    @Test
    fun `a comma inside quotes is part of the text, not a separator`() {
        val items = listOf(local("paris, france.jpg"), local("paris.jpg"), local("france.jpg"))
        assertEquals(3, search(items, q = "paris, france").size)
        assertEquals(listOf("paris, france.jpg"), namesFrom(search(items, q = "\"paris, france\"")))
    }

    @Test
    fun `an unclosed quote runs to the end of the query`() {
        assertEquals(listOf("summer beach party.jpg"), namesFrom(search(phraseLibrary, q = "\"summer beach")))
    }

    @Test
    fun `quoted and plain terms keep the comma and space rules`() {
        assertEquals(
            listOf("summer beach party.jpg", "forest.jpg"),
            namesFrom(search(phraseLibrary, q = "\"summer beach\" party, forest")),
        )
        assertTrue(search(phraseLibrary, q = "\"summer beach\" forest").isEmpty())
    }

    @Test
    fun `a quoted phrase is folded but never spans two fields of the metadata`() {
        assertEquals(listOf("summer beach party.jpg"), namesFrom(search(phraseLibrary, q = "\"SUMMÉR beach\"")))
        val june = local("x.jpg", at = juneDay)
        assertEquals(1, search(listOf(june), q = "2024 june").size)
        assertEquals(1, search(listOf(june), q = "\"june\"").size)
        assertTrue(search(listOf(june), q = "\"2024 june\"").isEmpty())
    }

    @Test
    fun `quote marks alone are no query`() {
        assertTrue(search(phraseLibrary, q = "\"\"").isEmpty())
    }
    // ── text read off the photo ─────────────────────────────────────────────────────────────────

    private fun showing(items: List<GalleryItem>, q: String, matches: Map<String, Set<String>>): List<GalleryItem> =
        SearchFilter.apply(
            items = items, q = q, filter = ContentFilter(), category = GalleryFilter.All,
            foldedMonths = englishMonths, foldedCategoryNames = categoryNames, photoTextMatches = matches,
        )

    @Test
    fun `a quoted term finds a photo whose read text holds it`() {
        val menu = local("IMG_1.jpg")
        val other = local("IMG_2.jpg")

        val out = showing(listOf(menu, other), "\"tofu\"", mapOf("tofu" to setOf(menu.stableId)))

        assertEquals(listOf(menu), out)
    }

    @Test
    fun `an unquoted term never matches the read text`() {
        val menu = local("IMG_1.jpg")

        val out = showing(listOf(menu), "tofu", mapOf("tofu" to setOf(menu.stableId)))

        assertTrue(out.isEmpty())
    }

    @Test
    fun `a quoted phrase with a space is looked up as one term`() {
        val menu = local("IMG_1.jpg")

        val out = showing(listOf(menu), "“Smoked Tofu”", mapOf("smoked tofu" to setOf(menu.stableId)))

        assertEquals(listOf(menu), out)
    }

    @Test
    fun `a quoted term still matches the name when the photo shows nothing`() {
        val named = local("tofu_recipe.jpg")

        assertEquals(listOf(named), showing(listOf(named), "\"tofu\"", emptyMap()))
    }

    @Test
    fun `a backed-up photo is found by text still kept under its device uri`() {
        val photo = synced("IMG_3.jpg")

        val out = showing(listOf(photo), "\"tofu\"", mapOf("tofu" to setOf("content://media/IMG_3.jpg")))

        assertEquals(listOf(photo), out)
    }

    @Test
    fun `a quoted term and an unquoted word must both match`() {
        val june = local("IMG_4.jpg", at = juneDay)
        val july = local("IMG_5.jpg", at = julyDay)
        val shown = mapOf("tofu" to setOf(june.stableId, july.stableId))

        assertEquals(listOf(june), showing(listOf(june, july), "\"tofu\" june", shown))
    }

    @Test
    fun `stored photo text is folded and its lines joined by single spaces`() {
        assertEquals("smoked tofu cafe", SearchFilter.foldedPhotoText(listOf("SMOKED", "Tofu  ", "  Café")))
    }

    @Test
    fun `a photo with no lines stores empty text`() {
        assertEquals("", SearchFilter.foldedPhotoText(emptyList()))
    }

    @Test
    fun `a quoted phrase keeps one space between its words when compared to stored text`() {
        assertEquals("smoked tofu", SearchFilter.textPhrase("  smoked 	  tofu "))
    }

    // ── name: terms ─────────────────────────────────────────────────────────────────────────────

    private fun named(
        items: List<GalleryItem>,
        q: String,
        labels: Map<String, List<String>> = emptyMap(),
        places: Map<String, String> = emptyMap(),
        matches: Map<String, Set<String>> = emptyMap(),
    ): List<GalleryItem> = SearchFilter.apply(
        items = items, q = q, filter = ContentFilter(), category = GalleryFilter.All,
        foldedMonths = englishMonths, foldedCategoryNames = categoryNames,
        foldedLabels = SearchFilter.foldLabels(labels), foldedPlaces = places, photoTextMatches = matches,
    )

    @Test
    fun `a name term finds the photo whose file name holds it, case and accents folded`() {
        val invoice = local("Számla_2024.jpg")
        val beach = local("beach.jpg")

        assertEquals(listOf(invoice), named(listOf(invoice, beach), "NAME:szamla"))
    }

    @Test
    fun `a name term ignores a label holding it`() {
        val photo = local("IMG_1.jpg")

        assertTrue(named(listOf(photo), "name:trip", labels = mapOf(photo.stableId to listOf("Trip"))).isEmpty())
    }

    @Test
    fun `a name term ignores a place holding it`() {
        val photo = local("IMG_1.jpg")

        assertTrue(named(listOf(photo), "name:budapest", places = mapOf(photo.stableId to "budapest")).isEmpty())
    }

    @Test
    fun `a name term ignores the year and month a photo was taken`() {
        val photo = local("IMG_1.jpg", at = juneDay)

        assertTrue(named(listOf(photo), "name:2024").isEmpty())
        assertTrue(named(listOf(photo), "name:june").isEmpty())
    }

    @Test
    fun `a name term ignores the type and category names`() {
        val shot = local("IMG_1", mime = "image/png", tags = setOf(1))

        assertTrue(named(listOf(shot), "name:screenshots").isEmpty())
        assertTrue(named(listOf(shot), "name:png").isEmpty())
    }

    @Test
    fun `a quoted name term ignores the text on the photo`() {
        val menu = local("IMG_1.jpg")

        assertTrue(named(listOf(menu), "name:\"tofu\"", matches = mapOf("tofu" to setOf(menu.stableId))).isEmpty())
    }

    @Test
    fun `a name term narrows the plain words beside it`() {
        val beachInvoice = local("invoice.jpg", at = juneDay)
        val julyInvoice = local("invoice_2.jpg", at = julyDay)
        val juneOther = local("other.jpg", at = juneDay)

        assertEquals(listOf(beachInvoice), named(listOf(beachInvoice, julyInvoice, juneOther), "june name:invoice"))
    }

    @Test
    fun `a name term in one alternative leaves the other alternative free`() {
        val invoice = local("invoice.jpg")
        val trip = local("IMG_1.jpg")

        assertEquals(
            listOf(invoice, trip),
            named(listOf(invoice, trip), "name:invoice, trip", labels = mapOf(trip.stableId to listOf("trip"))),
        )
    }

    // ── file-name pills ─────────────────────────────────────────────────────────────────────────

    @Test
    fun `a file-name pill alone lists the photos whose file name holds it`() {
        val invoice = local("Számla_2024.jpg")
        val beach = local("beach.jpg")

        assertEquals(listOf(invoice), search(listOf(invoice, beach), filter = ContentFilter(nameTerms = listOf("SZAMLA"))))
    }

    @Test
    fun `a file-name pill ignores the date and the category holding it`() {
        val photo = local("IMG_1.png", mime = "image/png", at = juneDay, tags = setOf(1))

        assertTrue(search(listOf(photo), filter = ContentFilter(nameTerms = listOf("june"))).isEmpty())
        assertTrue(search(listOf(photo), filter = ContentFilter(nameTerms = listOf("screenshots"))).isEmpty())
    }

    @Test
    fun `two file-name pills both have to be in the file name`() {
        val both = local("invoice_tofu.jpg")
        val invoiceOnly = local("invoice.jpg")
        val tofuOnly = local("tofu.jpg")

        assertEquals(
            listOf(both),
            search(listOf(both, invoiceOnly, tofuOnly), filter = ContentFilter(nameTerms = listOf("invoice", "tofu"))),
        )
    }

    @Test
    fun `a file-name pill narrows the typed words beside it`() {
        val juneInvoice = local("invoice.jpg", at = juneDay)
        val julyInvoice = local("invoice_2.jpg", at = julyDay)
        val juneOther = local("other.jpg", at = juneDay)

        assertEquals(
            listOf(juneInvoice),
            search(listOf(juneInvoice, julyInvoice, juneOther), q = "june", filter = ContentFilter(nameTerms = listOf("invoice"))),
        )
    }

    @Test
    fun `a file-name pill counts as something asked`() {
        assertFalse(SearchFilter.nothingAsked("", ContentFilter(nameTerms = listOf("IMG")), GalleryFilter.All, personSelected = false))
    }

    @Test
    fun `a quoted phrase is not found across the year and the month of a photo`() {
        val items = listOf(local("beach.jpg", at = juneDay))
        assertTrue(namesFrom(search(items, q = "\"2024 june\"")).isEmpty())
    }

    @Test
    fun `the type part of the mime is not searched, only its subtype`() {
        val items = listOf(local("a.jpg", mime = "image/jpeg"))
        assertTrue(namesFrom(search(items, q = "image")).isEmpty())
    }

    @Test
    fun `a word that is only part of a year finds the photos of that year`() {
        val items = listOf(local("a.jpg", at = juneDay), local("b.jpg", at = lastJune))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "024")))
    }

    @Test
    fun `a word with letters and digits is not read as a year`() {
        val items = listOf(local("a.jpg", at = juneDay))
        assertTrue(namesFrom(search(items, q = "y2024")).isEmpty())
    }

    @Test
    fun `a typed category name finds a photo filed under it by the server tag`() {
        val items = listOf(cloud("a.jpg", tags = setOf(8)), cloud("b.jpg"))
        assertEquals(listOf("a.jpg"), namesFrom(search(items, q = "panorama")))
    }

    @Test
    fun `plain ASCII folds to lower case`() {
        assertEquals("img_20240615.jpg", SearchFilter.fold("IMG_20240615.JPG"))
    }

    @Test
    fun `a name with both ASCII and accented letters still loses its accents`() {
        assertEquals("cafe_noel.jpg", SearchFilter.fold("CAFÉ_Noël.jpg"))
    }

    @Test(expected = java.util.concurrent.CancellationException::class)
    fun `a pass stops when it is told a newer query came`() {
        SearchFilter.apply(
            items = listOf(local("a.jpg")), q = "a", filter = ContentFilter(), category = GalleryFilter.All,
            foldedMonths = englishMonths, foldedCategoryNames = categoryNames,
            checkCancelled = { throw java.util.concurrent.CancellationException("newer query") },
        )
    }
}
