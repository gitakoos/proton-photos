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

package eu.akoos.photos.presentation.common

import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What a hidden photo is offered, the one rule the viewer and the Hidden page's selection share. */
class HiddenPhotoActionsTest {

    private fun cloud(linkId: String) = CloudPhoto(
        linkId = linkId,
        shareId = "share1",
        volumeId = "vol1",
        captureTime = 1L,
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        thumbnailUrl = null,
        revisionId = "rev1",
    )

    private val device = LocalMediaItem(
        uri = "content://media/external/images/media/42",
        dateTaken = 1_000L,
        displayName = "photo.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        bucketName = "Camera",
    )

    // ── the rule ────────────────────────────────────────────────────────────────────────────────

    @Test
    fun `a photo that is not hidden is offered everything`() {
        assertTrue(HiddenPhotoActions.offered(PhotoAction.PUBLIC_LINK, HiddenKind.NONE))
    }

    @Test
    fun `a hidden photo is not added to an album`() {
        assertFalse(HiddenPhotoActions.offered(PhotoAction.ADD_TO_ALBUM, HiddenKind.CLOUD))
    }

    @Test
    fun `a hidden photo is not shared with people or by link`() {
        assertEquals(
            listOf(false, false),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.SHARE_WITH_PEOPLE, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.PUBLIC_LINK, HiddenKind.CLOUD),
            ),
        )
    }

    @Test
    fun `a hidden photo may still be sent to another app`() {
        assertTrue(HiddenPhotoActions.offered(PhotoAction.SEND_TO_APP, HiddenKind.CLOUD))
    }

    @Test
    fun `a hidden Drive photo is not edited, its copy would land on the timeline`() {
        assertFalse(HiddenPhotoActions.offered(PhotoAction.EDIT, HiddenKind.CLOUD))
    }

    @Test
    fun `a vaulted photo is edited, its copy stays in the vault`() {
        assertTrue(HiddenPhotoActions.offered(PhotoAction.EDIT, HiddenKind.VAULT))
    }

    @Test
    fun `a vaulted video is not edited, the video editor saves to the gallery`() {
        assertFalse(HiddenPhotoActions.offered(PhotoAction.EDIT, HiddenKind.VAULT, isVideo = true))
    }

    @Test
    fun `no hidden photo is made into a GIF`() {
        assertEquals(
            listOf(false, false),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.MAKE_GIF, HiddenKind.CLOUD, isVideo = true),
                HiddenPhotoActions.offered(PhotoAction.MAKE_GIF, HiddenKind.VAULT, isVideo = true),
            ),
        )
    }

    @Test
    fun `a hidden photo gets no labels or faces and is not compressed or backed up`() {
        assertEquals(
            listOf(false, false, false, false),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.LABELS, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.FACES, HiddenKind.VAULT),
                HiddenPhotoActions.offered(PhotoAction.COMPRESS, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.BACK_UP, HiddenKind.VAULT),
            ),
        )
    }

    @Test
    fun `a hidden photo keeps favourite and the date and place editor, which keep it hidden`() {
        assertEquals(
            listOf(true, true, true, true),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.FAVORITE, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.FAVORITE, HiddenKind.VAULT),
                HiddenPhotoActions.offered(PhotoAction.EDIT_METADATA, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.EDIT_METADATA, HiddenKind.VAULT),
            ),
        )
    }

    @Test
    fun `a hidden Drive photo keeps rename, offline, save to device and delete, which leave it hidden`() {
        assertEquals(
            listOf(true, true, true, true),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.RENAME, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.OFFLINE, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.SAVE_TO_DEVICE, HiddenKind.CLOUD),
                HiddenPhotoActions.offered(PhotoAction.DELETE, HiddenKind.CLOUD),
            ),
        )
    }

    @Test
    fun `a vaulted photo keeps rename, strip and delete, which the vault carries out`() {
        assertEquals(
            listOf(true, true, true),
            listOf(
                HiddenPhotoActions.offered(PhotoAction.RENAME, HiddenKind.VAULT),
                HiddenPhotoActions.offered(PhotoAction.STRIP_METADATA, HiddenKind.VAULT),
                HiddenPhotoActions.offered(PhotoAction.DELETE, HiddenKind.VAULT),
            ),
        )
    }

    // ── how a photo is hidden ───────────────────────────────────────────────────────────────────

    @Test
    fun `a vaulted photo is the vault kind`() {
        assertEquals(
            HiddenKind.VAULT,
            HiddenPhotoActions.kindOf(GalleryItem.LocalOnly(device), vaulted = true, hiddenLinkIds = emptySet(), inHiddenArea = true),
        )
    }

    @Test
    fun `a Drive photo hidden by its link is the cloud kind wherever it is opened`() {
        assertEquals(
            HiddenKind.CLOUD,
            HiddenPhotoActions.kindOf(GalleryItem.CloudOnly(cloud("l1")), vaulted = false, hiddenLinkIds = setOf("l1"), inHiddenArea = false),
        )
    }

    @Test
    fun `a Drive photo opened from Hidden or a hidden album is the cloud kind before the hidden set is read`() {
        assertEquals(
            HiddenKind.CLOUD,
            HiddenPhotoActions.kindOf(GalleryItem.CloudOnly(cloud("l1")), vaulted = false, hiddenLinkIds = emptySet(), inHiddenArea = true),
        )
    }

    @Test
    fun `a backed-up photo hidden by its link is the cloud kind`() {
        assertEquals(
            HiddenKind.CLOUD,
            HiddenPhotoActions.kindOf(GalleryItem.Synced(cloud("l2"), device), vaulted = false, hiddenLinkIds = setOf("l2"), inHiddenArea = false),
        )
    }

    @Test
    fun `a Drive photo nobody hid is not hidden`() {
        assertEquals(
            HiddenKind.NONE,
            HiddenPhotoActions.kindOf(GalleryItem.CloudOnly(cloud("l1")), vaulted = false, hiddenLinkIds = setOf("other"), inHiddenArea = false),
        )
    }

    @Test
    fun `a device photo outside the vault is never hidden, even under Hidden`() {
        assertEquals(
            HiddenKind.NONE,
            HiddenPhotoActions.kindOf(GalleryItem.LocalOnly(device), vaulted = false, hiddenLinkIds = emptySet(), inHiddenArea = true),
        )
    }

    @Test
    fun `no photo is not hidden`() {
        assertEquals(
            HiddenKind.NONE,
            HiddenPhotoActions.kindOf(null, vaulted = false, hiddenLinkIds = emptySet(), inHiddenArea = true),
        )
    }

    @Test
    fun `a hidden backed-up photo is copied on Drive, never into the camera folder`() {
        assertTrue(HiddenPhotoActions.copiesOnDrive(GalleryItem.Synced(cloud("l1"), device), driveHidden = true))
    }

    @Test
    fun `a backed-up photo nobody hid is copied on the phone`() {
        assertFalse(HiddenPhotoActions.copiesOnDrive(GalleryItem.Synced(cloud("l1"), device), driveHidden = false))
    }

    @Test
    fun `a Drive-only photo is copied on Drive`() {
        assertTrue(HiddenPhotoActions.copiesOnDrive(GalleryItem.CloudOnly(cloud("l1")), driveHidden = false))
    }

    @Test
    fun `a device photo is copied on the phone`() {
        assertFalse(HiddenPhotoActions.copiesOnDrive(GalleryItem.LocalOnly(device), driveHidden = true))
    }
}
