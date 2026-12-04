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

package eu.akoos.photos.data.repository

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** The extra files-collection scan that finds the photos Android lists as plain files, such as a CR3. */
class PlainStillScanTest {

    @Test
    fun `only the photo extensions Android has no type for are looked for`() {
        val known = setOf("jpg", "jpeg", "jpe", "png", "webp", "gif", "avif", "heic", "heif", "hif", "tif", "tiff", "bmp", "jxl")

        val looked = unclassifiedStillExtensions { it in known }

        assertTrue("cr3" in looked)
        assertTrue("srw" in looked)
        assertFalse("jpg" in looked)
        assertFalse("hif" in looked)
        assertFalse("mp4" in looked)
    }

    @Test
    fun `a raw file is looked for, its first bytes deciding afterwards`() {
        assertTrue("raw" in unclassifiedStillExtensions { false })
    }

    @Test
    fun `a folder under a nomedia marker is hidden, however deep`() {
        val folders = NoMediaFolders { it.path == File("/storage/emulated/0/Pictures/Private").path }

        assertTrue(folders.hides(File("/storage/emulated/0/Pictures/Private")))
        assertTrue(folders.hides(File("/storage/emulated/0/Pictures/Private/2024/raw")))
    }

    @Test
    fun `a folder with no marker above it is not hidden`() {
        val folders = NoMediaFolders { false }

        assertFalse(folders.hides(File("/storage/emulated/0/DCIM/Camera")))
        assertFalse(folders.hides(null))
    }

    @Test
    fun `each folder is asked about once however many files it holds`() {
        val asked = mutableListOf<String>()
        val folders = NoMediaFolders { asked += it.path; false }

        folders.hides(File("/a/b"))
        folders.hides(File("/a/b"))
        folders.hides(File("/a/c"))

        assertEquals(listOf(File("/a/b").path, File("/a").path, File("/").path, File("/a/c").path), asked)
    }

    @Test
    fun `nothing is looked for when Android has a type for every photo extension`() {
        assertEquals(emptyList<String>(), unclassifiedStillExtensions { true })
    }

    @Test
    fun `an extension Android types as another kind of file is filed apart from the photos`() {
        assertFalse(filedAsPhoto("application/x-director"))
        assertFalse(filedAsPhoto(null))
        assertTrue(filedAsPhoto("image/x-sony-arw"))
    }

    @Test
    fun `the extensions are looked for in a stable order`() {
        assertEquals(listOf("cr3", "srw"), unclassifiedStillExtensions { it != "srw" && it != "cr3" })
    }

    @Test
    fun `other apps' plain files are listed from Android 11 with all-files access`() {
        assertTrue(listsOtherAppsPlainFiles(sdkInt = 30, isExternalStorageManager = true))
        assertTrue(listsOtherAppsPlainFiles(sdkInt = 36, isExternalStorageManager = true))
    }

    @Test
    fun `without all-files access no plain files are looked for`() {
        assertFalse(listsOtherAppsPlainFiles(sdkInt = 34, isExternalStorageManager = false))
    }

    @Test
    fun `Android 10 and older are never scanned for plain files`() {
        assertFalse(listsOtherAppsPlainFiles(sdkInt = 29, isExternalStorageManager = true))
        assertFalse(listsOtherAppsPlainFiles(sdkInt = 26, isExternalStorageManager = true))
    }

    @Test
    fun `the scan selects plain-file rows by name outside dot folders, finished or mid-write`() {
        assertEquals(
            "media_type = 0 AND (_display_name LIKE ? OR _display_name LIKE ?) AND is_pending <= 1 " +
                "AND relative_path NOT LIKE '.%' AND relative_path NOT LIKE '%/.%'",
            plainStillSelection(listOf("cr3", "srw")),
        )
    }

    @Test
    fun `a folder read selects only finished rows`() {
        assertEquals(
            "media_type = 0 AND (_display_name LIKE ?) AND is_pending = 0 " +
                "AND relative_path NOT LIKE '.%' AND relative_path NOT LIKE '%/.%'",
            plainStillSelection(listOf("cr3"), onlyFinished = true),
        )
    }

    @Test
    fun `there is no selection when there is nothing to look for`() {
        assertNull(plainStillSelection(emptyList()))
    }

    @Test
    fun `each extension is passed as its own name-ending argument`() {
        assertArrayEquals(arrayOf("%.cr3", "%.srw"), plainStillArgs(listOf("cr3", "srw")))
    }
}
