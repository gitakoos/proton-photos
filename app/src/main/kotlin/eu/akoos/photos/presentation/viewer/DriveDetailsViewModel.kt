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

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.details.DriveNodeFacts
import eu.akoos.photos.data.details.detailsJsonText
import eu.akoos.photos.data.repository.drive.LinkDetailHelpers
import eu.akoos.photos.data.sdk.SdkNodeDetailsOps
import eu.akoos.photos.data.sdk.driveNodeFactsOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.proton.core.accountmanager.domain.AccountManager
import javax.inject.Inject

/** What the details sheet knows of a Drive photo's own facts. */
sealed interface DriveDetailsState {
    /** Not a Drive photo, or no account to ask with. */
    data object None : DriveDetailsState
    data class Loading(val key: String) : DriveDetailsState
    data class Loaded(val key: String, val facts: DriveNodeFacts) : DriveDetailsState
    /** Drive gave nothing for it, or there is no account to ask with. */
    data class Missing(val key: String) : DriveDetailsState
}

/** The photo a [DriveDetailsState] is about, or null for [DriveDetailsState.None]. */
internal val DriveDetailsState.key: String?
    get() = when (this) {
        DriveDetailsState.None -> null
        is DriveDetailsState.Loading -> key
        is DriveDetailsState.Loaded -> key
        is DriveDetailsState.Missing -> key
    }

internal fun driveDetailsKey(volumeId: String, linkId: String): String = "$volumeId~$linkId"

/** Reads a Drive photo's facts for the details sheet and writes them out as JSON where the user picks. */
@HiltViewModel
class DriveDetailsViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val accountManager: AccountManager,
    private val sdkNodeDetails: SdkNodeDetailsOps,
    private val linkDetails: LinkDetailHelpers,
) : ViewModel() {
    private val _state = MutableStateFlow<DriveDetailsState>(DriveDetailsState.None)
    val state: StateFlow<DriveDetailsState> = _state.asStateFlow()
    private var loading: Job? = null

    /** Reads the photo [linkId] on [volumeId] unless it is the one already read; null clears the state. */
    fun load(volumeId: String?, linkId: String?) {
        if (volumeId.isNullOrBlank() || linkId.isNullOrBlank()) {
            loading?.cancel()
            _state.value = DriveDetailsState.None
            return
        }
        val key = driveDetailsKey(volumeId, linkId)
        val current = _state.value
        if (current is DriveDetailsState.Loaded && current.key == key) return
        if (current is DriveDetailsState.Loading && current.key == key) return
        loading?.cancel()
        _state.value = DriveDetailsState.Loading(key)
        loading = viewModelScope.launch {
            val userId = accountManager.getPrimaryUserId().first()
            if (userId == null) {
                _state.value = DriveDetailsState.Missing(key)
                return@launch
            }
            // The page holds rows for these reads, so a stalled network must not hold them for good.
            val facts = withTimeoutOrNull(DRIVE_READ_TIMEOUT_MS) {
                coroutineScope {
                    val node = async { readOrNull("node") { sdkNodeDetails.node(userId, volumeId, linkId) } }
                    val link = async { readOrNull("link") { linkDetails.batchFetchLinkDetails(userId, volumeId, listOf(linkId))[linkId] } }
                    driveNodeFactsOf(volumeId, linkId, node.await(), link.await())
                }
            }
            _state.value = if (facts != null) DriveDetailsState.Loaded(key, facts) else DriveDetailsState.Missing(key)
        }
    }

    /** Writes [facts] as JSON to [uri]; [sensitive] false leaves names and addresses out. True when it was written. */
    suspend fun save(facts: DriveNodeFacts, uri: Uri, sensitive: Boolean): Boolean = withContext(Dispatchers.IO) {
        try {
            val stream = context.contentResolver.openOutputStream(uri, "wt") ?: return@withContext false
            stream.use { it.write(detailsJsonText(facts, sensitive).toByteArray(Charsets.UTF_8)) }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "saving the details failed: ${e.javaClass.simpleName}")
            false
        }
    }

    // A failed read's message can carry a signer's address, so only its kind is logged.
    private suspend fun <T> readOrNull(what: String, read: suspend () -> T?): T? = try {
        read()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "reading the $what failed: ${e.javaClass.simpleName}")
        null
    }

    private companion object {
        const val TAG = "DriveDetails"
        const val DRIVE_READ_TIMEOUT_MS = 20_000L
    }
}
