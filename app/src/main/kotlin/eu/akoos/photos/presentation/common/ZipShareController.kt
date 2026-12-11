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

package eu.akoos.photos.presentation.common

import android.content.Context
import android.content.Intent
import android.os.StatFs
import android.util.Log
import androidx.core.net.toUri
import eu.akoos.photos.R
import eu.akoos.photos.data.preferences.SettingsKeys
import eu.akoos.photos.data.preferences.currentShareStripConfig
import eu.akoos.photos.data.preferences.settingsDataStore
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.util.ShareIntentBuilder
import eu.akoos.photos.util.ZipShareItem
import eu.akoos.photos.util.ZipShareResult
import eu.akoos.photos.util.writeShareZip
import eu.akoos.photos.util.zipNeededBytes
import eu.akoos.photos.util.zipPasswordUsable
import eu.akoos.photos.util.zipShareRefuses
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Where a Send as ZIP stands: nothing, the plain-or-password choice, or the ZIP being written. */
sealed class ZipShareState {
    data object Idle : ZipShareState()
    data class Choosing(val count: Int, val totalBytes: Long, val neededBytes: Long, val freeBytes: Long) : ZipShareState() {
        val fits: Boolean get() = freeBytes >= neededBytes
    }
    data class Working(val done: Int, val total: Int) : ZipShareState()
}

/** The message a finished ZIP share owes the user, or null when the chooser speaks for it. */
internal fun zipShareMessage(context: Context, result: ZipShareResult): String? {
    val lines = buildList {
        if (result.added > 0 || result.failed > 0) {
            shareOutcome(result.added, result.failed).message()?.let { add(it.resolve(context)) }
        }
        if (result.hidden > 0) {
            add(context.resources.getQuantityString(R.plurals.zip_hidden_left_out, result.hidden, result.hidden))
        }
    }
    return lines.takeIf { it.isNotEmpty() }?.joinToString("\n")
}

/** A [GalleryItem] as a ZIP share item; a Drive-only one is downloaded by [download] when its turn comes. */
fun GalleryItem.toZipShareItem(download: suspend (GalleryItem.CloudOnly) -> android.net.Uri): ZipShareItem {
    val (mime, name) = ShareIntentBuilder.shareMimeAndName(this)
    return when (this) {
        is GalleryItem.LocalOnly -> ZipShareItem(name, mime, captureTimeMs, local.sizeBytes, local.uri, null) {
            local.uri.toUri()
        }
        is GalleryItem.Synced -> ZipShareItem(name, mime, captureTimeMs, local.sizeBytes, local.uri, cloud.linkId) {
            local.uri.toUri()
        }
        is GalleryItem.CloudOnly -> ZipShareItem(name, mime, captureTimeMs, cloud.sizeBytes, null, cloud.linkId) {
            download(this)
        }
    }
}

/** Send as ZIP for one screen; the password lives only for the run and is never stored or logged. */
class ZipShareController(
    private val scope: CoroutineScope,
    private val context: Context,
    private val onIntent: (Intent) -> Unit,
    private val onMessage: (String) -> Unit,
    private val onStarted: () -> Unit = {},
    private val extraHiddenLinkIds: suspend () -> Set<String> = { emptySet() },
) {
    private val _state = MutableStateFlow<ZipShareState>(ZipShareState.Idle)
    val state: StateFlow<ZipShareState> = _state.asStateFlow()

    private var pending: List<ZipShareItem> = emptyList()
    private var refusedAtOffer = 0
    private var job: Job? = null

    /** Leaves out hidden items first, so the choice counts only what can go in; with none left it only says so. */
    fun offer(items: List<ZipShareItem>) {
        if (items.isEmpty() || _state.value !is ZipShareState.Idle || job?.isActive == true) return
        job = scope.launch {
            val hidden = try {
                hiddenCloudLinkIds()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "hidden set unreadable: ${e.javaClass.simpleName}")
                onMessage(context.getString(R.string.zip_failed))
                return@launch
            }
            val allowed = items.filterNot { zipShareRefuses(context, it, hidden) }
            val refused = items.size - allowed.size
            if (allowed.isEmpty()) {
                zipShareMessage(context, ZipShareResult(null, 0, 0, refused))?.let(onMessage)
                return@launch
            }
            pending = allowed
            refusedAtOffer = refused
            val total = allowed.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            val largest = allowed.maxOf { it.sizeBytes.coerceAtLeast(0L) }
            val free = runCatching { StatFs(context.cacheDir.path).availableBytes }.getOrDefault(Long.MAX_VALUE)
            _state.value = ZipShareState.Choosing(allowed.size, total, zipNeededBytes(total, largest), free)
        }
    }

    fun dismiss() {
        if (_state.value !is ZipShareState.Choosing) return
        pending = emptyList()
        _state.value = ZipShareState.Idle
    }

    fun start(password: String?) {
        val choosing = _state.value as? ZipShareState.Choosing ?: return
        if (password != null && !zipPasswordUsable(password)) return
        if (!choosing.fits) return
        val items = pending
        val refused = refusedAtOffer
        pending = emptyList()
        _state.value = ZipShareState.Working(0, items.size)
        onStarted()
        job = scope.launch {
            try {
                val hidden = hiddenCloudLinkIds()
                val stripConfig = currentShareStripConfig(context)
                val result = writeShareZip(context, items, password, hidden, stripConfig, onProgress = { done ->
                    _state.value = ZipShareState.Working(done, items.size)
                })
                result.uri?.let { onIntent(ShareIntentBuilder.buildSendIntent(context, listOf(it), "application/zip")) }
                zipShareMessage(context, result.copy(hidden = result.hidden + refused))?.let(onMessage)
            } catch (e: CancellationException) {
                onMessage(context.getString(R.string.zip_cancelled))
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "zip share failed: ${e.javaClass.simpleName}")
                onMessage(context.getString(R.string.zip_failed))
            }
        }.also {
            it.invokeOnCompletion { _ ->
                job = null
                _state.value = ZipShareState.Idle
            }
        }
    }

    fun cancel() {
        job?.cancel()
    }

    // Not caught: a hidden set that cannot be read stops the ZIP rather than letting a hidden photo in.
    private suspend fun hiddenCloudLinkIds(): Set<String> =
        context.settingsDataStore.data.first()[SettingsKeys.HIDDEN_CLOUD_PHOTO_IDS].orEmpty() + extraHiddenLinkIds()

    private companion object {
        const val TAG = "ZipShare"
    }
}
