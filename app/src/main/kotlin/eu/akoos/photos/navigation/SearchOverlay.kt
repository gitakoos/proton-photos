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
package eu.akoos.photos.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.hilt.navigation.HiltViewModelFactory
import androidx.lifecycle.HasDefaultViewModelProviderFactory
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

/** The view models of one open search: kept while a photo opened from it is shown, dropped when it closes. */
class SearchSessionStore : ViewModel() {
    val store = ViewModelStore()

    fun end() = store.clear()

    override fun onCleared() = store.clear()
}

private class SearchSessionOwner(
    private val sessionStore: ViewModelStore,
    override val defaultViewModelProviderFactory: ViewModelProvider.Factory,
    override val defaultViewModelCreationExtras: CreationExtras,
) : ViewModelStoreOwner, HasDefaultViewModelProviderFactory {
    override val viewModelStore: ViewModelStore get() = sessionStore
}

/** The dock's search drawn over [under], which stays composed, so closing the search does not rebuild it. */
@Composable
fun SearchOverlay(
    open: Boolean,
    onClose: () -> Unit,
    warmUp: ViewModelStoreOwner.() -> Unit,
    onEnd: ViewModelStoreOwner.() -> Unit,
    under: @Composable () -> Unit,
    content: @Composable (kept: ViewModelStoreOwner, open: Boolean) -> Unit,
) {
    val entry = LocalViewModelStoreOwner.current as NavBackStackEntry
    val session: SearchSessionStore = viewModel(viewModelStoreOwner = entry)
    val context = LocalContext.current
    val owner = remember(entry, session) {
        SearchSessionOwner(session.store, HiltViewModelFactory(context, entry), entry.defaultViewModelCreationExtras)
    }
    // Lives as long as the page under it, so what the search opens on is read once and kept in memory.
    val kept = remember(entry) {
        SearchSessionOwner(entry.viewModelStore, HiltViewModelFactory(context, entry), entry.defaultViewModelCreationExtras)
    }
    val isOpen = rememberUpdatedState(open)
    val progress = remember { Animatable(if (open) 1f else 0f) }
    LaunchedEffect(open) { progress.animateTo(if (open) 1f else 0f, tween(if (open) OPEN_MS else CLOSE_MS)) }
    // A closed search is composed ahead, off screen and undrawn, so opening it only slides in a page already built.
    var ready by remember { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    LaunchedEffect(open) {
        if (open) return@LaunchedEffect
        snapshotFlow { progress.value }.first { it == 0f }
        if (ready) { session.end(); kept.onEnd(); generation++ }
        ready = false
        delay(WARM_UP_DELAY_MS)
        kept.warmUp()
        ready = true
    }
    // Read from the slide's position, not whether it runs: the frame a close starts on has not started it yet.
    val slidIn by remember { derivedStateOf { progress.value == 1f } }
    val slidOut by remember { derivedStateOf { progress.value == 0f } }
    val covered = open && slidIn
    val hidden = !open && slidOut
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)
                .drawWithContent { if (!covered) drawContent() },
        ) { under() }
        if (!hidden || ready) key(generation) {
            // Leaving composition while open means a screen was opened from the search; it stays.
            DisposableEffect(Unit) { onDispose { if (!isOpen.value) { session.end(); kept.onEnd() } } }
            BackHandler(enabled = open, onBack = onClose)
            Box(
                Modifier.fillMaxSize()
                    .layout { measurable, constraints ->
                        val page = measurable.measure(constraints)
                        layout(page.width, page.height) { page.place(((1f - progress.value) * page.width).roundToInt(), 0) }
                    }
                    .then(if (hidden) Modifier.clearAndSetSemantics {} else Modifier.pointerInput(Unit) {})
                    .drawWithContent { if (!hidden) drawContent() },
            ) {
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content(kept, open) }
            }
        }
    }
}

private const val OPEN_MS = 300
private const val CLOSE_MS = 260
private const val WARM_UP_DELAY_MS = 2_000L
