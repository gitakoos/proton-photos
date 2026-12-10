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

package eu.akoos.photos.data.upload

import eu.akoos.photos.data.hidden.CopyNotHiddenException
import eu.akoos.photos.data.notification.EditUploadFailedNotifier
import eu.akoos.photos.data.repository.drive.CloudTrashOutcome
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.LinkBasis
import eu.akoos.photos.domain.entity.QueueSource
import eu.akoos.photos.domain.entity.SyncState
import eu.akoos.photos.domain.entity.SyncStatus
import eu.akoos.photos.domain.repository.DrivePhotoRepository
import eu.akoos.photos.domain.repository.PendingChangedCopy
import eu.akoos.photos.domain.repository.SyncStateRepository
import eu.akoos.photos.domain.usecase.CarryOverToReplacement
import eu.akoos.photos.domain.usecase.CloudLinkCheck
import eu.akoos.photos.domain.usecase.CloudPhotoReplacement
import eu.akoos.photos.domain.usecase.DriveLinkFacts
import eu.akoos.photos.domain.usecase.InMemoryChangedCopyReplaceStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A changed device file takes its Drive copy's place, and the old copy goes to the trash only once that is certain. */
class ChangedCopyReplacerTest {

    private val userId = UserId("u1")
    private val uri = "content://media/external/images/media/7"
    private val cloud = mockk<DrivePhotoRepository>(relaxed = true)
    private val rows = mockk<SyncStateRepository>(relaxed = true)
    private val carry = mockk<CarryOverToReplacement>(relaxed = true)
    private val links = mockk<CloudLinkCheck>()
    private val notifier = mockk<EditUploadFailedNotifier>(relaxed = true)
    private val store = InMemoryChangedCopyReplaceStore()
    private val replacer = ChangedCopyReplacer(cloud, rows, store, carry, links, notifier)

    @After
    fun tearDown() {
        CloudPhotoReplacement.Claims.release("old")
    }

    private fun pending() {
        store.entries[uri] = PendingChangedCopy(uri, "old", "edited-sha1")
    }

    private fun facts(
        live: Boolean = true,
        mime: String = "image/jpeg",
        tags: Set<Int> = emptySet(),
        keepsOthers: Boolean = false,
    ) = DriveLinkFacts(live, mime, tags, keepsOthers, captureTimeSec = 1_700_000_000L)

    private fun albums(old: Set<String>) {
        coEvery { cloud.getVerifiedAlbumIdsByPhoto(userId) } returns mapOf("old" to old)
    }

    private fun albumTakes(album: String, joined: Boolean) {
        coEvery { cloud.addPhotosToAlbum(userId, album, listOf("new")) } returns
            if (joined) DrivePhotoRepository.AddPhotosToAlbumResult(listOf("new"), emptyList())
            else DrivePhotoRepository.AddPhotosToAlbumResult(emptyList(), listOf("new"))
    }

    private fun trashOld() {
        coEvery { cloud.deleteFiles(userId, listOf("old")) } returns CloudTrashOutcome(setOf("old"), emptySet())
    }

    private fun row(link: String?, status: SyncStatus, backedUpAtMs: Long? = 5L, queued: Boolean = false) = SyncState(
        localUri = uri,
        cloudFileId = link,
        localHash = "edited-sha1",
        cloudHash = null,
        status = status,
        lastSyncAttemptMs = 0L,
        lastSyncSuccessMs = 1L,
        backedUpAtMs = backedUpAtMs,
        sizeBytes = 10L,
        queued = queued,
        linkBasis = LinkBasis.PROVEN,
    )

    @Test
    fun `the new copy joins every album and takes over before the old copy goes to the trash`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(setOf("a1", "a2"))
        albumTakes("a1", joined = true)
        albumTakes("a2", joined = true)
        trashOld()

        replacer.replaced(userId, uri, "new")

        coVerifyOrder {
            carry.hideCopy("old", "new")
            cloud.addPhotosToAlbum(userId, "a1", listOf("new"))
            cloud.addPhotosToAlbum(userId, "a2", listOf("new"))
            carry.invoke(userId, "old", "new", any(), any())
            cloud.deleteFiles(userId, listOf("old"))
        }
        assertNull(store.entries[uri])
        assertEquals("new", CloudPhotoReplacement.Replaced.map.value["old"])
        verify { notifier.notifyChangedCopy(ChangedCopyOutcome.REPLACED) }
    }

    @Test
    fun `an album that refuses the new copy keeps the old one and the edit stays as a copy`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(setOf("a1"))
        albumTakes("a1", joined = false)

        replacer.replaced(userId, uri, "new")

        coVerify { carry.keepCopyHidden("old", "new", listOf("a1")) }
        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
        coVerify(exactly = 0) { carry.invoke(any(), any(), any(), any(), any()) }
        assertNull(store.entries[uri])
        verify { notifier.notifyChangedCopy(ChangedCopyOutcome.KEPT_AS_COPY) }
    }

    @Test
    fun `an album add that fails on the network leaves both copies for a later try`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(setOf("a1"))
        coEvery { cloud.addPhotosToAlbum(userId, "a1", listOf("new")) } throws java.net.SocketTimeoutException("slow")

        replacer.replaced(userId, uri, "new")

        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
        coVerify(exactly = 0) { carry.keepCopyHidden(any(), any(), any()) }
        assertEquals("old", store.entries[uri]?.oldLinkId)
    }

    @Test
    fun `an old copy already in the trash ends the replace without another trash`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns false

        replacer.replaced(userId, uri, "new")

        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
        assertNull(store.entries[uri])
    }

    @Test
    fun `a trash Drive refuses keeps the entry while the old copy is still live`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(emptySet())
        coEvery { cloud.deleteFiles(userId, listOf("old")) } returns CloudTrashOutcome(emptySet(), setOf("old"))

        replacer.replaced(userId, uri, "new")

        assertEquals("old", store.entries[uri]?.oldLinkId)
        verify(exactly = 0) { notifier.notifyChangedCopy(any()) }
    }

    @Test
    fun `a copy that cannot be kept hidden goes to the trash and the file stays on the old copy`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(emptySet())
        coEvery { carry.hideCopy("old", "new") } throws CopyNotHiddenException("not hidden")
        coEvery { rows.getByUri(uri) } returns row("new", SyncStatus.SYNCED)

        replacer.replaced(userId, uri, "new")

        coVerify { rows.upsert(match { it.cloudFileId == "old" && it.backedUpAtMs == null && it.status == SyncStatus.SYNCED }, userId) }
        coVerify { cloud.deleteFiles(userId, listOf("new")) }
        coVerify(exactly = 0) { cloud.deleteFiles(userId, listOf("old")) }
        verify { notifier.notifyChangedCopy(ChangedCopyOutcome.NOT_UPLOADED) }
    }

    @Test
    fun `an old copy another device file is backed up by stays`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        coEvery { rows.syncedCloudIdsAmong(userId, listOf("old")) } returns setOf("old")

        replacer.replaced(userId, uri, "new")

        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
        assertNull(store.entries[uri])
    }

    @Test
    fun `nothing runs while another replacement holds the old copy`() = runTest {
        pending()
        assertTrue(CloudPhotoReplacement.Claims.tryClaim("old"))

        replacer.replaced(userId, uri, "new")

        coVerify(exactly = 0) { links.isLive(any(), any()) }
        assertEquals("old", store.entries[uri]?.oldLinkId)
    }

    @Test
    fun `a stopped run finishes from the row once its new copy is backed up`() = runTest {
        pending()
        coEvery { links.isLive(userId, "old") } returns true
        albums(emptySet())
        trashOld()

        replacer.retryPending(userId) { row("new", SyncStatus.SYNCED) }

        coVerify(exactly = 1) { cloud.deleteFiles(userId, listOf("old")) }
        assertNull(store.entries[uri])
    }

    private val marks = mockk<eu.akoos.photos.data.offline.ReplaceFollowSource>()
    private val markReading = ChangedCopyReplacer(cloud, rows, store, carry, links, notifier, marks)

    private fun newCopyMarked(mark: String?) {
        coEvery { marks.facts(userId, listOf("new")) } returns mapOf(
            "new" to eu.akoos.photos.data.offline.ReplaceLinkFacts(
                linkId = "new", live = true, trashed = false, createTime = 2L, trashTime = 0L, name = "Trip.jpg",
                captureTime = 1_600_000_000L, mark = mark, sha1 = null, mimeType = "image/jpeg",
            ),
        )
    }

    @Test
    fun `a stopped run whose new copy was paired by name finishes once that copy carries the replaces mark`() = runTest {
        pending()
        newCopyMarked("old")
        coEvery { links.isLive(userId, "old") } returns true
        albums(emptySet())
        trashOld()

        markReading.retryPending(userId) { row("new", SyncStatus.SYNCED, backedUpAtMs = null).copy(linkBasis = LinkBasis.NAME) }

        coVerify(exactly = 1) { carry.invoke(userId, "old", "new", any(), any()) }
        coVerify(exactly = 1) { cloud.deleteFiles(userId, listOf("old")) }
        assertNull(store.entries[uri])
    }

    @Test
    fun `a copy paired by name without the replaces mark leaves the old copy and the entry`() = runTest {
        pending()
        newCopyMarked(null)

        markReading.retryPending(userId) { row("new", SyncStatus.SYNCED, backedUpAtMs = null).copy(linkBasis = LinkBasis.NAME) }

        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
        assertEquals("old", store.entries[uri]?.oldLinkId)
    }

    @Test
    fun `a file changed again while its replace waits keeps the copy that replace was recorded for`() = runTest {
        pending()

        replacer.requeueAfterUpload(userId, row("new", SyncStatus.SYNCED), "changed-again", 20L)

        assertEquals(PendingChangedCopy(uri, "old", "changed-again", setOf("new")), store.entries[uri])
        coVerify { rows.markQueued(uri, QueueSource.MANUAL, any()) }
    }

    private fun stalledUpload(mark: String?) {
        store.entries[uri] = PendingChangedCopy(uri, "old", "edited-sha1", setOf("stalled"))
        coEvery { marks.facts(userId, setOf("stalled")) } returns mapOf(
            "stalled" to eu.akoos.photos.data.offline.ReplaceLinkFacts(
                linkId = "stalled", live = true, trashed = false, createTime = 2L, trashTime = 0L, name = "Trip.jpg",
                captureTime = 1_600_000_000L, mark = mark, sha1 = null, mimeType = "image/jpeg",
            ),
        )
        coEvery { links.isLive(userId, "old") } returns true
        trashOld()
        coEvery { cloud.deleteFiles(userId, listOf("stalled")) } returns CloudTrashOutcome(setOf("stalled"), emptySet())
    }

    @Test
    fun `a stalled upload of the same file goes to the trash after the newer one replaced the original`() = runTest {
        stalledUpload(mark = "old")
        albums(emptySet())

        markReading.replaced(userId, uri, "new")

        coVerifyOrder {
            cloud.deleteFiles(userId, listOf("old"))
            cloud.deleteFiles(userId, listOf("stalled"))
        }
        assertNull(store.entries[uri])
    }

    @Test
    fun `a stalled link without the replaces mark naming the original stays`() = runTest {
        stalledUpload(mark = null)
        albums(emptySet())

        markReading.replaced(userId, uri, "new")

        coVerify(exactly = 0) { cloud.deleteFiles(userId, listOf("stalled")) }
        assertNull(store.entries[uri])
    }

    @Test
    fun `a stalled upload in an album the newer copy is not in stays`() = runTest {
        stalledUpload(mark = "old")
        coEvery { cloud.getVerifiedAlbumIdsByPhoto(userId) } returns mapOf("stalled" to setOf("a9"))

        markReading.replaced(userId, uri, "new")

        coVerify(exactly = 1) { cloud.deleteFiles(userId, listOf("old")) }
        coVerify(exactly = 0) { cloud.deleteFiles(userId, listOf("stalled")) }
    }

    @Test
    fun `a stalled upload Drive would not trash keeps the entry for another try`() = runTest {
        stalledUpload(mark = "old")
        albums(emptySet())
        coEvery { cloud.deleteFiles(userId, listOf("stalled")) } returns CloudTrashOutcome(emptySet(), setOf("stalled"))

        markReading.replaced(userId, uri, "new")

        assertEquals(setOf("stalled"), store.entries[uri]?.stalledLinkIds)
    }

    @Test
    fun `a file still waiting to upload keeps its entry`() = runTest {
        pending()

        replacer.retryPending(userId) { row(null, SyncStatus.LOCAL_ONLY, backedUpAtMs = null, queued = true) }

        assertEquals("old", store.entries[uri]?.oldLinkId)
        coVerify(exactly = 0) { cloud.deleteFiles(any(), any()) }
    }

    @Test
    fun `a file taken off the queue goes back to its Drive copy`() = runTest {
        pending()

        replacer.retryPending(userId) { row(null, SyncStatus.LOCAL_ONLY, backedUpAtMs = null).copy(queueSource = QueueSource.AUTO_FOLDER) }

        coVerify { rows.upsert(match { it.cloudFileId == "old" && it.status == SyncStatus.SYNCED }, userId) }
        assertNull(store.entries[uri])
    }

    @Test
    fun `a Live Photo is refused`() = runTest {
        pending()
        coEvery { links.facts(userId, "old") } returns facts(tags = setOf(3))

        assertEquals(ChangedCopyPlan.Refused, replacer.planFor(userId, uri, "image/jpeg"))
    }

    @Test
    fun `a Drive photo kept with others is refused`() = runTest {
        pending()
        coEvery { links.facts(userId, "old") } returns facts(keepsOthers = true)

        assertEquals(ChangedCopyPlan.Refused, replacer.planFor(userId, uri, "image/jpeg"))
    }

    @Test
    fun `a photo changed into a video is refused`() = runTest {
        pending()
        coEvery { links.facts(userId, "old") } returns facts(mime = "image/jpeg")

        assertEquals(ChangedCopyPlan.Refused, replacer.planFor(userId, uri, "video/mp4"))
    }

    @Test
    fun `an old copy in the trash or gone counts as removed from Drive`() = runTest {
        pending()
        coEvery { links.facts(userId, "old") } returns facts(live = false)
        assertEquals(ChangedCopyPlan.Gone, replacer.planFor(userId, uri, "image/jpeg"))

        coEvery { links.facts(userId, "old") } returns null
        assertEquals(ChangedCopyPlan.Gone, replacer.planFor(userId, uri, "image/jpeg"))
    }

    @Test
    fun `the replace keeps the Drive name and capture time`() = runTest {
        pending()
        coEvery { links.facts(userId, "old") } returns facts()
        coEvery { cloud.cloudPhotosByLinkIds(userId, listOf("old")) } returns listOf(
            CloudPhoto("old", "s", "v", 1_600_000_000L, "Trip.jpg", "image/jpeg", 10L, null, "r"),
        )

        assertEquals(
            ChangedCopyPlan.Replace("old", "Trip.jpg", 1_600_000_000_000L),
            replacer.planFor(userId, uri, "image/jpeg"),
        )
    }

    @Test
    fun `a file with no pending replace has no plan`() = runTest {
        assertNull(replacer.planFor(userId, uri, "image/jpeg"))
    }

    @Test
    fun `a refused file stays on its Drive copy without its backup stamp`() = runTest {
        pending()

        replacer.refused(userId, row(null, SyncStatus.UPLOADING, backedUpAtMs = null))

        coVerify { rows.upsert(match { it.cloudFileId == "old" && it.backedUpAtMs == null && it.status == SyncStatus.SYNCED }, userId) }
        coVerify { rows.clearQueuedForSynced(uri) }
        assertNull(store.entries[uri])
        verify { notifier.notifyChangedCopy(ChangedCopyOutcome.NOT_UPLOADED) }
    }

    @Test
    fun `the upload name keeps the Drive name with the extension of the bytes sent`() {
        assertEquals("Trip.jpg", replacementName("Trip.jpg", "IMG_1.JPG"))
        assertEquals("Trip.jpg", replacementName("Trip.heic", "IMG_1.jpg"))
        assertEquals("Trip.mp4", replacementName("Trip", "clip.mp4"))
        assertEquals("Trip.heic", replacementName("Trip.heic", "noext"))
    }

    @Test
    fun `an unknown Drive type does not refuse`() {
        assertFalse(refusesReplace(facts(mime = "application/octet-stream"), "video/mp4"))
        assertTrue(refusesReplace(facts(mime = "video/mp4", tags = setOf(4)), "video/mp4"))
    }
}
