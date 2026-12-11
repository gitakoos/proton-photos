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

import androidx.compose.ui.unit.IntSize
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The viewer's sound and subtitle choices: what the player's tracks become, which are picked first, and the files beside a video. */
class VideoTracksTest {

    private fun format(
        mime: String,
        language: String? = null,
        label: String? = null,
        channels: Int = Format.NO_VALUE,
        flags: Int = 0,
        id: String? = null,
        codecs: String? = null,
    ) = Format.Builder()
        .setSampleMimeType(mime)
        .setLanguage(language)
        .setLabel(label)
        .setChannelCount(channels)
        .setSelectionFlags(flags)
        .setId(id)
        .setCodecs(codecs)
        .build()

    private fun group(format: Format, support: Int = C.FORMAT_HANDLED, selected: Boolean = false) =
        Tracks.Group(TrackGroup(format), false, intArrayOf(support), booleanArrayOf(selected))

    private fun tracks(vararg groups: Tracks.Group) = Tracks(groups.toList())

    private fun file(key: String, name: String, language: String = "", forced: Boolean = false, picked: Boolean = false) =
        SubtitleFile(key, name, picked, language, forced, MimeTypes.APPLICATION_SUBRIP, "/cache/$key.srt")

    private fun audio(key: String, language: String = "", isDefault: Boolean = false, playable: Boolean = true) =
        AudioTrack(key, 0, 0, 0, language, "", MimeTypes.AUDIO_AAC, 2, isDefault, playable, selected = false)

    private fun subtitle(
        key: String,
        language: String = "",
        forced: Boolean = false,
        picture: Boolean = false,
        playable: Boolean = true,
        file: SubtitleFile? = null,
    ) = SubtitleTrack(key, 0, 0, 0, language, "", forced, picture, playable, selected = false, file = file)

    // ---- Mapping the player's tracks ----

    @Test
    fun `sound tracks keep their file order, language, channels and default flag`() {
        val list = trackListOf(
            tracks(
                group(format(MimeTypes.VIDEO_H264)),
                group(format(MimeTypes.AUDIO_AAC, language = "en", channels = 2, flags = C.SELECTION_FLAG_DEFAULT), selected = true),
                group(format(MimeTypes.AUDIO_AC3, language = "hu", channels = 6)),
            ),
            emptyList(),
        )

        assertEquals(listOf("a0", "a1"), list.audio.map { it.key })
        assertEquals(listOf("en", "hu"), list.audio.map { it.language })
        assertEquals(listOf(2, 6), list.audio.map { it.channels })
        assertEquals(listOf(true, false), list.audio.map { it.isDefault })
        assertEquals("a0", list.selectedAudio?.key)
    }

    @Test
    fun `a sound track no decoder here reads is listed as not playable`() {
        val list = trackListOf(tracks(group(format(MimeTypes.AUDIO_DTS), support = C.FORMAT_UNSUPPORTED_SUBTYPE)), emptyList())

        assertFalse(list.audio.single().playable)
    }

    @Test
    fun `a forced subtitle inside the video is marked forced and keeps its label`() {
        val list = trackListOf(
            tracks(group(format(MimeTypes.APPLICATION_SUBRIP, language = "hu", label = "Signs", flags = C.SELECTION_FLAG_FORCED))),
            emptyList(),
        )

        val track = list.subtitles.single()
        assertEquals("s0", track.key)
        assertTrue(track.forced)
        assertEquals("Signs", track.title)
        assertNull(track.file)
    }

    @Test
    fun `a picture subtitle read into cues is still known as a picture`() {
        val list = trackListOf(
            tracks(group(format(MimeTypes.APPLICATION_MEDIA3_CUES, codecs = MimeTypes.APPLICATION_PGS))),
            emptyList(),
        )

        assertTrue(list.subtitles.single().picture)
    }

    @Test
    fun `a subtitle from a file is told apart by its key and takes the file's name and language`() {
        val beside = file("pfp-sub-1", "Movie.hu.srt", language = "hu")
        val list = trackListOf(
            tracks(
                group(format(MimeTypes.APPLICATION_SUBRIP, language = "en", id = "1")),
                group(format(MimeTypes.APPLICATION_SUBRIP, id = "pfp-sub-1")),
            ),
            listOf(beside),
        )

        assertEquals(listOf("s0", "file:pfp-sub-1"), list.subtitles.map { it.key })
        assertEquals("Movie.hu.srt", list.subtitles[1].title)
        assertEquals("hu", list.subtitles[1].language)
        assertEquals(beside, list.subtitles[1].file)
    }

    @Test
    fun `no tracks make an empty list`() {
        assertTrue(trackListOf(Tracks.EMPTY, emptyList()).isEmpty)
    }

    // ---- The tracks button ----

    @Test
    fun `a short clip with one sound track gets no tracks button`() {
        val list = VideoTrackList(listOf(audio("a0")), emptyList())

        assertFalse(showsTracksButton(list, durationMs = 59_999L))
    }

    @Test
    fun `a video of a minute or more gets the tracks button`() {
        assertTrue(showsTracksButton(VideoTrackList(listOf(audio("a0")), emptyList()), durationMs = 60_000L))
    }

    @Test
    fun `a second sound track gets the tracks button`() {
        assertTrue(showsTracksButton(VideoTrackList(listOf(audio("a0"), audio("a1")), emptyList()), durationMs = 5_000L))
    }

    @Test
    fun `any subtitle gets the tracks button`() {
        assertTrue(showsTracksButton(VideoTrackList(listOf(audio("a0")), listOf(subtitle("s0"))), durationMs = 5_000L))
    }

    @Test
    fun `an unknown length is not a minute`() {
        assertFalse(showsTracksButton(VideoTrackList.EMPTY, durationMs = C.TIME_UNSET))
    }

    // ---- What is picked first ----

    @Test
    fun `subtitles start off when nothing is forced or remembered`() {
        val list = VideoTrackList(listOf(audio("a0", "en")), listOf(subtitle("s0", "en")))

        assertEquals(TrackChoice("a0", null), firstChoice(list, VideoTrackPrefs()))
    }

    @Test
    fun `the remembered sound language wins over the default track`() {
        val list = VideoTrackList(listOf(audio("a0", "en", isDefault = true), audio("a1", "hu")), emptyList())

        assertEquals("a1", firstChoice(list, VideoTrackPrefs(audioLang = "hu")).audioKey)
    }

    @Test
    fun `the default sound track is picked when no language is remembered`() {
        val list = VideoTrackList(listOf(audio("a0", "en"), audio("a1", "hu", isDefault = true)), emptyList())

        assertEquals("a1", firstChoice(list, VideoTrackPrefs()).audioKey)
    }

    @Test
    fun `a default sound track that cannot play gives way to one that can`() {
        val list = VideoTrackList(listOf(audio("a0", "de", isDefault = true, playable = false), audio("a1", "en")), emptyList())

        assertEquals("a1", firstChoice(list, VideoTrackPrefs()).audioKey)
    }

    @Test
    fun `a forced subtitle in the language heard is shown`() {
        val list = VideoTrackList(listOf(audio("a0", "en")), listOf(subtitle("s0", "en"), subtitle("s1", "en", forced = true)))

        assertEquals("s1", firstChoice(list, VideoTrackPrefs()).subtitleKey)
    }

    @Test
    fun `a forced subtitle in another language than the sound stays off`() {
        val list = VideoTrackList(listOf(audio("a0", "en")), listOf(subtitle("s0", "hu", forced = true)))

        assertNull(firstChoice(list, VideoTrackPrefs()).subtitleKey)
    }

    @Test
    fun `remembered subtitles pick the text track in that language over a picture one`() {
        val list = VideoTrackList(
            listOf(audio("a0", "en")),
            listOf(subtitle("s0", "hu", picture = true), subtitle("s1", "hu")),
        )

        assertEquals("s1", firstChoice(list, VideoTrackPrefs(subtitlesOn = true, subtitleLang = "hu")).subtitleKey)
    }

    @Test
    fun `remembered subtitles fall back to a file beside the video in that language`() {
        val beside = file("k1", "Movie.hu.srt", language = "hu")
        val list = VideoTrackList(listOf(audio("a0", "en")), listOf(subtitle("s0", "en"), subtitle("file:k1", "hu", file = beside)))

        assertEquals("file:k1", firstChoice(list, VideoTrackPrefs(subtitlesOn = true, subtitleLang = "hu")).subtitleKey)
    }

    @Test
    fun `remembered subtitles switched off stay off`() {
        val list = VideoTrackList(listOf(audio("a0", "en")), listOf(subtitle("s0", "hu")))

        assertNull(firstChoice(list, VideoTrackPrefs(subtitlesOn = false, subtitleLang = "hu")).subtitleKey)
    }

    // ---- What is remembered ----

    @Test
    fun `picking a sound track remembers its language`() {
        assertEquals("hu", prefsAfterAudio(VideoTrackPrefs(audioLang = "en"), audio("a1", "hu")).audioLang)
    }

    @Test
    fun `picking a sound track with no language keeps the remembered one`() {
        assertEquals("en", prefsAfterAudio(VideoTrackPrefs(audioLang = "en"), audio("a1", "")).audioLang)
    }

    @Test
    fun `picking a subtitle turns subtitles on in its language`() {
        assertEquals(
            VideoTrackPrefs(subtitlesOn = true, subtitleLang = "hu"),
            prefsAfterSubtitle(VideoTrackPrefs(), subtitle("s0", "hu")),
        )
    }

    @Test
    fun `switching subtitles off remembers off and keeps the language`() {
        assertEquals(
            VideoTrackPrefs(subtitlesOn = false, subtitleLang = "hu"),
            prefsAfterSubtitle(VideoTrackPrefs(subtitlesOn = true, subtitleLang = "hu"), null),
        )
    }

    @Test
    fun `picking a forced subtitle changes nothing remembered`() {
        val prefs = VideoTrackPrefs(subtitlesOn = false, subtitleLang = "en")

        assertEquals(prefs, prefsAfterSubtitle(prefs, subtitle("s0", "hu", forced = true)))
    }

    // ---- Names ----

    private val numbered = { n: Int -> "Track $n" }

    @Test
    fun `a track name puts the language before the track's own title`() {
        assertEquals("Magyar · Full", trackName("Full", "hu", 0, numbered))
    }

    @Test
    fun `two tracks with the same title tell apart by language`() {
        assertEquals("English · Full", trackName("Full", "en", 1, numbered))
    }

    @Test
    fun `a title that only repeats the language shows the language alone`() {
        assertEquals("Magyar", trackName("Magyar", "hu", 0, numbered))
        assertEquals("Magyar", trackName("hu", "hu", 0, numbered))
    }

    @Test
    fun `a track with no language is named by its title`() {
        assertEquals("Commentary", trackName("Commentary", "", 0, numbered))
    }

    @Test
    fun `a track with no title is named by its language`() {
        assertEquals("Magyar", trackName("", "hu", 0, numbered))
    }

    @Test
    fun `a track with neither title nor language is numbered`() {
        assertEquals("Track 3", trackName("", "", 2, numbered))
    }

    @Test
    fun `language codes are made plain two-letter codes`() {
        assertEquals("de", normLang("ger"))
        assertEquals("hu", normLang("hu-HU"))
        assertEquals("", normLang("und"))
        assertEquals("", normLang(null))
    }

    @Test
    fun `audio codecs and surround layouts get their usual names`() {
        assertEquals("AC-3", audioCodecName(MimeTypes.AUDIO_AC3))
        assertEquals("AAC", audioCodecName(MimeTypes.AUDIO_AAC))
        assertEquals("5.1", surroundLayout(6))
        assertNull(surroundLayout(2))
    }

    // ---- Files beside the video ----

    @Test
    fun `subtitle files named like the video are found, case aside`() {
        val names = listOf("Movie.mkv", "movie.HU.srt", "Movie.en.forced.ass", "Movie.vtt", "Other.srt", "Movie.txt", "Movies.srt")

        assertEquals(listOf("Movie.en.forced.ass", "Movie.vtt", "movie.HU.srt"), subtitleNamesBeside("Movie.mkv", names))
    }

    @Test
    fun `a file name gives its language and whether it is forced`() {
        assertEquals("hu" to false, fileLanguage("Movie.mkv", "Movie.hu.srt"))
        assertEquals("en" to true, fileLanguage("Movie.mkv", "Movie.en.forced.ass"))
        assertEquals("" to false, fileLanguage("Movie.mkv", "Movie.srt"))
    }

    @Test
    fun `only subtitle types the player reads count as subtitle files`() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, subtitleMimeType("a.SRT"))
        assertEquals(MimeTypes.TEXT_VTT, subtitleMimeType("a.vtt"))
        assertEquals(MimeTypes.TEXT_SSA, subtitleMimeType("a.ass"))
        assertNull(subtitleMimeType("a.sub"))
    }

    // ---- Reading subtitle text ----

    @Test
    fun `utf-8 text is read as is, without its byte order mark`() {
        val bytes = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "Ő".toByteArray(Charsets.UTF_8)

        assertEquals("Ő", decodeSubtitle(bytes, "en"))
    }

    @Test
    fun `utf-16 text is read by its byte order mark`() {
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + "ő".toByteArray(Charsets.UTF_16LE)

        assertEquals("ő", decodeSubtitle(bytes, "en"))
    }

    @Test
    fun `an old Hungarian file is read in the Central European code page`() {
        val bytes = "őű".toByteArray(charset("windows-1250"))

        assertEquals("őű", decodeSubtitle(bytes, "hu"))
    }

    @Test
    fun `an old file in another language is read in the Western code page`() {
        val bytes = "é".toByteArray(charset("windows-1252"))

        assertEquals("é", decodeSubtitle(bytes, "fr"))
    }

    // ---- Where subtitles are drawn ----

    @Test
    fun `the subtitle layer fits the video frame inside the page`() {
        assertEquals(IntSize(1080, 607), fittedFrame(IntSize(1920, 1080), IntSize(1080, 2000)))
    }

    @Test
    fun `the subtitle layer fills the page while the frame is unknown`() {
        assertEquals(IntSize(1080, 2000), fittedFrame(IntSize.Zero, IntSize(1080, 2000)))
    }
}
