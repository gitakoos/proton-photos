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

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SheetState
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.akoos.photos.R
import eu.akoos.photos.domain.entity.LinkRole
import eu.akoos.photos.domain.entity.PublicLinkRules
import eu.akoos.photos.presentation.common.AppModalSheet
import eu.akoos.photos.presentation.common.ConfirmDialog
import eu.akoos.photos.presentation.common.PrimaryButton
import eu.akoos.photos.presentation.common.SecondaryButton
import eu.akoos.photos.presentation.common.cardFill
import eu.akoos.photos.presentation.metadata.CalendarCard
import eu.akoos.photos.presentation.theme.AppColors
import kotlinx.coroutines.delay
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/**
 * A photo's public link, laid out as the desktop share dialog's link card: an on/off switch, who
 * the link reaches and with which role, the URL with its copy button, and the link's password and
 * expiry. Turning the link off asks first, as anyone holding the URL loses the photo with it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ManagePublicLinkSheet(
    sheetState: SheetState,
    publicLinkState: PublicLinkState,
    onDismiss: () -> Unit,
    onCreateLink: () -> Unit,
    onCopyLink: () -> Unit,
    onRemoveLink: () -> Unit,
    /** null/blank clears the custom password; non-blank sets it. */
    onSetPassword: (String?) -> Unit,
    /** Epoch ms of the new expiry, or null to clear it. */
    onSetExpiry: (Long?) -> Unit,
    /** True for a not-yet-backed-up local photo: switching the link on uploads it first. */
    needsUpload: Boolean = false,
    onUploadAndCreate: () -> Unit = {},
) {
    val colors = AppColors.current
    var confirmingRemove by remember { mutableStateOf(false) }
    // A change to a legacy link gives it a new URL, so it is asked for first.
    var replacing by remember { mutableStateOf<(() -> Unit)?>(null) }
    // The replaced link has a new address, so the clipboard gets it, as the confirm says.
    var copyReplacement by remember { mutableStateOf(false) }
    LaunchedEffect(publicLinkState) {
        if (!copyReplacement || publicLinkState is PublicLinkState.Loading) return@LaunchedEffect
        if (publicLinkState is PublicLinkState.Active && publicLinkState.error == null) onCopyLink()
        copyReplacement = false
    }
    val guarded: (() -> Unit) -> Unit = { change ->
        if (publicLinkState is PublicLinkState.Active && !publicLinkState.canUpdate) {
            replacing = change
        } else {
            change()
        }
    }
    // While a change is in flight the card keeps showing the link it is changing.
    val lastLink = remember { arrayOfNulls<PublicLinkState.Active>(1) }
    val link = when (publicLinkState) {
        is PublicLinkState.Active -> publicLinkState.also { lastLink[0] = it }
        is PublicLinkState.Loading -> lastLink[0]
        is PublicLinkState.None, is PublicLinkState.Error -> null.also { lastLink[0] = null }
    }
    val busy = publicLinkState is PublicLinkState.Loading

    AppModalSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.sheetBg,
        scrimColor = Color.Black.copy(alpha = 0.5f),
    ) {
        val maxSheetHeight = (LocalConfiguration.current.screenHeightDp * 0.85f).dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxSheetHeight)
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier.padding(bottom = 16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                ShareItemIcon(Icons.Default.Image)
                Text(
                    stringResource(R.string.share_manage_link_title),
                    color = colors.fgPrimary,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }

            LinkCard(
                link = link,
                busy = busy,
                stateKnown = publicLinkState !is PublicLinkState.Error,
                onSwitch = {
                    when (linkSwitchAction(publicLinkState, needsUpload)) {
                        LinkSwitchAction.CREATE -> onCreateLink()
                        LinkSwitchAction.UPLOAD_AND_CREATE -> onUploadAndCreate()
                        LinkSwitchAction.CONFIRM_REMOVE -> confirmingRemove = true
                        LinkSwitchAction.NONE -> Unit
                    }
                },
                onCopyLink = onCopyLink,
                onSetPassword = { password -> guarded { onSetPassword(password) } },
                onSetExpiry = { expiresAt -> guarded { onSetExpiry(expiresAt) } },
            )

            link?.error?.let { message ->
                Text(message, color = colors.errorColor, fontSize = 13.sp, modifier = Modifier.padding(top = 10.dp))
            }

            if (link == null && needsUpload && !busy) {
                Text(
                    stringResource(R.string.share_link_local_only_note),
                    color = colors.fgMute, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }

            if (publicLinkState is PublicLinkState.Error) {
                Text(
                    publicLinkState.message,
                    color = colors.errorColor, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 12.dp, bottom = 10.dp),
                )
                PrimaryButton(
                    label = stringResource(R.string.share_retry),
                    icon = Icons.Default.Refresh,
                    onClick = if (needsUpload) onUploadAndCreate else onCreateLink,
                )
            }

            ShareE2eLine(modifier = Modifier.padding(top = 16.dp))
            Spacer(Modifier.height(12.dp))
        }
    }

    if (confirmingRemove) {
        ConfirmDialog(
            title = stringResource(R.string.share_remove_link_title),
            message = stringResource(R.string.share_remove_link_message),
            confirmLabel = stringResource(R.string.share_remove_link),
            dismissLabel = stringResource(R.string.share_invite_cancel),
            destructive = true,
            onConfirm = {
                confirmingRemove = false
                onRemoveLink()
            },
            onDismiss = { confirmingRemove = false },
        )
    }

    replacing?.let { change ->
        ConfirmDialog(
            title = stringResource(R.string.share_replace_link_title),
            message = stringResource(R.string.share_replace_link_message),
            confirmLabel = stringResource(R.string.share_replace_link_confirm),
            dismissLabel = stringResource(R.string.share_invite_cancel),
            destructive = true,
            onConfirm = {
                replacing = null
                copyReplacement = true
                change()
            },
            onDismiss = { replacing = null },
        )
    }
}

@Composable
private fun LinkCard(
    link: PublicLinkState.Active?,
    busy: Boolean,
    stateKnown: Boolean,
    onSwitch: () -> Unit,
    onCopyLink: () -> Unit,
    onSetPassword: (String?) -> Unit,
    onSetExpiry: (Long?) -> Unit,
) {
    val colors = AppColors.current
    val shape = RoundedCornerShape(14.dp)
    val on = link != null
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(cardFill(colors.cardBg))
            .border(0.5.dp, colors.cardBorder, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier
                    .size(8.dp)
                    .clip(CircleShape)
                    .background(if (on) colors.accent else colors.fgMute.copy(alpha = 0.5f)),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.share_public_link),
                color = colors.fgPrimary, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (busy) {
                CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp))
            }
            if (busy || stateKnown) {
                Text(
                    stringResource(
                        when {
                            busy -> R.string.share_link_busy
                            on -> R.string.share_link_active
                            else -> R.string.share_link_inactive
                        },
                    ),
                    color = colors.fgDim, fontSize = 13.sp,
                )
            }
            Spacer(Modifier.width(10.dp))
            Switch(
                checked = on,
                enabled = !busy,
                onCheckedChange = { onSwitch() },
                colors = SwitchDefaults.colors(
                    checkedTrackColor = colors.accent,
                    checkedThumbColor = Color.White,
                    uncheckedTrackColor = colors.line2,
                    uncheckedThumbColor = colors.fgMute,
                ),
            )
        }

        Spacer(Modifier.height(10.dp))
        val accessAlpha = if (on) 1f else 0.5f
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                Icons.Default.Public, null,
                tint = colors.fgDim.copy(alpha = accessAlpha), modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(10.dp))
            Text(
                stringResource(R.string.share_link_anyone),
                color = colors.fgPrimary.copy(alpha = accessAlpha), fontSize = 14.sp,
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                stringResource(roleLabel(link?.role ?: LinkRole.VIEWER)),
                color = colors.fgDim.copy(alpha = accessAlpha), fontSize = 13.sp,
            )
        }

        Spacer(Modifier.height(12.dp))
        UrlRow(url = link?.url, enabled = on && !busy, onCopyLink = onCopyLink)

        if (link != null) {
            Spacer(Modifier.height(6.dp))
            PasswordSetting(link = link, enabled = !busy, onSetPassword = onSetPassword)
            ExpirySetting(link = link, enabled = !busy, onSetExpiry = onSetExpiry)
        }
    }
}

internal fun roleLabel(role: LinkRole): Int = when (role) {
    LinkRole.VIEWER -> R.string.share_link_role_view
    LinkRole.EDITOR -> R.string.share_link_role_edit
}

@Composable
private fun UrlRow(url: String?, enabled: Boolean, onCopyLink: () -> Unit) {
    val colors = AppColors.current
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(copied) {
        if (copied) {
            delay(1600)
            copied = false
        }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            url.orEmpty(),
            color = colors.fgPrimary.copy(alpha = if (url != null) 1f else 0.5f),
            fontSize = 13.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .background(colors.pillBg, RoundedCornerShape(12.dp))
                .border(0.5.dp, colors.pillBorder, RoundedCornerShape(12.dp))
                .padding(horizontal = 12.dp, vertical = 13.dp),
        )
        Spacer(Modifier.width(8.dp))
        PrimaryButton(
            label = stringResource(if (copied) R.string.share_copied else R.string.share_copy_link),
            icon = Icons.Default.ContentCopy,
            enabled = enabled,
            onClick = {
                onCopyLink()
                copied = true
            },
        )
    }
}

@Composable
private fun PasswordSetting(link: PublicLinkState.Active, enabled: Boolean, onSetPassword: (String?) -> Unit) {
    val colors = AppColors.current
    var editing by remember(link) { mutableStateOf(false) }
    var draft by remember(link) { mutableStateOf("") }
    val tooLong = draft.length > PublicLinkRules.MAX_CUSTOM_PASSWORD_LENGTH
    val save: () -> Unit = {
        if (PublicLinkRules.isCustomPasswordAllowed(draft) && draft.isNotBlank()) {
            onSetPassword(draft)
            draft = ""
            editing = false
        }
    }

    SettingRow(
        icon = Icons.Default.Lock,
        name = stringResource(R.string.share_password_label),
        value = stringResource(if (link.hasPassword) R.string.share_password_on else R.string.share_password_none),
        enabled = enabled,
        editing = editing,
        onRemove = if (link.hasPassword) ({ onSetPassword(null) }) else null,
        editLabel = stringResource(if (link.hasPassword) R.string.share_action_change else R.string.share_action_add),
        onEdit = { editing = true },
    )
    if (editing) {
        OutlinedTextField(
            value = draft,
            onValueChange = { draft = it },
            shape = RoundedCornerShape(12.dp),
            singleLine = true,
            isError = tooLong,
            placeholder = { Text(stringResource(R.string.share_password_placeholder), color = colors.fgMute) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = colors.accent,
                unfocusedBorderColor = colors.line2,
                focusedTextColor = colors.fgPrimary,
                unfocusedTextColor = colors.fgPrimary,
                cursorColor = colors.accent,
            ),
        )
        if (tooLong) {
            Text(
                stringResource(R.string.share_password_too_long),
                color = colors.errorColor, fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
        EditButtons(
            canSave = enabled && draft.isNotBlank() && !tooLong,
            onSave = save,
            onCancel = {
                draft = ""
                editing = false
            },
        )
    }
}

@Composable
private fun ExpirySetting(link: PublicLinkState.Active, enabled: Boolean, onSetExpiry: (Long?) -> Unit) {
    val zone = remember { ZoneId.systemDefault() }
    val today = remember { LocalDate.now(zone) }
    val range = remember(today) { PublicLinkRules.expiryRange(today) }
    var editing by remember(link) { mutableStateOf(false) }
    var draft by remember(link) {
        mutableStateOf(
            link.expiresAt?.let { PublicLinkRules.dayOf(it, zone) }?.takeIf { it in range } ?: range.start,
        )
    }
    val shownDate = link.expiresAt?.let {
        DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).format(PublicLinkRules.dayOf(it, zone))
    }

    SettingRow(
        icon = Icons.Default.CalendarMonth,
        name = stringResource(R.string.share_expiry_label),
        value = shownDate ?: stringResource(R.string.share_expiry_never),
        enabled = enabled,
        editing = editing,
        onRemove = if (link.expiresAt != null) ({ onSetExpiry(null) }) else null,
        editLabel = stringResource(if (link.expiresAt != null) R.string.share_action_change else R.string.share_action_set),
        onEdit = { editing = true },
    )
    if (editing) {
        CalendarCard(
            selectedDay = draft.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            latest = range.endInclusive,
            earliest = range.start,
            onPick = { draft = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() },
        )
        Text(
            stringResource(R.string.share_expiry_range),
            color = AppColors.current.fgMute, fontSize = 12.sp,
            modifier = Modifier.padding(top = 6.dp),
        )
        EditButtons(
            canSave = enabled && draft in range,
            onSave = {
                onSetExpiry(PublicLinkRules.expiryOf(draft, zone))
                editing = false
            },
            onCancel = { editing = false },
        )
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    name: String,
    value: String,
    enabled: Boolean,
    editing: Boolean,
    onRemove: (() -> Unit)?,
    editLabel: String,
    onEdit: () -> Unit,
) {
    val colors = AppColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = colors.fgDim, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(name, color = colors.fgPrimary, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(value, color = colors.fgDim, fontSize = 12.sp)
        }
        if (!editing) {
            if (onRemove != null) {
                TextAction(stringResource(R.string.share_action_remove), colors.errorColor, enabled, onRemove)
            }
            TextAction(editLabel, colors.accent, enabled, onEdit)
        }
    }
}

@Composable
private fun TextAction(label: String, color: Color, enabled: Boolean, onClick: () -> Unit) {
    Text(
        label,
        color = color.copy(alpha = if (enabled) 1f else 0.5f),
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
    )
}

@Composable
private fun EditButtons(canSave: Boolean, onSave: () -> Unit, onCancel: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        SecondaryButton(stringResource(R.string.share_invite_cancel), onCancel, modifier = Modifier.weight(1f))
        PrimaryButton(stringResource(R.string.share_action_save), onSave, modifier = Modifier.weight(1f), enabled = canSave)
    }
}

/** The shared item's own kind, in the accent tint the share sheets open with. */
@Composable
internal fun ShareItemIcon(icon: ImageVector) {
    val colors = AppColors.current
    Box(
        modifier = Modifier
            .size(36.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(colors.accent.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, null, tint = colors.accent, modifier = Modifier.size(20.dp))
    }
}

/** The footer every share sheet ends with: what is shared through Proton stays encrypted. */
@Composable
internal fun ShareE2eLine(modifier: Modifier = Modifier) {
    val colors = AppColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Default.Lock, null, tint = colors.fgMute, modifier = Modifier.size(14.dp))
        Text(stringResource(R.string.share_e2e), color = colors.fgMute, fontSize = 12.sp)
    }
}
