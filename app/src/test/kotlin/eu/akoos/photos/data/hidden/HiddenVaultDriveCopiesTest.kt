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

package eu.akoos.photos.data.hidden

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.dao.TestDatabase
import eu.akoos.photos.data.db.entity.PhotoListingEntity
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Pins which vaulted photos the app shows as having a Drive copy ([HiddenVaultDriveCopies]): the ones whose
 * recorded copy the account's cloud listing still holds, so a copy trashed in Drive since the hide stops
 * counting, and every surface still gets an answer when nothing is paired.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HiddenVaultDriveCopiesTest {

    private lateinit var context: Context
    private lateinit var db: TestDatabase
    private val accounts = mockk<AccountManager>()

    @Before
    fun setUp(): Unit = runBlocking {
        context = ApplicationProvider.getApplicationContext()
        context.settingsDataStore.edit { it.clear() }
        db = Room.inMemoryDatabaseBuilder(context, TestDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        every { accounts.getPrimaryUserId() } returns flowOf(UserId("user1"))
    }

    @After
    fun tearDown(): Unit = runBlocking {
        db.close()
        context.settingsDataStore.edit { it.clear() }
    }

    private fun copies() = HiddenVaultDriveCopies(context, accounts, db.photoListingDao())

    private suspend fun pair(vararg entries: String) {
        context.settingsDataStore.edit { it[SettingsKeys.HIDDEN_URI_CLOUD_ID_MAP] = entries.toSet() }
    }

    private fun listed(linkId: String) = PhotoListingEntity(
        linkId = linkId,
        shareId = "share1",
        volumeId = "vol1",
        userId = "user1",
        captureTime = 1000L,
        displayName = "$linkId.jpg",
        mimeType = "image/jpeg",
        sizeBytes = 1024L,
        revisionId = "rev1",
        thumbnailUrl = null,
        parentLinkId = null,
        isChildOfAlbum = false,
    )

    @Test
    fun `with no paired vault photo it answers with no Drive copies`() = runBlocking {
        assertEquals(emptySet<String>(), copies().observeConfirmedUris().first())
    }

    @Test
    fun `with no account it answers with no Drive copies`() = runBlocking {
        every { accounts.getPrimaryUserId() } returns flowOf(null)
        pair("v/a|L1")
        db.photoListingDao().insertAll(listOf(listed("L1")))

        assertEquals(emptySet<String>(), copies().observeConfirmedUris().first())
    }

    @Test
    fun `a paired photo counts while the listing holds its Drive copy`() = runBlocking {
        pair("v/a|L1", "v/b|L2")
        db.photoListingDao().insertAll(listOf(listed("L1"), listed("L2")))

        assertEquals(setOf("v/a", "v/b"), copies().observeConfirmedUris().first())
    }

    @Test
    fun `a paired photo whose Drive copy left the listing stops counting`() = runBlocking {
        pair("v/a|L1", "v/b|L2")
        db.photoListingDao().insertAll(listOf(listed("L1"), listed("L2")))

        db.photoListingDao().deleteByLinkIds("user1", listOf("L1"))

        assertEquals(setOf("v/b"), copies().observeConfirmedUris().first())
    }
}
