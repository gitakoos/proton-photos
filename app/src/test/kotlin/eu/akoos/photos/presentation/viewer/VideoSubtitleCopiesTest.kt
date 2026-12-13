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

package eu.akoos.photos.presentation.viewer

import android.content.Context
import android.net.Uri
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** The subtitle copies a video player writes are gone once it closes, and an earlier process's leftovers go at start. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoSubtitleCopiesTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val copies = File(context.cacheDir, "video-subtitles")
    private val picked = File(context.cacheDir, "subtitle_source").apply { mkdirs() }.resolve("film.srt")

    @After
    fun cleanUp() {
        copies.deleteRecursively()
        picked.parentFile?.deleteRecursively()
    }

    private fun tracks(): VideoTracksState {
        val video = Uri.fromFile(File(context.cacheDir, "film.mp4"))
        return VideoTracksState(context, mockk<ExoPlayer>(relaxed = true), video, video)
    }

    @Test
    fun `a subtitle picked while the player closes leaves no copy`() = runBlocking {
        picked.writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n")
        val state = tracks()

        state.release()
        state.loadPicked(Uri.fromFile(picked))

        assertEquals(emptyList<String>(), copies.list().orEmpty().toList())
    }

    @Test
    fun `closing the player deletes the subtitle it read`() = runBlocking {
        picked.writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n")
        val state = tracks()
        state.loadPicked(Uri.fromFile(picked))
        assertEquals(1, copies.list().orEmpty().size)

        state.release()

        assertEquals(emptyList<String>(), copies.list().orEmpty().toList())
    }

    @Test
    fun `a subtitle read for a cancelled caller is deleted when the player closes`() = runBlocking {
        picked.writeText("1\n00:00:01,000 --> 00:00:02,000\nHello\n")
        val state = tracks()
        val reading = launch(Dispatchers.Default) { state.loadPicked(Uri.fromFile(picked)) }

        reading.cancel()
        reading.join()
        state.release()

        assertEquals(emptyList<String>(), copies.list().orEmpty().toList())
    }

    @Test
    fun `the start sweep deletes only copies older than this process`() {
        copies.mkdirs()
        File(copies, "pfp-sub-1.srt").apply { writeText("old") }.setLastModified(1_000L)
        File(copies, "pfp-sub-2.srt").apply { writeText("new") }.setLastModified(5_000L)

        sweepVideoSubtitleCopies(context, before = 2_000L)

        assertEquals(listOf("pfp-sub-2.srt"), copies.list().orEmpty().toList())
    }
}
