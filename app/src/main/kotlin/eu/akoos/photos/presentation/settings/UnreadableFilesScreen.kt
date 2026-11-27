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


package eu.akoos.photos.presentation.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.akoos.photos.R
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.presentation.common.FloatingHeader
import eu.akoos.photos.presentation.common.PrimaryButton
import eu.akoos.photos.presentation.common.SecondaryButton
import eu.akoos.photos.presentation.common.floatingHeaderContentTopPadding
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import eu.akoos.photos.presentation.settings.components.NavRow
import eu.akoos.photos.presentation.settings.components.SettingsCard
import eu.akoos.photos.presentation.theme.AppColors
import eu.akoos.photos.presentation.util.dayMonthYearFormat
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/** A row's line under its name, as the desktop writes it: the capture date when known, the reason, the state. */
internal fun unreadableFileLine(captureTimeMs: Long, reason: String, state: String, dateFormat: DateFormat): String =
    listOfNotNull(captureTimeMs.takeIf { it > 0L }?.let { dateFormat.format(Date(it)) }, reason, state)
        .joinToString(" · ")

/** The words the list uses for a [UnreadableReason]. */
@Composable
internal fun unreadableReasonLabel(reason: UnreadableReason): String = stringResource(
    when (reason) {
        UnreadableReason.NO_PICTURE -> R.string.unreadable_reason_no_picture
        UnreadableReason.TOO_LARGE -> R.string.unreadable_reason_too_large
        UnreadableReason.UNDECODABLE -> R.string.unreadable_reason_undecodable
        UnreadableReason.WAITS_FOR_CONNECTION -> R.string.unreadable_reason_waits_connection
        UnreadableReason.UNREADABLE -> R.string.unreadable_reason_unreadable
    },
)

/** The row that opens the list of files that could not be read, with its count, shown while it holds any. */
@Composable
fun UnreadableFilesRow(onOpen: () -> Unit, viewModel: UnreadableFilesViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    if (state.files.isEmpty()) return
    Spacer(Modifier.height(20.dp))
    SettingsCard {
        NavRow(
            label = stringResource(R.string.unreadable_files_title),
            description = pluralStringResource(
                R.plurals.unreadable_files_count,
                state.files.size,
                NumberFormat.getIntegerInstance().format(state.files.size),
            ),
            onClick = onOpen,
        )
    }
}

/**
 * The files the face scan or the search index could not read, reached from the Face recognition and the
 * search settings pages: each one's name, and on one line its capture date, why in plain words, and whether
 * it waits for another try or is skipped. Tapping one opens it in the viewer;
 * Skip settles a waiting one for good, Try again has the next pass read it. Goes back on its own once the
 * list is empty.
 */
@Composable
fun UnreadableFilesScreen(
    onBack: () -> Unit,
    onOpenPhoto: (items: List<GalleryItem>, index: Int) -> Unit,
    viewModel: UnreadableFilesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val colors = AppColors.current
    val glass = rememberGlassBackdrop(colors.pageBg)
    // A skip keeps its row, so only a list empty on opening or after Try again goes back.
    var leaveWhenEmpty by remember { mutableStateOf(true) }
    LaunchedEffect(state.loading, state.files.isEmpty(), leaveWhenEmpty) {
        if (leaveWhenEmpty && !state.loading && state.files.isEmpty()) onBack()
    }
    Box(modifier = Modifier.fillMaxSize().background(colors.pageBg)) {
        Box(Modifier.fillMaxSize().glassSource(glass)) {
            val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            LazyColumn(
                contentPadding = PaddingValues(
                    start = 20.dp,
                    end = 20.dp,
                    top = floatingHeaderContentTopPadding(),
                    bottom = 32.dp + navBottom,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                modifier = Modifier.fillMaxSize(),
            ) {
                itemsIndexed(state.files, key = { _, file -> file.photoKey }) { index, file ->
                    UnreadableFileEntry(
                        file = file,
                        onOpen = { onOpenPhoto(state.files.map { it.item }, index) },
                        onSkip = {
                            leaveWhenEmpty = false
                            viewModel.skip(file)
                        },
                        onTryAgain = {
                            leaveWhenEmpty = true
                            viewModel.tryAgain(file)
                        },
                    )
                }
            }
        }
        FloatingHeader(backdrop = glass, title = stringResource(R.string.unreadable_files_title), onBack = onBack)
    }
}

@Composable
private fun UnreadableFileEntry(
    file: UnreadableFileUi,
    onOpen: () -> Unit,
    onSkip: () -> Unit,
    onTryAgain: () -> Unit,
) {
    val colors = AppColors.current
    SettingsCard {
        Column(modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(16.dp)) {
            Text(
                file.name,
                color = colors.fgPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(Modifier.height(2.dp))
            val dateFormat = remember { dayMonthYearFormat() }
            Text(
                unreadableFileLine(
                    file.item.captureTimeMs,
                    unreadableReasonLabel(file.reason),
                    stringResource(if (file.waiting) R.string.unreadable_state_waiting else R.string.unreadable_state_skipped),
                    dateFormat,
                ),
                color = colors.fgMute,
                fontSize = 12.5.sp,
            )
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.fillMaxWidth()) {
                if (file.waiting) {
                    SecondaryButton(
                        label = stringResource(R.string.unreadable_skip),
                        onClick = onSkip,
                        modifier = Modifier.weight(1f),
                    )
                }
                PrimaryButton(
                    label = stringResource(R.string.unreadable_try_again),
                    onClick = onTryAgain,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}
