/*
 * Photos for Proton
 * Copyright (C) 2026 Akoos <https://akoos.eu>
 *
 * Source:  https://github.com/gitakoos/photos-desktop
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

package eu.akoos.photos.data.semantic

import eu.akoos.photos.domain.entity.GalleryItem

/**
 * Generation of the text reader the stored photo text came from, kept on every row. Raising it reads
 * every photo again with the new reader; the older text stays searchable until its row is replaced.
 */
const val PHOTO_TEXT_MODEL_VERSION = 1

/** How many reads of one photo in a row may fail (a timeout, an error in the reader) before the walk
 *  stores it as holding no text, so a photo the reader cannot finish is not fetched again for good. */
const val PHOTO_TEXT_READ_ATTEMPTS = 2

/**
 * One photo's share of a semantic pass: [embed] when it holds no embedding yet, [read] when its text
 * is still to be read. A photo with an embedding and no text row is a read-only item, which loads the
 * photo the same way but never writes an embedding.
 */
internal data class SemanticWork(val item: GalleryItem, val embed: Boolean, val read: Boolean) {
    val key: String get() = item.stableId
}

/**
 * Every photo the pass has work for, in library order. A photo is embedded when [embeddedKeys] holds no
 * row for it, and read when [readText] is on and [readKeys] (the rows of the current reader generation)
 * holds none. A photo whose embedding is a tombstone ([tombstoneKeys]) is not read: its source did not
 * load for the embedding and will not load for the reader either. Pure so the selection is unit-tested.
 */
internal fun semanticWorkItems(
    items: List<GalleryItem>,
    embeddedKeys: Set<String>,
    readText: Boolean,
    readKeys: Set<String> = emptySet(),
    tombstoneKeys: Set<String> = emptySet(),
): List<SemanticWork> = items.mapNotNull { item ->
    val key = item.stableId
    val embed = key !in embeddedKeys
    val read = readText && key !in readKeys && (embed || key !in tombstoneKeys)
    if (embed || read) SemanticWork(item, embed, read) else null
}

/** Whether a photo whose read just failed, after [priorAttempts] earlier failures, is now stored as
 *  holding no text rather than read again later. */
internal fun photoTextReadSettles(priorAttempts: Int): Boolean = priorAttempts + 1 >= PHOTO_TEXT_READ_ATTEMPTS
