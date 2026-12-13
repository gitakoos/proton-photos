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

package eu.akoos.photos.domain.usecase

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import eu.akoos.photos.data.db.AppDatabase
import eu.akoos.photos.data.db.entity.ClusterSummaryEntity
import eu.akoos.photos.data.db.entity.FaceEntity
import eu.akoos.photos.data.db.entity.NotPersonEntity
import eu.akoos.photos.data.db.entity.PersonEntity
import kotlinx.coroutines.test.runTest
import me.proton.core.domain.entity.UserId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SharedPhotoGroupsDbTest {

    private val acct = "acct"
    private val user = UserId(acct)
    private lateinit var db: AppDatabase
    private lateinit var cluster: ClusterFacesUseCase

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .build()
        cluster = ClusterFacesUseCase(
            db.faceDao(), db.personDao(), db.personManualPhotoDao(), db.notPersonDao(),
            db.personCoverDao(), db.clusterSummaryDao(), db,
        )
    }

    @After
    fun tearDown() = db.close()

    private fun embedding(axis: Int): ByteArray {
        val v = FloatArray(FACE_EMBEDDING_DIM)
        v[0] = 1f
        v[axis] = 0.1f
        val buffer = ByteBuffer.allocate(FACE_EMBEDDING_DIM * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (x in normalize(v)) buffer.putFloat(x)
        return buffer.array()
    }

    private suspend fun face(id: String, personId: Long?, axis: Int, manualName: String? = null) = db.faceDao().upsert(
        FaceEntity(
            id = id, userId = acct, photoKey = id.substringBefore('#'),
            left = 0.1f, top = 0.2f, right = 0.3f, bottom = 0.4f, landmarks = "",
            embedding = embedding(axis), personId = personId, score = 0.9f, manualName = manualName,
        ),
    )

    private suspend fun person(id: Long, name: String?, faces: Int, photos: Int, axis: Int) {
        db.personDao().upsert(PersonEntity(id = id, userId = acct, displayName = name, faceCount = photos))
        db.clusterSummaryDao().upsert(ClusterSummaryEntity(id, acct, embedding(axis), faces, FACE_MODEL_VERSION))
    }

    private suspend fun personOf(faceId: String): Long? = db.faceDao().faceById(faceId)!!.personId

    private suspend fun seedAnna() {
        person(1L, "Anna", faces = 4, photos = 4, axis = 1)
        for (i in 1..4) face("a$i#0", 1L, axis = i)
    }

    @Test
    fun `two faces of one new photo are never both placed on one person`() = runTest {
        seedAnna()
        face("new#0", null, axis = 1)
        face("new#1", null, axis = 2)

        assertTrue(cluster.assignNewFaces(user))

        assertEquals(1L, personOf("new#0"))
        assertNotEquals(1L, personOf("new#1"))
    }

    @Test
    fun `two faces of one new photo are never both placed on one person in batches`() = runTest {
        seedAnna()
        face("new#0", null, axis = 1)
        face("new#1", null, axis = 2)

        val batch = IncrementalBatch(limit = 10)
        assertTrue(cluster.assignNewFaces(user, batch = batch))

        assertEquals(1L, personOf("new#0"))
        assertNotEquals(1L, personOf("new#1"))
    }

    @Test
    fun `a face marked as not being a person stays unplaced and leaves that person to its photo's other face`() = runTest {
        seedAnna()
        face("new#0", null, axis = 1)
        face("new#1", null, axis = 2)
        db.notPersonDao().add(listOf(NotPersonEntity(acct, "Anna", "new#0")))

        assertTrue(cluster.assignNewFaces(user))

        assertNull(personOf("new#0"))
        assertEquals(1L, personOf("new#1"))
    }

    @Test
    fun `a new face on a photo the person is already on does not join that person`() = runTest {
        seedAnna()
        face("a1#1", null, axis = 1)

        assertTrue(cluster.assignNewFaces(user))

        assertNotEquals(1L, personOf("a1#1"))
    }

    private suspend fun seedMixedLibrary() {
        // Unnamed g1 and named n1 each hold two faces of one photo; on m1 one of two faces is confirmed.
        person(5L, null, faces = 4, photos = 3, axis = 1)
        face("g1#0", 5L, axis = 1)
        face("g1#1", 5L, axis = 2)
        face("g2#0", 5L, axis = 3)
        face("g3#0", 5L, axis = 4)
        person(1L, "Anna", faces = 2, photos = 1, axis = 5)
        face("n1#0", 1L, axis = 5)
        face("n1#1", 1L, axis = 6)
        person(6L, null, faces = 3, photos = 2, axis = 7)
        face("m1#0", 6L, axis = 9, manualName = "Bob")
        face("m1#1", 6L, axis = 7)
        face("m2#0", 6L, axis = 8)
    }

    @Test
    fun `the repair ungroups all but the face closest to an unnamed group's centre`() = runTest {
        seedMixedLibrary()

        assertEquals(2, cluster.splitSharedPhotoGroups(user))

        assertEquals(5L, personOf("g1#0"))
        assertNull(personOf("g1#1"))
        assertEquals(5L, personOf("g2#0"))
        assertEquals(3, db.personDao().personById(5L)!!.faceCount)
        assertEquals(3, db.clusterSummaryDao().getAllForUser(acct).single { it.personId == 5L }.memberCount)
    }

    @Test
    fun `the repair leaves named groups and confirmed faces alone`() = runTest {
        seedMixedLibrary()

        cluster.splitSharedPhotoGroups(user)

        assertEquals(1L, personOf("n1#0"))
        assertEquals(1L, personOf("n1#1"))
        assertEquals("the confirmed face stays though it is further from the centre", 6L, personOf("m1#0"))
        assertNull(personOf("m1#1"))
    }

    @Test
    fun `a second repair finds nothing to do`() = runTest {
        seedMixedLibrary()
        cluster.splitSharedPhotoGroups(user)

        assertEquals(0, cluster.splitSharedPhotoGroups(user))
    }

    @Test
    fun `a face the repair ungrouped is placed with someone else, never back`() = runTest {
        seedMixedLibrary()
        cluster.splitSharedPhotoGroups(user)

        assertTrue(cluster.assignNewFaces(user))

        assertNotEquals(5L, personOf("g1#1"))
        assertNotEquals(6L, personOf("m1#1"))
        assertEquals(db.faceDao().assignedFaceCount(acct), db.clusterSummaryDao().getAllForUser(acct).sumOf { it.memberCount })
    }

    @Test
    fun `a refused repair moves nothing`() = runTest {
        seedMixedLibrary()

        assertEquals(0, cluster.splitSharedPhotoGroups(user) { false })

        assertEquals(5L, personOf("g1#1"))
    }

    @Test
    fun `the group merge never folds two groups sharing a photo`() = runTest {
        person(5L, null, faces = 2, photos = 2, axis = 1)
        face("s1#0", 5L, axis = 1)
        face("s2#0", 5L, axis = 2)
        person(6L, null, faces = 2, photos = 2, axis = 2)
        face("s1#1", 6L, axis = 3)
        face("s3#0", 6L, axis = 4)
        person(7L, null, faces = 1, photos = 1, axis = 3)
        face("s4#0", 7L, axis = 3)

        val folded = cluster.mergeSimilarGroups(user)

        assertNotEquals(personOf("s1#0"), personOf("s1#1"))
        assertEquals("the group with no shared photo still folds", 1, folded)
    }
}
