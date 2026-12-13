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

package eu.akoos.photos.presentation.whatsnew

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.automirrored.filled.Sort
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Smartphone
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.LocalTextStyle
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import androidx.datastore.preferences.core.edit
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.BuildConfig
import eu.akoos.photos.R
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.presentation.common.floatingHeaderContentTopPadding
import eu.akoos.photos.presentation.common.FloatingHeader
import eu.akoos.photos.presentation.common.glassSource
import eu.akoos.photos.presentation.common.rememberGlassBackdrop
import eu.akoos.photos.presentation.theme.AppColors
import eu.akoos.photos.presentation.theme.PillBg
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Persists the one-time "What's new" dismissal. [markSeen] writes the current versionCode to
 * [SettingsKeys.WHATS_NEW_SEEN_VERSION] so the screen can never reappear for this version. The
 * screen calls it on every exit (Got-it or back), so whichever path the user takes out of the
 * screen settles the gate.
 */
@HiltViewModel
class WhatsNewViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
) : ViewModel() {
    fun markSeen() {
        viewModelScope.launch {
            context.settingsDataStore.edit {
                it[SettingsKeys.WHATS_NEW_SEEN_VERSION] = BuildConfig.VERSION_CODE
            }
        }
    }
}

/** Height of a [WhatsNewCard] around its text: the 14dp padding above and below and the 2dp title gap. */
private val WhatsNewCardChrome: Dp = 30.dp

private const val FEATURES_PAGE_URL = "https://www.photosforproton.eu/features/"

/** The features link atop the first page and under the last page's cards, at a text button's minimum height. */
private val WhatsNewFeaturesLinkHeight: Dp = 40.dp

/** Fewest contiguous pages that hold cards of [heights], balanced so six equal cards read as 3 + 3, not 5 + 1. */
internal fun packFeaturePages(heights: List<Dp>, pageHeight: Dp, spacing: Dp): List<IntRange> {
    val n = heights.size
    if (n == 0) return emptyList()
    fun span(from: Int, until: Int): Float =
        (from until until).sumOf { heights[it].value.toDouble() }.toFloat() + spacing.value * (until - from - 1)
    var pageCount = 1
    var used = heights[0].value
    for (i in 1 until n) {
        val next = used + spacing.value + heights[i].value
        if (next <= pageHeight.value) used = next else { pageCount++; used = heights[i].value }
    }
    // best[k][i]: the first i cards on k pages, scored by (tallest page, sum of squared page heights).
    val inf = Pair(Float.MAX_VALUE, Float.MAX_VALUE)
    val best = Array(pageCount + 1) { Array(n + 1) { inf } }
    val cut = Array(pageCount + 1) { IntArray(n + 1) }
    best[0][0] = Pair(0f, 0f)
    for (k in 1..pageCount) {
        for (i in k..n) {
            for (j in k - 1 until i) {
                val prev = best[k - 1][j]
                if (prev == inf) continue
                val h = span(j, i)
                val score = Pair(maxOf(prev.first, h), prev.second + h * h)
                val cur = best[k][i]
                if (score.first < cur.first || (score.first == cur.first && score.second < cur.second)) {
                    best[k][i] = score
                    cut[k][i] = j
                }
            }
        }
    }
    val pages = ArrayDeque<IntRange>()
    var end = n
    for (k in pageCount downTo 1) {
        val start = cut[k][end]
        pages.addFirst(start until end)
        end = start
    }
    return pages.toList()
}

/** Rough on-screen height of a section label plus the gap to the first card under it, subtracted from
 *  a page before its cards are packed so a labeled page holds one fewer card than a bare one. */
private val WhatsNewSectionHeaderHeight: Dp = 40.dp

/** One packed page of feature cards: the section label to draw above them (null when the release is
 *  not split into sections), and the cards on that page. */
internal class WhatsNewFeaturePage(val headerRes: Int?, val features: List<WhatsNewFeature>)

/** Pages a release's cards by measured height; each category starts a labeled page, the lead packs with the first card, the closing line with the last. */
internal fun categoryFeaturePages(
    release: WhatsNewRelease,
    cardHeights: List<Dp>,
    pageHeight: Dp,
    spacing: Dp,
    headerHeight: Dp,
    closingHeight: Dp = 0.dp,
    leadHeight: Dp = 0.dp,
): List<WhatsNewFeaturePage> {
    val heights = cardHeights.toMutableList()
    if (leadHeight > 0.dp && heights.isNotEmpty()) heights[0] += leadHeight + spacing
    if (closingHeight > 0.dp && heights.isNotEmpty()) heights[heights.lastIndex] += spacing + closingHeight
    val indexed = release.features.indices.toList()
    val categories = release.features.map { it.category }.distinct()
    if (categories.size <= 1) {
        return packFeaturePages(heights, pageHeight, spacing)
            .map { range -> WhatsNewFeaturePage(null, release.features.slice(range)) }
    }
    val pages = mutableListOf<WhatsNewFeaturePage>()
    for (category in categories) {
        val items = indexed.filter { release.features[it].category == category }
        val available = (pageHeight - headerHeight).coerceAtLeast(0.dp)
        for (range in packFeaturePages(items.map { heights[it] }, available, spacing)) {
            pages.add(WhatsNewFeaturePage(category.titleRes, items.slice(range).map { release.features[it] }))
        }
    }
    return pages
}

/**
 * One-time post-update highlights screen. Shown once after an upgrade (see the gate in NavGraph) on
 * top of the Gallery: a floating-pill header over a size-aware horizontal pager. Feature cards are
 * packed so each page shows as many whole cards as the screen's height fits, with the page dots and
 * the primary dismiss button pinned at the bottom on every page (no scrolling to reach it). A
 * release's headline card, where it has one, takes the first page alone.
 *
 * Shows ONE release: [release] defaults to the newest, which is what the post-update gate wants;
 * Settings passes an older one to re-read it. Any exit marks the current version seen via
 * [WhatsNewViewModel.markSeen] so the post-update screen does not return until the next release,
 * which is correct for a browse too (the user has now read it).
 */
@Composable
fun WhatsNewScreen(
    onDone: () -> Unit,
    version: String? = null,
    viewModel: WhatsNewViewModel = hiltViewModel(),
) {
    val colors = AppColors.current
    val release = remember(version) { whatsNewReleaseFor(version) }

    // On a preview (test) build, lead with a card asking testers to send the diagnostics when
    // something looks wrong, so a file problem can be told apart from something else. A public
    // release name has no "-test" suffix, so the card never shows there.
    val showDiagnosticsIntro = remember { BuildConfig.VERSION_NAME.contains("-test") }

    // A system back gesture pops this screen through the host's own handler, which never reaches the
    // header's onBack, so the version stayed unseen and the screen returned on every launch. Marking
    // it here first makes the gesture settle the gate exactly as the button and the arrow do.
    BackHandler {
        viewModel.markSeen()
        onDone()
    }

    // The page as its floating header frosts it, when the frosted pills are on.
    val glass = rememberGlassBackdrop(colors.pageBg)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.pageBg),
    ) {
        val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        // Room the floating header reserves at the top: the status-bar inset + the pill-row height.
        val contentTopPad = floatingHeaderContentTopPadding()

        Box(Modifier.fillMaxSize().glassSource(glass)) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                // The usable page is the screen minus the header inset and the pinned bottom band. The
                // band figure is a slight over-estimate of the real dots + button + nav insets, so the
                // pager it packs against is never taller than the space the cards actually get.
                val bottomBandHeight = 108.dp + navBottom
                // The page's trailing spacer and its gap are part of the scroll content, so they come off too.
                val pageHeight = (maxHeight - contentTopPad - bottomBandHeight - 32.dp).coerceAtLeast(160.dp)
                val featureTexts = release.features.map { stringResource(it.titleRes) to it.bodyRes?.let { res -> stringResource(res) }.orEmpty() }
                val closingText = release.moreRes?.let { stringResource(it) }
                val measurer = rememberTextMeasurer()
                val density = LocalDensity.current
                val baseStyle = LocalTextStyle.current
                // The card's text column: the page minus its 16dp margins, the card's 14dp padding, the chip and its gap.
                val textWidth = maxWidth - 32.dp - 28.dp - 40.dp - 12.dp
                // Page order: the preview build's diagnostics card, then the headline card, then the feature pages.
                val introPages = if (showDiagnosticsIntro) 1 else 0
                val heroPages = if (release.hero != null) 1 else 0
                val leadHeight = if (introPages + heroPages == 0) WhatsNewFeaturesLinkHeight else 0.dp
                val featurePages = remember(pageHeight, textWidth, release, featureTexts, closingText, baseStyle, density, leadHeight) {
                    fun measure(text: String, style: TextStyle, width: Dp): Dp = with(density) {
                        measurer.measure(text, style, constraints = Constraints(maxWidth = width.roundToPx())).size.height.toDp()
                    }
                    val titleStyle = baseStyle.merge(TextStyle(fontSize = 16.sp, fontWeight = FontWeight.SemiBold))
                    val bodyStyle = baseStyle.merge(TextStyle(fontSize = 13.sp))
                    val cardHeights = featureTexts.map { (title, body) ->
                        WhatsNewCardChrome + maxOf(40.dp - 2.dp, measure(title, titleStyle, textWidth) + measure(body, bodyStyle, textWidth))
                    }
                    val closingLineHeight = closingText?.let { measure(it, bodyStyle, maxWidth - 40.dp) + 4.dp + 12.dp } ?: 0.dp
                    val closingHeight = closingLineHeight + WhatsNewFeaturesLinkHeight
                    categoryFeaturePages(release, cardHeights, pageHeight, 12.dp, WhatsNewSectionHeaderHeight, closingHeight, leadHeight)
                }
                val pageCount = introPages + heroPages + featurePages.size
                val pagerState = rememberPagerState(pageCount = { pageCount })

                Column(modifier = Modifier.fillMaxSize()) {
                    Spacer(Modifier.height(contentTopPad))
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                    ) { page ->
                        val pageScroll = rememberScrollState()
                        Box(modifier = Modifier.fillMaxSize()) {
                            Column(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .verticalScroll(pageScroll)
                                    .padding(horizontal = 16.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                if (page == 0) WhatsNewFeaturesLink()
                                if (introPages == 1 && page == 0) {
                                    WhatsNewDiagnosticsCard()
                                } else {
                                    val innerPage = page - introPages
                                    if (heroPages == 1 && innerPage == 0) {
                                        when (release.hero) {
                                            WhatsNewHero.Hide -> WhatsNewHideCard()
                                            WhatsNewHero.AlbumOrder -> WhatsNewAlbumOrderCard()
                                            null -> Unit
                                        }
                                    } else {
                                        val featurePage = featurePages[innerPage - heroPages]
                                        featurePage.headerRes?.let { headerRes ->
                                            WhatsNewSectionHeader(stringResource(headerRes))
                                        }
                                        for (feature in featurePage.features) {
                                            WhatsNewCard(
                                                icon = feature.icon,
                                                title = stringResource(feature.titleRes),
                                                body = feature.bodyRes?.let { stringResource(it) },
                                            )
                                        }
                                    }
                                }
                                // The closing line comes from the release being read, not from the app, so
                                // an older release cannot advertise changes that shipped after it.
                                val moreRes = release.moreRes
                                if (moreRes != null && page == pageCount - 1) {
                                    Text(
                                        stringResource(moreRes),
                                        color = colors.fgMute, fontSize = 13.sp,
                                        modifier = Modifier.padding(top = 4.dp, start = 4.dp, end = 4.dp),
                                    )
                                }
                                if (page == pageCount - 1 && page > 0) WhatsNewFeaturesLink()
                                // A little breathing room so the last card clears the scroll hint.
                                Spacer(Modifier.height(20.dp))
                            }
                            // A downward chevron while this page can still scroll down, so a page taller
                            // than the screen (a long card, or a large font scale) reads as scrollable
                            // instead of looking cut off. It disappears once the bottom is reached.
                            if (pageScroll.canScrollForward) {
                                Box(
                                    Modifier
                                        .align(Alignment.BottomCenter)
                                        .fillMaxWidth()
                                        .height(48.dp)
                                        .background(
                                            androidx.compose.ui.graphics.Brush.verticalGradient(
                                                listOf(colors.pageBg.copy(alpha = 0f), colors.pageBg),
                                            ),
                                        ),
                                )
                                WhatsNewScrollHint(Modifier.align(Alignment.BottomCenter))
                            }
                        }
                    }

                    // Pinned bottom band: page dots then the dismiss button, clear of the nav bar.
                    Spacer(Modifier.height(12.dp))
                    WhatsNewPagerDots(current = pagerState.currentPage, count = pageCount)
                    Spacer(Modifier.height(14.dp))
                    Button(
                        onClick = {
                            viewModel.markSeen()
                            onDone()
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp),
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.accent,
                            contentColor = colors.activeChipText,
                        ),
                    ) {
                        Text(
                            stringResource(R.string.whats_new_done),
                            fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(vertical = 4.dp),
                        )
                    }
                    Spacer(Modifier.height(navBottom + 12.dp))
                }
            }
        }

        // Floating pill header (matches the other secondary screens): title pill + a back button
        // that dismisses exactly like Got-it. Back marks the version seen too.
        FloatingHeader(
            backdrop = glass,
            title = stringResource(R.string.whats_new_title),
            onBack = {
                viewModel.markSeen()
                onDone()
            },
        )
    }
}

/** The page-position dots under the pager: a stretched accent pill for the current page, muted dots
 *  for the rest. */
@Composable
private fun WhatsNewPagerDots(current: Int, count: Int) {
    val colors = AppColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(count) { i ->
            val active = i == current
            Box(
                modifier = Modifier
                    .padding(horizontal = 3.dp)
                    .size(width = if (active) 18.dp else 6.dp, height = 6.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(if (active) colors.accent else colors.line2),
            )
        }
    }
}

/** The "there is more below" affordance: a downward chevron in a soft accent chip, shown at the
 *  bottom of a page only while it can still scroll down. */
@Composable
private fun WhatsNewScrollHint(modifier: Modifier = Modifier) {
    val colors = AppColors.current
    Box(
        modifier = modifier
            .padding(bottom = 6.dp)
            .size(28.dp)
            .clip(CircleShape)
            .background(colors.accent.copy(alpha = 0.16f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = colors.accent,
            modifier = Modifier.size(20.dp),
        )
    }
}

/** A section label above a group of cards ("New" / "Improved"), in the accent colour so it reads as a
 *  divider between the release's brand-new features and its improvements, not as another card. */
@Composable
private fun WhatsNewSectionHeader(text: String) {
    val colors = AppColors.current
    Text(
        text,
        color = colors.accent,
        fontSize = 13.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier.padding(start = 4.dp, top = 2.dp),
    )
}

/** Opens the website's full feature list in the browser. */
@Composable
private fun WhatsNewFeaturesLink() {
    val context = LocalContext.current
    TextButton(
        onClick = { runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, FEATURES_PAGE_URL.toUri())) } },
    ) {
        Text(
            stringResource(R.string.whats_new_features_link),
            color = AppColors.current.accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.width(6.dp))
        Icon(
            Icons.AutoMirrored.Filled.OpenInNew,
            contentDescription = null,
            tint = AppColors.current.accent,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** One feature highlight: a leading icon chip, a bold title, and a short description when there is one. */
@Composable
private fun WhatsNewCard(
    icon: ImageVector,
    title: String,
    body: String?,
) {
    val colors = AppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PillBg)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = if (body == null) Alignment.CenterVertically else Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.accent.copy(alpha = 0.16f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = colors.accent, modifier = Modifier.size(22.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(title, color = colors.fgPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
            if (body != null) Text(body, color = colors.fgDim, fontSize = 13.sp)
        }
    }
}

/**
 * The lead card on a preview build: it asks the tester to send the diagnostics when something looks
 * wrong, so a file problem can be told apart from something else. Gated to test builds in
 * [WhatsNewScreen], so a public release never shows it.
 */
@Composable
private fun WhatsNewDiagnosticsCard() {
    val colors = AppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PillBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.BugReport, null, tint = colors.accent, modifier = Modifier.size(22.dp))
            }
            Text(
                stringResource(R.string.whats_new_diag_title),
                color = colors.fgPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Text(stringResource(R.string.whats_new_diag_body), color = colors.fgDim, fontSize = 13.sp)
    }
}

/**
 * The Hide highlight, shown first. Each of the three photo kinds is anchored to the badge the user
 * actually sees on the tile (green cloud = backed up, white cloud = cloud-only, a phone for a photo
 * that is only on this device), so the plain-language line maps to something recognisable instead of
 * to jargon. A Column with even spacing keeps the cases from crowding each other.
 */
@Composable
private fun WhatsNewHideCard() {
    val colors = AppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PillBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.VisibilityOff, null, tint = colors.accent, modifier = Modifier.size(22.dp))
            }
            Text(
                stringResource(R.string.whats_new_hide_title),
                color = colors.fgPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Text(stringResource(R.string.whats_new_hide_intro), color = colors.fgDim, fontSize = 13.sp)
        HideBadgeRow(Icons.Default.Smartphone, Color.White, stringResource(R.string.whats_new_hide_device))
        HideBadgeRow(Icons.Default.Cloud, Color(0xFF30D158), stringResource(R.string.whats_new_hide_backed))
        HideBadgeRow(Icons.Default.Cloud, Color.White, stringResource(R.string.whats_new_hide_cloud))
        Text(stringResource(R.string.whats_new_hide_albums), color = colors.fgDim, fontSize = 13.sp)
    }
}

/**
 * The album ordering highlight. The four option names are pulled from the Albums tab's OWN menu
 * strings, so this card can never name an option differently from the menu it is describing.
 */
@Composable
private fun WhatsNewAlbumOrderCard() {
    val colors = AppColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(PillBg)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.accent.copy(alpha = 0.16f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.AutoMirrored.Filled.Sort, null, tint = colors.accent, modifier = Modifier.size(22.dp))
            }
            Text(
                stringResource(R.string.whats_new_albums_title),
                color = colors.fgPrimary, fontSize = 16.sp, fontWeight = FontWeight.SemiBold,
            )
        }
        Text(stringResource(R.string.whats_new_albums_intro), color = colors.fgDim, fontSize = 13.sp)
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            AlbumSortOptionRow(stringResource(R.string.albums_sort_name))
            AlbumSortOptionRow(stringResource(R.string.albums_sort_activity))
            AlbumSortOptionRow(stringResource(R.string.albums_sort_count))
            AlbumSortOptionRow(stringResource(R.string.albums_sort_custom))
        }
        Text(stringResource(R.string.whats_new_albums_drag), color = colors.fgDim, fontSize = 13.sp)
    }
}

/** One sort option, named exactly as the Albums tab's own menu names it. */
@Composable
private fun AlbumSortOptionRow(label: String) {
    val colors = AppColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(6.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(colors.accent),
        )
        Text(label, color = colors.fgPrimary, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}

/** One Hide case: the tile badge the user recognises, then its plain-language description. */
@Composable
private fun HideBadgeRow(icon: ImageVector, tint: Color, text: String) {
    val colors = AppColors.current
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(26.dp)
                .clip(RoundedCornerShape(6.dp))
                .background(Color.Black.copy(alpha = 0.55f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = tint, modifier = Modifier.size(15.dp))
        }
        Text(text, color = colors.fgDim, fontSize = 13.sp, modifier = Modifier.weight(1f))
    }
}
