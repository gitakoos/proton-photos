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
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.layout.ContentScale
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.ClosedCaptionOff
import androidx.compose.material.icons.filled.FastForward
import androidx.compose.material.icons.filled.FastRewind
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.ui.PlayerView
import eu.akoos.photos.R
import eu.akoos.photos.presentation.common.decoderFallbackRenderersFactory
import eu.akoos.photos.presentation.common.pillSurface
import eu.akoos.photos.presentation.common.rememberVideoFilmstripFrames
import eu.akoos.photos.presentation.theme.Accent
import eu.akoos.photos.presentation.theme.FgPrimary
import androidx.compose.ui.graphics.toArgb
import eu.akoos.photos.presentation.theme.Bg0
import eu.akoos.photos.presentation.theme.PillBg
import eu.akoos.photos.presentation.theme.PillBgOpaque
import eu.akoos.photos.presentation.theme.PillBorder
import eu.akoos.photos.presentation.util.formatVideoTime
import kotlin.math.roundToInt
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

// ── Video player ───────────────────────────────────────────────────────────────

/** The on-screen size of a decoded frame: Media3 reports coded width/height plus a pixel aspect and a
 *  rotation the surface applies, so a 90/270 clip is shown with its sides swapped. Mirrors PlayerView's
 *  own TextureView handling, so face tags letterbox to exactly the frame the player draws. The rotation
 *  field is 0 on modern decoders (the codec rotates the output) and non-zero on older ones, so reading
 *  it stays correct across both. */
@Suppress("DEPRECATION")
private fun displaySizeOf(v: androidx.media3.common.VideoSize): IntSize {
    if (v.width <= 0 || v.height <= 0) return IntSize.Zero
    val w = (v.width * v.pixelWidthHeightRatio).roundToInt().coerceAtLeast(1)
    val rotated = v.unappliedRotationDegrees == 90 || v.unappliedRotationDegrees == 270
    return if (rotated) IntSize(v.height, w) else IntSize(w, v.height)
}

/** Whether a video page offers its play pill and frame scrubber: never once it shows that the video cannot play. */
internal fun offersVideoControls(isVideo: Boolean, unplayable: Boolean): Boolean = isVideo && !unplayable

/** True when [tracks] hold a picture no decoder here reads; beyond the stated limits counts as readable unless its profile is unknown to every decoder. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun hasUndecodableVideo(
    tracks: androidx.media3.common.Tracks,
    profileReadable: (androidx.media3.common.Format) -> Boolean = ::someDecoderListsProfile,
): Boolean {
    val video = tracks.groups.filter { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO }
    return video.isNotEmpty() && video.none { group ->
        (0 until group.length).any { i ->
            when (group.getTrackSupport(i)) {
                androidx.media3.common.C.FORMAT_HANDLED -> true
                androidx.media3.common.C.FORMAT_EXCEEDS_CAPABILITIES -> profileReadable(group.getTrackFormat(i))
                else -> false
            }
        }
    }
}

/** Whether a decoder here lists the codec profile [format] names (High 4:4:4 decodes to garbage where none does); true when it cannot tell. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun someDecoderListsProfile(format: androidx.media3.common.Format): Boolean = runCatching {
    val mime = format.sampleMimeType ?: return@runCatching true
    val profile = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getCodecProfileAndLevel(format)?.first
        ?: return@runCatching true
    val decoders = androidx.media3.exoplayer.mediacodec.MediaCodecUtil.getDecoderInfos(mime, false, false)
    decoders.isEmpty() || decoders.any { d -> d.capabilities?.profileLevels?.any { it.profile == profile } ?: true }
}.getOrDefault(true)

/** True when a layout gave the video surface a non-empty size it did not have before. */
internal fun surfaceGainedSize(oldWidth: Int, oldHeight: Int, newWidth: Int, newHeight: Int): Boolean =
    newWidth > 0 && newHeight > 0 && (newWidth != oldWidth || newHeight != oldHeight)

/**
 * A SurfaceView creates its surface only in a pre-draw pass that finds it with a size. Inside Compose the PlayerView
 * is laid out in the frame that adds it, after that frame's pre-draw, so on a screen where nothing else redraws (an
 * inline motion clip over its still) no later pass comes: the clip decodes to no surface and the page stays black
 * until something else repaints. Once the surface has its size, one more frame is asked for, posted so it lands after
 * the current pass, so the SurfaceView makes its surface at once.
 */
private val surfaceFrameRequest = android.view.View.OnLayoutChangeListener { v, l, t, r, b, ol, ot, or, ob ->
    if (surfaceGainedSize(or - ol, ob - ot, r - l, b - t)) v.post { v.rootView.invalidate() }
}

/**
 * Plays a video file or content URI using ExoPlayer (Media3).
 * Released automatically when the composable leaves the composition.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoPlayer(
    uri: Uri,
    onPlayerReady: (ExoPlayer) -> Unit = {},
    modifier: Modifier = Modifier,
    /** Mixed into the player's `remember` key so an Overwrite-save (same URI, fresh bytes) builds
     *  a new ExoPlayer instead of reusing one whose MediaSource points at the pre-edit state. */
    reloadKey: Any = Unit,
    /** When false the player prepares (first frame visible) but doesn't play; the pill flips this
     *  true. Lets the surface fade in immediately and tap-to-play feel instant. */
    autoPlay: Boolean = true,
    /** Non-null = play once and call this on natural end (inline motion-photo); null = loop. */
    onEnded: (() -> Unit)? = null,
    /** Holds the screen awake only while a video is actually playing; clears on pause/stop/close. */
    keepOn: Boolean = false,
    /** The decoded frame's on-screen size (pixel aspect and rotation applied), for pinning face tags
     *  over the playing surface. Reports [IntSize.Zero] until the decoder knows the size. */
    onVideoSize: (IntSize) -> Unit = {},
    /** Pinch-zoom transform, applied to the PlayerView itself (view.scaleX / scaleY / translation)
     *  rather than a Compose graphicsLayer, which cannot scale a SurfaceView's separate compositor
     *  layer. The same shared center-pivot scale/offset the still image uses; 1f / Zero = no zoom. */
    scale: Float = 1f,
    offset: androidx.compose.ui.geometry.Offset = androidx.compose.ui.geometry.Offset.Zero,
    /** Letterbox and shutter fill — matches the viewer page (theme Bg0, or pitch black while
     *  immersive). The PlayerView paints these itself, so Compose's page background alone cannot
     *  reach the bars beside a landscape clip. */
    pageBackground: Color = Bg0,
    /** Called once when the video fails to play or has a picture no decoder reads; the player then stays stopped. */
    onUnplayable: () -> Unit = {},
    /** Non-null turns on sound and subtitle track choices and hands over their state; null leaves the tracks as the file sets them. */
    onTracks: ((VideoTracksState) -> Unit)? = null,
) {
    val context = LocalContext.current
    val loop = onEnded == null
    val withTracks = onTracks != null
    val (exoPlayer, tracksState) = remember(uri, reloadKey) {
        val readableUri = eu.akoos.photos.data.localcrypto.VaultFiles.readableUri(context, uri)
        val player = ExoPlayer.Builder(context, decoderFallbackRenderersFactory(context)).build()
        val tracks = if (withTracks) VideoTracksState(context, player, readableUri, uri) else null
        player.apply {
            tracks?.initialParameters(this)
            if (tracks == null) {
                setMediaItem(MediaItem.fromUri(readableUri))
                prepare()
            }
            playWhenReady = autoPlay
            repeatMode = if (loop) ExoPlayer.REPEAT_MODE_ONE else ExoPlayer.REPEAT_MODE_OFF
        }
        onPlayerReady(player)
        tracks?.let { onTracks?.invoke(it) }
        player to tracks
    }
    var frameSize by remember(exoPlayer) { mutableStateOf(IntSize.Zero) }
    if (tracksState != null) {
        LaunchedEffect(tracksState) { tracksState.prepareWithFilesBeside() }
    }
    var unplayable by remember(exoPlayer) { mutableStateOf(false) }
    LaunchedEffect(exoPlayer, autoPlay, unplayable) {
        exoPlayer.playWhenReady = autoPlay && !unplayable
    }
    // rememberUpdatedState keeps the STATE_ENDED listener pinned to the latest lambda without
    // re-registering on every recomposition.
    val currentOnEnded by androidx.compose.runtime.rememberUpdatedState(onEnded)
    val currentOnUnplayable by androidx.compose.runtime.rememberUpdatedState(onUnplayable)
    DisposableEffect(exoPlayer) {
        val listener = object : androidx.media3.common.Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == androidx.media3.common.Player.STATE_ENDED) {
                    currentOnEnded?.invoke()
                }
                tracksState?.onDuration()
            }
            override fun onCues(cueGroup: androidx.media3.common.text.CueGroup) {
                tracksState?.onCues(cueGroup.cues)
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                markUnplayable()
            }
            // Sound with a black picture is no way to watch a video: stop it and say so.
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (hasUndecodableVideo(tracks)) markUnplayable() else tracksState?.onTracksChanged(tracks)
            }
            private fun markUnplayable() {
                if (unplayable) return
                unplayable = true
                exoPlayer.playWhenReady = false
                // Stopped rather than paused, so a later play() finds nothing loaded and plays no sound.
                exoPlayer.stop()
                currentOnUnplayable()
            }
            // Face tags letterbox to the frame, so report its size the moment the decoder knows it
            // (and again if a track change resizes it).
            override fun onVideoSizeChanged(videoSize: androidx.media3.common.VideoSize) {
                frameSize = displaySizeOf(videoSize)
                onVideoSize(frameSize)
            }
        }
        exoPlayer.addListener(listener)
        // A reused player may already know its size, so no fresh callback fires; emit it once now.
        exoPlayer.videoSize.let {
            if (it.width > 0 && it.height > 0) {
                frameSize = displaySizeOf(it)
                onVideoSize(frameSize)
            }
        }
        onDispose {
            exoPlayer.removeListener(listener)
            tracksState?.release()
            exoPlayer.release()
        }
    }
    // Pause when the app leaves the foreground so a video never keeps playing in the background.
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    DisposableEffect(exoPlayer, lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_PAUSE) exoPlayer.playWhenReady = false
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
    // Inflate PlayerView from XML where surface_type="surface_view" is set. The decoder writes straight
    // to a dedicated compositor layer (lower power, and reliable on quirky hardware decoders that render
    // a TextureView's GL surface wrong); pinch-zoom scales the PlayerView itself via view.scaleX /
    // scaleY / translation in the update lambda below, because a SurfaceView's separate layer ignores a
    // Compose graphicsLayer. resize_mode="fit" wraps it in an AspectRatioFrameLayout that letterboxes the
    // video so its aspect ratio is preserved instead of stretched. The controller stays off; our own pill
    // and the ExoPlayer listeners drive playback.
    // Fill the PlayerView shutter (shown until the first frame) and its letterbox with the viewer page
    // background, instead of the XML's opaque black, so a video opens without a white flash or a
    // white-to-black jump and matches the surrounding viewer and the photo path — including the
    // fade to pitch black when the chrome hides.
    val shutterColor = pageBackground.toArgb()
    Box(modifier) {
        AndroidView(
            factory = { ctx ->
                (android.view.LayoutInflater.from(ctx)
                    .inflate(R.layout.view_video_player, null) as PlayerView)
                    .apply {
                        player = exoPlayer
                        setShutterBackgroundColor(shutterColor)
                        setBackgroundColor(shutterColor)
                        videoSurfaceView?.addOnLayoutChangeListener(surfaceFrameRequest)
                        // The subtitle layer below draws them instead, unscaled by a pinch-zoom.
                        if (withTracks) subtitleView?.visibility = android.view.View.GONE
                    }
            },
            update = { view ->
                view.player = exoPlayer
                view.setShutterBackgroundColor(shutterColor)
                view.setBackgroundColor(shutterColor)
                // Drives FLAG_KEEP_SCREEN_ON on the host window; auto-clears when keepOn goes false.
                view.keepScreenOn = keepOn
                // A SurfaceView ignores a graphicsLayer; the View's centre pivot matches the still image's zoom.
                view.scaleX = scale
                view.scaleY = scale
                view.translationX = offset.x
                view.translationY = offset.y
            },
            modifier = Modifier.fillMaxSize(),
        )
        if (tracksState != null) VideoSubtitleLayer(tracksState, frameSize, Modifier.fillMaxSize())
    }
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoControlPill(
    player: ExoPlayer?,
    videoStarted: Boolean,
    /** True while EITHER this pill or the reel filmstrip is being dragged, so the paused-only frame
     *  step buttons don't flash in mid-scrub (a seek briefly reports the player as not playing). */
    isScrubbing: Boolean = false,
    onScrubbingChange: (Boolean) -> Unit = {},
    onPlay: () -> Unit,
    modifier: Modifier = Modifier,
    /** The playing video's sound and subtitle tracks; null leaves the tracks button out. */
    tracks: VideoTracksState? = null,
) {
    var showTracks by remember(tracks) { mutableStateOf(false) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val pickSubtitleFile = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
    ) { picked ->
        val target = tracks
        if (picked != null && target != null) scope.launch { target.loadPicked(picked) }
    }
    var isPlaying  by remember { mutableStateOf(false) }
    var isMuted    by remember { mutableStateOf(false) }
    var currentMs  by remember { mutableLongStateOf(0L) }
    var durationMs by remember { mutableLongStateOf(0L) }
    var isSeeking  by remember { mutableStateOf(false) }
    var seekRatio  by remember { mutableStateOf(0f) }
    var trackWidthPx by remember { mutableStateOf(1f) }

    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        // Frame-accurate seeking so taps and single-frame steps land on the exact frame, not the
        // nearest keyframe. Rapid drag temporarily drops to keyframe seeks (below) to stay smooth.
        player.setSeekParameters(SeekParameters.EXACT)
        while (true) {
            isPlaying  = player.isPlaying
            durationMs = player.duration.coerceAtLeast(0)
            if (!isSeeking) currentMs = player.currentPosition
            delay(if (isSeeking) 33 else 200)
        }
    }

    val progress = when {
        isSeeking -> seekRatio
        durationMs > 0 -> (currentMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else -> 0f
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp)
            .pillSurface(PillBgOpaque, infoPillShape, border = PillBorder)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(
            modifier = Modifier.size(28.dp).clip(CircleShape).clickable {
                when {
                    !videoStarted -> onPlay()
                    isPlaying     -> player?.pause()
                    else          -> player?.play()
                }
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (videoStarted && isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                // FgPrimary (not white): the pill goes near-white in light mode.
                stringResource(if (videoStarted && isPlaying) R.string.cd_video_pause else R.string.cd_video_play),
                tint = FgPrimary, modifier = Modifier.size(20.dp),
            )
        }

        // Canvas draw lambdas are not composable scope — resolve the reactive color here.
        val seekColor = FgPrimary

        Canvas(
            modifier = Modifier
                .weight(1f)
                .height(28.dp)
                .onGloballyPositioned { trackWidthPx = it.size.width.toFloat().coerceAtLeast(1f) }
                .pointerInput(player) {
                    if (player == null) return@pointerInput
                    detectDragGestures(
                        onDragStart = { offset ->
                            isSeeking = true
                            onScrubbingChange(true)
                            // Scrubbing mode tunes the decode pipeline for rapid drag seeks so the
                            // frame follows the finger live; EXACT still lands the precise frame.
                            player.setScrubbingModeEnabled(true)
                            seekRatio = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                            player.seekTo((seekRatio * durationMs).toLong())
                        },
                        onDrag = { change, _ ->
                            change.consume()
                            seekRatio = (change.position.x / trackWidthPx).coerceIn(0f, 1f)
                            player.seekTo((seekRatio * durationMs).toLong())
                        },
                        onDragEnd = {
                            player.seekTo((seekRatio * durationMs).toLong())
                            player.setScrubbingModeEnabled(false)
                            isSeeking = false
                            onScrubbingChange(false)
                        },
                        onDragCancel = {
                            player.setScrubbingModeEnabled(false)
                            isSeeking = false
                            onScrubbingChange(false)
                        },
                    )
                }
                .pointerInput(player) {
                    if (player == null) return@pointerInput
                    detectTapGestures { offset ->
                        val ratio = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                        player.seekTo((ratio * durationMs).toLong())
                    }
                },
        ) {
            val cy = size.height / 2f
            drawLine(seekColor.copy(alpha = 0.25f),
                Offset(0f, cy), Offset(size.width, cy),
                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            val px = size.width * progress
            if (px > 0f) {
                drawLine(seekColor, Offset(0f, cy), Offset(px, cy),
                    strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
            }
            drawCircle(seekColor, radius = 5.dp.toPx(), center = Offset(px, cy))
        }

        Text(
            if (durationMs > 0) "${formatVideoTime(currentMs)} / ${formatVideoTime(durationMs)}"
            else "0:00",
            color = FgPrimary, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        )

        if (tracks != null && tracks.showsButton) {
            Box(
                modifier = Modifier.size(28.dp).clip(CircleShape).clickable { showTracks = true },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    if (tracks.subtitlesOn) Icons.Default.ClosedCaption else Icons.Default.ClosedCaptionOff,
                    stringResource(R.string.video_tracks),
                    tint = if (tracks.subtitlesOn) Accent else FgPrimary,
                    modifier = Modifier.size(20.dp),
                )
            }
        }

        Box(
            modifier = Modifier.size(28.dp).clip(CircleShape).clickable {
                isMuted = !isMuted
                player?.volume = if (isMuted) 0f else 1f
            },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                stringResource(if (isMuted) R.string.video_editor_unmute else R.string.video_editor_mute),
                tint = FgPrimary.copy(alpha = if (videoStarted) 1f else 0.4f),
                modifier = Modifier.size(18.dp),
            )
        }
    }
    if (showTracks && tracks != null && !tracks.released) {
        VideoTracksSheet(
            state = tracks,
            onLoadFile = { pickSubtitleFile.launch(arrayOf("*/*")) },
            onDismiss = { showTracks = false },
        )
    }
}

/**
 * A frame filmstrip scrubber for the viewer: a row of evenly-spaced thumbnails pulled from the clip
 * with a playhead line; tap or drag anywhere on it to seek. Gives the Google-Photos-style "see the
 * frames as you scrub" strip on top of the compact pill. Twelve frames come from the shared
 * extractor and fill in as they decode; a source the retriever cannot open (still downloading, odd
 * codec) just stays a plain track with the playhead.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@Composable
internal fun VideoFilmstrip(
    player: ExoPlayer?,
    videoUri: Uri,
    modifier: Modifier = Modifier,
    /** Reports scrub start/stop so a shared control (the pill) can hide its paused-only affordances
     *  while the strip is being dragged. */
    onScrubbingChange: (Boolean) -> Unit = {},
) {
    var durationMs by remember { mutableLongStateOf(0L) }
    var positionMs by remember { mutableLongStateOf(0L) }
    var isSeeking by remember { mutableStateOf(false) }
    var seekRatio by remember { mutableStateOf(0f) }
    var trackWidthPx by remember { mutableStateOf(1f) }
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        while (true) {
            durationMs = player.duration.coerceAtLeast(0)
            if (!isSeeking) positionMs = player.currentPosition
            delay(if (isSeeking) 33 else 200)
        }
    }
    // 12 evenly-spaced sync-frames from the shared extractor: progressive fill, bounded-parallel
    // decode, and a small cache so a pager settle back onto this clip is instant. The extractor
    // reads the clip length itself and keys on the URI, so the strip starts filling the moment the
    // page opens instead of waiting on the player to prepare and report a duration. A source the
    // retrievers cannot open yields empty slots and the strip stays a plain track. The cache owns
    // the frames' lifecycle (recycled on eviction), so the viewer keeps them warm across settles.
    val thumbs = rememberVideoFilmstripFrames(
        uri = videoUri,
        frameCount = 12,
        targetPx = 240,
    ).frames

    val frac = when {
        isSeeking -> seekRatio
        durationMs > 0 -> (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)
        else -> 0f
    }

    Box(
        modifier = modifier
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(8.dp))
            .background(PillBg)
            .onGloballyPositioned { trackWidthPx = it.size.width.toFloat().coerceAtLeast(1f) }
            .pointerInput(player) {
                if (player == null) return@pointerInput
                detectDragGestures(
                    onDragStart = { offset ->
                        isSeeking = true
                        onScrubbingChange(true)
                        player.setScrubbingModeEnabled(true)
                        seekRatio = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                        player.seekTo((seekRatio * durationMs).toLong())
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        seekRatio = (change.position.x / trackWidthPx).coerceIn(0f, 1f)
                        player.seekTo((seekRatio * durationMs).toLong())
                    },
                    onDragEnd = {
                        player.seekTo((seekRatio * durationMs).toLong())
                        player.setScrubbingModeEnabled(false)
                        isSeeking = false
                        onScrubbingChange(false)
                    },
                    onDragCancel = {
                        player.setScrubbingModeEnabled(false)
                        isSeeking = false
                        onScrubbingChange(false)
                    },
                )
            }
            .pointerInput(player) {
                if (player == null) return@pointerInput
                detectTapGestures { offset ->
                    val r = (offset.x / trackWidthPx).coerceIn(0f, 1f)
                    player.seekTo((r * durationMs).toLong())
                }
            },
    ) {
        Row(modifier = Modifier.fillMaxSize()) {
            for (i in 0 until 12) {
                val bmp = thumbs.getOrNull(i)
                if (bmp != null) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.weight(1f).fillMaxSize(),
                        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                    )
                } else {
                    Box(modifier = Modifier.weight(1f).fillMaxSize().background(PillBg))
                }
            }
        }
        Canvas(modifier = Modifier.fillMaxSize()) {
            val x = size.width * frac
            drawLine(
                Color.White, Offset(x, 0f), Offset(x, size.height),
                strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round,
            )
            drawCircle(Color.White, radius = 4.dp.toPx(), center = Offset(x, size.height / 2f))
        }
    }
}

/** Phone rotation through this angle (~110°) sweeps the whole strip end to end, so the gyro pan
 *  scales to the strip's width; a larger angle = gentler pan per unit of physical rotation. */
private const val PANO_SWEEP_RAD = 1.9f

/** How a panorama is drawn: in tiles over a modest base, or as one capped decode. */
private sealed interface PanoramaDecode {
    data object Single : PanoramaDecode
    class Tiled(val info: DeepZoomInfo) : PanoramaDecode
}

/**
 * Immersive horizontal-pan view for a panorama still: the photo at the screen's height, overflowing the width,
 * and the scroll container pans across it (gyro tilt drives the same scroll). A photo the deep zoom reads at
 * [deepZoomSource] is drawn as a modest decode of the whole strip with the part on screen read in tiles at the
 * detail the screen needs; anything else is decoded once, capped in width.
 */
@Composable
internal fun PanoramaPager(
    model: Any,
    deepZoomSource: Uri?,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val scrollState = rememberScrollState()
    var container by remember { mutableStateOf(IntSize.Zero) }
    // The model on screen and how it is drawn; the previous one stays until the next one's header is read, so
    // the thumbnail does not blink out when the original arrives.
    var shown by remember { mutableStateOf<Pair<Any, PanoramaDecode>?>(null) }
    LaunchedEffect(model, deepZoomSource) {
        val decode = deepZoomSource?.let { readPanoramaDeepZoomInfo(context.applicationContext, it) }
            ?.let { PanoramaDecode.Tiled(it) } ?: PanoramaDecode.Single
        shown = model to decode
    }

    // The sensor callback runs off the main thread, so it only posts the raw yaw delta onto a
    // channel; the consumer maps it to pixels and drives the same scroll state as the drag.
    val rotationDeltas = remember { Channel<Float>(Channel.UNLIMITED) }
    DisposableEffect(Unit) {
        val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val gyro = sensorManager?.getDefaultSensor(Sensor.TYPE_GYROSCOPE)
        var lastTs = 0L
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                if (lastTs != 0L) {
                    val dt = (event.timestamp - lastTs) * 1e-9f
                    // values[1] = rotation rate (rad/s) around the device's vertical axis (yaw).
                    rotationDeltas.trySend(event.values[1] * dt)
                }
                lastTs = event.timestamp
            }
            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }
        if (gyro != null) {
            sensorManager.registerListener(listener, gyro, SensorManager.SENSOR_DELAY_GAME)
        }
        onDispose { sensorManager?.unregisterListener(listener) }
    }
    LaunchedEffect(Unit) {
        for (radians in rotationDeltas) {
            // Yield to an active finger drag / fling so the two inputs never fight.
            if (scrollState.isScrollInProgress) continue
            val range = scrollState.maxValue
            if (range <= 0) continue
            // Turn left → reveal the left of the strip (scroll toward the start); turn right → right.
            scrollState.scrollBy(-radians * (range / PANO_SWEEP_RAD))
        }
    }

    // Side-arrow hint: a brief outward nudge on both edges telling the user to move the device
    // (or drag) to look around. Fades out after a few seconds so it never lingers over the photo.
    var showHint by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) { delay(4500); showHint = false }
    val hintAlpha by animateFloatAsState(
        targetValue = if (showHint) 1f else 0f,
        animationSpec = tween(400),
        label = "panoHintAlpha",
    )
    val hintTransition = rememberInfiniteTransition(label = "panoHint")
    val nudge by hintTransition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(850, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "panoHintNudge",
    )

    Box(modifier = modifier.fillMaxSize().onSizeChanged { container = it }) {
        val current = shown
        if (container != IntSize.Zero && current != null) {
            when (val d = current.second) {
                PanoramaDecode.Single -> PanoramaSingleStrip(current.first, container, scrollState)
                is PanoramaDecode.Tiled -> PanoramaTiledStrip(current.first, d.info, container, scrollState)
            }
        }

        if (hintAlpha > 0.01f) {
            PanoramaHintArrow(
                icon = Icons.Default.ChevronLeft,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 12.dp)
                    .offset(x = (nudge * -5).dp)
                    .alpha(hintAlpha),
            )
            PanoramaHintArrow(
                icon = Icons.Default.ChevronRight,
                modifier = Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 12.dp)
                    .offset(x = (nudge * 5).dp)
                    .alpha(hintAlpha),
            )
        }
    }
}

/** The panorama decoded once, at most [panoramaSingleDecodeSize], and stretched to the screen's height. */
@Composable
private fun PanoramaSingleStrip(model: Any, container: IntSize, scrollState: ScrollState) {
    val context = LocalContext.current
    val cap = panoramaSingleDecodeSize(container)
    val request = remember(model, cap) { panoramaRequest(context, model, cap) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(scrollState),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.FillHeight,
            modifier = Modifier
                .fillMaxHeight()
                .wrapContentWidth(unbounded = true),
        )
    }
}

/**
 * The panorama strip laid out from the photo's own size, a modest decode of all of it underneath, and the
 * deep zoom tiles of the part on screen over it, which follow the scroll and are freed when this leaves.
 */
@Composable
private fun PanoramaTiledStrip(model: Any, info: DeepZoomInfo, container: IntSize, scrollState: ScrollState) {
    val context = LocalContext.current
    val strip = panoramaStripSize(info.upright, container)
    val base = panoramaBaseSize(info.upright, container)
    val request = remember(model, base) { panoramaRequest(context, model, base) }
    Box(
        modifier = Modifier
            .fillMaxSize()
            .horizontalScroll(scrollState),
        contentAlignment = Alignment.Center,
    ) {
        AsyncImage(
            model = request,
            contentDescription = null,
            contentScale = ContentScale.FillBounds,
            modifier = with(LocalDensity.current) { Modifier.size(strip.width.toDp(), strip.height.toDp()) },
        )
    }
    if (panoramaNeedsTiles(info.upright, container)) {
        val scale = panoramaScale(info.upright, container)
        // A right-to-left scroll starts at the strip's right end; the offset counts from its left end.
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        DeepZoomTiles(
            info = info,
            container = container,
            scale = { scale },
            offset = {
                val fromLeft = if (rtl) scrollState.maxValue - scrollState.value else scrollState.value
                panoramaOffset(info.upright, container, fromLeft)
            },
            modifier = Modifier.fillMaxSize(),
            steadyWhileSameTiles = true,
        )
    }
}

/** A decode of [model] that fits inside [size] and is never scaled up past the photo's own pixels. */
private fun panoramaRequest(context: Context, model: Any, size: IntSize): ImageRequest =
    ImageRequest.Builder(context)
        .data(model)
        .size(size.width, size.height)
        .scale(Scale.FIT)
        .precision(Precision.INEXACT)
        .build()

/** One edge arrow of the panorama "move to look around" hint — a chevron in a soft pill disc. */
@Composable
private fun PanoramaHintArrow(
    icon: ImageVector,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(PillBg)
            .border(0.5.dp, PillBorder, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            icon,
            contentDescription = null,
            tint = FgPrimary,
            modifier = Modifier.size(24.dp),
        )
    }
}

/** What a double tap on a video does: the outer thirds seek, the middle zooms as it does on a photo. */
internal enum class VideoDoubleTap { Back, Zoom, Forward }

/** How far one double tap on a video's side seeks. */
internal const val VIDEO_SEEK_STEP_MS = 10_000L

/** What a double tap at [x] across a viewer [width] px wide does on a video shown at [scale]: zoomed in, it zooms back out. */
internal fun videoDoubleTap(x: Float, width: Float, scale: Float): VideoDoubleTap = when {
    scale > 1f || width <= 0f -> VideoDoubleTap.Zoom
    x < width / 3f -> VideoDoubleTap.Back
    x > width * 2f / 3f -> VideoDoubleTap.Forward
    else -> VideoDoubleTap.Zoom
}

/** Where a seek of [deltaMs] from [positionMs] lands, inside the clip; [durationMs] is zero or less while not known. */
internal fun videoSeekTarget(positionMs: Long, deltaMs: Long, durationMs: Long): Long {
    val target = (positionMs + deltaMs).coerceAtLeast(0L)
    return if (durationMs > 0) target.coerceAtMost(durationMs) else target
}

/** The speeds a held side can play a video at, fastest first. */
internal val VIDEO_HOLD_SPEEDS = listOf(2f, 1.75f, 1.5f, 1.25f)

/**
 * The fastest hold speed at which a video of [fps] frames a second stays inside [decodableFps], the frame rate this
 * device's decoder is measured to keep up for its size; the full speed when either is not known. Switching speed
 * while held stalls the picture, so it is chosen once: a 4K 60 fps clip plays at 1.5x where it would stall at 2x.
 */
internal fun videoHoldSpeedFor(fps: Float, decodableFps: Double?): Float =
    if (fps <= 0f || decodableFps == null || decodableFps <= 0.0) {
        VIDEO_HOLD_SPEEDS.first()
    } else {
        VIDEO_HOLD_SPEEDS.firstOrNull { fps * it <= decodableFps } ?: VIDEO_HOLD_SPEEDS.last()
    }

/** The lowest frame rate this device's decoders are measured to reach for a [width] x [height] [mime] video, or null. */
internal fun decodableFrameRate(mime: String?, width: Int, height: Int): Double? {
    if (mime == null || width <= 0 || height <= 0) return null
    val key = "$mime $width x $height"
    decodableFrameRates[key]?.let { return it.takeIf { r -> r > 0.0 } }
    val found = runCatching {
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos
            .filter { !it.isEncoder && it.supportedTypes.any { t -> t.equals(mime, ignoreCase = true) } }
            .sortedByDescending { android.os.Build.VERSION.SDK_INT >= 29 && it.isHardwareAccelerated }
            .firstNotNullOfOrNull { info ->
                runCatching { info.getCapabilitiesForType(mime).videoCapabilities?.getAchievableFrameRatesFor(width, height)?.lower }
                    .getOrNull()
            }
    }.getOrNull()
    decodableFrameRates[key] = found ?: 0.0
    return found
}

/** What [decodableFrameRate] found per type and size; the codec list is slow to read on every hold. */
private val decodableFrameRates = java.util.concurrent.ConcurrentHashMap<String, Double>()

/** The speed a held side plays [player]'s current video at, by its size, frame rate and this device's decoder. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal fun videoHoldSpeedOf(player: ExoPlayer): Float {
    val format = player.videoFormat ?: return VIDEO_HOLD_SPEEDS.first()
    return videoHoldSpeedFor(format.frameRate, decodableFrameRate(format.sampleMimeType, format.width, format.height))
}

/** A held speed as the label writes it: 2, 1.75, 1.5 with the locale's decimal mark. */
internal fun videoHoldSpeedText(speed: Float, locale: java.util.Locale): String =
    java.text.DecimalFormat("0.##", java.text.DecimalFormatSymbols.getInstance(locale)).format(speed)

/** Whether holding a press at [x] on a video plays it faster: the outer thirds do, the middle keeps its long press. */
internal fun videoHoldPlaysFaster(x: Float, width: Float, scale: Float): Boolean =
    videoDoubleTap(x, width, scale) != VideoDoubleTap.Zoom

/** The "2x" label at the top while a held side plays the video faster, with the speed it plays at. */
@Composable
internal fun VideoHoldSpeedLabel(speed: Float?, modifier: Modifier = Modifier) {
    var last by remember { mutableStateOf(speed ?: VIDEO_HOLD_SPEEDS.first()) }
    if (speed != null) last = speed
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    Box(modifier = modifier.fillMaxSize().padding(top = 120.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(visible = speed != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(200))) {
            Row(
                modifier = Modifier
                    .pillSurface(PillBg, infoPillShape, border = PillBorder)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    stringResource(R.string.viewer_video_hold_speed, videoHoldSpeedText(last, locale)),
                    color = FgPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Icon(Icons.Default.FastForward, null, tint = FgPrimary, modifier = Modifier.size(20.dp))
            }
        }
    }
}

/** The seek label of a run of double taps on one side; [tick] restarts its timer on every tap. */
internal data class VideoSeekFlash(val forward: Boolean, val seconds: Int, val tick: Long)

/** The label after a double tap: a tap on the side whose label still shows adds a step, the other side starts over. */
internal fun nextVideoSeekFlash(shown: VideoSeekFlash?, forward: Boolean): VideoSeekFlash {
    val step = (VIDEO_SEEK_STEP_MS / 1000).toInt()
    val seconds = if (shown != null && shown.forward == forward) shown.seconds + step else step
    return VideoSeekFlash(forward, seconds, (shown?.tick ?: 0L) + 1)
}

/** The "10 s" label on the side a double tap seeked to, gone shortly after the last tap. */
@Composable
internal fun VideoSeekFlashLabel(flash: VideoSeekFlash?, onDone: () -> Unit, modifier: Modifier = Modifier) {
    LaunchedEffect(flash?.tick) {
        if (flash != null) {
            delay(VIDEO_SEEK_FLASH_MS)
            onDone()
        }
    }
    var last by remember { mutableStateOf(flash) }
    if (flash != null) last = flash
    val shown = last ?: return
    Box(
        modifier = modifier.fillMaxSize().padding(horizontal = 32.dp),
        contentAlignment = if (shown.forward) Alignment.CenterEnd else Alignment.CenterStart,
    ) {
        AnimatedVisibility(visible = flash != null, enter = fadeIn(tween(120)), exit = fadeOut(tween(250))) {
            Row(
                modifier = Modifier
                    .pillSurface(PillBg, infoPillShape, border = PillBorder)
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (!shown.forward) {
                    Icon(Icons.Default.FastRewind, null, tint = FgPrimary, modifier = Modifier.size(20.dp))
                }
                Text(
                    stringResource(R.string.viewer_video_seek_seconds, shown.seconds),
                    color = FgPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                if (shown.forward) {
                    Icon(Icons.Default.FastForward, null, tint = FgPrimary, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

private const val VIDEO_SEEK_FLASH_MS = 700L
