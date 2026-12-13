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

package eu.akoos.photos.data.db.dao

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.entity.PhotoTextEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Just the text table, so these tests need nothing else from the app's schema. */
@Database(entities = [PhotoTextEntity::class], version = 1, exportSchema = false)
abstract class PhotoTextDaoTestDatabase : RoomDatabase() {
    abstract fun photoTextDao(): PhotoTextDao
}

/**
 * The text read off each photo: found by a quoted phrase without its text ever leaving the database,
 * moved with the photo when it is backed up, and gone with the account's search index.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhotoTextDaoTest {

    private lateinit var db: PhotoTextDaoTestDatabase
    private lateinit var dao: PhotoTextDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, PhotoTextDaoTestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        dao = db.photoTextDao()
    }

    @After
    fun tearDown() = db.close()

    private fun row(photoKey: String, text: String, userId: String = USER, version: Int = 1) =
        PhotoTextEntity(userId, photoKey, text, version)

    private suspend fun matching(phrase: String, userId: String = USER): Set<String> =
        dao.keysMatching(userId, photoTextLikePattern(phrase)).toSet()

    @Test
    fun `a phrase finds the photos whose text holds it anywhere`() = runTest {
        dao.upsert(row(URI_A, "menu smoked tofu 4.50"))
        dao.upsert(row(URI_B, "beach"))

        assertEquals(setOf(URI_A), matching("smoked tofu"))
    }

    @Test
    fun `a photo read with no text is never a match`() = runTest {
        dao.upsert(row(URI_A, ""))

        assertEquals(emptySet<String>(), matching("a"))
    }

    @Test
    fun `a percent sign in the phrase is taken literally`() = runTest {
        dao.upsert(row(URI_A, "sale 1000 off"))
        dao.upsert(row(URI_B, "sale 100% off"))

        assertEquals(setOf(URI_B), matching("100%"))
    }

    @Test
    fun `an underscore in the phrase is taken literally`() = runTest {
        dao.upsert(row(URI_A, "file a-b"))
        dao.upsert(row(URI_B, "file a_b"))

        assertEquals(setOf(URI_B), matching("a_b"))
    }

    @Test
    fun `the escape character in the phrase is taken literally`() = runTest {
        dao.upsert(row(URI_A, "wow!"))
        dao.upsert(row(URI_B, "wow"))

        assertEquals(setOf(URI_A), matching("wow!"))
    }

    @Test
    fun `another account's text is never a match`() = runTest {
        dao.upsert(row(URI_A, "tofu", userId = OTHER_USER))

        assertEquals(emptySet<String>(), matching("tofu"))
    }

    @Test
    fun `only rows of the current reader generation count as read`() = runTest {
        dao.upsert(row(URI_A, "old", version = 1))
        dao.upsert(row(URI_B, "new", version = 2))

        assertEquals(listOf(URI_B), dao.readKeysForUser(USER, modelVersion = 2))
    }

    @Test
    fun `a device-keyed row moves to its cloud key`() = runTest {
        dao.upsert(row(URI_A, "tofu"))

        val moved = dao.rekeyPhotos(USER, listOf(URI_A to LINK_A))

        assertEquals(1, moved)
        assertEquals(setOf(LINK_A), matching("tofu"))
    }

    @Test
    fun `an existing cloud-keyed row wins and the device-keyed row is dropped`() = runTest {
        dao.upsert(row(URI_A, "device"))
        dao.upsert(row(LINK_A, "cloud"))

        dao.rekeyPhotos(USER, listOf(URI_A to LINK_A))

        assertEquals(listOf(LINK_A), dao.keysForUser(USER))
        assertEquals(setOf(LINK_A), matching("cloud"))
    }

    @Test
    fun `wiping an account leaves the other account's text`() = runTest {
        dao.upsert(row(URI_A, "tofu"))
        dao.upsert(row(URI_A, "tofu", userId = OTHER_USER))

        dao.deleteAllForUser(USER)

        assertEquals(emptyList<String>(), dao.keysForUser(USER))
        assertEquals(listOf(URI_A), dao.keysForUser(OTHER_USER))
    }

    private companion object {
        const val USER = "u1"
        const val OTHER_USER = "u2"
        const val URI_A = "content://media/external/images/media/1"
        const val URI_B = "content://media/external/images/media/2"
        const val LINK_A = "linkA"
    }
}
