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
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.input.pointer.pointerInput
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
import kotlinx.coroutines.delay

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
    under: @Composable () -> Unit,
    content: @Composable () -> Unit,
) {
    val entry = LocalViewModelStoreOwner.current as NavBackStackEntry
    val session: SearchSessionStore = viewModel(viewModelStoreOwner = entry)
    val context = LocalContext.current
    val owner = remember(entry, session) {
        SearchSessionOwner(session.store, HiltViewModelFactory(context, entry), entry.defaultViewModelCreationExtras)
    }
    // The search's view model is built while the page under it is idle, so opening it starts drawing sooner.
    LaunchedEffect(open) { if (!open) { delay(WARM_UP_DELAY_MS); owner.warmUp() } }
    val isOpen = rememberUpdatedState(open)
    val shown = remember { MutableTransitionState(open) }
    shown.targetState = open
    // Once the search covers the screen, the page under it is neither drawn nor read out.
    val covered = shown.currentState && shown.isIdle
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier.fillMaxSize()
                .then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)
                .drawWithContent { if (!covered) drawContent() },
        ) { under() }
        AnimatedVisibility(
            visibleState = shown,
            enter = slideInHorizontally(animationSpec = tween(300)) { it },
            exit = slideOutHorizontally(animationSpec = tween(260)) { it },
        ) {
            // Leaving composition while still open means a screen was opened from the search; it stays.
            DisposableEffect(Unit) { onDispose { if (!isOpen.value) session.end() } }
            BackHandler(onBack = onClose)
            Box(Modifier.fillMaxSize().pointerInput(Unit) {}) {
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) { content() }
            }
        }
    }
}

private const val WARM_UP_DELAY_MS = 2_000L
