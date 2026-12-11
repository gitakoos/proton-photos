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

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * Proves the pure clustering rule the people grouping relies on: well-separated groups stay apart,
 * near-identical crops collapse, a moderately similar but distinct face is held out by the precision
 * floor, a weak crop needs a closer match to join, and a person split by arrival order is folded back
 * together by the merge pass. Vectors are built by hand and L2-normalised so a dot product is a cosine.
 */
class FaceClusteringTest {

    private fun unit(vararg values: Float): FloatArray {
        var sumSq = 0.0
        for (v in values) sumSq += v.toDouble() * v
        val norm = sqrt(sumSq).toFloat()
        return FloatArray(values.size) { values[it] / norm }
    }

    /** Wraps bare vectors as confident [FaceSample]s (equal score unless [scores] is given). */
    private fun cluster(
        vectors: List<FloatArray>,
        threshold: Float = FACE_CLUSTER_THRESHOLD,
        scores: List<Float>? = null,
    ): IntArray = clusterFaces(
        vectors.mapIndexed { i, v -> FaceSample(v, scores?.get(i) ?: 1f) },
        threshold,
    )

    private fun clusterCount(assignment: IntArray): Int = assignment.toSet().size

    private fun norm(v: FloatArray): Float {
        var sumSq = 0.0
        for (x in v) sumSq += x.toDouble() * x
        return sqrt(sumSq).toFloat()
    }

    @Test
    fun nameable_cluster_rule_matches_the_people_grid_and_the_review_badge() {
        // A named person is never a "to name" suggestion.
        assertFalse("a named person is not nameable", isNameableCluster("Ada", isOther = false, photoCount = 9))
        // The Unsorted leftover bucket is never offered for naming, at any size.
        assertFalse("the Unsorted bucket is not nameable", isNameableCluster(null, isOther = true, photoCount = 40))
        // A one-off detection stays below the photo-count floor, so it is held back from People.
        assertFalse("a single-photo cluster is below the floor", isNameableCluster(null, isOther = false, photoCount = 1))
        assertTrue(
            "a blank name reads as unnamed, so it stays nameable",
            isNameableCluster("  ", isOther = false, photoCount = 5),
        )
        // A recurring unnamed face at or above the floor is surfaced to be named.
        assertTrue(
            "an unnamed cluster at the floor is nameable",
            isNameableCluster(null, isOther = false, photoCount = MIN_FACES_TO_SHOW_PERSON),
        )
        assertTrue("a larger unnamed cluster is nameable", isNameableCluster(null, isOther = false, photoCount = 12))
    }

    @Test
    fun two_well_separated_groups_form_exactly_two_clusters() {
        val a1 = unit(1f, 0f, 0f)
        val a2 = unit(0.98f, 0.02f, 0f)
        val a3 = unit(0.97f, 0f, 0.03f)
        val b1 = unit(0f, 1f, 0f)
        val b2 = unit(0.02f, 0.98f, 0f)
        val b3 = unit(0f, 0.99f, 0.02f)

        val assignment = cluster(listOf(a1, b1, a2, b2, a3, b3))

        assertEquals("two identities give two clusters", 2, clusterCount(assignment))
        assertEquals("a2 joins a1", assignment[0], assignment[2])
        assertEquals("a3 joins a1", assignment[0], assignment[4])
        assertEquals("b2 joins b1", assignment[1], assignment[3])
        assertEquals("b3 joins b1", assignment[1], assignment[5])
        assertTrue("the two identities stay apart", assignment[0] != assignment[1])
    }

    @Test
    fun a_near_identical_vector_joins_the_existing_cluster() {
        val v = unit(0.30f, 0.60f, 0.75f)
        val nearlyV = unit(0.31f, 0.59f, 0.74f)

        val assignment = cluster(listOf(v, nearlyV))

        assertEquals("a near-duplicate does not open a second cluster", 1, clusterCount(assignment))
        assertEquals(assignment[0], assignment[1])
    }

    @Test
    fun two_orthogonal_vectors_form_two_clusters() {
        val assignment = cluster(listOf(unit(1f, 0f), unit(0f, 1f)))
        assertEquals("a zero dot is below the threshold", 2, clusterCount(assignment))
        assertTrue(assignment[0] != assignment[1])
    }

    @Test
    fun moderately_similar_faces_stay_apart_at_the_precision_threshold() {
        val v = unit(1f, 0f, 0f)
        val w = unit(0.30f, 0.954f, 0f) // cosine to v is about 0.30

        assertEquals("cosine 0.30 is below the precision floor", 2, clusterCount(cluster(listOf(v, w))))
        assertEquals(
            "the same pair collapses once the floor drops to 0.25",
            1,
            clusterCount(cluster(listOf(v, w), threshold = 0.25f)),
        )
    }

    @Test
    fun a_weak_face_needs_a_closer_match_to_join() {
        // Cosine 0.54 sits between the 0.5 confident floor and the 0.58 weak floor. The merge is
        // switched off (a high floor) so the join rule alone decides.
        val anchor = unit(1f, 0f, 0f)
        val candidate = unit(0.54f, 0.842f, 0f)

        assertEquals(
            "a confident face clears the 0.5 floor and joins",
            1,
            clusterCount(clusterFaces(listOf(FaceSample(anchor, 0.9f, true), FaceSample(candidate, 0.8f, true)), 0.5f, 0.99f)),
        )
        assertEquals(
            "a weak face must clear the stricter bar, so it stays apart",
            2,
            clusterCount(clusterFaces(listOf(FaceSample(anchor, 0.9f, true), FaceSample(candidate, 0.8f, false)), 0.5f, 0.99f)),
        )
    }

    @Test
    fun an_unconfirmed_weak_face_matching_nothing_is_left_unassigned() {
        // A weak crop far from every cluster is not allowed to seed one: it is left unassigned (-1), so a
        // run of junk detections cannot coalesce into a cluster. Merge off, so only the seed rule decides.
        val anchor = unit(1f, 0f, 0f)
        val junk = unit(0f, 1f, 0f) // orthogonal to the anchor, matches nothing
        val assignment = clusterFaces(
            listOf(FaceSample(anchor, 0.9f, confident = true), FaceSample(junk, 0.4f, confident = false)),
            0.5f, 0.99f,
        )
        assertEquals("the confident anchor seeds its cluster", 0, assignment[0])
        assertEquals("the unconfirmed weak face is left unassigned", -1, assignment[1])
    }

    @Test
    fun a_confirmed_weak_face_matching_nothing_still_seeds_a_cluster() {
        // A face the user confirmed seeds even when its crop is weak, so a named person is never lost to
        // the Unsorted bucket for want of a confident crop.
        val anchor = unit(1f, 0f, 0f)
        val confirmedWeak = unit(0f, 1f, 0f)
        val assignment = clusterFaces(
            listOf(
                FaceSample(anchor, 0.9f, confident = true),
                FaceSample(confirmedWeak, 0.4f, confident = false, confirmed = true),
            ),
            0.5f, 0.99f,
        )
        assertTrue("the confirmed weak face is assigned, not left out", assignment[1] >= 0)
        assertTrue("it forms its own cluster distinct from the anchor", assignment[0] != assignment[1])
    }

    @Test
    fun a_weak_face_close_to_a_confident_cluster_still_joins_it() {
        // The seed change does not strand a real weak face: one close enough to a confident cluster still
        // joins it. Only a weak face matching NOTHING is left unassigned.
        val anchor = unit(1f, 0f, 0f)
        val near = unit(0.97f, 0.24f, 0f) // cosine about 0.97, clears the weak bar
        val assignment = clusterFaces(
            listOf(FaceSample(anchor, 0.9f, confident = true), FaceSample(near, 0.4f, confident = false)),
            0.5f, 0.99f,
        )
        assertEquals("the weak but close face joins the confident cluster", assignment[0], assignment[1])
        assertTrue("it is not left unassigned", assignment[1] >= 0)
    }

    @Test
    fun the_unassigned_leftover_never_merges_into_a_real_cluster() {
        // Two confident faces of one identity plus an unconfirmed weak junk face orthogonal to them: the
        // junk stays -1 through the merge pass and is never pulled into the real cluster.
        val a1 = unit(1f, 0f, 0f)
        val a2 = unit(0.9f, 0.44f, 0f)
        val junk = unit(0f, 0f, 1f)
        val assignment = clusterFaces(
            listOf(
                FaceSample(a1, 0.9f, confident = true),
                FaceSample(a2, 0.85f, confident = true),
                FaceSample(junk, 0.3f, confident = false),
            ),
            0.5f, FACE_CLUSTER_MERGE_THRESHOLD,
        )
        assertEquals("the junk face is left unassigned", -1, assignment[2])
        assertTrue("the two real faces are clustered", assignment[0] >= 0 && assignment[1] >= 0)
        assertEquals("the two real faces fold into one person", assignment[0], assignment[1])
    }

    @Test
    fun the_unassigned_leftover_is_never_given_a_name() {
        // A confirmed face that landed in the -1 leftover must not turn -1 into a named cluster (which
        // would then pull the person's faces into the Unsorted bucket). Cluster -1 gets no name.
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L),
            manualNamePerFace = listOf(null, null, "Ákos"),
            clusterPerFace = intArrayOf(0, 0, -1),
            names = mapOf(5L to "Ákos"),
        )
        assertEquals("the name follows the real cluster, never the -1 leftover", mapOf(0 to "Ákos"), result)
    }

    @Test
    fun a_merge_pass_folds_one_person_split_by_arrival_order_back_together() {
        // One identity whose crops arrive out of order: a1 seeds, a3 opens a second cluster, a2 joins
        // a1. The two clusters' mean directions are close, so the merge folds them into one person.
        val a1 = unit(1f, 0f, 0f)
        val a2 = unit(0.9f, 0.44f, 0f)
        val a3 = unit(0.44f, 0.9f, 0f)
        val vecs = listOf(a1, a2, a3)
        val scores = listOf(0.9f, 0.7f, 0.8f)
        fun run(mergeThreshold: Float) = clusterFaces(
            vecs.mapIndexed { i, v -> FaceSample(v, scores[i]) }, 0.5f, mergeThreshold,
        )

        assertEquals("arrival order alone splits the person in two", 2, clusterCount(run(0.99f)))
        assertEquals("the merge folds them back into one", 1, clusterCount(run(FACE_CLUSTER_MERGE_THRESHOLD)))
    }

    @Test
    fun a_named_person_keeps_its_name_when_its_faces_stay_in_one_cluster() {
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L),
            manualNamePerFace = listOf(null, null, null),
            clusterPerFace = intArrayOf(2, 2, 2),
            names = mapOf(5L to "Ákos"),
        )
        assertEquals(mapOf(2 to "Ákos"), result)
    }

    @Test
    fun a_split_person_keeps_its_name_on_the_larger_fragment() {
        // Person 5's four faces land three in cluster 0 and one in cluster 1; the name follows the
        // majority so it does not chase the stray face into cluster 1.
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L, 5L),
            manualNamePerFace = listOf(null, null, null, null),
            clusterPerFace = intArrayOf(0, 0, 0, 1),
            names = mapOf(5L to "Ákos"),
        )
        assertEquals(mapOf(0 to "Ákos"), result)
    }

    @Test
    fun two_people_merged_into_one_cluster_do_not_both_claim_it() {
        // Persons 5 (three faces) and 6 (one face) both land in cluster 0. The larger claims the name;
        // the smaller has nowhere else to go, so its name drops rather than mislabel the cluster.
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L, 6L),
            manualNamePerFace = listOf(null, null, null, null),
            clusterPerFace = intArrayOf(0, 0, 0, 0),
            names = mapOf(5L to "Ákos", 6L to "Béla"),
        )
        assertEquals(mapOf(0 to "Ákos"), result)
    }

    @Test
    fun two_named_people_in_separate_clusters_each_keep_their_name() {
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 6L),
            manualNamePerFace = listOf(null, null),
            clusterPerFace = intArrayOf(0, 1),
            names = mapOf(5L to "Ákos", 6L to "Béla"),
        )
        assertEquals(mapOf(0 to "Ákos", 1 to "Béla"), result)
    }

    @Test
    fun an_unnamed_or_unknown_face_produces_no_name() {
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(null, 9L),
            manualNamePerFace = listOf(null, null),
            clusterPerFace = intArrayOf(0, 1),
            names = mapOf(5L to "Ákos"),
        )
        assertTrue("no named person's faces are present", result.isEmpty())
    }

    @Test
    fun a_lone_confirmed_face_does_not_steal_the_name_from_the_person_bulk() {
        // The base pass split one confirmed odd-angle face of person 5 ("Ákos") into its own cluster 1,
        // while the person's 55 carried faces stay in cluster 0. The name must follow the 55, not chase
        // the single confirmation into cluster 1 (the regression that emptied a named person after a
        // suggestion was accepted).
        val result = resolveClusterNames(
            oldPersonIdPerFace = List(56) { 5L },
            manualNamePerFace = List(56) { i -> if (i == 55) "Ákos" else null },
            clusterPerFace = IntArray(56) { i -> if (i == 55) 1 else 0 },
            names = mapOf(5L to "Ákos"),
        )
        assertEquals(mapOf(0 to "Ákos"), result)
    }

    @Test
    fun a_confirmation_breaks_a_tie_between_equal_clusters() {
        // Two clusters each hold two of person 5's faces; the one that also carries a confirmation wins.
        val result = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L, 5L),
            manualNamePerFace = listOf(null, null, null, "Ákos"),
            clusterPerFace = intArrayOf(0, 0, 1, 1),
            names = mapOf(5L to "Ákos"),
        )
        assertEquals(mapOf(1 to "Ákos"), result)
    }

    @Test
    fun a_face_confirmed_as_a_new_name_keeps_it_inside_a_bigger_named_cluster() {
        // Person 5 ("Ákos") holds four faces; the fifth, a near-identical crop, was moved to a new person
        // 6 ("Béla"), which confirmed it. The base pass still groups all five together, so Ákos wins the
        // vote, yet the confirmed face must come out under its own name.
        val embeddings = listOf(
            unit(1f, 0f, 0f), unit(0.99f, 0.1f, 0f), unit(0.98f, 0f, 0.2f), unit(0.97f, 0.2f, 0f),
            unit(0.99f, 0.05f, 0.05f),
        )
        val scores = FloatArray(embeddings.size) { 0.9f }
        val manualNames = listOf(null, null, null, null, "Béla")
        val assignment = clusterFaces(
            embeddings.mapIndexed { i, v -> FaceSample(v, scores[i], confirmed = manualNames[i] != null) },
        )
        assertEquals("the base pass keeps the five faces together", 1, clusterCount(assignment))

        val voted = resolveClusterNames(
            oldPersonIdPerFace = listOf(5L, 5L, 5L, 5L, 6L),
            manualNamePerFace = manualNames,
            clusterPerFace = assignment,
            names = mapOf(5L to "Ákos", 6L to "Béla"),
        )
        assertEquals("the bigger person wins the shared cluster", mapOf(assignment[0] to "Ákos"), voted)

        val (split, names) = splitOutUnclaimedNames(manualNames, assignment, voted)
        val placed = attractToNamedClusters(
            embeddings = embeddings,
            scores = scores,
            assignment = split,
            clusterName = names,
            manualName = manualNames,
            threshold = FACE_CLUSTER_THRESHOLD,
        )
        assertEquals("the confirmed face keeps its new name", "Béla", names[placed[4]])
        for (i in 0..3) assertEquals("the other faces stay with the majority", "Ákos", names[placed[i]])
    }

    @Test
    fun an_unclaimed_confirmed_name_gets_a_fresh_cluster_and_only_its_confirmed_faces_move() {
        val (result, names) = splitOutUnclaimedNames(
            manualNamePerFace = listOf(null, "Ákos", "Béla", null, "Béla"),
            clusterPerFace = intArrayOf(0, 0, 0, 1, 1),
            nameForCluster = mapOf(0 to "Ákos"),
        )
        assertArrayEquals(
            "the Béla faces move to one fresh cluster past every id in use; the rest stay put",
            intArrayOf(0, 0, 2, 1, 2),
            result,
        )
        assertEquals(mapOf(0 to "Ákos", 2 to "Béla"), names)
    }

    @Test
    fun a_confirmed_name_that_won_a_cluster_is_left_to_the_attract_pass() {
        val assignment = intArrayOf(0, 0, 1)
        val voted = mapOf(0 to "Ákos", 1 to "Béla")
        val (result, names) = splitOutUnclaimedNames(listOf(null, "Béla", null), assignment, voted)
        assertArrayEquals("nothing moves when every confirmed name holds a cluster", assignment, result)
        assertEquals(voted, names)
    }

    @Test
    fun a_confirmed_face_in_the_leftover_is_split_out_under_its_name() {
        // Past the cluster cap a confirmed face can sit in the -1 leftover: its name still gets a cluster,
        // while an unconfirmed leftover face stays unassigned.
        val (result, names) = splitOutUnclaimedNames(
            manualNamePerFace = listOf(null, "Béla", null),
            clusterPerFace = intArrayOf(0, -1, -1),
            nameForCluster = mapOf(0 to "Ákos"),
        )
        assertArrayEquals(intArrayOf(0, 1, -1), result)
        assertEquals(mapOf(0 to "Ákos", 1 to "Béla"), names)
    }

    @Test
    fun several_unclaimed_names_take_fresh_ids_in_name_order() {
        val (result, names) = splitOutUnclaimedNames(
            manualNamePerFace = listOf("Dóra", "Béla", null),
            clusterPerFace = intArrayOf(0, 0, 0),
            nameForCluster = mapOf(0 to "Ákos"),
        )
        assertArrayEquals(intArrayOf(2, 1, 0), result)
        assertEquals(mapOf(0 to "Ákos", 1 to "Béla", 2 to "Dóra"), names)
    }

    @Test
    fun a_confirmed_face_moves_into_the_cluster_carrying_its_name() {
        val v = unit(1f, 0f, 0f)
        val result = attractToNamedClusters(
            embeddings = listOf(v, v, v),
            scores = floatArrayOf(1f, 1f, 1f),
            assignment = intArrayOf(0, 2, 2),
            clusterName = mapOf(0 to null, 2 to "Ákos"),
            manualName = listOf("Ákos", null, null),
            threshold = FACE_CLUSTER_THRESHOLD,
        )
        assertEquals("the confirmed face joins the cluster carrying its name", 2, result[0])
    }

    @Test
    fun an_unnamed_face_matching_a_confirmed_person_is_pulled_in() {
        val v = unit(1f, 0f, 0f)
        val near = unit(0.9f, 0.436f, 0f) // cosine to v about 0.9, above the floor
        val result = attractToNamedClusters(
            embeddings = listOf(v, near),
            scores = floatArrayOf(1f, 1f),
            assignment = intArrayOf(0, 1),
            clusterName = mapOf(0 to "Ákos", 1 to null),
            manualName = listOf("Ákos", null),
            threshold = FACE_CLUSTER_THRESHOLD,
        )
        assertEquals("a close unnamed face is pulled onto the confirmed person", 0, result[1])
    }

    @Test
    fun a_distant_face_is_not_pulled_onto_a_confirmed_person() {
        val v = unit(1f, 0f, 0f)
        val far = unit(0.2f, 0.98f, 0f) // cosine to v about 0.2, below the floor
        val result = attractToNamedClusters(
            embeddings = listOf(v, far),
            scores = floatArrayOf(1f, 1f),
            assignment = intArrayOf(0, 1),
            clusterName = mapOf(0 to "Ákos", 1 to null),
            manualName = listOf("Ákos", null),
            threshold = FACE_CLUSTER_THRESHOLD,
        )
        assertEquals("a distant face stays where the base pass put it", 1, result[1])
    }

    @Test
    fun suggests_each_unnamed_cluster_to_its_closest_named_person_above_the_floor() {
        val a = unit(1f, 0f, 0f)
        val b = unit(0f, 1f, 0f)
        val named = listOf(10L to a, 20L to b)
        val unnamed = listOf(
            30L to unit(0.95f, 0.31f, 0f), // close to A
            40L to unit(0.10f, 0.99f, 0f), // close to B
            50L to unit(0.15f, 0.15f, 0.98f), // far from both, below the floor
        )
        val res = suggestPersonMatches(named, unnamed, FACE_SUGGEST_THRESHOLD)
        val to = res.associate { it.second to it.first }
        assertEquals("only the two close clusters are offered", 2, res.size)
        assertEquals("cluster 30 is offered as person A", 10L, to[30L])
        assertEquals("cluster 40 is offered as person B", 20L, to[40L])
        assertTrue("the far cluster is not offered", 50L !in to)
    }

    @Test
    fun with_no_confirmed_people_the_assignment_is_unchanged() {
        val a = intArrayOf(0, 1, 0, 2)
        val result = attractToNamedClusters(
            embeddings = listOf(unit(1f, 0f), unit(0f, 1f), unit(1f, 0f), unit(1f, 1f)),
            scores = floatArrayOf(1f, 1f, 1f, 1f),
            assignment = a,
            clusterName = mapOf(0 to null, 1 to null, 2 to null),
            manualName = listOf(null, null, null, null),
            threshold = FACE_CLUSTER_THRESHOLD,
        )
        assertArrayEquals("no named clusters means nothing moves", a, result)
    }

    @Test
    fun a_face_carried_under_a_named_person_stays_with_it_when_the_rebuild_puts_it_in_an_unnamed_cluster() {
        val (result, names) = keepNamedOwners(
            oldNamePerFace = listOf("Ákos", "Ákos", "Ákos", null),
            assignment = intArrayOf(0, 0, 1, 1),
            clusterName = mapOf(0 to "Ákos"),
        )
        assertArrayEquals(intArrayOf(0, 0, 0, 1), result)
        assertEquals(mapOf(0 to "Ákos"), names)
    }

    @Test
    fun a_face_carried_under_a_named_person_stays_with_it_when_the_rebuild_leaves_it_out_of_every_cluster() {
        val (result, names) = keepNamedOwners(
            oldNamePerFace = listOf("Ákos", "Ákos", null),
            assignment = intArrayOf(0, -1, -1),
            clusterName = mapOf(0 to "Ákos"),
        )
        assertArrayEquals(intArrayOf(0, 0, -1), result)
        assertEquals(mapOf(0 to "Ákos"), names)
    }

    @Test
    fun a_named_person_left_with_no_cluster_gets_one_fresh_cluster_for_all_its_faces() {
        val (result, names) = keepNamedOwners(
            oldNamePerFace = listOf("Dóra", "Béla", null, "Béla", "Dóra"),
            assignment = intArrayOf(1, -1, 1, 0, -1),
            clusterName = emptyMap(),
        )
        assertArrayEquals(intArrayOf(2, 3, 1, 3, 2), result)
        assertEquals(mapOf(2 to "Dóra", 3 to "Béla"), names)
    }

    @Test
    fun a_face_blocked_for_its_person_leaves_it_in_the_rebuild() {
        val (result, names) = keepNamedOwners(
            oldNamePerFace = listOf("Ákos", "Ákos", "Ákos"),
            assignment = intArrayOf(0, 1, -1),
            clusterName = mapOf(0 to "Ákos"),
            blockedNames = listOf(emptySet(), setOf("Ákos"), setOf("Ákos")),
        )
        assertArrayEquals(intArrayOf(0, 1, -1), result)
        assertEquals(mapOf(0 to "Ákos"), names)
    }

    @Test
    fun a_face_the_rebuild_moves_to_another_named_person_stays_there() {
        val (result, names) = keepNamedOwners(
            oldNamePerFace = listOf("Ákos", "Ákos"),
            assignment = intArrayOf(0, 1),
            clusterName = mapOf(0 to "Ákos", 1 to "Béla"),
        )
        assertArrayEquals(intArrayOf(0, 1), result)
        assertEquals(mapOf(0 to "Ákos", 1 to "Béla"), names)
    }

    @Test
    fun the_same_input_always_yields_the_same_assignment() {
        val input = listOf(
            unit(1f, 0f, 0f),
            unit(0f, 1f, 0f),
            unit(0.95f, 0.05f, 0f),
            unit(0f, 0f, 1f),
            unit(0.02f, 0.98f, 0f),
        )
        assertArrayEquals(cluster(input), cluster(input))
    }

    @Test
    fun assign_incremental_places_a_close_face_on_the_matching_centroid() {
        val centroids = listOf(unit(1f, 0f, 0f))
        val near = unit(0.95f, 0.31f, 0f) // cosine about 0.95, well above the join floor
        val result = assignIncremental(listOf(FaceSample(near, 1f, confident = true)), centroids)
        assertEquals("a face close to a centroid joins it", 0, result[0])
    }

    @Test
    fun assign_incremental_leaves_a_far_face_unassigned() {
        val centroids = listOf(unit(1f, 0f, 0f))
        val far = unit(0f, 1f, 0f) // orthogonal to the centroid, cosine 0, below the floor
        val result = assignIncremental(listOf(FaceSample(far, 1f, confident = true)), centroids)
        assertEquals("a face matching no centroid is left unassigned", -1, result[0])
    }

    @Test
    fun assign_incremental_holds_a_weak_face_to_the_stricter_bar() {
        // Cosine 0.62 sits above the 0.58 confident floor but below the 0.66 weak floor
        // (FACE_CLUSTER_THRESHOLD + FACE_CLUSTER_STRICT_DELTA), so the same match joins when confident
        // and is held out when weak.
        val centroids = listOf(unit(1f, 0f, 0f))
        val candidate = unit(0.62f, 0.785f, 0f)
        val confident = assignIncremental(listOf(FaceSample(candidate, 1f, confident = true)), centroids)
        assertEquals("a confident face clears the join floor", 0, confident[0])
        val weak = assignIncremental(listOf(FaceSample(candidate, 1f, confident = false)), centroids)
        assertEquals("a weak face must clear the stricter bar, so it stays unassigned", -1, weak[0])
    }

    @Test
    fun assign_incremental_picks_the_nearest_of_several_centroids() {
        val centroids = listOf(unit(1f, 0f, 0f), unit(0f, 1f, 0f), unit(0f, 0f, 1f))
        val face = unit(0.6f, 0.8f, 0f) // cosine 0.6 to the first centroid, 0.8 to the second
        val result = assignIncremental(listOf(FaceSample(face, 1f, confident = true)), centroids)
        assertEquals("the face joins its closest centroid, not the first it clears", 1, result[0])
    }

    @Test
    fun incremental_centroid_stays_unit_length() {
        val updated = incrementalCentroid(unit(1f, 0f, 0f), count = 3, add = unit(0f, 1f, 0f))
        assertEquals("the updated centroid is L2-normalised", 1f, norm(updated), 1e-4f)
    }

    @Test
    fun incremental_centroid_is_stable_under_a_repeated_identical_vector() {
        val v = unit(0.30f, 0.60f, 0.75f)
        val updated = incrementalCentroid(v, count = 5, add = v)
        assertArrayEquals("folding in the same direction leaves the centroid unmoved", v, updated, 1e-4f)
    }

    @Test
    fun unpack_reads_the_little_endian_floats_the_indexer_packed() {
        val vector = FloatArray(FACE_EMBEDDING_DIM) { (it - 5) * 0.01f }
        val buffer = ByteBuffer.allocate(vector.size * Float.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        for (value in vector) buffer.putFloat(value)
        assertArrayEquals(vector, unpackEmbedding(buffer.array()), 0f)
    }

    @Test
    fun unpack_rejects_a_blob_of_the_wrong_width() {
        val oldModelBlob = ByteArray(128 * Float.SIZE_BYTES)
        assertTrue(unpackEmbedding(oldModelBlob).isEmpty())
    }

    @Test
    fun merge_counts_as_skipped_only_above_the_merge_cap() {
        val atCap = IntArray(MERGE_MAX_CLUSTERS * 2) { if (it % 2 == 0) it / 2 else -1 }
        assertFalse(mergeWasSkipped(atCap))
        val overCap = IntArray(MERGE_MAX_CLUSTERS + 1) { it }
        assertTrue(mergeWasSkipped(overCap))
        assertFalse(mergeWasSkipped(null))
    }

    @Test
    fun clustering_more_people_than_the_merge_cap_reports_its_merge_skipped() {
        val dim = MERGE_MAX_CLUSTERS + 1
        // Every face points its own way, so each is its own group and the merge is left out.
        val samples = List(dim) { i -> FaceSample(FloatArray(dim).also { it[i] = 1f }, score = 0.99f) }
        assertTrue(mergeWasSkipped(clusterFaces(samples)))
        assertFalse(mergeWasSkipped(clusterFaces(samples.take(10))))
    }

    @Test
    fun four_close_faces_of_one_collage_land_in_four_groups() {
        val samples = listOf(
            FaceSample(unit(1f, 0f, 0f), 0.9f, photoKey = "collage"),
            FaceSample(unit(0.99f, 0.1f, 0f), 0.8f, photoKey = "collage"),
            FaceSample(unit(0.99f, 0f, 0.1f), 0.7f, photoKey = "collage"),
            FaceSample(unit(0.98f, 0.1f, 0.1f), 0.6f, photoKey = "collage"),
        )

        val assignment = clusterFaces(samples)

        assertEquals("one person appears once on a photo, so four faces make four groups", 4, clusterCount(assignment))
    }

    @Test
    fun the_same_faces_on_four_photos_still_form_one_group() {
        val samples = listOf(
            FaceSample(unit(1f, 0f, 0f), 0.9f, photoKey = "p1"),
            FaceSample(unit(0.99f, 0.1f, 0f), 0.8f, photoKey = "p2"),
            FaceSample(unit(0.99f, 0f, 0.1f), 0.7f, photoKey = "p3"),
            FaceSample(unit(0.98f, 0.1f, 0.1f), 0.6f, photoKey = "p4"),
        )

        assertEquals(1, clusterCount(clusterFaces(samples)))
    }

    @Test
    fun a_face_of_a_photo_already_in_its_best_group_joins_the_next_best() {
        val first = FaceSample(unit(1f, 0f, 0f), 0.9f, photoKey = "p1")
        val second = FaceSample(unit(0.5f, 0.866f, 0f), 0.8f, photoKey = "p2")
        // Cosine about 0.91 to the first group and 0.81 to the second, both over the bar.
        val onFirstPhoto = FaceSample(unit(0.9f, 0.4f, 0f), 0.5f, photoKey = "p1")

        val assignment = clusterFaces(listOf(first, second, onFirstPhoto))

        assertEquals("the face skips the group holding its photo", assignment[1], assignment[2])
        assertTrue(assignment[0] != assignment[2])
    }

    @Test
    fun a_weak_face_with_no_other_group_over_the_bar_is_left_unsorted() {
        val first = FaceSample(unit(1f, 0f, 0f), 0.9f, photoKey = "p1")
        val weakOnFirstPhoto = FaceSample(unit(0.99f, 0.1f, 0f), 0.3f, confident = false, photoKey = "p1")

        val assignment = clusterFaces(listOf(first, weakOnFirstPhoto))

        assertEquals(0, assignment[0])
        assertEquals("a weak face may not open a group, so it goes to Unsorted", -1, assignment[1])
    }

    @Test
    fun the_merge_pass_never_folds_two_groups_holding_faces_of_one_photo() {
        // The split the merge pass folds back together when every face is on its own photo.
        val a1 = FaceSample(unit(1f, 0f, 0f), 0.9f, photoKey = "p1")
        val a2 = FaceSample(unit(0.9f, 0.44f, 0f), 0.7f, photoKey = "p2")
        val a3 = FaceSample(unit(0.44f, 0.9f, 0f), 0.8f, photoKey = "p1")

        val assignment = clusterFaces(listOf(a1, a2, a3), 0.5f, FACE_CLUSTER_MERGE_THRESHOLD)

        assertEquals("both groups hold a face of p1, so they stay apart", 2, clusterCount(assignment))
    }

    @Test
    fun grouping_is_unchanged_when_every_face_is_on_its_own_photo() {
        val vectors = listOf(
            unit(1f, 0f, 0f), unit(0.9f, 0.44f, 0f), unit(0.44f, 0.9f, 0f),
            unit(0f, 1f, 0f), unit(0f, 0.1f, 1f), unit(0.05f, 0f, 1f),
        )
        val scores = listOf(0.9f, 0.7f, 0.8f, 0.6f, 0.95f, 0.5f)
        val withoutPhotos = clusterFaces(vectors.mapIndexed { i, v -> FaceSample(v, scores[i]) }, 0.5f)

        val withOwnPhotos = clusterFaces(vectors.mapIndexed { i, v -> FaceSample(v, scores[i], photoKey = "p$i") }, 0.5f)

        assertArrayEquals(withoutPhotos, withOwnPhotos)
    }

    @Test
    fun incremental_placement_never_puts_two_faces_of_one_new_photo_on_one_person() {
        val anna = unit(1f, 0f, 0f)
        val bea = unit(0.5f, 0.866f, 0f)
        val faces = listOf(
            FaceSample(unit(0.99f, 0.1f, 0f), 0.9f, photoKey = "new"),
            FaceSample(unit(0.9f, 0.4f, 0f), 0.8f, photoKey = "new"),
        )

        val assignment = assignIncremental(faces, listOf(anna, bea))

        assertArrayEquals("the first takes Anna, the second the next best", intArrayOf(0, 1), assignment)
    }

    @Test
    fun a_face_matched_to_a_person_it_is_marked_as_not_being_holds_nothing_for_its_photo() {
        val anna = unit(1f, 0f, 0f)
        val faces = listOf(
            FaceSample(unit(0.99f, 0.1f, 0f), 0.9f, photoKey = "new"),
            FaceSample(unit(0.98f, 0.1f, 0.1f), 0.8f, photoKey = "new"),
        )

        val assignment = assignIncremental(faces, listOf(anna), blockedPerFace = listOf(setOf(0), emptySet()))

        assertArrayEquals("the blocked face reports its match, the other face may still take Anna", intArrayOf(0, 0), assignment)
    }

    @Test
    fun incremental_placement_skips_a_person_already_on_the_photo() {
        val anna = unit(1f, 0f, 0f)
        val face = FaceSample(unit(0.99f, 0.1f, 0f), 0.9f, photoKey = "p1")

        val assignment = assignIncremental(listOf(face), listOf(anna), holdersByPhoto = mapOf("p1" to setOf(0)))

        assertArrayEquals(intArrayOf(-1), assignment)
    }

    @Test
    fun parallel_placement_keeps_two_faces_of_one_photo_apart_across_slices() = kotlinx.coroutines.test.runTest {
        val dim = 300
        val centroids = List(dim) { i -> FloatArray(dim).also { it[i] = 1f } }
        val faces = List(240) { i ->
            val v = FloatArray(dim).also { it[i % dim] = 1f; it[(i + 1) % dim] = 0.1f }
            FaceSample(normalize(v), 0.9f, photoKey = "p$i")
        }.toMutableList()
        // The last face, in the last slice, is the first face's twin on the first face's photo.
        faces[239] = FaceSample(faces[0].embedding, 0.9f, photoKey = "p0")

        val parallel = assignIncrementalParallel(faces, centroids)

        assertEquals(0, parallel[0])
        assertTrue("the twin does not join the person its photo already went to", parallel[239] != 0)
        assertArrayEquals(assignIncremental(faces, centroids), parallel)
    }

    @Test
    fun a_face_is_not_pulled_into_a_named_person_already_on_its_photo() {
        val v = unit(1f, 0f, 0f)
        val near = unit(0.9f, 0.436f, 0f)
        val result = attractToNamedClusters(
            embeddings = listOf(v, near),
            scores = floatArrayOf(1f, 1f),
            assignment = intArrayOf(0, 1),
            clusterName = mapOf(0 to "Anna", 1 to null),
            manualName = listOf("Anna", null),
            threshold = FACE_CLUSTER_THRESHOLD,
            photoKeys = listOf("p1", "p1"),
        )

        assertEquals("the face stays in its unnamed group", 1, result[1])
    }

    @Test
    fun two_faces_of_one_photo_are_not_both_pulled_into_one_named_person() {
        val v = unit(1f, 0f, 0f)
        val result = attractToNamedClusters(
            embeddings = listOf(v, unit(0.95f, 0.3f, 0f), unit(0.9f, 0.436f, 0f)),
            scores = floatArrayOf(1f, 0.9f, 0.8f),
            assignment = intArrayOf(0, 1, 2),
            clusterName = mapOf(0 to "Anna", 1 to null, 2 to null),
            manualName = listOf("Anna", null, null),
            threshold = FACE_CLUSTER_THRESHOLD,
            photoKeys = listOf("p1", "p2", "p2"),
        )

        assertArrayEquals(intArrayOf(0, 0, 2), result)
    }
}
