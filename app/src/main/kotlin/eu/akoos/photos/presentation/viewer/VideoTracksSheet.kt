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

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.akoos.photos.R
import eu.akoos.photos.presentation.common.AppModalSheet
import eu.akoos.photos.presentation.common.sheetPageTransition
import eu.akoos.photos.presentation.theme.Accent
import eu.akoos.photos.presentation.theme.FgDim
import eu.akoos.photos.presentation.theme.FgMute
import eu.akoos.photos.presentation.theme.FgPrimary
import eu.akoos.photos.presentation.theme.SheetBg

private enum class TracksPage(val depth: Int) { Main(0), Audio(1), Subtitles(1), Size(1) }

/** Audio, Subtitles and Subtitle size, each a page of its own inside one sheet, like the details sheet. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun VideoTracksSheet(state: VideoTracksState, onLoadFile: () -> Unit, onDismiss: () -> Unit) {
    var pages by remember { mutableStateOf(listOf(TracksPage.Main)) }
    val back = { pages = pages.dropLast(1).ifEmpty { listOf(TracksPage.Main) } }
    val push = { page: TracksPage -> pages = pages + page }
    AppModalSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = SheetBg,
        scrimColor = Color.Black.copy(alpha = 0.5f),
        onBackStep = { (pages.size > 1).also { stepped -> if (stepped) back() } },
    ) {
        val list = state.list
        val resources = LocalResources.current
        val mono = stringResource(R.string.video_tracks_mono)
        val stereo = stringResource(R.string.video_tracks_stereo)
        val failed = stringResource(R.string.video_track_failed)
        val off = stringResource(R.string.video_tracks_off)
        val inVideo = stringResource(R.string.video_tracks_in_video)
        val beside = stringResource(R.string.video_tracks_beside)
        val number = { n: Int -> resources.getString(R.string.video_tracks_numbered, n) }
        val audioName = { a: AudioTrack -> trackName(a.title, a.language, a.ordinal, number) }
        val audioDetail = { a: AudioTrack ->
            val layout = when (a.channels) {
                1 -> mono
                2 -> stereo
                else -> surroundLayout(a.channels)
            }
            val codec = listOfNotNull(audioCodecName(a.mimeType).takeIf { it.isNotEmpty() }, layout).joinToString(", ")
            if (a.playable) codec else listOf(codec, failed).filter { it.isNotEmpty() }.joinToString(" · ")
        }
        val subtitleName = { s: SubtitleTrack ->
            val name = s.file?.name ?: trackName(s.title, s.language, s.ordinal, number)
            if (s.forced && s.file == null) resources.getString(R.string.video_tracks_forced, name) else name
        }
        val subtitleDetail = { s: SubtitleTrack ->
            when {
                !s.playable -> failed
                s.file == null -> inVideo
                s.file.picked -> ""
                else -> beside
            }
        }
        val sizeName = @Composable { size: SubtitleSize ->
            stringResource(
                when (size) {
                    SubtitleSize.SMALL -> R.string.video_tracks_small
                    SubtitleSize.MEDIUM -> R.string.video_tracks_medium
                    SubtitleSize.LARGE -> R.string.video_tracks_large
                },
            )
        }
        AnimatedContent(
            targetState = pages.last(),
            transitionSpec = { sheetPageTransition(forward = targetState.depth > initialState.depth) },
            label = "tracksPage",
        ) { page ->
            when (page) {
                TracksPage.Main -> DetailsPageFrame {
                    DetailsPageHeader(stringResource(R.string.video_tracks))
                    DetailsCard {
                        TracksNavRow(stringResource(R.string.video_tracks_audio), list.selectedAudio?.let(audioName).orEmpty()) {
                            push(TracksPage.Audio)
                        }
                        DetailsDivider()
                        TracksNavRow(stringResource(R.string.video_tracks_subtitles), list.selectedSubtitle?.let(subtitleName) ?: off) {
                            push(TracksPage.Subtitles)
                        }
                        DetailsDivider()
                        TracksNavRow(stringResource(R.string.video_tracks_size), sizeName(state.prefs.size)) {
                            push(TracksPage.Size)
                        }
                    }
                }
                TracksPage.Audio -> DetailsPageFrame {
                    DetailsPageHeader(stringResource(R.string.video_tracks_audio), onBack = back)
                    DetailsCard {
                        list.audio.forEachIndexed { i, a ->
                            if (i > 0) DetailsDivider()
                            TracksChoiceRow(audioName(a), audioDetail(a), a.selected, a.playable) { state.pickAudio(a) }
                        }
                    }
                }
                TracksPage.Subtitles -> DetailsPageFrame {
                    DetailsPageHeader(stringResource(R.string.video_tracks_subtitles), onBack = back)
                    DetailsCard {
                        TracksChoiceRow(off, "", list.selectedSubtitle == null, enabled = true) { state.pickSubtitle(null) }
                        list.subtitles.forEach { s ->
                            DetailsDivider()
                            TracksChoiceRow(subtitleName(s), subtitleDetail(s), s.selected, s.playable) { state.pickSubtitle(s) }
                        }
                        DetailsDivider()
                        TracksLoadRow(stringResource(R.string.video_tracks_load), onLoadFile)
                    }
                }
                TracksPage.Size -> DetailsPageFrame {
                    DetailsPageHeader(stringResource(R.string.video_tracks_size), onBack = back)
                    DetailsCard {
                        SubtitleSize.entries.forEachIndexed { i, size ->
                            if (i > 0) DetailsDivider()
                            TracksChoiceRow(sizeName(size), "", state.prefs.size == size, enabled = true) { state.pickSize(size) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TracksNavRow(label: String, value: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(label, color = FgPrimary, fontSize = 15.sp, modifier = Modifier.weight(1f))
        Text(
            value,
            color = FgDim, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 160.dp),
        )
        Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = FgMute, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun TracksChoiceRow(label: String, detail: String, selected: Boolean, enabled: Boolean, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .alpha(if (enabled) 1f else 0.5f)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
            colors = RadioButtonDefaults.colors(
                selectedColor = Accent,
                unselectedColor = FgMute,
                disabledSelectedColor = FgMute,
                disabledUnselectedColor = FgMute,
            ),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(label, color = FgPrimary, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail.isNotEmpty()) Text(detail, color = FgMute, fontSize = 12.5.sp)
        }
    }
}

@Composable
private fun TracksLoadRow(label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Icon(Icons.Outlined.Description, contentDescription = null, tint = Accent, modifier = Modifier.padding(2.dp).size(20.dp))
        Text(label, color = Accent, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}
