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

package eu.akoos.photos.presentation.editor

/** Where the photo or video open in an editor lives, which decides what its save can do. */
internal enum class EditorSourceKind {
    /** Only on this device (a vaulted file included). */
    DEVICE,

    /** Only in the user's own Drive. */
    DRIVE,

    /** On this device and in Drive, paired. */
    SYNCED,

    /** A file another app handed over ("Open with", "Edit with"): never written to. */
    FOREIGN,
}

internal fun editorSourceKind(isExternal: Boolean, isCloud: Boolean, hasCloudCounterpart: Boolean): EditorSourceKind =
    when {
        isExternal -> EditorSourceKind.FOREIGN
        isCloud -> EditorSourceKind.DRIVE
        hasCloudCounterpart -> EditorSourceKind.SYNCED
        else -> EditorSourceKind.DEVICE
    }

/** The save choices the sheet offers, in the order it lists them. */
internal fun saveChoicesFor(kind: EditorSourceKind): List<SaveMode> =
    if (kind == EditorSourceKind.FOREIGN) listOf(SaveMode.Copy) else listOf(SaveMode.Copy, SaveMode.Overwrite)

/** How "Replace the original" is carried out. */
internal enum class ReplaceRoute {
    /** The device file is written over in place. */
    OVERWRITE_DEVICE,

    /** The edit is uploaded as a new Drive photo that takes the original's albums, favourite and labels;
     *  the original goes to the Drive trash last. */
    REPLACE_ON_DRIVE,

    /** The device file is written over in place, and Drive gets [REPLACE_ON_DRIVE] with the device file
     *  paired to the new Drive photo. */
    OVERWRITE_DEVICE_AND_REPLACE_ON_DRIVE,

    /** The original cannot take the edit (its format, a motion photo, a foreign file), so a copy is saved. */
    SAVE_AS_COPY,
}

/** [overwritable] is whether the edit can be written in the original's own format without losing part of it. */
internal fun replaceRouteFor(kind: EditorSourceKind, overwritable: Boolean): ReplaceRoute = when {
    kind == EditorSourceKind.FOREIGN || !overwritable -> ReplaceRoute.SAVE_AS_COPY
    kind == EditorSourceKind.DEVICE -> ReplaceRoute.OVERWRITE_DEVICE
    kind == EditorSourceKind.DRIVE -> ReplaceRoute.REPLACE_ON_DRIVE
    else -> ReplaceRoute.OVERWRITE_DEVICE_AND_REPLACE_ON_DRIVE
}

/** Whether an edited video can take the original's place: the editor writes MP4 only. */
internal fun videoOverwritable(mimeType: String, displayName: String): Boolean {
    val mime = mimeType.trim().lowercase(java.util.Locale.ROOT)
    if (mime == "video/mp4") return true
    if (mime.isNotEmpty() && mime != "video/*" && mime != "application/octet-stream") return false
    return displayName.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) == "mp4"
}
