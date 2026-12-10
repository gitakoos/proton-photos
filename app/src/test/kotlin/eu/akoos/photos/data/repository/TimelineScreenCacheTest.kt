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

package eu.akoos.photos.data.repository

import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** The kept top of the timeline comes back exactly as written, and only under the key it was written under. */
class TimelineScreenCacheTest {

    @get:Rule val folder = TemporaryFolder()

    private val local = LocalMediaItem(
        uri = "content://media/external/images/media/7",
        dateTaken = 1_700_000_000_000L,
        displayName = "a.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1234L,
        bucketName = "Camera",
        width = 4000,
        height = 3000,
        duration = 0L,
        dateModified = 1_700_000_001L,
        tags = setOf(1, 3),
        userTags = setOf(9),
        dateTakenIsExplicit = false,
        dateExpiresSec = 1_800_000_000L,
    )
    private val cloud = CloudPhoto(
        linkId = "link-1",
        shareId = "share",
        volumeId = "volume",
        captureTime = 1_700_000_000L,
        displayName = "b.mp4",
        mimeType = "video/mp4",
        sizeBytes = 99L,
        thumbnailUrl = "file:///thumbs/link-1",
        revisionId = "rev",
        contentHash = "hash",
        tags = setOf(0),
        durationMs = 4_000L,
    )
    private val screen = TimelineScreen(
        items = listOf(GalleryItem.Synced(cloud, local), GalleryItem.CloudOnly(cloud.copy(linkId = "link-2", thumbnailUrl = null, contentHash = null, durationMs = null))),
        onThisDay = listOf(GalleryItem.LocalOnly(local.copy(uri = "content://media/external/images/media/8", bucketName = null, dateExpiresSec = null))),
        hiddenCloudLinkIds = setOf("link-2"),
        albumHideCloudIds = setOf("link-1"),
    )
    private val settings = mapOf<String, Any?>("hidden_photo_uris" to setOf("b", "a"), "app_lock_enabled" to false, "grid_columns" to 3)
    private val key = timelineScreenKey("user-1", "true,true|primary:mounted", settings)

    private fun cache() = TimelineScreenCache(File(folder.root, "screen.bin"), { file, bytes -> file.writeBytes(bytes) }, { it.readBytes() })

    @Test
    fun `a kept screen reads back exactly as written`() {
        val cache = cache()

        cache.write(key, screen)
        val read = cache.read(key)!!

        assertEquals(screen.items, read.items)
        assertEquals(screen.onThisDay, read.onThisDay)
        assertEquals(screen.hiddenCloudLinkIds, read.hiddenCloudLinkIds)
        assertEquals(screen.albumHideCloudIds, read.albumHideCloudIds)
    }

    @Test
    fun `a screen kept under another key is refused and removed`() {
        val cache = cache()
        cache.write(key, screen)

        assertNull(cache.read(key + "x"))
        assertFalse(File(folder.root, "screen.bin").exists())
    }

    @Test
    fun `another account gives another key`() {
        assertNotEquals(key, timelineScreenKey("user-2", "true,true|primary:mounted", settings))
        assertNotEquals(key, timelineScreenKey(null, "true,true|primary:mounted", settings))
    }

    @Test
    fun `another media access gives another key`() {
        assertNotEquals(key, timelineScreenKey("user-1", "true,false|primary:mounted", settings))
    }

    @Test
    fun `a hide, a vault change or the app lock gives another key`() {
        assertNotEquals(key, timelineScreenKey("user-1", "true,true|primary:mounted", settings + ("hidden_photo_uris" to setOf("a", "b", "c"))))
        assertNotEquals(key, timelineScreenKey("user-1", "true,true|primary:mounted", settings + ("app_lock_enabled" to true)))
        assertNotEquals(key, timelineScreenKey("user-1", "true,true|primary:mounted", settings + ("timeline_excluded_folder_names" to setOf("Screenshots"))))
    }

    @Test
    fun `a setting that shows the same photos keeps the key`() {
        assertEquals(key, timelineScreenKey("user-1", "true,true|primary:mounted", settings + ("grid_columns" to 4)))
        assertEquals(key, timelineScreenKey("user-1", "true,true|primary:mounted", settings + ("hidden_photo_uris" to setOf("a", "b"))))
    }

    @Test
    fun `a damaged file reads as none`() {
        val file = File(folder.root, "screen.bin")
        val cache = cache()
        cache.write(key, screen)
        file.writeBytes(file.readBytes().copyOf(40))

        assertNull(cache.read(key))
    }

    @Test
    fun `a dropped screen reads as none`() {
        val cache = cache()
        cache.write(key, screen)

        cache.drop()

        assertNull(cache.read(key))
    }
}
