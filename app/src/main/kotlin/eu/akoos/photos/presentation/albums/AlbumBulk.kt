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

package eu.akoos.photos.presentation.albums

import eu.akoos.photos.domain.entity.Album
import kotlinx.coroutines.CancellationException

/** The actions a selection of albums is offered; each one only when it applies to every album picked. */
data class AlbumBulkOffer(
    val delete: Boolean,
    val hide: Boolean,
    val download: Boolean,
)

/** How a run over albums ended: [ok] in the order they ran, with what each step returned, and [failed]. */
data class InTurnResult<T>(
    val ok: List<Pair<String, T>>,
    val failed: List<String>,
)

/** A delete run sorted: gone, held back by the server because photos live only in that album, or failed. */
data class SortedDeletes(
    val deleted: List<String>,
    val stranded: List<String>,
    val failed: List<String>,
)

/** The selection side of the Albums grid, kept to plain data so the desktop's rules can be matched case by case. */
object AlbumBulk {

    /** Deleting is the owner's, so an album someone else shared keeps Delete off. Download needs a photo somewhere in the selection. */
    fun offer(albums: List<Album>): AlbumBulkOffer {
        if (albums.isEmpty()) return AlbumBulkOffer(delete = false, hide = false, download = false)
        return AlbumBulkOffer(
            delete = albums.none { it.isSharedWithMe },
            hide = true,
            download = albums.any { it.photoCount > 0 },
        )
    }

    /** The selection narrowed to the albums still on screen, or null when nothing has to go. */
    fun keepShown(selected: Set<String>, shown: List<String>): Set<String>? {
        val kept = selected.intersect(shown.toSet())
        return if (kept.size == selected.size) null else kept
    }

    /**
     * Runs [step] over the albums one at a time, since each album is its own request on the server.
     * One that fails leaves the rest to run; a cancelled run stops. [onProgress] hears how many are
     * done after each album.
     */
    suspend fun <T> runInTurn(
        ids: List<String>,
        step: suspend (String) -> T,
        onProgress: (done: Int, total: Int) -> Unit = { _, _ -> },
    ): InTurnResult<T> {
        val ok = mutableListOf<Pair<String, T>>()
        val failed = mutableListOf<String>()
        for (id in ids) {
            try {
                ok += id to step(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                failed += id
            }
            onProgress(ok.size + failed.size, ids.size)
        }
        return InTurnResult(ok, failed)
    }

    /** [run]'s steps answer true for an album deleted and false for one the server held back. */
    fun sortDeletes(run: InTurnResult<Boolean>): SortedDeletes = SortedDeletes(
        deleted = run.ok.filter { it.second }.map { it.first },
        stranded = run.ok.filterNot { it.second }.map { it.first },
        failed = run.failed,
    )

    /** An album's photos to download: its members less the hidden ones, each once. */
    fun photosToDownload(members: List<String>, hidden: Set<String>): List<String> =
        members.filterNot { it in hidden }.distinct()
}
