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

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.BuildConfig
import eu.akoos.photos.R
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.sdk.SdkGate
import eu.akoos.photos.data.sdk.routeOn
import eu.akoos.photos.data.sdk.routesShown
import eu.akoos.photos.presentation.common.ConfirmDialog
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import me.proton.core.accountmanager.domain.AccountManager

/** Due once after What's New: signed in, a device the Drive library runs on, never shown, and a switch of the library on. */
internal fun sdkInfoDue(prefs: Preferences, capable: Boolean, signedIn: Boolean, debug: Boolean): Boolean {
    if (!capable || !signedIn || prefs[SettingsKeys.SDK_INFO_SHOWN] == true) return false
    return routesShown(debug).any { routeOn(it, prefs[it.key], debug) }
}

/** When the question after this note may come: at once, or once the Drive library settings page is left. */
internal enum class SdkInfoNext { NOW, AFTER_SETTINGS }

@HiltViewModel
class SdkInfoPromptViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountManager: AccountManager,
    private val sdkGate: SdkGate,
) : ViewModel() {

    private val _visible = MutableStateFlow(false)
    val visible: StateFlow<Boolean> = _visible.asStateFlow()

    private val _next = MutableStateFlow<SdkInfoNext?>(null)
    internal val next: StateFlow<SdkInfoNext?> = _next.asStateFlow()

    fun afterWhatsNew(): Job = viewModelScope.launch {
        val signedIn = accountManager.getPrimaryUserId().first() != null
        val due = sdkInfoDue(context.settingsDataStore.data.first(), sdkGate.isCapable, signedIn, BuildConfig.DEBUG)
        if (due) _visible.value = true else _next.value = SdkInfoNext.NOW
    }

    fun answer(openSettings: Boolean): Job {
        _visible.value = false
        _next.value = if (openSettings) SdkInfoNext.AFTER_SETTINGS else SdkInfoNext.NOW
        return viewModelScope.launch { context.settingsDataStore.edit { it[SettingsKeys.SDK_INFO_SHOWN] = true } }
    }

    fun nextTaken() {
        _next.value = null
    }
}

@Composable
internal fun SdkInfoPrompt(onAnswer: (openSettings: Boolean) -> Unit) {
    val path = listOf(
        stringResource(R.string.settings_title),
        stringResource(R.string.settings_more_title),
        stringResource(R.string.sdk_settings_title),
    ).joinToString(" > ")
    val message = listOf(
        stringResource(R.string.sdk_info_on),
        stringResource(R.string.sdk_info_fallback),
        stringResource(R.string.sdk_info_slower),
        stringResource(R.string.sdk_info_turn_off, path),
    ).joinToString("\n\n")
    // A swipe away counts as OK, so the settings button is the confirm one.
    ConfirmDialog(
        title = stringResource(R.string.sdk_info_title),
        message = message,
        confirmLabel = stringResource(R.string.onboarding_open_settings),
        dismissLabel = stringResource(R.string.sdk_info_ok),
        onConfirm = { onAnswer(true) },
        onDismiss = { onAnswer(false) },
    )
}
