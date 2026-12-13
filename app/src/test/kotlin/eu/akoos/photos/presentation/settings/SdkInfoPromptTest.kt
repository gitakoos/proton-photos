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
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.preferencesOf
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.data.sdk.SdkGate
import eu.akoos.photos.data.sdk.SdkRoute
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import me.proton.core.accountmanager.domain.AccountManager
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The note after What's New about Proton's Drive library: when it is due, and that the backup question waits for it. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SdkInfoPromptTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var vm: SdkInfoPromptViewModel? = null

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        runBlocking { context.settingsDataStore.edit { it.clear() } }
    }

    @After
    fun tearDown() {
        vm?.viewModelScope?.cancel()
        Dispatchers.resetMain()
    }

    @Test
    fun `a signed in upgrade that never saw the note gets it`() {
        assertTrue(sdkInfoDue(preferencesOf(), capable = true, signedIn = true, debug = false))
    }

    @Test
    fun `a guest never gets the note`() {
        assertFalse(sdkInfoDue(preferencesOf(), capable = true, signedIn = false, debug = false))
    }

    @Test
    fun `a phone the Drive library cannot run on never gets the note`() {
        assertFalse(sdkInfoDue(preferencesOf(), capable = false, signedIn = true, debug = false))
    }

    @Test
    fun `the note is shown only once`() {
        val prefs = preferencesOf(SettingsKeys.SDK_INFO_SHOWN to true)
        assertFalse(sdkInfoDue(prefs, capable = true, signedIn = true, debug = false))
    }

    @Test
    fun `every switch turned off by hand leaves the note out`() {
        val prefs = preferencesOf(*SdkRoute.entries.map { it.key to false }.toTypedArray())
        assertFalse(sdkInfoDue(prefs, capable = true, signedIn = true, debug = false))
    }

    @Test
    fun `one switch left on keeps the note due`() {
        val prefs = preferencesOf(SettingsKeys.SDK_ROUTE_TAGS to false, SettingsKeys.SDK_ROUTE_UPLOAD to false)
        assertTrue(sdkInfoDue(prefs, capable = true, signedIn = true, debug = false))
    }

    @Test
    fun `when the note is due the backup question waits`() = runBlocking {
        val vm = viewModel(signedIn = true)

        vm.afterWhatsNew().join()

        assertTrue(vm.visible.value)
        assertNull(vm.next.value)
    }

    @Test
    fun `OK hands over to the backup question at once and stores the note as shown`() = runBlocking {
        val vm = viewModel(signedIn = true)
        vm.afterWhatsNew().join()

        vm.answer(openSettings = false).join()

        assertFalse(vm.visible.value)
        assertEquals(SdkInfoNext.NOW, vm.next.value)
        assertEquals(true, context.settingsDataStore.data.first()[SettingsKeys.SDK_INFO_SHOWN])
    }

    @Test
    fun `open settings hands over to the backup question after the settings page`() = runBlocking {
        val vm = viewModel(signedIn = true)
        vm.afterWhatsNew().join()

        vm.answer(openSettings = true).join()

        assertEquals(SdkInfoNext.AFTER_SETTINGS, vm.next.value)
        assertEquals(true, context.settingsDataStore.data.first()[SettingsKeys.SDK_INFO_SHOWN])
    }

    @Test
    fun `with no note due the backup question comes at once`() = runBlocking {
        val vm = viewModel(signedIn = false)

        vm.afterWhatsNew().join()

        assertFalse(vm.visible.value)
        assertEquals(SdkInfoNext.NOW, vm.next.value)
    }

    @Test
    fun `a note seen before is not shown after the next What's New`() = runBlocking {
        context.settingsDataStore.edit { it[SettingsKeys.SDK_INFO_SHOWN] = true }
        val vm = viewModel(signedIn = true)

        vm.afterWhatsNew().join()

        assertFalse(vm.visible.value)
        assertEquals(SdkInfoNext.NOW, vm.next.value)
    }

    @Test
    fun `the handover is taken once`() = runBlocking {
        val vm = viewModel(signedIn = false)
        vm.afterWhatsNew().join()

        vm.nextTaken()

        assertNull(vm.next.value)
    }

    private fun viewModel(signedIn: Boolean): SdkInfoPromptViewModel {
        val accounts = mockk<AccountManager> {
            every { getPrimaryUserId() } returns flowOf(if (signedIn) UserId("user") else null)
        }
        val gate = mockk<SdkGate> { every { isCapable } returns true }
        return SdkInfoPromptViewModel(context, accounts, gate).also { vm = it }
    }
}
