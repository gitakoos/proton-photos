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

import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import eu.akoos.photos.R
import eu.akoos.photos.data.details.DriveNodeFacts
import eu.akoos.photos.data.details.SignaturePart
import eu.akoos.photos.data.details.SignatureState
import eu.akoos.photos.data.details.detailsFileName
import eu.akoos.photos.data.details.exactBytes
import eu.akoos.photos.data.details.signatureState
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.presentation.common.ShimmerTextLine
import eu.akoos.photos.presentation.theme.ErrorColor
import eu.akoos.photos.presentation.theme.FgDim
import eu.akoos.photos.presentation.theme.FgMute
import eu.akoos.photos.presentation.theme.FgPrimary
import eu.akoos.photos.presentation.theme.Line2
import eu.akoos.photos.presentation.theme.StatusSynced
import kotlinx.coroutines.launch

/**
 * The Drive facts of [cloud], read once its details page shows; [DriveDetailsState.None] for a photo not on Drive.
 * Until its own read starts, the state another photo left reads as this one loading.
 */
@Composable
internal fun driveDetails(cloud: CloudPhoto?): DriveDetailsState {
    if (cloud == null || cloud.volumeId.isBlank() || cloud.linkId.isBlank()) return DriveDetailsState.None
    val viewModel: DriveDetailsViewModel = hiltViewModel()
    LaunchedEffect(cloud.volumeId, cloud.linkId) { viewModel.load(cloud.volumeId, cloud.linkId) }
    val state by viewModel.state.collectAsState()
    return state.takeIf { it.key == driveDetailsKey(cloud.volumeId, cloud.linkId) } ?: DriveDetailsState.Loading(driveDetailsKey(cloud.volumeId, cloud.linkId))
}

/**
 * One quiet line on whether Drive's signatures on the photo held and whose they are, or naming what failed.
 * Its place is kept while the facts load, so the rows below stay still.
 */
@Composable
internal fun DetailsSignatureBanner(drive: DriveDetailsState) {
    val state = (drive as? DriveDetailsState.Loaded)?.let { signatureState(it.facts) }
    if (state == null) {
        if (drive is DriveDetailsState.Loading) BannerPlace()
        return
    }
    val text = when (state) {
        is SignatureState.Verified ->
            stringResource(R.string.details_signature_verified, state.by ?: stringResource(R.string.details_signature_anonymous))
        is SignatureState.Unverified -> stringResource(
            R.string.details_signature_unverified,
            state.failed.map { stringResource(it.labelRes()) }.joinToString(", "),
        )
    }
    Row(modifier = Modifier.fillMaxWidth().heightIn(min = BANNER_HEIGHT), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (state is SignatureState.Verified) Icons.Outlined.Lock else Icons.Outlined.Info,
            contentDescription = null,
            tint = if (state is SignatureState.Verified) StatusSynced else ErrorColor,
            modifier = Modifier.size(16.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, color = FgDim, fontSize = 12.5.sp)
    }
}

/** The banner's place while Drive is asked, as tall as the two lines the signer's line takes on a phone. */
@Composable
private fun BannerPlace() {
    Text(
        " ",
        fontSize = 12.5.sp, minLines = 2,
        modifier = Modifier.fillMaxWidth().heightIn(min = BANNER_HEIGHT).clearAndSetSemantics { },
    )
}

private val BANNER_HEIGHT = 44.dp

private fun SignaturePart.labelRes(): Int = when (this) {
    SignaturePart.KEY -> R.string.details_signature_part_key
    SignaturePart.NAME -> R.string.details_signature_part_name
    SignaturePart.CONTENT -> R.string.details_signature_part_content
}

/**
 * The Advanced details of a Drive photo, folded until opened: its exact sizes, digest, Easy Switch mark and
 * uid, and the two downloads of its details as JSON, saved where the user picks. Nothing for a photo not on Drive.
 */
@Composable
internal fun DetailsAdvancedSection(drive: DriveDetailsState, fileName: String) {
    if (drive !is DriveDetailsState.Loading && drive !is DriveDetailsState.Loaded) return
    var open by rememberSaveable { mutableStateOf(false) }
    val facts = (drive as? DriveDetailsState.Loaded)?.facts
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable { open = !open }
                .padding(bottom = 6.dp, top = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.details_advanced).uppercase(),
                color = FgMute, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp, modifier = Modifier.weight(1f),
            )
            val turn by animateFloatAsState(if (open) 180f else 0f, label = "advancedChevron")
            Icon(Icons.Default.KeyboardArrowDown, contentDescription = null, tint = FgMute, modifier = Modifier.size(18.dp).rotate(turn))
        }
        if (open) {
            DetailsCard { if (facts != null) AdvancedRows(facts, fileName) else AdvancedSkeleton() }
        }
    }
}

@Composable
private fun AdvancedRows(facts: DriveNodeFacts, fileName: String) {
    val locale = LocalLocale.current.platformLocale
    val revision = facts.activeRevision
    revision?.storageSize?.let { MetaRow(stringResource(R.string.details_size_bytes), exactBytes(it, locale)) }
    revision?.claimedSize?.let { MetaRow(stringResource(R.string.details_original_size_bytes), exactBytes(it, locale)) }
    revision?.sha1?.let { MetaRowWrap(stringResource(R.string.details_sha1), it, mono = true) }
    revision?.isImported?.let {
        MetaRow(stringResource(R.string.details_easy_switch), stringResource(if (it) R.string.details_yes else R.string.details_no))
    }
    MetaRowWrap(stringResource(R.string.details_uid), facts.uid, mono = true)
    DetailsDownloadRow(facts, facts.name ?: fileName)
}

/** The Advanced rows while Drive is asked, each in its place; a row Drive has no value for goes when it answers. */
@Composable
private fun AdvancedSkeleton() {
    MetaSkeletonRow(stringResource(R.string.details_size_bytes), short = true)
    MetaSkeletonRow(stringResource(R.string.details_original_size_bytes), short = true)
    MetaSkeletonRow(stringResource(R.string.details_sha1), lines = 2)
    MetaSkeletonRow(stringResource(R.string.details_easy_switch), short = true)
    MetaSkeletonRow(stringResource(R.string.details_uid), lines = 2)
    DetailsDownloadRow(null, "")
}

/** Download details: the full data or the copy without names and addresses, each saved where the user picks. */
@Composable
private fun DetailsDownloadRow(facts: DriveNodeFacts?, name: String) {
    val viewModel: DriveDetailsViewModel = hiltViewModel()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var sensitive by rememberSaveable { mutableStateOf(true) }
    val savedText = stringResource(R.string.details_saved)
    val failedText = stringResource(R.string.details_save_failed)
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null || facts == null) return@rememberLauncherForActivityResult
        saving = true
        scope.launch {
            val written = viewModel.save(facts, uri, sensitive)
            saving = false
            Toast.makeText(context, if (written) savedText else failedText, Toast.LENGTH_SHORT).show()
        }
    }
    val pick = { withNames: Boolean ->
        sensitive = withNames
        picker.launch(detailsFileName(name, withNames))
    }
    // The two choices take a line of their own under the label, so a long translation never squeezes them.
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp)) {
        Text(stringResource(R.string.details_download), color = FgMute, fontSize = 13.sp)
        Row(
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val ready = facts != null && !saving
            SaveChip(stringResource(R.string.details_full_data), enabled = ready, modifier = Modifier.weight(1f)) { pick(true) }
            SaveChip(stringResource(R.string.details_no_sensitive), enabled = ready, modifier = Modifier.weight(1f)) { pick(false) }
        }
    }
}

@Composable
private fun SaveChip(label: String, enabled: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(50)
    Box(
        modifier = modifier
            .heightIn(min = 36.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(shape)
            .border(0.5.dp, Line2, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = FgPrimary, fontSize = 12.sp, textAlign = TextAlign.Center)
    }
}

/** A row whose value wraps instead of being cut, and can be selected: an address, a digest, a uid. */
@Composable
internal fun MetaRowWrap(label: String, value: String, mono: Boolean = false) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(label, color = FgMute, fontSize = 13.sp, modifier = Modifier.weight(0.4f))
        SelectionContainer(modifier = Modifier.weight(0.6f)) {
            Text(
                value,
                color = if (mono) FgDim else FgPrimary,
                fontSize = if (mono) 12.sp else 13.sp,
                fontWeight = if (mono) FontWeight.Normal else FontWeight.Medium,
                fontFamily = if (mono) FontFamily.Monospace else null,
                textAlign = TextAlign.End,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/** One details row as [cell] has it: its value, a skeleton of the same height, or nothing. */
@Composable
internal fun MetaCellRow(label: String, cell: DetailsCell?, wrap: Boolean = false) {
    when (cell) {
        null -> Unit
        DetailsCell.Loading -> MetaSkeletonRow(label)
        is DetailsCell.Shown -> if (wrap) MetaRowWrap(label, cell.text) else MetaRow(label, cell.text)
    }
}

/** A row whose value is still to come: its label, and a shimmer where the value goes, as tall as [lines] of it. */
@Composable
internal fun MetaSkeletonRow(label: String, short: Boolean = false, lines: Int = 1) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = FgMute, fontSize = 13.sp, modifier = Modifier.weight(0.4f))
        Box(modifier = Modifier.weight(0.6f)) {
            // An unseen value of the row's own type holds the height a value takes.
            Text(
                List(lines) { "\u00a0" }.joinToString("\n"),
                color = Color.Transparent, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                modifier = Modifier.fillMaxWidth(),
            )
            Column(
                modifier = Modifier.matchParentSize(),
                verticalArrangement = Arrangement.SpaceEvenly,
                horizontalAlignment = Alignment.End,
            ) {
                repeat(lines) { ShimmerTextLine(widthFraction = if (short) 0.4f else 0.7f, height = 11.dp) }
            }
        }
    }
}
