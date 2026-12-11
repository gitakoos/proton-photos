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

@file:androidx.annotation.OptIn(markerClass = [androidx.media3.common.util.UnstableApi::class])

package eu.akoos.photos.presentation.viewer

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Tracks
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Locale

internal enum class SubtitleSize { SMALL, MEDIUM, LARGE }

/** What the viewer remembers on this phone between videos; never synced. */
internal data class VideoTrackPrefs(
    val audioLang: String = "",
    val subtitlesOn: Boolean = false,
    val subtitleLang: String = "",
    val size: SubtitleSize = SubtitleSize.MEDIUM,
)

/** A subtitle file found beside the video or picked, as the UTF-8 copy at [path] the player reads. */
internal data class SubtitleFile(
    val key: String,
    val name: String,
    val picked: Boolean,
    val language: String,
    val forced: Boolean,
    val mimeType: String,
    val path: String,
)

/** A sound track; [group] and [index] place it in the player's current tracks, [key] stays the same across reloads. */
internal data class AudioTrack(
    val key: String,
    val ordinal: Int,
    val group: Int,
    val index: Int,
    val language: String,
    val title: String,
    val mimeType: String,
    val channels: Int,
    val isDefault: Boolean,
    val playable: Boolean,
    val selected: Boolean,
)

/** A subtitle track inside the video, or one read from [file]. */
internal data class SubtitleTrack(
    val key: String,
    val ordinal: Int,
    val group: Int,
    val index: Int,
    val language: String,
    val title: String,
    val forced: Boolean,
    val picture: Boolean,
    val playable: Boolean,
    val selected: Boolean,
    val file: SubtitleFile?,
)

internal data class VideoTrackList(val audio: List<AudioTrack>, val subtitles: List<SubtitleTrack>) {
    val isEmpty: Boolean get() = audio.isEmpty() && subtitles.isEmpty()
    val selectedAudio: AudioTrack? get() = audio.firstOrNull { it.selected }
    val selectedSubtitle: SubtitleTrack? get() = subtitles.firstOrNull { it.selected }

    companion object {
        val EMPTY = VideoTrackList(emptyList(), emptyList())
    }
}

/** A null [subtitleKey] means subtitles off. */
internal data class TrackChoice(val audioKey: String?, val subtitleKey: String?)

private val PICTURE_SUBTITLES = setOf(MimeTypes.APPLICATION_PGS, MimeTypes.APPLICATION_VOBSUB, MimeTypes.APPLICATION_DVBSUBS)

/** The format a track was before Media3 turned its text into cues while reading the file. */
private fun originalMime(format: Format): String =
    (if (format.sampleMimeType == MimeTypes.APPLICATION_MEDIA3_CUES) format.codecs else format.sampleMimeType).orEmpty()

/** The sound and subtitle tracks the player found, in file order, with the files in [files] told apart by their key. */
internal fun trackListOf(tracks: Tracks, files: List<SubtitleFile>): VideoTrackList {
    val audio = mutableListOf<AudioTrack>()
    val subtitles = mutableListOf<SubtitleTrack>()
    var embedded = 0
    tracks.groups.forEachIndexed { g, group ->
        for (i in 0 until group.length) {
            val format = group.getTrackFormat(i)
            val playable = group.isTrackSupported(i, /* allowExceedsCapabilities= */ true)
            when (group.type) {
                C.TRACK_TYPE_AUDIO -> audio += AudioTrack(
                    key = "a${audio.size}",
                    ordinal = audio.size,
                    group = g,
                    index = i,
                    language = normLang(format.language),
                    title = format.label?.trim().orEmpty(),
                    mimeType = originalMime(format),
                    channels = format.channelCount,
                    isDefault = format.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0,
                    playable = playable,
                    selected = group.isTrackSelected(i),
                )
                C.TRACK_TYPE_TEXT -> {
                    val file = files.firstOrNull { f -> format.id == f.key || format.id?.endsWith(":${f.key}") == true }
                    subtitles += SubtitleTrack(
                        key = file?.let { "file:${it.key}" } ?: "s${embedded++}",
                        ordinal = subtitles.size,
                        group = g,
                        index = i,
                        language = file?.language ?: normLang(format.language),
                        title = if (file != null) file.name else format.label?.trim().orEmpty(),
                        forced = file?.forced ?: (format.selectionFlags and C.SELECTION_FLAG_FORCED != 0),
                        picture = originalMime(format) in PICTURE_SUBTITLES,
                        playable = playable,
                        selected = group.isTrackSelected(i),
                        file = file,
                    )
                }
            }
        }
    }
    return VideoTrackList(audio, subtitles)
}

/** Whether the video gets the tracks button: more than one sound track, any subtitle, or a minute or more. */
internal fun showsTracksButton(list: VideoTrackList, durationMs: Long): Boolean =
    list.audio.size > 1 || list.subtitles.isNotEmpty() || durationMs >= 60_000L

/** The sound in the language last picked (else default, else first) that plays here, and a forced or last-picked subtitle. */
internal fun firstChoice(list: VideoTrackList, prefs: VideoTrackPrefs): TrackChoice {
    val playable = list.audio.filter { it.playable }
    val audio = playable.firstOrNull { prefs.audioLang.isNotEmpty() && it.language == prefs.audioLang }
        ?: playable.firstOrNull { it.isDefault }
        ?: playable.firstOrNull()
    val heard = audio?.language.orEmpty()
    fun fits(language: String) = language.isEmpty() || heard.isEmpty() || language == heard
    val subtitles = list.subtitles.filter { it.playable }
    val inVideo = subtitles.filter { it.file == null }
    val inFiles = subtitles.filter { it.file != null }
    val wanted = if (prefs.subtitlesOn && prefs.subtitleLang.isNotEmpty()) {
        val same = inVideo.filter { !it.forced && it.language == prefs.subtitleLang }
        same.firstOrNull { !it.picture } ?: same.firstOrNull()
            ?: inFiles.firstOrNull { !it.forced && it.language == prefs.subtitleLang }
    } else {
        null
    }
    val subtitle = wanted
        ?: inVideo.firstOrNull { it.forced && fits(it.language) }
        ?: inFiles.firstOrNull { it.forced && fits(it.language) }
    return TrackChoice(audio?.key, subtitle?.key)
}

/** The preferences after the user picked [track], or switched subtitles off with null. */
internal fun prefsAfterSubtitle(prefs: VideoTrackPrefs, track: SubtitleTrack?): VideoTrackPrefs = when {
    track == null -> prefs.copy(subtitlesOn = false)
    track.forced -> prefs
    else -> prefs.copy(subtitlesOn = true, subtitleLang = track.language.ifEmpty { prefs.subtitleLang })
}

internal fun prefsAfterAudio(prefs: VideoTrackPrefs, track: AudioTrack): VideoTrackPrefs =
    if (track.language.isEmpty()) prefs else prefs.copy(audioLang = track.language)

private val BIBLIOGRAPHIC = mapOf(
    "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "chi" to "zh", "cze" to "cs", "dut" to "nl",
    "fre" to "fr", "geo" to "ka", "ger" to "de", "gre" to "el", "ice" to "is", "mac" to "mk", "mao" to "mi",
    "may" to "ms", "per" to "fa", "rum" to "ro", "slo" to "sk", "tib" to "bo", "wel" to "cy",
)

/** A track's language as a lower-case code, "" when it has none or says it is unknown. */
internal fun normLang(code: String?): String {
    val raw = code.orEmpty().trim().lowercase(Locale.ROOT).split('-', '_').first()
    if (raw.isEmpty() || raw == "und" || raw == "mul" || raw == "zxx" || !raw.matches(Regex("[a-z]{2,3}"))) return ""
    val known = BIBLIOGRAPHIC[raw] ?: raw
    if (known.length == 2) return known
    return Locale.getAvailableLocales().firstOrNull { runCatching { it.isO3Language == known }.getOrDefault(false) }
        ?.language?.takeIf { it.isNotEmpty() } ?: known
}

/** A language's name in that language, capitalised: "Magyar", "Deutsch". */
internal fun languageName(code: String): String {
    if (code.isEmpty()) return ""
    val locale = Locale.forLanguageTag(code)
    val name = locale.getDisplayLanguage(locale)
    if (name.isEmpty() || name.equals(code, ignoreCase = true)) return code
    return name.replaceFirstChar { it.titlecase(locale) }
}

/** A track's language followed by its own title ("Magyar · Full"), so two tracks with the same title tell apart. */
internal fun trackName(title: String, language: String, ordinal: Int, numbered: (Int) -> String): String {
    val lang = languageName(language)
    val own = title.trim()
    val sameAsLang = own.equals(lang, ignoreCase = true) || own.equals(language, ignoreCase = true)
    return listOf(lang, if (sameAsLang) "" else own).filter { it.isNotEmpty() }.joinToString(" · ")
        .ifEmpty { numbered(ordinal + 1) }
}

private val AUDIO_CODECS = mapOf(
    MimeTypes.AUDIO_AAC to "AAC",
    MimeTypes.AUDIO_AC3 to "AC-3",
    MimeTypes.AUDIO_E_AC3 to "E-AC-3",
    MimeTypes.AUDIO_E_AC3_JOC to "E-AC-3",
    MimeTypes.AUDIO_AC4 to "AC-4",
    MimeTypes.AUDIO_DTS to "DTS",
    MimeTypes.AUDIO_DTS_HD to "DTS-HD",
    MimeTypes.AUDIO_DTS_EXPRESS to "DTS Express",
    MimeTypes.AUDIO_DTS_X to "DTS:X",
    MimeTypes.AUDIO_TRUEHD to "TrueHD",
    MimeTypes.AUDIO_MPEG to "MP3",
    MimeTypes.AUDIO_MPEG_L2 to "MP2",
    MimeTypes.AUDIO_OPUS to "Opus",
    MimeTypes.AUDIO_VORBIS to "Vorbis",
    MimeTypes.AUDIO_FLAC to "FLAC",
    MimeTypes.AUDIO_ALAC to "ALAC",
    MimeTypes.AUDIO_RAW to "PCM",
    MimeTypes.AUDIO_AMR_NB to "AMR",
    MimeTypes.AUDIO_AMR_WB to "AMR-WB",
)

internal fun audioCodecName(mimeType: String): String =
    AUDIO_CODECS[mimeType] ?: mimeType.substringAfter('/').substringAfterLast('.').uppercase(Locale.ROOT)

/** A sound track's channels: null for mono or stereo, which the caller words, or when unknown. */
internal fun surroundLayout(channels: Int): String? = when {
    channels == 6 -> "5.1"
    channels == 8 -> "7.1"
    channels > 2 -> channels.toString()
    else -> null
}

// ---- Subtitle files ----

internal val SUBTITLE_EXTENSIONS = listOf("srt", "vtt", "ass", "ssa")

private fun extensionOf(name: String): String =
    name.substringAfterLast('.', "").lowercase(Locale.ROOT)

private fun stemOf(name: String): String {
    val dot = name.lastIndexOf('.')
    return (if (dot <= 0) name else name.substring(0, dot)).lowercase(Locale.ROOT)
}

internal fun isSubtitleName(name: String): Boolean = extensionOf(name) in SUBTITLE_EXTENSIONS

internal fun subtitleMimeType(name: String): String? = when (extensionOf(name)) {
    "srt" -> MimeTypes.APPLICATION_SUBRIP
    "vtt" -> MimeTypes.TEXT_VTT
    "ass", "ssa" -> MimeTypes.TEXT_SSA
    else -> null
}

/** The subtitle files among [names] that belong to the video [videoName]: `Movie.srt`, `Movie.hu.srt`, `Movie.en.forced.ass`. */
internal fun subtitleNamesBeside(videoName: String, names: List<String>): List<String> {
    val stem = stemOf(videoName)
    if (stem.isEmpty()) return emptyList()
    return names.filter { isSubtitleName(it) && it.lowercase(Locale.ROOT).startsWith("$stem.") }.sorted()
}

/** What a subtitle file's name says between the video's name and its type: its language, and whether it is forced. */
internal fun fileLanguage(videoName: String, fileName: String): Pair<String, Boolean> {
    val stem = stemOf(videoName)
    val inner = stemOf(fileName).drop(stem.length).split('.').filter { it.isNotEmpty() }
    val forced = "forced" in inner
    val language = inner.map(::normLang).firstOrNull { it.isNotEmpty() }.orEmpty()
    return language to forced
}

private val LEGACY_1250 = setOf("hu", "cs", "sk", "pl", "sl")

/** A subtitle file's bytes as text: by its byte order mark, as UTF-8, else in the older code page of [appLanguage]. */
internal fun decodeSubtitle(bytes: ByteArray, appLanguage: String): String {
    fun from(offset: Int, charset: Charset) = String(bytes, offset, bytes.size - offset, charset)
    if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return from(2, Charsets.UTF_16LE)
    if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return from(2, Charsets.UTF_16BE)
    val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
    val start = if (bom) 3 else 0
    return try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, start, bytes.size - start))
            .toString()
    } catch (_: CharacterCodingException) {
        from(start, Charset.forName(if (appLanguage in LEGACY_1250) "windows-1250" else "windows-1252"))
    }
}

// ---- Remembered choices ----

internal object VideoTrackPrefsStore {
    private const val FILE_NAME = "video_tracks"
    private const val KEY_AUDIO_LANG = "audio_lang"
    private const val KEY_SUBTITLES_ON = "subtitles_on"
    private const val KEY_SUBTITLE_LANG = "subtitle_lang"
    private const val KEY_SIZE = "size"

    fun of(context: Context): SharedPreferences = context.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    fun read(prefs: SharedPreferences): VideoTrackPrefs = VideoTrackPrefs(
        audioLang = prefs.getString(KEY_AUDIO_LANG, null).orEmpty(),
        subtitlesOn = prefs.getBoolean(KEY_SUBTITLES_ON, false),
        subtitleLang = prefs.getString(KEY_SUBTITLE_LANG, null).orEmpty(),
        size = SubtitleSize.entries.firstOrNull { it.name == prefs.getString(KEY_SIZE, null) } ?: SubtitleSize.MEDIUM,
    )

    fun write(prefs: SharedPreferences, value: VideoTrackPrefs) {
        prefs.edit {
            putString(KEY_AUDIO_LANG, value.audioLang)
            putBoolean(KEY_SUBTITLES_ON, value.subtitlesOn)
            putString(KEY_SUBTITLE_LANG, value.subtitleLang)
            putString(KEY_SIZE, value.size.name)
        }
    }
}
