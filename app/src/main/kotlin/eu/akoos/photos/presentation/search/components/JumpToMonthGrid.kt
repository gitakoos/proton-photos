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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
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
import eu.akoos.photos.presentation.gallery.rememberStoreThumbnailUrl
import eu.akoos.photos.presentation.gallery.rememberSeamlessGrid
import eu.akoos.photos.presentation.theme.AppColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * One bucket per (year, month) combination — used by [JumpToMonthGrid] to render the
 * search empty-state's month-picker. [coverItem] is the most-recent photo in that
 * month, which we use as the tile thumbnail.
 */
data class MonthBucket(
    val year: Int,
    val month: Int,           // 1-12 (NOT the Calendar.MONTH ordinal)
    val coverItem: GalleryItem,
    val count: Int,
)

/**
 * Groups the merged gallery into year+month buckets, newest-first, dropping empty months.
 *
 * The picker only surfaces months the user actually has photos in, so cycling through
 * a freshly synced library never opens an empty filter view. [coverItem] picks the most
 * recent capture per month — that's almost always the most "memorable" thumbnail.
 */
fun buildMonthBuckets(items: List<GalleryItem>): List<MonthBucket> {
    if (items.isEmpty()) return emptyList()
    val cal = Calendar.getInstance()
    return items
        .groupBy { item ->
            cal.timeInMillis = item.captureTimeMs
            cal.get(Calendar.YEAR) to (cal.get(Calendar.MONTH) + 1)
        }
        .map { (key, bucketItems) ->
            val (year, month) = key
            // Cover = newest item in the month — sortedByDescending so [first] is the most recent.
            val cover = bucketItems.maxByOrNull { it.captureTimeMs } ?: bucketItems.first()
            MonthBucket(year = year, month = month, coverItem = cover, count = bucketItems.size)
        }
        .sortedWith(compareByDescending<MonthBucket> { it.year }.thenByDescending { it.month })
}

/**
 * Section header for the search empty-state's month picker. Split out from the row tiles so the
 * parent [androidx.compose.foundation.lazy.LazyColumn] can host the header and each tile row as
 * separate list items, which lets a position-based scrubber scrub through the months.
 */
@Composable
fun JumpToMonthHeader(modifier: Modifier = Modifier) {
    val colors = AppColors.current
    Text(
        text = stringResource(R.string.search_section_jump_to_month),
        color = colors.fgPrimary,
        fontSize = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = (-0.3).sp,
        modifier = modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 10.dp),
    )
}

/**
 * One row of up to three month tiles. Hosted as a standalone list item by the parent
 * [androidx.compose.foundation.lazy.LazyColumn] so the month picker scrolls (and scrubs) as
 * granular items rather than one tall block. The bottom padding stands in for the inter-row
 * spacing the single-block layout used to get from a shared vertical arrangement.
 */
@Composable
fun MonthTileRow(
    row: List<MonthBucket>,
    onMonthClick: (year: Int, month: Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    // The tiles lay out exactly as the results grid does, so a tile is the same size here as there.
    val seamless = rememberSeamlessGrid()
    val gap = if (seamless) 2.dp else 4.dp
    Row(
        horizontalArrangement = Arrangement.spacedBy(gap),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (seamless) 0.dp else 6.dp)
            .padding(bottom = gap),
    ) {
        row.forEach { bucket ->
            MonthTile(
                bucket = bucket,
                corner = if (seamless) 0.dp else 10.dp,
                onClick = { onMonthClick(bucket.year, bucket.month) },
                modifier = Modifier.weight(1f),
            )
        }
        // Pad the trailing row with invisible weight-1 spacers so the last tiles
        // don't stretch across the full width when the row isn't full.
        repeat(3 - row.size) {
            Box(modifier = Modifier.weight(1f))
        }
    }
}

/** [MonthTileRow] while the library loads: three shimmering tiles in the same places. */
@Composable
fun MonthTileRowSkeleton(modifier: Modifier = Modifier) {
    val seamless = rememberSeamlessGrid()
    val gap = if (seamless) 2.dp else 4.dp
    Row(
        horizontalArrangement = Arrangement.spacedBy(gap),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = if (seamless) 0.dp else 6.dp)
            .padding(bottom = gap),
    ) {
        repeat(3) {
            ShimmerBox(modifier = Modifier.weight(1f).aspectRatio(1f), cornerRadius = if (seamless) 0.dp else 10.dp)
        }
    }
}

@Composable
private fun MonthTile(
    bucket: MonthBucket,
    corner: Dp,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = AppColors.current
    val storeUrl by rememberStoreThumbnailUrl((bucket.coverItem as? GalleryItem.CloudOnly)?.cloud?.linkId)
    val imageModel: Any? = when (val item = bucket.coverItem) {
        is GalleryItem.LocalOnly -> android.net.Uri.parse(item.local.uri)
        is GalleryItem.Synced    -> android.net.Uri.parse(item.local.uri)
        is GalleryItem.CloudOnly -> storeUrl ?: item.cloud.thumbnailUrl
    }
    val label = remember(bucket.year, bucket.month) {
        val cal = Calendar.getInstance().apply {
            set(Calendar.YEAR, bucket.year)
            set(Calendar.MONTH, bucket.month - 1)
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val locale = Locale.getDefault()
        SimpleDateFormat(android.text.format.DateFormat.getBestDateTimePattern(locale, "yMMM"), locale).format(cal.time)
    }

    Box(
        modifier = modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(corner))
            .background(colors.bg2)
            .clickable(onClick = onClick),
    ) {
        AsyncImage(
            model = imageModel,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        // Bottom gradient + label band — same legibility treatment the gallery's
        // "on this day" tiles use. The caption sits inside the tile to keep the
        // grid visually tight; a separate Text below the tile would balloon the
        // row height without a clear reading hierarchy.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(42.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        listOf(Color.Transparent, Color.Black.copy(alpha = 0.7f)),
                    ),
                ),
        )
        Text(
            text = label,
            color = Color.White,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(horizontal = 8.dp, vertical = 6.dp),
        )
    }
}
