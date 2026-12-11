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

import androidx.datastore.preferences.core.preferencesOf
import eu.akoos.photos.data.preferences.SettingsKeys
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** When the question after What's New about the backup to Drive is due, and what it lists. */
class DriveBackupPromptTest {

    private val allOn = preferencesOf(
        SettingsKeys.AI_FEATURES_ENABLED to true,
        SettingsKeys.FACE_ENABLED to true,
        SettingsKeys.SEMANTIC_ENABLED to true,
    )

    @Test
    fun an_account_never_asked_with_the_backup_off_gets_faces_search_and_the_rest() {
        assertEquals(
            listOf(DriveBackupItem.FACES, DriveBackupItem.SEARCH, DriveBackupItem.REST),
            driveBackupPromptItems(allOn, capable = true, signedIn = true),
        )
    }

    @Test
    fun a_guest_is_never_asked() {
        assertNull(driveBackupPromptItems(allOn, capable = true, signedIn = false))
    }

    @Test
    fun a_phone_the_drive_client_cannot_run_on_is_never_asked() {
        assertNull(driveBackupPromptItems(allOn, capable = false, signedIn = true))
    }

    @Test
    fun a_backup_already_on_is_not_asked_about() {
        val prefs = preferencesOf(SettingsKeys.SHARED_BACKUP_ENABLED to true)
        assertNull(driveBackupPromptItems(prefs, capable = true, signedIn = true))
    }

    @Test
    fun an_answered_question_is_not_asked_again() {
        val prefs = preferencesOf(SettingsKeys.SHARED_BACKUP_PROMPTED to true)
        assertNull(driveBackupPromptItems(prefs, capable = true, signedIn = true))
    }

    @Test
    fun a_backup_that_ran_once_and_was_turned_off_is_not_asked_about() {
        val prefs = preferencesOf(SettingsKeys.SHARED_BACKUP_LAST_AT to 1_000L, SettingsKeys.SHARED_BACKUP_ENABLED to false)
        assertNull(driveBackupPromptItems(prefs, capable = true, signedIn = true))
    }

    @Test
    fun with_faces_and_search_off_only_the_rest_is_listed() {
        assertEquals(listOf(DriveBackupItem.REST), driveBackupPromptItems(preferencesOf(), capable = true, signedIn = true))
    }

    @Test
    fun copy_text_alone_lists_the_search_line() {
        val prefs = preferencesOf(SettingsKeys.OCR_ENABLED to true)
        assertEquals(
            listOf(DriveBackupItem.SEARCH, DriveBackupItem.REST),
            driveBackupPromptItems(prefs, capable = true, signedIn = true),
        )
    }

    @Test
    fun faces_with_the_ai_features_switched_off_are_not_listed() {
        val prefs = preferencesOf(SettingsKeys.AI_FEATURES_ENABLED to false, SettingsKeys.FACE_ENABLED to true)
        assertEquals(listOf(DriveBackupItem.REST), driveBackupPromptItems(prefs, capable = true, signedIn = true))
    }
}
