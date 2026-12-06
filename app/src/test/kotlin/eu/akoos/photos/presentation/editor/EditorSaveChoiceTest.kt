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

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which save choices an edited photo or video gets, and how Replace the original is carried out for it. */
class EditorSaveChoiceTest {

    @Test
    fun `a file handed over by another app is a foreign source even when it also looks like a Drive one`() {
        assertEquals(EditorSourceKind.FOREIGN, editorSourceKind(isExternal = true, isCloud = true, hasCloudCounterpart = true))
    }

    @Test
    fun `a Drive photo is a Drive source`() {
        assertEquals(EditorSourceKind.DRIVE, editorSourceKind(isExternal = false, isCloud = true, hasCloudCounterpart = false))
    }

    @Test
    fun `a device photo with a Drive counterpart is a synced source`() {
        assertEquals(EditorSourceKind.SYNCED, editorSourceKind(isExternal = false, isCloud = false, hasCloudCounterpart = true))
    }

    @Test
    fun `a device photo without a Drive counterpart is a device source`() {
        assertEquals(EditorSourceKind.DEVICE, editorSourceKind(isExternal = false, isCloud = false, hasCloudCounterpart = false))
    }

    @Test
    fun `a device source offers both choices, copy first`() {
        assertEquals(listOf(SaveMode.Copy, SaveMode.Overwrite), saveChoicesFor(EditorSourceKind.DEVICE))
    }

    @Test
    fun `a Drive source offers both choices, copy first`() {
        assertEquals(listOf(SaveMode.Copy, SaveMode.Overwrite), saveChoicesFor(EditorSourceKind.DRIVE))
    }

    @Test
    fun `a synced source offers both choices, copy first`() {
        assertEquals(listOf(SaveMode.Copy, SaveMode.Overwrite), saveChoicesFor(EditorSourceKind.SYNCED))
    }

    @Test
    fun `a foreign source offers only the copy`() {
        assertEquals(listOf(SaveMode.Copy), saveChoicesFor(EditorSourceKind.FOREIGN))
    }

    @Test
    fun `a device original is written over in place`() {
        assertEquals(ReplaceRoute.OVERWRITE_DEVICE, replaceRouteFor(EditorSourceKind.DEVICE, overwritable = true))
    }

    @Test
    fun `a Drive original is replaced on Drive`() {
        assertEquals(ReplaceRoute.REPLACE_ON_DRIVE, replaceRouteFor(EditorSourceKind.DRIVE, overwritable = true))
    }

    @Test
    fun `a synced original is written over on the device and replaced on Drive`() {
        assertEquals(
            ReplaceRoute.OVERWRITE_DEVICE_AND_REPLACE_ON_DRIVE,
            replaceRouteFor(EditorSourceKind.SYNCED, overwritable = true),
        )
    }

    @Test
    fun `a foreign original is never written to`() {
        assertEquals(ReplaceRoute.SAVE_AS_COPY, replaceRouteFor(EditorSourceKind.FOREIGN, overwritable = true))
    }

    @Test
    fun `a device original that cannot take the edit gets a copy`() {
        assertEquals(ReplaceRoute.SAVE_AS_COPY, replaceRouteFor(EditorSourceKind.DEVICE, overwritable = false))
    }

    @Test
    fun `a Drive original that cannot take the edit gets a copy`() {
        assertEquals(ReplaceRoute.SAVE_AS_COPY, replaceRouteFor(EditorSourceKind.DRIVE, overwritable = false))
    }

    @Test
    fun `a synced original that cannot take the edit gets a copy`() {
        assertEquals(ReplaceRoute.SAVE_AS_COPY, replaceRouteFor(EditorSourceKind.SYNCED, overwritable = false))
    }

    @Test
    fun `an MP4 video can be replaced`() {
        assertTrue(videoOverwritable("video/mp4", "clip.mp4"))
    }

    @Test
    fun `an MP4 type decides over another extension`() {
        assertTrue(videoOverwritable("VIDEO/MP4", "clip.mov"))
    }

    @Test
    fun `a QuickTime video cannot be replaced`() {
        assertFalse(videoOverwritable("video/quicktime", "clip.mov"))
    }

    @Test
    fun `a known other type decides over an mp4 extension`() {
        assertFalse(videoOverwritable("video/webm", "clip.mp4"))
    }

    @Test
    fun `an unknown type falls back to the mp4 extension`() {
        assertTrue(videoOverwritable("application/octet-stream", "clip.MP4"))
    }

    @Test
    fun `an empty type with another extension cannot be replaced`() {
        assertFalse(videoOverwritable("", "clip.3gp"))
    }

    @Test
    fun `a name without an extension and no type cannot be replaced`() {
        assertFalse(videoOverwritable("", "clip"))
    }
}
