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

package eu.akoos.photos.data.db.entity

import androidx.room.Entity
import androidx.room.Index

/**
 * The text read off one photo by the on-device reader, kept so a quoted search term finds the photos
 * that show those words. [photoKey] is the GalleryItem.stableId keyspace the image embeddings use, so a
 * match joins straight back to the timeline and follows the photo through a backup re-key.
 *
 * [text] is folded the way the search folds a query (lower case, accents removed) with every run of
 * whitespace collapsed to one space, the lines joined in reading order, so a phrase that wraps onto the
 * next line still matches. An empty [text] means the photo was read and holds no text, which keeps it
 * from being read again. [modelVersion] is the reader generation that produced the row, so a newer
 * reader reads the photo again while the older text stays searchable until it is replaced.
 */
@Entity(
    tableName = "photo_text",
    primaryKeys = ["userId", "photoKey"],
    indices = [Index("userId")],
)
data class PhotoTextEntity(
    val userId: String,
    val photoKey: String,
    val text: String,
    val modelVersion: Int,
)
