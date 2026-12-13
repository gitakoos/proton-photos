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
import eu.akoos.photos.R
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.sdk.SdkGate
import eu.akoos.photos.data.sharedbackup.SharedBackupScheduler
import eu.akoos.photos.presentation.common.ConfirmDialog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import me.proton.core.accountmanager.domain.AccountManager

/** What the question after What's New lists as going to Drive. */
internal enum class DriveBackupItem { FACES, SEARCH, REST }

/** Null unless due: signed in, Drive client capable, backup off, never asked, no round ever run (one turned off stays off). */
internal fun driveBackupPromptItems(prefs: Preferences, capable: Boolean, signedIn: Boolean): List<DriveBackupItem>? {
    if (!capable || !signedIn) return null
    if (prefs[SettingsKeys.SHARED_BACKUP_ENABLED] == true || prefs[SettingsKeys.SHARED_BACKUP_PROMPTED] == true) return null
    if (prefs[SettingsKeys.SHARED_BACKUP_LAST_AT] != null) return null
    val ai = prefs[SettingsKeys.AI_FEATURES_ENABLED] == true
    return buildList {
        if (ai && prefs[SettingsKeys.FACE_ENABLED] == true) add(DriveBackupItem.FACES)
        if ((ai && prefs[SettingsKeys.SEMANTIC_ENABLED] == true) || prefs[SettingsKeys.OCR_ENABLED] == true) add(DriveBackupItem.SEARCH)
        add(DriveBackupItem.REST)
    }
}

@HiltViewModel
class DriveBackupPromptViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val scheduler: SharedBackupScheduler,
    private val accountManager: AccountManager,
    private val sdkGate: SdkGate,
) : ViewModel() {

    private val _items = MutableStateFlow<List<DriveBackupItem>?>(null)
    internal val items: StateFlow<List<DriveBackupItem>?> = _items.asStateFlow()

    fun afterWhatsNew() {
        viewModelScope.launch {
            val signedIn = accountManager.getPrimaryUserId().first() != null
            _items.value = driveBackupPromptItems(context.settingsDataStore.data.first(), sdkGate.isCapable, signedIn)
        }
    }

    fun answer(turnOn: Boolean) {
        _items.value = null
        viewModelScope.launch {
            context.settingsDataStore.edit { it[SettingsKeys.SHARED_BACKUP_PROMPTED] = true }
            if (turnOn) scheduler.setEnabled(true)
        }
    }
}

@Composable
internal fun DriveBackupPrompt(items: List<DriveBackupItem>, onAnswer: (Boolean) -> Unit) {
    val lines = items.map {
        when (it) {
            DriveBackupItem.FACES -> stringResource(R.string.drive_backup_prompt_faces)
            DriveBackupItem.SEARCH -> stringResource(R.string.drive_backup_prompt_search)
            DriveBackupItem.REST -> stringResource(R.string.drive_backup_prompt_rest)
        }
    }
    val message = lines.joinToString("\n") { "• $it" } + "\n\n" + stringResource(R.string.drive_backup_prompt_note)
    ConfirmDialog(
        title = stringResource(R.string.drive_backup_prompt_title),
        message = message,
        confirmLabel = stringResource(R.string.drive_backup_turn_on),
        dismissLabel = stringResource(R.string.drive_backup_prompt_not_now),
        onConfirm = { onAnswer(true) },
        onDismiss = { onAnswer(false) },
    )
}
