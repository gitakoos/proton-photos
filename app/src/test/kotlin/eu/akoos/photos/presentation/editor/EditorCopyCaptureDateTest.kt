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

import android.content.Context
import android.net.Uri
import eu.akoos.photos.data.preferences.InMemoryPreferencesDataStore
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.util.CaptureDateOverride
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A saved copy of a WebP or PNG keeps its original's date. MediaStore empties DATE_TAKEN for those formats
 * and dates the file to the day it was added, so the copy records its date as a capture-date override while
 * it is still pending.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EditorCopyCaptureDateTest {

    private val originalMs = 1_500_000_000_000L
    private val uri = Uri.parse("content://media/external/images/media/42")
    private val context = mockk<Context>()
    private val store = InMemoryPreferencesDataStore()

    @Before
    fun setUp() {
        InMemoryPreferencesDataStore.install(context, store)
    }

    @After
    fun tearDown() = InMemoryPreferencesDataStore.uninstall()

    private fun overrides() = store.current[SettingsKeys.DOWNLOAD_DATE_OVERRIDES]

    @Test
    fun `a copy records its original date`() = runTest {
        recordCopyCaptureDate(context, uri, originalMs)

        assertEquals(setOf(CaptureDateOverride.encode(uri.toString(), originalMs, null)), overrides())
    }

    @Test
    fun `an original with no known date records nothing`() = runTest {
        recordCopyCaptureDate(context, uri, 0L)

        assertNull(overrides())
    }

    @Test
    fun `the entries of other files are kept`() = runTest {
        val other = CaptureDateOverride.encode("content://media/external/images/media/7", 1_000L, 5L)
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply { this[SettingsKeys.DOWNLOAD_DATE_OVERRIDES] = setOf(other) }
        }

        recordCopyCaptureDate(context, uri, originalMs)

        assertEquals(setOf(other, CaptureDateOverride.encode(uri.toString(), originalMs, null)), overrides())
    }

    @Test
    fun `an earlier entry for the same file is replaced`() = runTest {
        store.updateData { prefs ->
            prefs.toMutablePreferences().apply {
                this[SettingsKeys.DOWNLOAD_DATE_OVERRIDES] = setOf(CaptureDateOverride.encode(uri.toString(), 1_000L, 5L))
            }
        }

        recordCopyCaptureDate(context, uri, originalMs)

        assertEquals(setOf(CaptureDateOverride.encode(uri.toString(), originalMs, null)), overrides())
    }
}
