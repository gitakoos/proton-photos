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

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.ml.VideoPreviewStore
import io.mockk.mockk
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** A video Drive holds no thumbnail of shows the preview this device kept; other rows are left to Drive. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoPreviewThumbnailTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val account = "acct"
    private val preview = byteArrayOf(-1, -40, -1, 1, 2, 3)
    private lateinit var cacheDir: File
    private lateinit var previews: VideoPreviewStore

    private val plainWrite: (File, ByteArray) -> Unit = { file, bytes -> file.writeBytes(bytes) }

    private fun video(revision: String = "rev1", serverThumbnailUrl: String? = null, mimeType: String = "video/mp4") =
        PhotoListingEntity(
            linkId = "v1", shareId = "s", volumeId = "vol", userId = account, captureTime = 1L,
            displayName = "clip.mp4", mimeType = mimeType, sizeBytes = 1L, revisionId = revision,
            serverThumbnailUrl = serverThumbnailUrl,
        )

    private fun thumbFile() = File(cacheDir, "thumb_v1.jpg")

    @Before
    fun setUp() {
        cacheDir = temp.newFolder("thumbnails")
        previews = VideoPreviewStore(File(temp.root, "video_previews"), plainWrite, { it.readBytes() })
    }

    @Test
    fun `a video Drive holds no thumbnail of shows the preview kept on this device`() {
        previews.put(account, "v1", "rev1", preview)

        val url = videoPreviewThumbnailUrl(cacheDir, previews, account, video(), plainWrite)

        assertEquals("file://${thumbFile().absolutePath}", url)
        assertArrayEquals(preview, thumbFile().readBytes())
    }

    @Test
    fun `a preview already in the thumbnail cache is shown as it is`() {
        previews.put(account, "v1", "rev1", preview)
        thumbFile().writeBytes(byteArrayOf(9))

        val url = videoPreviewThumbnailUrl(cacheDir, previews, account, video()) { _, _ -> error("not written again") }

        assertEquals("file://${thumbFile().absolutePath}", url)
        assertArrayEquals(byteArrayOf(9), thumbFile().readBytes())
    }

    @Test
    fun `a video with no preview kept shows nothing`() {
        assertNull(videoPreviewThumbnailUrl(cacheDir, previews, account, video(), plainWrite))
        assertFalse(thumbFile().exists())
    }

    @Test
    fun `a preview of an older revision is not shown for the new one`() {
        previews.put(account, "v1", "rev1", preview)

        assertNull(videoPreviewThumbnailUrl(cacheDir, previews, account, video(revision = "rev2"), plainWrite))
    }

    @Test
    fun `another account's preview is not shown`() {
        previews.put("other", "v1", "rev1", preview)

        assertNull(videoPreviewThumbnailUrl(cacheDir, previews, account, video(), plainWrite))
    }

    @Test
    fun `a video Drive holds a thumbnail of is left to Drive`() {
        previews.put(account, "v1", "rev1", preview)

        assertNull(videoPreviewThumbnailUrl(cacheDir, previews, account, video(serverThumbnailUrl = "https://cdn/t"), plainWrite))
    }

    @Test
    fun `a photo is never given a video preview`() {
        previews.put(account, "v1", "rev1", preview)

        assertNull(videoPreviewThumbnailUrl(cacheDir, previews, account, video(mimeType = "image/jpeg"), plainWrite))
    }

    @Test
    fun `a thumbnail that cannot be written shows nothing`() {
        previews.put(account, "v1", "rev1", preview)

        val url = videoPreviewThumbnailUrl(cacheDir, previews, account, video()) { _, _ -> throw java.io.IOException("full") }

        assertNull(url)
    }

    @Test
    fun `a sign-out drops every kept video preview`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        val dir = VideoPreviewStore.dirOf(context)
        VideoPreviewStore(dir, plainWrite, { it.readBytes() }).put(account, "v1", "rev1", preview)

        PhotoDownloadService(
            apiProvider = mockk(relaxed = true),
            cryptoHelper = mockk(relaxed = true),
            cryptoServiceClient = mockk(relaxed = true),
            shareService = mockk(relaxed = true),
            linkDetailHelpers = mockk(relaxed = true),
            cdnBlockFetcher = mockk(relaxed = true),
            albumCryptoChain = mockk(relaxed = true),
            sharedAlbumKeyStore = mockk(relaxed = true),
            photoListingDao = mockk(relaxed = true),
            sdkRouting = mockk(relaxed = true),
            sdkPhotoDownloadOps = mockk(relaxed = true),
            photoLocationDao = mockk(relaxed = true),
            photoLocationResolver = mockk(relaxed = true),
            context = context,
        ).clearDecryptedCaches()

        assertFalse(dir.exists())
    }
}
