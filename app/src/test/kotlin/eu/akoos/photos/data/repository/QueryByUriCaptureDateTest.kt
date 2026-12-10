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

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.MediaStore
import androidx.datastore.preferences.core.edit
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.util.CaptureDateOverride
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.runBlocking
import eu.akoos.photos.util.StartupReadHold
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** One device photo read on its own, as the upload of a queued photo reads it, dated as the timeline dates it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class QueryByUriCaptureDateTest {

    /** The device's image index holding photo 42, its date column as [dateTakenMs]. */
    class FakeMedia : ContentProvider() {
        override fun onCreate() = true
        override fun getType(uri: Uri): String? = null
        override fun insert(uri: Uri, values: ContentValues?): Uri? = null
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0
        override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            args: Array<out String>?,
            sort: String?,
        ): Cursor {
            val cursor = MatrixCursor(
                arrayOf(
                    MediaStore.MediaColumns._ID,
                    MediaStore.MediaColumns.DATE_TAKEN,
                    MediaStore.MediaColumns.DATE_ADDED,
                    MediaStore.MediaColumns.DISPLAY_NAME,
                    MediaStore.MediaColumns.MIME_TYPE,
                ),
            )
            if (uri.lastPathSegment == "42") {
                cursor.addRow(arrayOf<Any?>(42L, dateTakenMs, ADDED_SECONDS, "photo_edit.png", "image/png"))
            }
            return cursor
        }

        companion object {
            @Volatile var dateTakenMs: Long? = null
        }
    }

    private lateinit var context: Context
    private lateinit var repository: LocalMediaRepositoryImpl

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        Robolectric.setupContentProvider(FakeMedia::class.java, MediaStore.AUTHORITY)
        FakeMedia.dateTakenMs = null
        repository = LocalMediaRepositoryImpl(
            context = context,
            localTagDao = mockk(relaxed = true),
            localTagScanScheduler = mockk(relaxed = true),
            appScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined),
            readHold = StartupReadHold.none(CoroutineScope(Dispatchers.Unconfined)),
            screenCache = mockk(relaxed = true),
        )
    }

    private suspend fun recordOverride(captureMs: Long) {
        context.settingsDataStore.edit {
            it[SettingsKeys.DOWNLOAD_DATE_OVERRIDES] = setOf(CaptureDateOverride.encode(PHOTO, captureMs, null))
        }
    }

    @Test
    fun `a photo with no date of its own reads the recorded capture date`() = runBlocking {
        recordOverride(ORIGINAL_MS)

        val item = repository.queryByUri(PHOTO)

        assertEquals(ORIGINAL_MS, item?.dateTaken)
    }

    @Test
    fun `a recorded capture date wins over the date column`() = runBlocking {
        FakeMedia.dateTakenMs = 1_795_000_000_000L
        recordOverride(ORIGINAL_MS)

        val item = repository.queryByUri(PHOTO)

        assertEquals(ORIGINAL_MS, item?.dateTaken)
    }

    @Test
    fun `a photo with nothing recorded keeps its date column`() = runBlocking {
        FakeMedia.dateTakenMs = 1_795_000_000_000L

        val item = repository.queryByUri(PHOTO)

        assertEquals(1_795_000_000_000L, item?.dateTaken)
    }

    @Test
    fun `a photo with no date and nothing recorded falls back to the time it was added`() = runBlocking {
        val item = repository.queryByUri(PHOTO)

        assertEquals(ADDED_SECONDS * 1000L, item?.dateTaken)
    }

    @Test
    fun `a capture date recorded for another photo is not applied`() = runBlocking {
        context.settingsDataStore.edit {
            it[SettingsKeys.DOWNLOAD_DATE_OVERRIDES] =
                setOf(CaptureDateOverride.encode("content://media/external/images/media/7", ORIGINAL_MS, null))
        }

        val item = repository.queryByUri(PHOTO)

        assertEquals(ADDED_SECONDS * 1000L, item?.dateTaken)
    }

    private companion object {
        const val PHOTO = "content://media/external/images/media/42"
        const val ORIGINAL_MS = 1_795_187_716_000L
        const val ADDED_SECONDS = 1_795_300_000L
    }
}
