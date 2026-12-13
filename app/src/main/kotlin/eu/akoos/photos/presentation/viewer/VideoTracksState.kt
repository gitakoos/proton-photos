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

import android.content.ContentResolver
import android.content.Context
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.TypedValue
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.text.Cue
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

private const val MAX_SUBTITLE_BYTES = 4L * 1024 * 1024
private const val SUBTITLE_COPIES_DIR = "video-subtitles"

/** Deletes the subtitle copies an earlier process left, those last written before [before]. */
fun sweepVideoSubtitleCopies(context: Context, before: Long) {
    for (f in File(context.cacheDir, SUBTITLE_COPIES_DIR).listFiles().orEmpty()) {
        if (f.isFile && f.lastModified() < before) runCatching { f.delete() }
    }
}

/** Track choices for one video player: the lists, what is chosen and remembered, and the subtitle files it reads. */
@Stable
internal class VideoTracksState(
    private val context: Context,
    val player: ExoPlayer,
    private val mediaUri: Uri,
    private val sourceUri: Uri,
) {
    private val store = VideoTrackPrefsStore.of(context)
    private val startPrefs = VideoTrackPrefsStore.read(store)
    private val copies = File(context.cacheDir, SUBTITLE_COPIES_DIR)
    private var userChoice: TrackChoice? = null
    private val closed = AtomicBoolean(false)
    // Every copy is tracked here as it is written, since a reader cancelled mid-read never gets it back.
    private val written: MutableSet<File> = ConcurrentHashMap.newKeySet()

    var prefs by mutableStateOf(startPrefs)
        private set
    var list by mutableStateOf(VideoTrackList.EMPTY)
        private set
    var files by mutableStateOf<List<SubtitleFile>>(emptyList())
        private set
    var cues by mutableStateOf<List<Cue>>(emptyList())
        private set
    var released by mutableStateOf(false)
        private set
    private var durationMs by mutableLongStateOf(C.TIME_UNSET)

    val showsButton: Boolean get() = !released && showsTracksButton(list, durationMs)
    val subtitlesOn: Boolean get() = list.selectedSubtitle != null

    /** The media item with every subtitle file attached; subtitles start off until a choice turns them on. */
    fun mediaItem(): MediaItem = MediaItem.Builder()
        .setUri(mediaUri)
        .setSubtitleConfigurations(
            files.map { f ->
                MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(File(f.path)))
                    .setId(f.key)
                    .setMimeType(f.mimeType)
                    .setLanguage(f.language.ifEmpty { null })
                    .setLabel(f.name)
                    .setSelectionFlags(if (f.forced) C.SELECTION_FLAG_FORCED else 0)
                    .build()
            },
        )
        .build()

    fun initialParameters(player: Player) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .setPreferredAudioLanguage(startPrefs.audioLang.ifEmpty { null })
            .build()
    }

    fun onTracksChanged(tracks: Tracks) {
        durationMs = player.duration
        val next = trackListOf(tracks, files)
        list = next
        if (next.isEmpty) return
        val wanted = userChoice ?: firstChoice(next, startPrefs)
        if (next.selectedAudio?.key != wanted.audioKey || next.selectedSubtitle?.key != wanted.subtitleKey) apply(wanted)
    }

    fun onCues(next: List<Cue>) {
        cues = next
    }

    fun onDuration() {
        durationMs = player.duration
    }

    fun pickAudio(track: AudioTrack) {
        if (!track.playable) return
        savePrefs(prefsAfterAudio(prefs, track))
        choose(TrackChoice(track.key, current().subtitleKey))
    }

    fun pickSubtitle(track: SubtitleTrack?) {
        if (track != null && !track.playable) return
        savePrefs(prefsAfterSubtitle(prefs, track))
        choose(TrackChoice(current().audioKey, track?.key))
    }

    fun pickSize(size: SubtitleSize) {
        savePrefs(prefs.copy(size = size))
    }

    /** Attaches the subtitle files named like the video in its folder, then prepares, so no later reload restarts playback. */
    suspend fun prepareWithFilesBeside() {
        val found = withContext(Dispatchers.IO) {
            val video = runCatching { devicePath(context.contentResolver, sourceUri) }.getOrNull()?.let(::File)
                ?: return@withContext emptyList()
            val names = video.parentFile?.takeIf { it.canRead() }?.list()?.toList() ?: return@withContext emptyList()
            subtitleNamesBeside(video.name, names).mapNotNull { name ->
                val (language, forced) = fileLanguage(video.name, name)
                runCatching { File(video.parentFile, name).inputStream().use { copyOf(name, it, picked = false, language, forced) } }.getOrNull()
            }
        }
        if (released) return
        files = files + found
        player.setMediaItem(mediaItem())
        player.prepare()
    }

    /** Reads a subtitle file the user picked; kept for this viewing only. */
    suspend fun loadPicked(uri: Uri) {
        val file = withContext(Dispatchers.IO) {
            val name = displayName(context.contentResolver, uri) ?: return@withContext null
            if (!isSubtitleName(name)) return@withContext null
            runCatching {
                context.contentResolver.openInputStream(uri)?.use { copyOf(name, it, picked = true, language = "", forced = false) }
            }.getOrNull()
        } ?: return
        if (released) return
        userChoice = TrackChoice(current().audioKey, "file:${file.key}")
        addFiles(listOf(file))
    }

    fun release() {
        released = true
        closed.set(true)
        deleteWritten()
    }

    private fun deleteWritten() {
        written.toList().forEach { if (written.remove(it)) runCatching { it.delete() } }
    }

    private fun current(): TrackChoice = userChoice ?: TrackChoice(list.selectedAudio?.key, list.selectedSubtitle?.key)

    private fun choose(choice: TrackChoice) {
        userChoice = choice
        apply(choice)
    }

    private fun apply(choice: TrackChoice) {
        val groups = player.currentTracks.groups
        val builder = player.trackSelectionParameters.buildUpon()
        list.audio.firstOrNull { it.key == choice.audioKey && it.group < groups.size }?.let { a ->
            builder.setOverrideForType(TrackSelectionOverride(groups[a.group].mediaTrackGroup, a.index))
        }
        val subtitle = list.subtitles.firstOrNull { it.key == choice.subtitleKey && it.group < groups.size }
        when {
            choice.subtitleKey == null ->
                builder.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            subtitle != null ->
                builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(groups[subtitle.group].mediaTrackGroup, subtitle.index))
        }
        player.trackSelectionParameters = builder.build()
    }

    private fun addFiles(more: List<SubtitleFile>) {
        val replaced = files.filter { f -> more.any { it.name == f.name && it.picked == f.picked } }
        replaced.forEach { runCatching { File(it.path).delete() } }
        files = files - replaced.toSet() + more
        // A stopped player is one that could not play the video; loading it again would only fail again.
        if (player.playbackState == Player.STATE_IDLE) return
        player.setMediaItem(mediaItem(), /* resetPosition= */ false)
    }

    private fun savePrefs(next: VideoTrackPrefs) {
        prefs = next
        VideoTrackPrefsStore.write(store, next)
    }

    private fun copyOf(name: String, input: java.io.InputStream, picked: Boolean, language: String, forced: Boolean): SubtitleFile? {
        val mime = subtitleMimeType(name) ?: return null
        val bytes = input.readNBytesCapped(MAX_SUBTITLE_BYTES) ?: return null
        val text = decodeSubtitle(bytes, context.resources.configuration.locales[0].language)
        val key = "pfp-sub-${nextKey.incrementAndGet()}"
        copies.mkdirs()
        val copy = File(copies, "$key.${name.substringAfterLast('.')}")
        copy.writeText(text, Charsets.UTF_8)
        written += copy
        if (closed.get()) {
            deleteWritten()
            return null
        }
        return SubtitleFile(key, name, picked, language, forced, mime, copy.absolutePath)
    }

    private companion object {
        val nextKey = AtomicInteger()
    }
}

/** The whole stream, or null when it is larger than [max] bytes. */
private fun java.io.InputStream.readNBytesCapped(max: Long): ByteArray? {
    val out = java.io.ByteArrayOutputStream()
    val buffer = ByteArray(16 * 1024)
    var total = 0L
    while (true) {
        val read = read(buffer)
        if (read < 0) break
        total += read
        if (total > max) return null
        out.write(buffer, 0, read)
    }
    return out.toByteArray()
}

/** The file path of a phone video from the media store, null for anything else. */
@Suppress("DEPRECATION")
private fun devicePath(resolver: ContentResolver, uri: Uri): String? {
    if (uri.scheme != ContentResolver.SCHEME_CONTENT || uri.authority != MediaStore.AUTHORITY) return null
    resolver.query(uri, arrayOf(MediaStore.MediaColumns.DATA), null, null, null)?.use { c ->
        if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotBlank() }
    }
    return null
}

private fun displayName(resolver: ContentResolver, uri: Uri): String? {
    if (uri.scheme == ContentResolver.SCHEME_FILE) return uri.lastPathSegment
    resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) return c.getString(0)?.takeIf { it.isNotBlank() }
    }
    return null
}

internal fun subtitleTextSp(size: SubtitleSize): Float = when (size) {
    SubtitleSize.SMALL -> 13f
    SubtitleSize.MEDIUM -> 16f
    SubtitleSize.LARGE -> 20f
}

/** The largest [frame]-shaped box that fits in [bounds], or [bounds] while the frame is unknown. */
internal fun fittedFrame(frame: IntSize, bounds: IntSize): IntSize {
    if (frame.width <= 0 || frame.height <= 0 || bounds.width <= 0 || bounds.height <= 0) return bounds
    val scale = minOf(bounds.width.toFloat() / frame.width, bounds.height.toFloat() / frame.height)
    return IntSize((frame.width * scale).toInt(), (frame.height * scale).toInt())
}

private val SUBTITLE_STYLE = CaptionStyleCompat(
    AndroidColor.WHITE,
    0x9E000000.toInt(),
    AndroidColor.TRANSPARENT,
    CaptionStyleCompat.EDGE_TYPE_NONE,
    AndroidColor.BLACK,
    null,
)

/** Subtitles over the unzoomed video frame, so a pinch-zoom never scales them. */
@Composable
internal fun VideoSubtitleLayer(state: VideoTracksState, frame: IntSize, modifier: Modifier = Modifier) {
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val bounds = with(density) { IntSize(maxWidth.roundToPx(), maxHeight.roundToPx()) }
        val fitted = fittedFrame(frame, bounds)
        val textSp = subtitleTextSp(state.prefs.size)
        val cues = state.cues
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            AndroidView(
                factory = { ctx ->
                    SubtitleView(ctx).apply {
                        setStyle(SUBTITLE_STYLE)
                        setApplyEmbeddedStyles(false)
                        setApplyEmbeddedFontSizes(false)
                    }
                },
                update = { view ->
                    view.setFixedTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
                    view.setCues(cues)
                },
                modifier = with(density) { Modifier.size(fitted.width.toDp(), fitted.height.toDp()) },
            )
        }
    }
}
