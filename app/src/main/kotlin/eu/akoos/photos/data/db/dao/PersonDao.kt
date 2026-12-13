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
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import eu.akoos.photos.data.db.entity.PersonEntity
import eu.akoos.photos.util.flatMapSqlChunks
import kotlinx.coroutines.flow.Flow

/** Person ids per recount statement, well inside the 999 host-variable floor of Android 11 and older. */
private const val RECOUNT_SLICE = 500

/** True for a person row the user hid, matched by name against `person_hidden`; the rows an ordinary people
 *  list leaves out and the hidden list reads. */
private const val IS_HIDDEN =
    "EXISTS (SELECT 1 FROM person_hidden h WHERE h.userId = person.userId AND h.name = person.displayName AND h.hidden = 1)"

@Dao
interface PersonDao {

    /** Inserts a new person and returns its generated id, so the faces it owns can point back to it
     *  right away. */
    @Insert
    suspend fun insert(person: PersonEntity): Long

    /** Insert or replace a person by id, for updating a cluster the app already tracks. */
    @Upsert
    suspend fun upsert(person: PersonEntity)

    /** Live stream of the account's people, most-photographed first, the people screen's source. A hidden person
     *  is left out, so no people surface or suggestion built on this stream offers it. */
    @Query("SELECT * FROM person WHERE userId = :userId AND NOT $IS_HIDDEN ORDER BY faceCount DESC")
    fun observePeopleForUser(userId: String): Flow<List<PersonEntity>>

    /** [observePeopleForUser] narrowed to the people carrying a name, in the same order, for the surfaces
     *  that show or count named people only: a write then re-reads those rows rather than every group. A
     *  name of spaces still comes through, so the caller's own blank check stays what decides. */
    @Query(
        "SELECT * FROM person WHERE userId = :userId AND displayName IS NOT NULL AND displayName != '' " +
            "AND NOT $IS_HIDDEN ORDER BY faceCount DESC, id",
    )
    fun observeNamedPeopleForUser(userId: String): Flow<List<PersonEntity>>

    /** The people the user hid, most-photographed first, named and never-named groups alike. A never-named group
     *  carries its reserved name in [PersonEntity.displayName]; the caller shows it as unnamed. */
    @Query("SELECT * FROM person WHERE userId = :userId AND $IS_HIDDEN ORDER BY faceCount DESC, id")
    fun observeHiddenPeopleForUser(userId: String): Flow<List<PersonEntity>>

    /** The ids of the account's hidden people, for the passes that must never offer or merge one. */
    @Query("SELECT id FROM person WHERE userId = :userId AND $IS_HIDDEN")
    suspend fun hiddenPersonIds(userId: String): List<Long>

    /** [namedPeopleForUser] without the hidden people, for a pass that offers people to choose from. */
    @Query("SELECT * FROM person WHERE userId = :userId AND displayName IS NOT NULL AND NOT $IS_HIDDEN")
    suspend fun visibleNamedPeopleForUser(userId: String): List<PersonEntity>

    /** Live stream of one of the account's people, or null while there is none of that id. */
    @Query("SELECT * FROM person WHERE userId = :userId AND id = :id LIMIT 1")
    fun observePersonForUser(userId: String, id: Long): Flow<PersonEntity?>

    /** One person by id, or null. */
    @Query("SELECT * FROM person WHERE id = :id LIMIT 1")
    suspend fun personById(id: Long): PersonEntity?

    /** The people among [ids] that still exist, in statements inside the SQL host-variable limit. */
    suspend fun peopleByIds(ids: Collection<Long>): List<PersonEntity> =
        ids.toSet().flatMapSqlChunks { peopleByIdsChunk(it) }

    @Query("SELECT * FROM person WHERE id IN (:ids)")
    suspend fun peopleByIdsChunk(ids: List<Long>): List<PersonEntity>

    /** Every person the user has named, read before a rebuild so those names can be carried onto the
     *  new clusters instead of being lost when the person table is rebuilt. */
    @Query("SELECT * FROM person WHERE userId = :userId AND displayName IS NOT NULL")
    suspend fun namedPeopleForUser(userId: String): List<PersonEntity>

    /** Every person (named and unnamed clusters), for one-shot passes like the suggestion engine. */
    @Query("SELECT * FROM person WHERE userId = :userId")
    suspend fun allForUser(userId: String): List<PersonEntity>

    /** The account's single "Unsorted" bucket id, read before a rebuild so the leftover faces keep the
     *  same person id across passes (an open screen keyed to it does not go stale). Null when none. */
    @Query("SELECT id FROM person WHERE userId = :userId AND isOther = 1 LIMIT 1")
    suspend fun otherPersonId(userId: String): Long?

    /** Renames a person, or clears the name back to null. */
    @Query("UPDATE person SET displayName = :name WHERE id = :id")
    suspend fun updateName(id: Long, name: String?)

    /** Refreshes a person's cover face and cached photo count (distinct photos, never faces). */
    @Query("UPDATE person SET coverFaceId = :coverFaceId, faceCount = :faceCount WHERE id = :id")
    suspend fun updateCoverAndCount(id: Long, coverFaceId: String?, faceCount: Int)

    /** Recounts each of [ids]' cached photo count from its kept faces (distinct photos), in slices that
     *  stay inside the host-variable limit. Faces only: a named person's manually attached photos are
     *  not in this count, so the caller refreshes those through the manual-photo union instead. */
    suspend fun recountPhotos(ids: Collection<Long>) {
        for (slice in ids.chunked(RECOUNT_SLICE)) recountPhotosSlice(slice)
    }

    /** Deletes the people [ids], in slices that stay inside the host-variable limit. */
    suspend fun deleteByIds(ids: Collection<Long>) {
        for (slice in ids.chunked(RECOUNT_SLICE)) deleteByIdsSlice(slice)
    }

    @Query("DELETE FROM person WHERE id IN (:ids)")
    suspend fun deleteByIdsSlice(ids: List<Long>)

    @Query(
        "UPDATE person SET faceCount = (SELECT COUNT(DISTINCT photoKey) FROM face " +
            "WHERE face.personId = person.id AND face.rejected = 0) WHERE id IN (:ids)",
    )
    suspend fun recountPhotosSlice(ids: List<Long>)

    /** Sets only a person's cover face, for a user's explicit cover pick. */
    @Query("UPDATE person SET coverFaceId = :coverFaceId WHERE id = :id")
    suspend fun updateCover(id: Long, coverFaceId: String)

    /** The account's people whose cover is one of [faceIds], so a backup re-key can move each cover off a
     *  face it merges away or renames. Chunked for the SQL host-variable limit. */
    suspend fun peopleCoveredBy(userId: String, faceIds: Collection<String>): List<PersonEntity> =
        faceIds.flatMapSqlChunks { peopleCoveredByChunk(userId, it) }

    @Query("SELECT * FROM person WHERE userId = :userId AND coverFaceId IN (:faceIds)")
    suspend fun peopleCoveredByChunk(userId: String, faceIds: List<String>): List<PersonEntity>

    /** Follows each of the account's covers that is a face on [oldKey] (a face id is `photoKey#index`) to the
     *  same face under [newKey], when a backup re-key moves the photo's faces. The substr prefix match avoids
     *  LIKE wildcards a content uri could contain. */
    @Query(
        "UPDATE person SET coverFaceId = :newKey || substr(coverFaceId, length(:oldKey) + 1) " +
            "WHERE userId = :userId AND substr(coverFaceId, 1, length(:oldKey)) = :oldKey " +
            "AND substr(coverFaceId, length(:oldKey) + 1, 1) = '#'",
    )
    suspend fun rekeyCoverPhoto(userId: String, oldKey: String, newKey: String)

    /** Drops people that ended up with no faces, so an emptied cluster leaves no tile behind. */
    @Query("DELETE FROM person WHERE userId = :userId AND faceCount = 0")
    suspend fun deleteEmpty(userId: String)

    /** Removes every person for the account, for the sign-out wipe. */
    @Query("DELETE FROM person WHERE userId = :userId")
    suspend fun clearForUser(userId: String)

    /** Re-keys every person from one owner to another, to adopt a guest's people on sign-in. The
     *  autogenerated person id is global, so face/cluster references stay valid across the re-key. */
    @Query("UPDATE person SET userId = :to WHERE userId = :from")
    suspend fun updateUserId(from: String, to: String)

    /** How many people an owner holds, so a sign-in migration can report what it carried or dropped. */
    @Query("SELECT COUNT(*) FROM person WHERE userId = :userId")
    suspend fun countForUser(userId: String): Int

    /** The same count, live, for a surface that appears once the account holds any person (hidden ones included). */
    @Query("SELECT COUNT(*) FROM person WHERE userId = :userId")
    fun observeCountForUser(userId: String): Flow<Int>

    /** How many of the account's people carry a name (the Unsorted bucket never counts), for the diagnostics. */
    @Query(
        "SELECT COUNT(*) FROM person WHERE userId = :userId AND isOther = 0 " +
            "AND displayName IS NOT NULL AND TRIM(displayName) != ''",
    )
    suspend fun namedCountForUser(userId: String): Int
}
