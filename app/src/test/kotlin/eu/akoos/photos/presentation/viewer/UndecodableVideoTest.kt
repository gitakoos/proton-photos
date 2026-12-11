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

import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** When the viewer gives up on a video because no decoder on the phone reads its picture. */
class UndecodableVideoTest {

    private fun group(mime: String, support: Int) = Tracks.Group(
        TrackGroup(Format.Builder().setSampleMimeType(mime).build()),
        false,
        intArrayOf(support),
        booleanArrayOf(false),
    )

    private fun tracks(vararg groups: Tracks.Group) = Tracks(groups.toList())

    @Test
    fun `a video track no decoder supports makes the video unplayable`() {
        assertTrue(hasUndecodableVideo(tracks(group(MimeTypes.VIDEO_VP9, C.FORMAT_UNSUPPORTED_SUBTYPE))))
    }

    @Test
    fun `a playable sound track does not save an unplayable picture`() {
        val tracks = tracks(
            group(MimeTypes.VIDEO_H265, C.FORMAT_UNSUPPORTED_TYPE),
            group(MimeTypes.AUDIO_AAC, C.FORMAT_HANDLED),
        )

        assertTrue(hasUndecodableVideo(tracks))
    }

    @Test
    fun `a supported video track plays`() {
        assertFalse(hasUndecodableVideo(tracks(group(MimeTypes.VIDEO_H264, C.FORMAT_HANDLED))))
    }

    @Test
    fun `a video track beyond the decoder's stated limits is still tried`() {
        assertFalse(hasUndecodableVideo(tracks(group(MimeTypes.VIDEO_H265, C.FORMAT_EXCEEDS_CAPABILITIES)), profileReadable = { true }))
    }

    @Test
    fun `a video track whose profile no decoder lists is unplayable`() {
        assertTrue(hasUndecodableVideo(tracks(group(MimeTypes.VIDEO_H264, C.FORMAT_EXCEEDS_CAPABILITIES)), profileReadable = { false }))
    }

    @Test
    fun `a fully supported track is never held to the profile check`() {
        assertFalse(hasUndecodableVideo(tracks(group(MimeTypes.VIDEO_H264, C.FORMAT_HANDLED)), profileReadable = { false }))
    }

    @Test
    fun `the profile check reads the track's own format`() {
        val seen = mutableListOf<String?>()
        val track = Tracks.Group(
            TrackGroup(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).setCodecs("avc1.F4001E").build()),
            false,
            intArrayOf(C.FORMAT_EXCEEDS_CAPABILITIES),
            booleanArrayOf(false),
        )

        hasUndecodableVideo(tracks(track), profileReadable = { seen += it.codecs; true })

        assertEquals(listOf<String?>("avc1.F4001E"), seen)
    }

    @Test
    fun `one supported video track among several is enough`() {
        val tracks = tracks(
            group(MimeTypes.VIDEO_AV1, C.FORMAT_UNSUPPORTED_SUBTYPE),
            group(MimeTypes.VIDEO_H264, C.FORMAT_HANDLED),
        )

        assertFalse(hasUndecodableVideo(tracks))
    }

    @Test
    fun `a playable video offers its controls`() {
        assertTrue(offersVideoControls(isVideo = true, unplayable = false))
    }

    @Test
    fun `a video showing that it cannot play offers no controls`() {
        assertFalse(offersVideoControls(isVideo = true, unplayable = true))
    }

    @Test
    fun `a photo offers no video controls`() {
        assertFalse(offersVideoControls(isVideo = false, unplayable = false))
    }

    @Test
    fun `a file with no video track is not judged here`() {
        assertFalse(hasUndecodableVideo(tracks(group(MimeTypes.AUDIO_AAC, C.FORMAT_UNSUPPORTED_SUBTYPE))))
        assertFalse(hasUndecodableVideo(Tracks.EMPTY))
    }
}
