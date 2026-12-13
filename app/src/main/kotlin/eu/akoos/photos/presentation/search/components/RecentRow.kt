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

package eu.akoos.photos.presentation.search.components

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil.compose.AsyncImage
import eu.akoos.photos.R
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.presentation.common.ShimmerBox
import eu.akoos.photos.presentation.gallery.LocalThumbnailUrls
import eu.akoos.photos.presentation.gallery.rememberSeamlessGrid
import eu.akoos.photos.presentation.theme.AppColors

/**
 * "Recent" section of the Search empty state.
 *
 * Renders the first 6 of [items] as a non-scrollable 3-column × 2-row grid. No
 * horizontal scrolling — only the freshest 6 photos surface, so the user gets a
 * quick at-a-glance shortcut to the newest captures without flicking through a
 * carousel.
 *
 * Caller is responsible for hiding this composable when [items] is empty.
 */
@Composable
fun RecentRow(
    items: List<GalleryItem>,
    onPhotoClick: (items: List<GalleryItem>, index: Int) -> Unit,
) {
    val colors = AppColors.current
    val six = items.take(6)
    RecentFrame(count = six.size) { index, corner, modifier ->
        RecentTile(
            item = six[index],
            placeholderBg = colors.cardBg,
            corner = corner,
            onClick = { onPhotoClick(six, index) },
            modifier = modifier,
        )
    }
}

/** [RecentRow] while the library loads: its heading and six shimmering tiles where the photos will be. */
@Composable
fun RecentRowSkeleton() {
    RecentFrame(count = 6) { _, corner, modifier -> ShimmerBox(modifier = modifier, cornerRadius = corner) }
}

@Composable
private fun RecentFrame(count: Int, tile: @Composable (index: Int, corner: Dp, modifier: Modifier) -> Unit) {
    val colors = AppColors.current
    // The tiles lay out exactly as the results grid does (its side margin, gap and corner, edge to edge
    // when seamless), so a photo is the same size whether the page is idle or showing results.
    val seamless = rememberSeamlessGrid()
    val gap = if (seamless) 2.dp else 4.dp
    val side = if (seamless) 0.dp else 6.dp
    val corner = if (seamless) 0.dp else 10.dp

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = side)
            .padding(top = 8.dp, bottom = 16.dp),
    ) {
        // The heading keeps the 14dp the other sections of this page start their text at.
        Text(
            text = stringResource(R.string.search_section_recent),
            color = colors.fgPrimary,
            fontSize = 18.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            modifier = Modifier.padding(start = 14.dp - side, top = 6.dp, bottom = 10.dp),
        )
        // Two rows of three, each cell weight(1f) so the tiles scale evenly with the screen width.
        val rows = (0 until count).chunked(3)
        for ((rowIdx, row) in rows.withIndex()) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(gap),
            ) {
                for (i in 0 until 3) {
                    val index = row.getOrNull(i)
                    if (index != null) {
                        tile(index, corner, Modifier.weight(1f).aspectRatio(1f))
                    } else {
                        // Pad the trailing row so the remaining tiles don't stretch sideways.
                        Box(modifier = Modifier.weight(1f).aspectRatio(1f))
                    }
                }
            }
            if (rowIdx < rows.lastIndex) Spacer(modifier = Modifier.height(gap))
        }
    }
}

@Composable
private fun RecentTile(
    item: GalleryItem,
    placeholderBg: Color,
    corner: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val imageModel: Any? = when (item) {
        is GalleryItem.LocalOnly -> android.net.Uri.parse(item.local.uri)
        is GalleryItem.Synced    -> android.net.Uri.parse(item.local.uri)
        is GalleryItem.CloudOnly ->
            LocalThumbnailUrls.current.value[item.cloud.linkId] ?: item.cloud.thumbnailUrl
    }
    val mimeType = when (item) {
        is GalleryItem.LocalOnly -> item.local.mimeType
        is GalleryItem.Synced    -> item.local.mimeType
        is GalleryItem.CloudOnly -> item.cloud.mimeType
    }
    val isVideo = mimeType.startsWith("video/")
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(corner))
            .background(placeholderBg)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = imageModel,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        if (isVideo) {
            Box(
                modifier = Modifier
                    .padding(8.dp)
                    .align(Alignment.BottomEnd)
                    .background(Color.Black.copy(alpha = 0.55f), CircleShape)
                    .padding(4.dp),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.Default.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.padding(0.dp).clip(CircleShape),
                )
            }
        }
    }
}
