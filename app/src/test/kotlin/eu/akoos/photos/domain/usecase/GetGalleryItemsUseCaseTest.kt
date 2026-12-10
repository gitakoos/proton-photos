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

import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import me.proton.core.domain.entity.UserId
import eu.akoos.photos.data.db.dao.SyncStateLite
import eu.akoos.photos.data.repository.SyncStateSnapshot
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.LocalMediaItem
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.LocalMediaRepository
import eu.akoos.photos.util.ON_THIS_DAY_MAX_WINDOW_DAYS
import eu.akoos.photos.util.onThisDaySpans
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GetGalleryItemsUseCaseTest {

    private lateinit var useCase: GetGalleryItemsUseCase

    @Before
    fun setUp() {
        // merge() is pure (it never touches the repos or scope for the inputs used here), so plain
        // mocks and a throwaway scope suffice. The tests call merge() directly rather than the flow
        // pipeline, which runs on Dispatchers.Default + sample() and cannot be driven by virtual time.
        useCase = GetGalleryItemsUseCase(
            mockk<LocalMediaRepository>(),
            mockk<DrivePhotoRepository>(),
            mockk<SyncStateSnapshot>(),
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
    }

    private fun localItem(uri: String, dateTaken: Long = 1000L) = LocalMediaItem(
        uri = uri,
        dateTaken = dateTaken,
        displayName = "photo_$uri.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        bucketName = "Camera",
    )

    private fun cloudPhoto(linkId: String, captureTime: Long = 1L) = CloudPhoto(
        linkId = linkId,
        shareId = "share1",
        volumeId = "vol1",
        captureTime = captureTime,
        displayName = "photo_$linkId.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        thumbnailUrl = null,
        revisionId = "rev1",
    )

    private fun syncState(uri: String, cloudId: String?, status: SyncStatus = SyncStatus.SYNCED) =
        SyncState(
            localUri = uri,
            cloudFileId = cloudId,
            localHash = "",
            cloudHash = null,
            status = status,
            lastSyncAttemptMs = 0L,
            lastSyncSuccessMs = null,
            backedUpAtMs = null,
            sizeBytes = 1024L,
        )

    @Test
    fun `local only items when no cloud photos exist`() {
        val local = listOf(localItem("uri://1"), localItem("uri://2"))

        val result = useCase.merge(local, emptyList(), emptyList())

        assertEquals(2, result.size)
        assertTrue(result.all { it is GalleryItem.LocalOnly })
    }

    @Test
    fun `cloud only items when no local media exists`() {
        val cloud = listOf(cloudPhoto("link1"), cloudPhoto("link2"))

        val result = useCase.merge(emptyList(), cloud, emptyList())

        assertEquals(2, result.size)
        assertTrue(result.all { it is GalleryItem.CloudOnly })
    }

    @Test
    fun `synced item when local matches cloud via cloudFileId`() {
        val local = listOf(localItem("uri://1"))
        val cloud = listOf(cloudPhoto("link1"))
        val states = listOf(syncState("uri://1", cloudId = "link1"))

        val result = useCase.merge(local, cloud, states)

        assertEquals(1, result.size)
        val item = result.first()
        assertTrue("Expected Synced, got $item", item is GalleryItem.Synced)
        assertEquals("link1", (item as GalleryItem.Synced).cloud.linkId)
        assertEquals("uri://1", item.local.uri)
    }

    @Test
    fun `mixed items — synced, local only, and cloud only`() {
        val local = listOf(localItem("uri://synced"), localItem("uri://local"))
        val cloud = listOf(cloudPhoto("link-synced"), cloudPhoto("link-cloud-only"))
        val states = listOf(syncState("uri://synced", cloudId = "link-synced"))

        val result = useCase.merge(local, cloud, states)

        assertEquals(3, result.size)
        assertTrue(result.any { it is GalleryItem.Synced })
        assertTrue(result.any { it is GalleryItem.LocalOnly })
        assertTrue(result.any { it is GalleryItem.CloudOnly })
    }

    @Test
    fun `result is sorted by captureTime descending`() {
        val local = listOf(
            localItem("uri://old", dateTaken = 1_000L),
            localItem("uri://new", dateTaken = 9_000L),
        )

        val result = useCase.merge(local, emptyList(), emptyList())

        assertEquals("uri://new", (result[0] as GalleryItem.LocalOnly).local.uri)
        assertEquals("uri://old", (result[1] as GalleryItem.LocalOnly).local.uri)
    }

    @Test
    fun `a link the cloud listing carries twice becomes one CloudOnly item`() {
        // The grid keys a cloud item by its link and throws on a repeat.
        val cloud = listOf(cloudPhoto("link1", captureTime = 5L), cloudPhoto("link2"), cloudPhoto("link1", captureTime = 4L))

        val result = useCase.merge(emptyList(), cloud, emptyList())

        assertEquals(listOf("link1", "link2"), result.map { it.stableId })
        assertEquals(5L, (result.first() as GalleryItem.CloudOnly).cloud.captureTime)
    }

    @Test
    fun `cloud photo already matched is not duplicated as CloudOnly`() {
        val local = listOf(localItem("uri://1"))
        val cloud = listOf(cloudPhoto("link1"))
        val states = listOf(syncState("uri://1", cloudId = "link1"))

        val result = useCase.merge(local, cloud, states)

        // Should be exactly 1 Synced item, NOT 1 Synced + 1 CloudOnly
        assertEquals(1, result.size)
        assertTrue(result.first() is GalleryItem.Synced)
    }

    @Test
    fun `sync state without cloudFileId keeps item as LocalOnly`() {
        val local = listOf(localItem("uri://1"))
        val cloud = listOf(cloudPhoto("link1"))
        val states = listOf(syncState("uri://1", cloudId = null, status = SyncStatus.LOCAL_ONLY))

        val result = useCase.merge(local, cloud, states)

        assertEquals(2, result.size)
        assertTrue(result.any { it is GalleryItem.LocalOnly })
        assertTrue(result.any { it is GalleryItem.CloudOnly })
    }

    // ─── pairing needs the sync layer's proof ─────────────────────────────────
    // A device file pairs with a Drive photo only through its sync_state row: the cloud id the row
    // names, or the hash the row recorded equal to the photo's Drive content hash. A shared name,
    // capture second or size pairs nothing, so a different file of the same name shows as a device
    // item next to a Drive item that can still be saved.

    private fun localVideo(uri: String, name: String, dateTaken: Long = 5000L, size: Long = 999L) =
        LocalMediaItem(
            uri = uri,
            dateTaken = dateTaken,
            displayName = name,
            mimeType = "video/mp4",
            sizeBytes = size,
            bucketName = "Camera",
        )

    private fun cloudVideo(linkId: String, name: String, captureTime: Long = 1L, size: Long = 0L) =
        CloudPhoto(
            linkId = linkId,
            shareId = "share1",
            volumeId = "vol1",
            captureTime = captureTime,
            displayName = name,
            mimeType = "video/mp4",
            sizeBytes = size,
            thumbnailUrl = null,
            revisionId = "rev1",
        )

    private fun namedPhoto(uri: String, name: String, dateTakenMs: Long, size: Long) = LocalMediaItem(
        uri = uri, dateTaken = dateTakenMs, displayName = name, mimeType = "image/jpeg", sizeBytes = size, bucketName = "Camera",
    )

    private fun namedDrivePhoto(linkId: String, name: String, captureSec: Long, size: Long, contentHash: String? = null) = CloudPhoto(
        linkId = linkId, shareId = "share1", volumeId = "vol1", captureTime = captureSec, displayName = name,
        mimeType = "image/jpeg", sizeBytes = size, thumbnailUrl = null, revisionId = "rev1", contentHash = contentHash,
    )

    @Test
    fun `a device file of the same name and size as a Drive photo stays apart from it with no row`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_900_000_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 4096L, contentHash = "hmac-other"))

        val result = useCase.merge(local, cloud, emptyList())

        assertEquals(2, result.size)
        assertEquals("uri://p1", result.filterIsInstance<GalleryItem.LocalOnly>().single().local.uri)
        assertEquals(
            "the Drive photo stays a cloud item, so it can still be saved",
            "link-p1", result.filterIsInstance<GalleryItem.CloudOnly>().single().cloud.linkId,
        )
    }

    @Test
    fun `the same name and capture second pairs nothing without a row`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_135_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 0L))

        val result = useCase.merge(local, cloud, emptyList())

        assertTrue(result.none { it is GalleryItem.Synced })
        assertEquals(1, result.count { it is GalleryItem.LocalOnly })
        assertEquals(1, result.count { it is GalleryItem.CloudOnly })
    }

    @Test
    fun `a device video of the same name and size as a Drive video stays apart from it with no row`() {
        val local = listOf(localVideo("uri://v1", "VID_0001.mp4", size = 5_000_000L))
        val cloud = listOf(cloudVideo("link-v1", "VID_0001.mp4", size = 5_000_000L))

        val result = useCase.merge(local, cloud, emptyList())

        assertTrue(result.none { it is GalleryItem.Synced })
        assertEquals(1, result.count { it is GalleryItem.LocalOnly })
        assertEquals(1, result.count { it is GalleryItem.CloudOnly })
    }

    @Test
    fun `a same-named Drive photo stays apart when the row ties the file to another one`() {
        // The row links the device file to its real Drive copy; a second Drive photo of the same name is
        // not its copy and stays a cloud item.
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_135_000L, size = 4096L))
        val cloud = listOf(
            namedDrivePhoto("link-real", "IMG_0001 (1).jpg", 1_783_507_135L, size = 0L),
            namedDrivePhoto("link-other", "IMG_0001.jpg", 1_783_507_135L, size = 0L),
        )

        val result = useCase.merge(local, cloud, listOf(syncState("uri://p1", "link-real")))

        assertEquals("link-real", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
        assertEquals("link-other", result.filterIsInstance<GalleryItem.CloudOnly>().single().cloud.linkId)
    }

    @Test
    fun `a row whose recorded hash is the Drive photo's pairs it whatever the names`() {
        val cloudRepo = mockk<DrivePhotoRepository>()
        every { cloudRepo.cloudContentHash(any()) } answers { "hmac-${firstArg<String>()}" }
        val merger = GetGalleryItemsUseCase(
            mockk<LocalMediaRepository>(), cloudRepo, mockk<SyncStateSnapshot>(),
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_900_000_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "renamed.jpg", 1_783_507_135L, size = 0L, contentHash = "hmac-sha-p1"))
        val row = syncState("uri://p1", cloudId = null, status = SyncStatus.LOCAL_ONLY).copy(localHash = "sha-p1")

        val result = merger.merge(local, cloud, listOf(row))

        assertEquals("link-p1", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
    }

    @Test
    fun `a row reconcile makes again after a reinstall pairs the file and shows the Drive date`() {
        // After a reinstall reconcile writes the row anew: the Drive photo's cloud id and no hash yet.
        // The pair reads its date from the Drive copy, so a PNG whose device date is the download day
        // shows the photo's own date.
        val local = listOf(
            LocalMediaItem(
                uri = "uri://p1",
                dateTaken = 1_783_900_000_000L,
                displayName = "Oops!.png",
                mimeType = "image/png",
                sizeBytes = 4096L,
                bucketName = "Camera",
            ),
        )
        val cloud = listOf(
            CloudPhoto(
                linkId = "link-p1",
                shareId = "share1",
                volumeId = "vol1",
                captureTime = 1_783_507_135L,
                displayName = "Oops!.png",
                mimeType = "image/png",
                sizeBytes = 0L,
                thumbnailUrl = null,
                revisionId = "rev1",
            ),
        )

        val result = useCase.merge(local, cloud, listOf(syncState("uri://p1", "link-p1")))

        assertEquals(1, result.size)
        val item = result.single() as GalleryItem.Synced
        assertEquals("link-p1", item.cloud.linkId)
        assertEquals("the paired photo must show the cloud capture time", 1_783_507_135_000L, item.captureTimeMs)
    }

    @Test
    fun `a Drive photo two rows name is paired with the first device file only`() {
        val local = listOf(
            localVideo("uri://first", "VID_0001.mp4"),
            localVideo("uri://second", "VID_0001.mp4"),
        )
        val cloud = listOf(cloudVideo("link-v1", "VID_0001.mp4"))
        val rows = listOf(syncState("uri://first", "link-v1"), syncState("uri://second", "link-v1"))

        val result = useCase.merge(local, cloud, rows)

        assertEquals(2, result.size)
        val synced = result.filterIsInstance<GalleryItem.Synced>().single()
        assertEquals("uri://first", synced.local.uri)
        assertEquals("uri://second", result.filterIsInstance<GalleryItem.LocalOnly>().single().local.uri)
        assertTrue("claimed cloud video must not resurface as CloudOnly", result.none { it is GalleryItem.CloudOnly })
    }

    @Test
    fun `a device file saved over from a Drive photo shows as one item for both`() {
        val local = listOf(localItem("uri://saved", dateTaken = 1_700_000_002_000L))
        val cloud = listOf(cloudPhoto("link-x", captureTime = 1_700_000_002L))

        val result = useCase.merge(local, cloud, listOf(syncState("uri://saved", "link-x")))

        assertEquals(listOf("link-x"), result.map { it.stableId })
        assertEquals("uri://saved", (result.single() as GalleryItem.Synced).local.uri)
    }

    @Test
    fun `two device files linked to one Drive photo leave one item with its link`() {
        val local = listOf(
            localItem("uri://first", dateTaken = 1_700_000_002_000L),
            localItem("uri://second", dateTaken = 1_700_000_001_000L),
        )
        val cloud = listOf(cloudPhoto("link-x", captureTime = 1_700_000_002L))
        val rows = listOf(syncState("uri://first", "link-x"), syncState("uri://second", "link-x"))

        val result = useCase.merge(local, cloud, rows)

        assertEquals(listOf("link-x", "uri://second"), result.map { it.stableId })
    }

    // ─── a link reconcile made by name ─────────────────────────────────────────
    // Such a row pairs for display while the file still agrees with the Drive photo on the exact name and
    // capture second. Drive's listing reports no size, so the size is never weighed.

    private fun nameRow(uri: String, linkId: String, basis: Int) = syncState(uri, linkId).copy(linkBasis = basis)

    @Test
    fun `a name link to a Drive photo reporting no size shows one item`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_135_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 0L))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME)))

        assertEquals("link-p1", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
        assertEquals(1, result.size)
    }

    @Test
    fun `after a reinstall a backed-up library reconcile links by name shows each photo once`() {
        // Reconcile links each file with no recorded hash by its name and capture second; the listing
        // reports no Drive size, and the files' own sizes differ from what went up.
        val local = (1..5).map { i -> namedPhoto("uri://p$i", "IMG_000$i.jpg", (1_783_507_100L + i) * 1000L + 250L, size = 4_000L + i) }
        val cloud = (1..5).map { i -> namedDrivePhoto("link-p$i", "IMG_000$i.jpg", 1_783_507_100L + i, size = 0L) }
        val rows = (1..5).map { i -> nameRow("uri://p$i", "link-p$i", LinkBasis.NAME) }

        val result = useCase.merge(local, cloud, rows)

        assertEquals(5, result.size)
        assertTrue(result.all { it is GalleryItem.Synced })
    }

    @Test
    fun `a download whose saved bytes were stamped shows once through its name link`() {
        // Saving wrote the place and the Drive capture time into the file: other bytes, a larger size, the
        // same name and second.
        val local = listOf(namedPhoto("uri://dl", "IMG_0009.jpg", 1_783_507_135_000L, size = 9_999L))
        val cloud = listOf(namedDrivePhoto("link-dl", "IMG_0009.jpg", 1_783_507_135L, size = 0L, contentHash = "as-uploaded"))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://dl", "link-dl", LinkBasis.NAME)))

        assertEquals("link-dl", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
    }

    @Test
    fun `a name link that agrees on size as well shows one item`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_135_400L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 4096L))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME)))

        assertEquals("link-p1", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
    }

    @Test
    fun `a name link off by a capture second shows two items`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_136_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 4096L))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME)))

        assertTrue(result.none { it is GalleryItem.Synced })
        assertEquals(2, result.size)
    }

    @Test
    fun `a name link of rewritten bytes pairs on name and capture second, the re-encoded name too`() {
        val local = listOf(
            LocalMediaItem(
                uri = "uri://p1", dateTaken = 1_783_507_135_000L, displayName = "IMG_0001.heic",
                mimeType = "image/heic", sizeBytes = 9_000L, bucketName = "Camera",
            ),
        )
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 0L))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME_REWRITTEN)))

        assertEquals("link-p1", result.filterIsInstance<GalleryItem.Synced>().single().cloud.linkId)
    }

    @Test
    fun `a name link of rewritten bytes off by a capture second shows two items`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_200_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 0L))

        val result = useCase.merge(local, cloud, listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME_REWRITTEN)))

        assertTrue(result.none { it is GalleryItem.Synced })
    }

    @Test
    fun `the lean sync rows carry the link mark, so they show a name link the same way`() {
        val local = listOf(namedPhoto("uri://p1", "IMG_0001.jpg", 1_783_507_135_000L, size = 4096L))
        val cloud = listOf(namedDrivePhoto("link-p1", "IMG_0001.jpg", 1_783_507_135L, size = 0L))
        val rows = listOf(nameRow("uri://p1", "link-p1", LinkBasis.NAME))

        assertEquals(
            useCase.merge(local, cloud, rows),
            useCase.merge(local, cloud, SyncStateSnapshot.Rows(rows.map { it.lite() })),
        )
    }

    @Test
    fun `merge drops a cloud-only photo that belongs to a hidden album`() {
        val cloud = listOf(cloudPhoto("hidden-1"), cloudPhoto("visible-1"))

        val result = useCase.merge(emptyList(), cloud, emptyList(), hiddenLinkIds = setOf("hidden-1"))

        assertEquals(1, result.size)
        assertEquals("visible-1", result.filterIsInstance<GalleryItem.CloudOnly>().single().cloud.linkId)
    }

    @Test
    fun `merge drops a synced photo whose cloud copy is in a hidden album`() {
        // A device photo paired with a cloud copy in a hidden album must vanish from the shared list
        // (hidden everywhere at once); its device file is left untouched on disk.
        val local = listOf(localItem("uri://s1"))
        val cloud = listOf(cloudPhoto("hidden-s1"))
        val states = listOf(syncState("uri://s1", "hidden-s1"))

        val result = useCase.merge(local, cloud, states, hiddenLinkIds = setOf("hidden-s1"))

        assertTrue("a synced photo in a hidden album must be dropped", result.isEmpty())
    }

    @Test
    fun `merge keeps a device-only photo even when hidden albums exist`() {
        // An album hide only removes items with a cloud linkId; a LocalOnly device photo has none,
        // so it is never hidden by an album (device-only photos use the separate hidden vault).
        val local = listOf(localItem("uri://local-only"))

        val result = useCase.merge(local, emptyList(), emptyList(), hiddenLinkIds = setOf("anything"))

        assertEquals(1, result.size)
        assertTrue(result.single() is GalleryItem.LocalOnly)
    }

    @Test
    fun `merge drops the cloud twin of a photo vaulted into the Hidden area`() {
        // A photo vaulted into the Hidden area keeps its Drive copy but loses its MediaStore file, so
        // the merge classifies the twin as CloudOnly. The HIDDEN row's cloudFileId is exactly that
        // twin's cloud.linkId, so promoting the HIDDEN signal to a filter drops it. No explicit
        // hiddenLinkIds argument is needed, the syncState alone carries the signal.
        val cloud = listOf(cloudPhoto("vaulted-1"), cloudPhoto("visible-1"))
        val states = listOf(syncState("uri://gone", cloudId = "vaulted-1", status = SyncStatus.HIDDEN))

        val result = useCase.merge(emptyList(), cloud, states)

        assertEquals(1, result.size)
        assertEquals("visible-1", result.filterIsInstance<GalleryItem.CloudOnly>().single().cloud.linkId)
    }

    @Test
    fun `isInHiddenAlbum matches cloud and synced items but never local-only`() {
        val hidden = setOf("h1")
        assertTrue(useCase.isInHiddenAlbum(GalleryItem.CloudOnly(cloudPhoto("h1")), hidden))
        assertTrue(useCase.isInHiddenAlbum(GalleryItem.Synced(cloudPhoto("h1"), localItem("uri://x")), hidden))
        assertFalse(useCase.isInHiddenAlbum(GalleryItem.CloudOnly(cloudPhoto("other")), hidden))
        assertFalse(useCase.isInHiddenAlbum(GalleryItem.LocalOnly(localItem("uri://y")), hidden))
        assertFalse("an empty hidden set hides nothing", useCase.isInHiddenAlbum(GalleryItem.CloudOnly(cloudPhoto("h1")), emptySet()))
    }

    // ─── session-free local-only feed ─────────────────────────────────────────
    // invokeLocalOnly() backs the no-account (local-only) mode: it maps the device's own media into
    // GalleryItem.LocalOnly with no Proton session, so it must reach none of the userId-gated or
    // session-scoped sources and yield exactly what invoke()'s LocalOnly rows would be.

    @Test
    fun `invokeLocalOnly emits only LocalOnly items and touches no session-scoped source`() = runBlocking {
        val local = listOf(localItem("uri://old", dateTaken = 1_000L), localItem("uri://new", dateTaken = 9_000L))
        val localRepo = mockk<LocalMediaRepository>()
        every { localRepo.observeLocalMedia() } returns flowOf(local)
        val cloudRepo = mockk<DrivePhotoRepository>()
        val syncSnapshot = mockk<SyncStateSnapshot>()
        val localOnlyUseCase = GetGalleryItemsUseCase(
            localRepo,
            cloudRepo,
            syncSnapshot,
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )

        val result = localOnlyUseCase.invokeLocalOnly().first()

        assertEquals(2, result.size)
        assertTrue("every item must be LocalOnly", result.all { it is GalleryItem.LocalOnly })
        // Same capture-time-descending order invoke() applies, so a no-account user sees the identical
        // arrangement a signed-in user's local-only items get.
        assertEquals(
            listOf("uri://new", "uri://old"),
            result.filterIsInstance<GalleryItem.LocalOnly>().map { it.local.uri },
        )
        verify(exactly = 0) { cloudRepo.observeCloudPhotos(any()) }
        verify(exactly = 0) { syncSnapshot.observe(any()) }
        verify(exactly = 0) { cloudRepo.observeHiddenAlbumMemberLinkIds() }
    }

    // ─── quick start ──────────────────────────────────────────────────────────

    private fun quickStartUseCase(
        lastKnown: List<LocalMediaItem>? = null,
        newest: suspend () -> List<LocalMediaItem>,
    ): GetGalleryItemsUseCase {
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.newestMedia(any()) } coAnswers { newest() }
        coEvery { localRepo.lastKnownMedia() } returns lastKnown
        return GetGalleryItemsUseCase(
            localRepo,
            mockk<DrivePhotoRepository>(),
            mockk<SyncStateSnapshot>(),
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
    }

    @Test
    fun `quick start puts the newest photos ahead of the full feed`() = runBlocking {
        val newest = listOf(localItem("uri://new", dateTaken = 9_000L))
        val fullList = listOf(
            GalleryItem.LocalOnly(localItem("uri://new", dateTaken = 9_000L)),
            GalleryItem.LocalOnly(localItem("uri://old", dateTaken = 1_000L)),
        )
        val full = flow {
            delay(300)
            emit(fullList)
        }

        val emitted = quickStartUseCase { newest }.withQuickStart(null, full).toList()

        assertEquals(2, emitted.size)
        assertEquals(listOf("uri://new"), emitted[0].filterIsInstance<GalleryItem.LocalOnly>().map { it.local.uri })
        assertEquals(fullList, emitted[1])
    }

    @Test
    fun `quick start shows the whole list the last scan kept, not just the newest photos`() = runBlocking {
        val kept = listOf(localItem("uri://new", dateTaken = 9_000L), localItem("uri://old", dateTaken = 1_000L))
        val fullList = kept.map { GalleryItem.LocalOnly(it) }
        val full = flow {
            delay(300)
            emit(fullList)
        }

        // A photo shot while the app was closed is read live and joins the kept list.
        val emitted = quickStartUseCase(lastKnown = kept) {
            listOf(localItem("uri://fresh", dateTaken = 10_000L), localItem("uri://new", dateTaken = 9_000L))
        }.withQuickStart(null, full).toList()

        assertEquals(2, emitted.size)
        assertEquals(
            listOf("uri://fresh", "uri://new", "uri://old"),
            emitted[0].filterIsInstance<GalleryItem.LocalOnly>().map { it.local.uri },
        )
    }

    @Test
    fun `live newest photos replace their kept copies`() {
        val kept = listOf(localItem("uri://a", dateTaken = 1L), localItem("uri://b", dateTaken = 2L))
        val live = listOf(localItem("uri://b", dateTaken = 5L))
        assertEquals(listOf(live[0], kept[0]), withLiveNewest(kept, live))
        assertEquals(kept, withLiveNewest(kept, emptyList()))
    }

    @Test
    fun `an empty snapshot falls back to the newest photos`() = runBlocking {
        val full = flow {
            delay(300)
            emit(emptyList<GalleryItem>())
        }
        val emitted = quickStartUseCase(lastKnown = emptyList()) { listOf(localItem("uri://new", dateTaken = 9_000L)) }
            .withQuickStart(null, full).toList()

        assertEquals(listOf("uri://new"), emitted[0].filterIsInstance<GalleryItem.LocalOnly>().map { it.local.uri })
    }

    @Test
    fun `quick start never lands after the full feed`() = runBlocking {
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://old", dateTaken = 1_000L)))

        val emitted = quickStartUseCase {
            delay(300)
            listOf(localItem("uri://new", dateTaken = 9_000L))
        }.withQuickStart(null, flowOf(fullList)).toList()

        assertEquals(listOf(fullList), emitted)
    }

    @Test
    fun `quick start with nothing to read leaves just the full feed`() = runBlocking {
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://a")))

        val emitted = quickStartUseCase { emptyList() }.withQuickStart(null, flowOf(fullList)).toList()

        assertEquals(listOf(fullList), emitted)
    }

    @Test
    fun `quick start sends the newest kept photos first, then the whole kept list, then the full feed`() = runBlocking {
        val kept = List(3_002) { localItem("uri://$it", dateTaken = 1_700_000_000_000L - it * 1_000L) }
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned", dateTaken = 1_700_000_000_000L)))
        val full = flow {
            delay(300)
            emit(fullList)
        }

        val emitted = quickStartUseCase(lastKnown = kept) { emptyList() }.withQuickStart(null, full).toList()

        assertEquals(3, emitted.size)
        assertEquals(3_000, emitted[0].size)
        assertEquals("uri://0", (emitted[0].first() as GalleryItem.LocalOnly).local.uri)
        assertEquals("uri://2999", (emitted[0].last() as GalleryItem.LocalOnly).local.uri)
        assertEquals(3_002, emitted[1].size)
        assertEquals(fullList, emitted[2])
    }

    @Test
    fun `with no first list to cut, the kept list goes out on the whole Drive listing and sync rows`() = runBlocking {
        val user = UserId("user")
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } returns listOf(localItem("uri://kept", dateTaken = 1_700_000_000_000L))
        coEvery { localRepo.newestMedia(any()) } returns emptyList()
        val cloudRepo = mockk<DrivePhotoRepository>()
        every { cloudRepo.observeCloudPhotos(user) } returns flowOf(emptyList())
        every { cloudRepo.observeHiddenAlbumMemberLinkIds() } returns flowOf(emptySet())
        val syncSnapshot = mockk<SyncStateSnapshot>()
        every { syncSnapshot.observe(user) } returns flowOf(SyncStateSnapshot.Rows(emptyList()))
        val useCase = GetGalleryItemsUseCase(
            localRepo, cloudRepo, syncSnapshot,
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned")))
        val full = flow {
            delay(2_000)
            emit(fullList)
        }

        val emitted = withTimeout(5_000) { useCase.withQuickStart(user, full).toList() }

        assertEquals(
            listOf(listOf<GalleryItem>(GalleryItem.LocalOnly(localItem("uri://kept", dateTaken = 1_700_000_000_000L))), fullList),
            emitted,
        )
    }

    @Test
    fun `the first list goes out on the rows of its own items while the whole sync table is still being read`() = runBlocking {
        val user = UserId("user")
        val kept = List(3_002) { localItem("uri://$it", dateTaken = 1_700_000_000_000L - it * 1_000L) }
        val paired = cloudPhoto("c0", captureTime = 1_700_000_000L).copy(displayName = "photo_uri://0.jpg")
        val vaulted = cloudPhoto("c-vaulted", captureTime = 1_699_999_999L)
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } returns kept
        coEvery { localRepo.newestMedia(any()) } returns emptyList()
        val cloudRepo = mockk<DrivePhotoRepository>()
        every { cloudRepo.observeCloudPhotos(user) } returns flow { delay(60_000) }
        every { cloudRepo.observeHiddenAlbumMemberLinkIds() } returns flowOf(emptySet())
        coEvery { cloudRepo.cloudPhotosCaptured(user, any(), any()) } returns emptyList()
        coEvery { cloudRepo.cloudPhotosCaptured(user, 1_699_997_001L, Long.MAX_VALUE) } returns listOf(paired, vaulted)
        coEvery { cloudRepo.cloudPhotosByLinkIds(user, any()) } returns emptyList()
        every { cloudRepo.cloudContentHash(any()) } returns null
        val syncSnapshot = mockk<SyncStateSnapshot>()
        every { syncSnapshot.observe(user) } returns flow { delay(60_000) }
        coEvery { syncSnapshot.rowsByUris(user, any()) } returns listOf(
            SyncStateLite("uri://0", "c0", "", SyncStatus.SYNCED, queued = false, linkBasis = LinkBasis.PROVEN),
        )
        coEvery { syncSnapshot.hiddenRows(user) } returns listOf(
            SyncStateLite("file:///vault/a.jpg", "c-vaulted", "", SyncStatus.HIDDEN, queued = false),
        )
        coEvery { syncSnapshot.rowsByCloudIds(user, any()) } returns emptyList()
        val useCase = GetGalleryItemsUseCase(
            localRepo, cloudRepo, syncSnapshot,
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned")))
        val full = flow {
            delay(1_000)
            emit(fullList)
        }

        val emitted = withTimeout(5_000) { useCase.withQuickStart(user, full).toList() }

        assertEquals(2, emitted.size)
        assertEquals(3_000, emitted[0].size)
        assertEquals(GalleryItem.Synced(paired, kept[0]), emitted[0][0])
        assertEquals(listOf<GalleryItem>(), emitted[0].filter { it is GalleryItem.CloudOnly })
        assertEquals(fullList, emitted[1])
    }

    // Pairs across the cut: by link, by hash, and a Drive copy with no capture time.
    private val headBase = 1_700_000_000_000L
    private val headL1 = localItem("uri://l1", dateTaken = headBase + 9_000L)
    private val headL2 = localItem("uri://l2", dateTaken = headBase + 8_000L)
    private val headL3 = localItem("uri://l3", dateTaken = headBase + 1_000L)
    private val headL4 = localItem("uri://l4", dateTaken = headBase + 500L)
    private val headL5 = localItem("uri://l5", dateTaken = headBase + 100L)
    private val headC1 = cloudPhoto("c1", captureTime = (headBase + 9_000L) / 1_000L)
    private val headC2 = cloudPhoto("c2", captureTime = 0L)
    private val headC3 = cloudPhoto("c3", captureTime = (headBase + 12_000L) / 1_000L)
    private val headC4 = cloudPhoto("c4", captureTime = (headBase + 11_000L) / 1_000L).copy(contentHash = "hmac-sha4")
    private val headC6 = cloudPhoto("c6", captureTime = (headBase + 15_000L) / 1_000L)
    private val headC7 = cloudPhoto("c7", captureTime = (headBase + 100L) / 1_000L)
    private val headLocal = listOf(headL1, headL2, headL3, headL4, headL5)
    private val headCloud = listOf(headC1, headC2, headC3, headC4, headC6, headC7)
    private val headSync = SyncStateSnapshot.Rows(
        listOf(
            SyncStateLite("uri://l1", "c1", "", SyncStatus.SYNCED, queued = false, linkBasis = LinkBasis.PROVEN),
            SyncStateLite("uri://l2", "c2", "", SyncStatus.SYNCED, queued = false, linkBasis = LinkBasis.PROVEN),
            SyncStateLite("uri://l3", "c3", "", SyncStatus.SYNCED, queued = false, linkBasis = LinkBasis.PROVEN),
            SyncStateLite("uri://l4", null, "sha4", SyncStatus.LOCAL_ONLY, queued = false),
        ),
    )
    private val headExpected = listOf(
        GalleryItem.CloudOnly(headC6),
        GalleryItem.Synced(headC3, headL3),
        GalleryItem.Synced(headC4, headL4),
        GalleryItem.Synced(headC1, headL1),
        GalleryItem.Synced(headC2, headL2),
    )

    @Test
    fun `the first list holds the pairs that reach across its cut, once each and with their badges`() {
        val useCase = hashingUseCase()
        val head = quickStartHead(headLocal, headCloud, headSync, size = 2, contentHash = { "hmac-$it" })!!

        val shown = useCase.merge(head.local, head.cloud, headSync).takeWhile { it.captureTimeMs >= head.cutoffMs }

        assertEquals(headBase + 8_000L, head.cutoffMs)
        assertEquals(headExpected, shown)
    }

    @Test
    fun `the first list is the top of the whole list`() {
        val whole = hashingUseCase().merge(headLocal, headCloud, headSync)

        assertEquals(headExpected, whole.take(5))
    }

    @Test
    fun `no first list is cut from a library no larger than it`() {
        assertEquals(null, quickStartHead(headLocal, headCloud, headSync, size = 5, contentHash = { "hmac-$it" }))
    }

    @Test
    fun `the first list also takes the older photos of the spans it shows, with their Drive pairs`() {
        val old = localItem("uri://old", dateTaken = 5_000_000L)
        val oldCloud = cloudPhoto("c-old", captureTime = 5_000L)
        val sync = SyncStateSnapshot.Rows(
            headSync.rows + SyncStateLite("uri://old", "c-old", "", SyncStatus.SYNCED, queued = false, linkBasis = LinkBasis.PROVEN),
        )

        val head = quickStartHead(headLocal + old, headCloud + oldCloud, sync, size = 2, contentHash = { "hmac-$it" }, spans = listOf(4_000_000L..6_000_000L))!!

        assertTrue(old in head.local)
        assertTrue(oldCloud in head.cloud)
        assertEquals(GalleryItem.Synced(oldCloud, old), hashingUseCase().merge(head.local, head.cloud, sync).last())
    }

    @Test
    fun `the first list carries the photos On this day reads when they are older than its cut`() = runBlocking {
        val now = System.currentTimeMillis()
        val recent = List(3_002) { localItem("uri://$it", dateTaken = now - it * 1_000L) }
        val yearAgo = onThisDaySpans(ON_THIS_DAY_MAX_WINDOW_DAYS).first().second.let { (it.first + it.last) / 2 }
        val memory = localItem("uri://memory", dateTaken = yearAgo)
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned")))
        val full = flow {
            delay(300)
            emit(fullList)
        }

        val emitted = quickStartUseCase(lastKnown = recent + memory) { emptyList() }.withQuickStart(null, full).toList()

        val head = emitted[0] as QuickStartList
        assertEquals(3_000, head.size)
        assertEquals(listOf<GalleryItem>(GalleryItem.LocalOnly(memory)), head.onThisDay)
    }

    private fun slowHeadUseCase(user: UserId, kept: List<LocalMediaItem>, rowsDelayMs: Long): GetGalleryItemsUseCase {
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } returns kept
        coEvery { localRepo.newestMedia(any()) } returns emptyList()
        val cloudRepo = mockk<DrivePhotoRepository>()
        every { cloudRepo.observeCloudPhotos(user) } returns flow { delay(60_000) }
        every { cloudRepo.observeHiddenAlbumMemberLinkIds() } returns flowOf(emptySet())
        coEvery { cloudRepo.cloudPhotosCaptured(user, any(), any()) } returns emptyList()
        every { cloudRepo.cloudContentHash(any()) } returns null
        val syncSnapshot = mockk<SyncStateSnapshot>()
        every { syncSnapshot.observe(user) } returns flow { delay(60_000) }
        coEvery { syncSnapshot.rowsByUris(user, any()) } coAnswers {
            delay(rowsDelayMs)
            emptyList()
        }
        coEvery { syncSnapshot.hiddenRows(user) } returns emptyList()
        coEvery { syncSnapshot.rowsByCloudIds(user, any()) } returns emptyList()
        return GetGalleryItemsUseCase(
            localRepo, cloudRepo, syncSnapshot,
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
    }

    @Test
    fun `the full feed's device scan starts once the first list is out`() = runBlocking {
        val user = UserId("user")
        val kept = List(3_002) { localItem("uri://$it", dateTaken = 1_700_000_000_000L - it * 1_000L) }
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned")))
        val began = System.nanoTime()
        var scanStartMs = -1L
        val full = flow {
            scanStartMs = (System.nanoTime() - began) / 1_000_000L
            emit(fullList)
        }

        val emitted = withTimeout(10_000) { slowHeadUseCase(user, kept, rowsDelayMs = 300).withQuickStart(user, full).toList() }

        assertEquals(3_000, emitted[0].size)
        assertEquals(fullList, emitted.last())
        assertTrue("scan began at $scanStartMs ms", scanStartMs in 300L..1_500L)
    }

    @Test
    fun `the full feed's device scan waits no more than two seconds after the kept list for the first list`() = runBlocking {
        val user = UserId("user")
        val kept = List(3_002) { localItem("uri://$it", dateTaken = 1_700_000_000_000L - it * 1_000L) }
        val fullList = listOf(GalleryItem.LocalOnly(localItem("uri://scanned")))
        val began = System.nanoTime()
        var scanStartMs = -1L
        val full = flow {
            scanStartMs = (System.nanoTime() - began) / 1_000_000L
            emit(fullList)
        }

        val emitted = withTimeout(10_000) { slowHeadUseCase(user, kept, rowsDelayMs = 3_500).withQuickStart(user, full).toList() }

        assertEquals(listOf(fullList), emitted)
        assertTrue("scan began at $scanStartMs ms", scanStartMs in 1_900L..3_000L)
    }

    @Test
    fun `the whole Drive listing and sync table are read only once the first list is out`() = runBlocking {
        val user = UserId("user")
        val kept = List(3_002) { localItem("uri://$it", dateTaken = 1_700_000_000_000L - it * 1_000L) }
        val began = System.nanoTime()
        var wholeReadMs = -1L
        val cloudRepo = mockk<DrivePhotoRepository>()
        val syncSnapshot = mockk<SyncStateSnapshot>()
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } returns kept
        coEvery { localRepo.newestMedia(any()) } returns emptyList()
        every { cloudRepo.observeCloudPhotos(user) } returns flow {
            if (wholeReadMs < 0) wholeReadMs = (System.nanoTime() - began) / 1_000_000L
            emit(emptyList())
        }
        every { cloudRepo.observeHiddenAlbumMemberLinkIds() } returns flowOf(emptySet())
        coEvery { cloudRepo.cloudPhotosCaptured(user, any(), any()) } returns emptyList()
        every { cloudRepo.cloudContentHash(any()) } returns null
        every { syncSnapshot.observe(user) } returns flow {
            if (wholeReadMs < 0) wholeReadMs = (System.nanoTime() - began) / 1_000_000L
            emit(SyncStateSnapshot.Rows(emptyList()))
        }
        coEvery { syncSnapshot.rowsByUris(user, any()) } coAnswers {
            delay(300)
            emptyList()
        }
        coEvery { syncSnapshot.hiddenRows(user) } returns emptyList()
        coEvery { syncSnapshot.rowsByCloudIds(user, any()) } returns emptyList()
        val watched = GetGalleryItemsUseCase(
            localRepo, cloudRepo, syncSnapshot,
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
        val full = flow<List<GalleryItem>> { delay(60_000) }

        val emitted = withTimeout(10_000) { watched.withQuickStart(user, full).take(2).toList() }

        assertEquals(3_000, emitted[0].size)
        assertEquals(3_002, emitted[1].size)
        assertTrue("whole read began at $wholeReadMs ms", wholeReadMs >= 300L)
    }

    @Test
    fun `the full feed's device scan starts at once without a kept list`() = runTest {
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } returns null
        coEvery { localRepo.newestMedia(any()) } coAnswers {
            delay(5_000)
            emptyList()
        }
        val useCase = GetGalleryItemsUseCase(localRepo, mockk(), mockk(), backgroundScope)
        var scanStartMs = -1L
        val full = flow {
            scanStartMs = currentTime
            emit(emptyList<GalleryItem>())
        }

        useCase.withQuickStart(null, full).toList()

        assertEquals(0L, scanStartMs)
    }

    @Test
    fun `the full feed's device scan never waits more than ten seconds for the kept list`() = runTest {
        val localRepo = mockk<LocalMediaRepository>()
        coEvery { localRepo.lastKnownMedia() } coAnswers {
            delay(60_000)
            null
        }
        coEvery { localRepo.newestMedia(any()) } returns emptyList()
        val useCase = GetGalleryItemsUseCase(localRepo, mockk(), mockk(), backgroundScope)
        var scanStartMs = -1L
        val full = flow {
            scanStartMs = currentTime
            emit(emptyList<GalleryItem>())
        }

        useCase.withQuickStart(null, full).toList()

        assertEquals(10_000L, scanStartMs)
    }

    // ─── lean sync rows ───────────────────────────────────────────────────────
    // The signed-in feed merges against the shared lean copy of the sync rows. It must give exactly
    // the list the full rows give: the same pairs through every pairing path, the same badges, the
    // same hidden photos gone, in the same order. The fixture reaches every branch the rows steer.

    /** The row as the lean query returns it: the five projected columns and nothing else. */
    private fun SyncState.lite() = SyncStateLite(
        localUri = localUri,
        cloudFileId = cloudFileId,
        localHash = localHash,
        status = status,
        queued = queued,
        linkBasis = linkBasis,
    )

    private fun fullRow(
        uri: String,
        cloudId: String?,
        status: SyncStatus,
        localHash: String = "",
        queued: Boolean = false,
    ) = SyncState(
        localUri = uri,
        cloudFileId = cloudId,
        localHash = localHash,
        // Columns the projection leaves out, set to values that would show if the merge read them.
        cloudHash = "cloud-hash-$uri",
        status = status,
        lastSyncAttemptMs = 11L,
        lastSyncSuccessMs = 12L,
        backedUpAtMs = 13L,
        sizeBytes = 4_096L,
        queued = queued,
        queueSource = if (queued) "AUTO_FOLDER" else null,
    )

    private fun device(uri: String, name: String, dateTakenMs: Long, mime: String = "image/jpeg", size: Long = 2_048L) =
        LocalMediaItem(uri = uri, dateTaken = dateTakenMs, displayName = name, mimeType = mime, sizeBytes = size, bucketName = "Camera")

    private fun drive(linkId: String, name: String, captureSec: Long, mime: String = "image/jpeg", size: Long = 0L, contentHash: String? = null) =
        CloudPhoto(
            linkId = linkId,
            shareId = "share1",
            volumeId = "vol1",
            captureTime = captureSec,
            displayName = name,
            mimeType = mime,
            sizeBytes = size,
            thumbnailUrl = null,
            revisionId = "rev1",
            contentHash = contentHash,
        )

    private val fixtureDevice = listOf(
        device("uri://paired", "IMG_1.jpg", 1_700_000_100_000L),
        device("uri://stale-id", "DSC_2.jpg", 1_650_000_000_000L),
        device("uri://hash", "DSC_3.jpg", 1_650_000_001_000L),
        device("uri://name-date", "IMG_4.jpg", 1_700_000_400_500L),
        device("uri://video", "VID_5.mp4", 1_700_000_500_000L, mime = "video/mp4", size = 5_000_000L),
        device("uri://name-only", "Oops!.png", 1_783_900_000_000L, mime = "image/png"),
        device("uri://claimed-twice", "DSC_7.jpg", 1_650_000_002_000L),
        device("uri://local-only", "DSC_8.jpg", 1_650_000_003_000L),
        device("uri://album-hidden-pair", "IMG_10.jpg", 1_700_001_000_000L),
        device("uri://hash-miss", "DSC_11.jpg", 1_650_000_004_000L),
    )

    private val fixtureDrive = listOf(
        drive("c-paired", "IMG_1.jpg", 1_700_000_100L),
        drive("c-by-hash", "renamed_2.jpg", 1_700_000_200L, contentHash = "hmac-sha-2"),
        drive("c-by-hash-only", "renamed_3.jpg", 1_700_000_300L, contentHash = "hmac-sha-3"),
        drive("c-by-name-date", "IMG_4.jpg", 1_700_000_400L),
        drive("c-video", "VID_5.mp4", 1_600_000_000L, mime = "video/mp4", size = 5_000_000L),
        drive("c-name-only", "Oops!.png", 1_700_000_600L, mime = "image/png"),
        drive("c-cloud-only", "IMG_7.jpg", 1_700_000_700L),
        drive("c-vaulted", "IMG_8.jpg", 1_700_000_800L),
        drive("c-album-hidden", "IMG_9.jpg", 1_700_000_900L),
        drive("c-album-hidden-pair", "IMG_10.jpg", 1_700_001_000L),
        drive("c-same-time-b", "IMG_12.jpg", 1_700_001_100L),
        drive("c-same-time-a", "IMG_11.jpg", 1_700_001_100L),
    )

    private val fixtureRows = listOf(
        // Paired by the stored cloud id.
        fullRow("uri://paired", "c-paired", SyncStatus.SYNCED),
        // A stored cloud id Drive no longer lists falls through to the stored content hash.
        fullRow("uri://stale-id", "c-gone", SyncStatus.SYNCED, localHash = "sha-2"),
        fullRow("uri://hash", null, SyncStatus.LOCAL_ONLY, localHash = "sha-3"),
        // A row with neither id nor hash pairs nothing, whatever the name and capture second share.
        fullRow("uri://name-date", null, SyncStatus.LOCAL_ONLY),
        // Its cloud id is already claimed by the row above, so it must not pair a second time.
        fullRow("uri://claimed-twice", "c-paired", SyncStatus.SYNCED),
        fullRow("uri://local-only", null, SyncStatus.LOCAL_ONLY, queued = true),
        fullRow("uri://album-hidden-pair", "c-album-hidden-pair", SyncStatus.SYNCED),
        fullRow("uri://hash-miss", null, SyncStatus.LOCAL_ONLY, localHash = "sha-unknown"),
        // Vaulted photos: the one with a cloud id drops its Drive copy, the other drops nothing.
        fullRow("uri://vaulted", "c-vaulted", SyncStatus.HIDDEN),
        fullRow("uri://vaulted-unpaired", null, SyncStatus.HIDDEN),
        // A freed-up device file: its row names a device uri that is gone, so it steers nothing.
        fullRow("uri://freed", "c-cloud-only", SyncStatus.CLOUD_ONLY),
    )

    private val fixtureAlbumHidden = setOf("c-album-hidden", "c-album-hidden-pair")

    /** A use case whose Drive stand-in answers the content-hash conversion, which the hash path needs. */
    private fun hashingUseCase(): GetGalleryItemsUseCase {
        val cloudRepo = mockk<DrivePhotoRepository>()
        every { cloudRepo.cloudContentHash(any()) } answers { "hmac-${firstArg<String>()}" }
        return GetGalleryItemsUseCase(
            mockk<LocalMediaRepository>(),
            cloudRepo,
            mockk<SyncStateSnapshot>(),
            CoroutineScope(Dispatchers.Unconfined + CoroutineExceptionHandler { _, _ -> }),
        )
    }

    @Test
    fun `the lean sync rows merge into exactly the list the full rows give`() {
        val merger = hashingUseCase()
        val lean = SyncStateSnapshot.Rows(fixtureRows.map { it.lite() })

        val fromFull = merger.merge(fixtureDevice, fixtureDrive, fixtureRows, hiddenLinkIds = fixtureAlbumHidden)
        val fromLean = merger.merge(fixtureDevice, fixtureDrive, lean, hiddenLinkIds = fixtureAlbumHidden)

        assertEquals("same items, same order", fromFull, fromLean)
        assertEquals(
            "every pairing path pairs the same device file with the same Drive copy",
            mapOf(
                "uri://paired" to "c-paired",
                "uri://stale-id" to "c-by-hash",
                "uri://hash" to "c-by-hash-only",
            ),
            fromLean.filterIsInstance<GalleryItem.Synced>().associate { it.local.uri to it.cloud.linkId },
        )
        assertEquals(
            setOf(
                "uri://claimed-twice", "uri://local-only", "uri://hash-miss",
                "uri://name-date", "uri://video", "uri://name-only",
            ),
            fromLean.filterIsInstance<GalleryItem.LocalOnly>().map { it.local.uri }.toSet(),
        )
        assertEquals(
            "the vaulted twin and both album-hidden photos are gone",
            listOf("c-same-time-a", "c-same-time-b", "c-cloud-only", "c-name-only", "c-by-name-date", "c-video"),
            fromLean.filterIsInstance<GalleryItem.CloudOnly>().map { it.cloud.linkId },
        )
    }

    @Test
    fun `the lean sync rows merge like the full rows with no album hidden`() {
        val merger = hashingUseCase()
        val lean = SyncStateSnapshot.Rows(fixtureRows.map { it.lite() })

        val fromFull = merger.merge(fixtureDevice, fixtureDrive, fixtureRows)
        val fromLean = merger.merge(fixtureDevice, fixtureDrive, lean)

        assertEquals(fromFull, fromLean)
        assertTrue(
            "the album-hidden pair shows when no album is hidden",
            fromLean.any { it is GalleryItem.Synced && it.cloud.linkId == "c-album-hidden-pair" },
        )
        assertTrue(
            "the vaulted twin stays out whatever the album hides",
            fromLean.none { it is GalleryItem.CloudOnly && it.cloud.linkId == "c-vaulted" },
        )
    }

    @Test
    fun `empty lean sync rows merge like no rows at all`() {
        val merger = hashingUseCase()

        assertEquals(
            merger.merge(fixtureDevice, fixtureDrive, emptyList()),
            merger.merge(fixtureDevice, fixtureDrive, SyncStateSnapshot.Rows(emptyList())),
        )
    }
}
