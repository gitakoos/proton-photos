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

package eu.akoos.photos.presentation.common

import androidx.activity.compose.BackHandler
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBarsIgnoringVisibility
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.statusBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import eu.akoos.photos.presentation.theme.SheetBg
import kotlinx.coroutines.launch

/**
 * The app's bottom sheet ("drawer"): a [ModalBottomSheet] that turns to glass when the frosted pills are on.
 * The sheet opens in a window of its own over a screen that stands still under its scrim, so it frosts one
 * picture of the whole app taken as it opens ([LocalRootGlass], [GlassBackdrop.freeze]); until that picture
 * is ready, and with the pills plain, it is the solid [containerColor] sheet it always was.
 *
 * The glass is drawn by the sheet's content column, which moves with the sheet, rather than by the sheet's
 * own surface, whose slide in happens inside its modifier chain; the column also carries the drag handle and
 * the window insets, so the glass reaches the handle and the area behind the navigation bar. Its modifier
 * chain stays the same when the picture arrives, which keeps the sheet's show animation running.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AppModalSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: SheetState = rememberModalBottomSheetState(),
    containerColor: Color = SheetBg,
    scrimColor: Color = BottomSheetDefaults.ScrimColor,
    /** For a sheet with pages: the back gesture asks this first and closes the sheet only when it returns
     *  false. The sheet's own back handling is set when it opens and never changes after, so a sheet that
     *  steps back passes this from the start. */
    onBackStep: (() -> Boolean)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val root = LocalRootGlass.current
    var frozen by remember { mutableStateOf<GlassBackdrop?>(null) }
    LaunchedEffect(root) { frozen = root?.freeze() }
    val shape = BottomSheetDefaults.ExpandedShape
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val maxHeight = with(density) {
        sheetMaxHeightPx(
            windowPx = LocalWindowInfo.current.containerSize.height,
            statusBarPx = WindowInsets.statusBarsIgnoringVisibility.getTop(density),
            topGapPx = SheetTopGap.roundToPx(),
        ).toDp()
    }
    val scrollGuard = remember { SheetScrollGuard() }
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        modifier = modifier,
        sheetState = sheetState,
        shape = shape,
        containerColor = Color.Transparent,
        scrimColor = scrimColor,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = onBackStep == null),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxHeight)
                .nestedScroll(scrollGuard)
                .glassPanel(frozen, containerColor, shape)
                .windowInsetsPadding(WindowInsets.navigationBarsIgnoringVisibility.union(WindowInsets.ime).only(WindowInsetsSides.Bottom)),
        ) {
            if (onBackStep != null) {
                BackHandler {
                    if (!onBackStep()) scope.launch { sheetState.hide() }.invokeOnCompletion { onDismissRequest() }
                }
            }
            BottomSheetDefaults.DragHandle(modifier = Modifier.align(Alignment.CenterHorizontally))
            CompositionLocalProvider(LocalOnGlassSheet provides (frozen != null)) { content() }
        }
    }
}

private val SheetTopGap = 24.dp

/**
 * Decides which scroll a sheet's content hands on to the sheet. A scroll past the content's end never moves
 * the sheet. A pull down moves the sheet, and a fling down closes it, only when the gesture began with the
 * content already at its top: one that scrolled the content first stops there.
 */
internal class SheetScrollGuard : NestedScrollConnection {
    private var contentScrolled = false

    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
        if (consumed.y != 0f) contentScrolled = true
        // A fling's leftover must stay unconsumed, or the fling runs on unseen and the sheet settles only after it.
        val keep = source == NestedScrollSource.UserInput && (available.y < 0f || (available.y > 0f && contentScrolled))
        return if (keep) Offset(0f, available.y) else Offset.Zero
    }

    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        val scrolled = contentScrolled || consumed.y != 0f
        contentScrolled = false
        return if (available.y < 0f || scrolled) Velocity(0f, available.y) else Velocity.Zero
    }
}

/**
 * The tallest a sheet may be: it stops short of the status bar, so it never needs a top inset. Its height
 * then never follows the system bars showing or hiding, which would move the sheet's resting place under it
 * and keep it bouncing.
 */
internal fun sheetMaxHeightPx(windowPx: Int, statusBarPx: Int, topGapPx: Int): Int =
    (windowPx - statusBarPx - topGapPx).coerceAtLeast(0)

/**
 * How a sheet with pages steps between them: [forward] slides the next page in from the end while the one it
 * leaves drifts a third of the way out, back reverses it, and the sheet's height follows on the same spring.
 */
internal fun sheetPageTransition(forward: Boolean): ContentTransform {
    val spec = spring<IntOffset>(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = Spring.StiffnessMediumLow)
    return ContentTransform(
        targetContentEnter = slideInHorizontally(spec) { if (forward) it else -it / 3 } + fadeIn(),
        initialContentExit = slideOutHorizontally(spec) { if (forward) -it / 3 else it } + fadeOut(),
        sizeTransform = SizeTransform(clip = false) { _, _ -> spring(stiffness = Spring.StiffnessMediumLow) },
    )
}
