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

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import eu.akoos.photos.data.db.entity.PhotoTextEntity

/** Pairs [PhotoTextDao.rekeyPhotos] moves per transaction, the same bound the embedding re-key uses. */
private const val TEXT_REKEY_BATCH_SIZE = 500

@Dao
interface PhotoTextDao {

    @Upsert
    suspend fun upsert(row: PhotoTextEntity)

    /** Every photo key already read by the reader generation [modelVersion] for the account: the walk's
     *  skip set for the text pass. A row from an older generation is not in it, so that photo is read again. */
    @Query("SELECT photoKey FROM photo_text WHERE userId = :userId AND modelVersion = :modelVersion")
    suspend fun readKeysForUser(userId: String, modelVersion: Int): List<String>

    /** Every photo key holding a text row for the account, of any generation, so a backup re-key moves
     *  older rows too. */
    @Query("SELECT photoKey FROM photo_text WHERE userId = :userId")
    suspend fun keysForUser(userId: String): List<String>

    /**
     * The photo keys whose text holds [pattern], a LIKE pattern built by [photoTextLikePattern]. Keys
     * only: the text itself never leaves the database, so a large library is never loaded to search it.
     */
    @Query("SELECT photoKey FROM photo_text WHERE userId = :userId AND text LIKE :pattern ESCAPE '!'")
    suspend fun keysMatching(userId: String, pattern: String): List<String>

    @Query("DELETE FROM photo_text WHERE userId = :userId AND photoKey = :photoKey")
    suspend fun deleteByPhotoKey(userId: String, photoKey: String)

    @Query("UPDATE OR IGNORE photo_text SET photoKey = :newKey WHERE userId = :userId AND photoKey = :oldKey")
    suspend fun moveRowIfKeyFree(userId: String, oldKey: String, newKey: String): Int

    /**
     * Moves each photo's text from its device content URI ([Pair.first]) to its Drive linkId
     * ([Pair.second]) once it is backed up, exactly as the embedding re-key does: when the linkId already
     * holds a row that row is kept and the URI row dropped, so one row per photo remains. A self pair
     * changes nothing. Returns how many rows moved.
     */
    suspend fun rekeyPhotos(userId: String, pairs: List<Pair<String, String>>): Int {
        var moved = 0
        for (batch in pairs.chunked(TEXT_REKEY_BATCH_SIZE)) moved += rekeyPhotoBatch(userId, batch)
        return moved
    }

    @Transaction
    suspend fun rekeyPhotoBatch(userId: String, pairs: List<Pair<String, String>>): Int {
        var moved = 0
        for ((oldKey, newKey) in pairs) {
            if (oldKey == newKey) continue
            moved += moveRowIfKeyFree(userId, oldKey, newKey)
            deleteByPhotoKey(userId, oldKey)
        }
        return moved
    }

    /** Removes every text row for the account, with the rest of its search index. */
    @Query("DELETE FROM photo_text WHERE userId = :userId")
    suspend fun deleteAllForUser(userId: String)
}

/** A LIKE pattern matching any text that holds [phrase] as it is, with LIKE's own wildcards and the
 *  escape character in it taken literally. */
fun photoTextLikePattern(phrase: String): String =
    "%" + phrase.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%"
