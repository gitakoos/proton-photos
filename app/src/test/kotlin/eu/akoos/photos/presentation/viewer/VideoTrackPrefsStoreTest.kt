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
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The sound and subtitle choices this phone remembers between videos. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class VideoTrackPrefsStoreTest {

    private val prefs = VideoTrackPrefsStore.of(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun `nothing remembered yet means subtitles off at medium size`() {
        assertEquals(VideoTrackPrefs(), VideoTrackPrefsStore.read(prefs))
    }

    @Test
    fun `what is written is read back`() {
        val written = VideoTrackPrefs(audioLang = "hu", subtitlesOn = true, subtitleLang = "en", size = SubtitleSize.LARGE)

        VideoTrackPrefsStore.write(prefs, written)

        assertEquals(written, VideoTrackPrefsStore.read(prefs))
    }

    @Test
    fun `an unknown stored size reads as medium`() {
        prefs.edit().putString("size", "HUGE").commit()

        assertEquals(SubtitleSize.MEDIUM, VideoTrackPrefsStore.read(prefs).size)
    }
}
