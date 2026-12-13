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

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.autofill.ContentDataType
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDataType
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import eu.akoos.photos.R
import eu.akoos.photos.presentation.theme.AppColors
import eu.akoos.photos.presentation.util.formatBytes
import eu.akoos.photos.presentation.viewer.PhotoShareSheet
import eu.akoos.photos.util.ZIP_LARGE_BYTES
import eu.akoos.photos.util.zipPasswordProblem

/** The plain-or-password choice and the running ZIP's progress, for any screen that owns a [ZipShareController]. */
@Composable
fun ZipShareSheets(controller: ZipShareController) {
    val state by controller.state.collectAsStateWithLifecycle()
    when (val s = state) {
        is ZipShareState.Choosing -> ZipShareChoiceSheet(s, onStart = controller::start, onDismiss = controller::dismiss)
        is ZipShareState.Working -> ZipShareProgressSheet(s, onCancel = controller::cancel)
        ZipShareState.Idle -> Unit
    }
}

/** Send to another app or Send as ZIP, for a selection bar whose Share has no drawer of its own. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionShareChoiceSheet(itemCount: Int, onDismiss: () -> Unit, onSendToApp: () -> Unit, onSendAsZip: () -> Unit) {
    PhotoShareSheet(
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        canCreateLink = false,
        onDismiss = onDismiss,
        onSendToApp = { onDismiss(); onSendToApp() },
        onShareWithPeople = onDismiss,
        onManagePublicLink = onDismiss,
        showPublicLink = false,
        showShareWithPeople = false,
        onSendAsZip = { onDismiss(); onSendAsZip() },
        itemCount = itemCount,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ZipShareChoiceSheet(state: ZipShareState.Choosing, onStart: (String?) -> Unit, onDismiss: () -> Unit) {
    val colors = AppColors.current
    var locked by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var repeat by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf<Int?>(null) }
    val fieldsReady = rememberSheetFieldsReady()
    val submit = {
        if (!locked) {
            onStart(null)
        } else {
            problem = zipPasswordProblem(password, repeat)
            if (problem == null) onStart(password)
        }
    }
    AppModalSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = colors.sheetBg,
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = with(LocalDensity.current) { (LocalWindowInfo.current.containerSize.height * 0.85f).toDp() })
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(stringResource(R.string.share_zip), color = colors.fgPrimary, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
            ZipOptionRow(
                selected = !locked,
                title = stringResource(R.string.zip_plain),
                description = stringResource(R.string.zip_plain_desc),
                onClick = { locked = false; problem = null },
            )
            ZipOptionRow(
                selected = locked,
                title = stringResource(R.string.zip_locked),
                description = stringResource(R.string.zip_locked_desc),
                onClick = { locked = true; problem = null },
            )
            if (locked) {
                ZipPasswordField(password, { password = it; problem = null }, stringResource(R.string.zip_password), fieldsReady, last = false)
                ZipPasswordField(repeat, { repeat = it; problem = null }, stringResource(R.string.zip_repeat), fieldsReady, last = true)
                Text(stringResource(R.string.zip_not_stored), color = colors.fgDim, fontSize = 13.sp)
                problem?.let { Text(stringResource(it), color = colors.errorColor, fontSize = 12.5.sp) }
            }
            if (!state.fits) {
                Text(
                    stringResource(R.string.zip_no_space, formatBytes(state.neededBytes), formatBytes(state.freeBytes)),
                    color = colors.errorColor,
                    fontSize = 13.sp,
                )
            } else if (state.totalBytes > ZIP_LARGE_BYTES) {
                Text(stringResource(R.string.zip_large, formatBytes(state.totalBytes)), color = colors.fgDim, fontSize = 13.sp)
            }
            Spacer(Modifier.height(4.dp))
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                SecondaryButton(stringResource(R.string.cancel), onDismiss, modifier = Modifier.weight(1f))
                PrimaryButton(stringResource(R.string.zip_continue), submit, modifier = Modifier.weight(1f), enabled = state.fits)
            }
        }
    }
}

@Composable
private fun ZipOptionRow(selected: Boolean, title: String, description: String, onClick: () -> Unit) {
    val colors = AppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.pillBg, RoundedCornerShape(12.dp))
            .border(0.5.dp, if (selected) colors.accent else colors.pillBorder, RoundedCornerShape(12.dp))
            .clickable(role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            colors = RadioButtonDefaults.colors(selectedColor = colors.accent, unselectedColor = colors.fgMute),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(title, color = colors.fgPrimary, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(description, color = colors.fgMute, fontSize = 12.sp)
        }
    }
}

@Composable
private fun ZipPasswordField(value: String, onValueChange: (String) -> Unit, label: String, ready: Boolean, last: Boolean) {
    val colors = AppColors.current
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label, color = colors.fgMute) },
        singleLine = true,
        visualTransformation = PasswordVisualTransformation(),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
            imeAction = if (last) ImeAction.Done else ImeAction.Next,
        ),
        // A one-off ZIP password: no password manager may offer to save or fill it.
        modifier = Modifier
            .fillMaxWidth()
            .focusProperties { canFocus = ready }
            .semantics { contentDataType = ContentDataType.None },
        shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = colors.accent,
            unfocusedBorderColor = colors.line2,
            focusedTextColor = colors.fgPrimary,
            unfocusedTextColor = colors.fgPrimary,
            cursorColor = colors.accent,
        ),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ZipShareProgressSheet(state: ZipShareState.Working, onCancel: () -> Unit) {
    val colors = AppColors.current
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { it != SheetValue.Hidden },
    )
    AppModalSheet(
        onDismissRequest = {},
        sheetState = sheetState,
        containerColor = colors.sheetBg,
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(top = 8.dp, bottom = 32.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            CircularProgressIndicator(
                progress = { if (state.total > 0) (state.done.toFloat() / state.total).coerceIn(0f, 1f) else 0f },
                color = colors.accent,
                strokeWidth = 3.dp,
                modifier = Modifier.size(34.dp),
            )
            Spacer(Modifier.height(18.dp))
            Text(
                stringResource(R.string.zip_progress, state.done, state.total),
                color = colors.fgPrimary,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(20.dp))
            SecondaryButton(stringResource(R.string.cancel), onCancel, modifier = Modifier.fillMaxWidth())
        }
    }
}
