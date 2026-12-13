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

// How the All details page lays out while its values still arrive: what is known shows at once, a row
// expected to come holds its place as a skeleton, and everything else waits for the one settle at the end,
// so the page reflows at most once.

/** Where a details value comes from when it is not known at once. */
enum class DetailsInput {
    /** The file's own metadata: its EXIF, or a cloud file's download and the readings taken off it. */
    FILE,
    /** The photo's coordinates and their place name. */
    PLACE,
    /** The cloud albums the photo is in. */
    ALBUMS,
    /** What Drive itself says of the photo: its signers, sizes, digest and uid. */
    DRIVE,
}

/** One row of the page while it loads: its value, or a skeleton of the same height in its place. */
internal sealed interface DetailsCell {
    data class Shown(val text: String) : DetailsCell
    data object Loading : DetailsCell
}

/** The loading token of [input] for the photo [key], as the viewer keeps it. */
internal fun detailsLoadToken(input: DetailsInput, key: String): String = "${input.name}:$key"

/** The inputs still loading for the photo [key], read off the viewer's loading counts. */
internal fun detailsLoadingFor(loading: Map<String, Int>, key: String): Set<DetailsInput> =
    DetailsInput.entries.filterTo(LinkedHashSet()) { (loading[detailsLoadToken(it, key)] ?: 0) > 0 }

/** [counts] with one more load of [token]. */
internal fun startedLoad(counts: Map<String, Int>, token: String): Map<String, Int> =
    counts + (token to (counts[token] ?: 0) + 1)

/** [counts] with one load of [token] fewer; the token goes once none is left. */
internal fun endedLoad(counts: Map<String, Int>, token: String): Map<String, Int> {
    val left = (counts[token] ?: 0) - 1
    return if (left > 0) counts + (token to left) else counts - token
}

/**
 * The row of [value] from [source] on a page where [pending] still loads and [seen] has loaded since the page
 * opened, or null to leave the row out for now.
 *
 * A row already [shownBefore] keeps its value, and so does one known when the page opened ([source] null, or
 * never seen loading). Once nothing is pending every row shows its value and an empty one goes. Until then an
 * [expected] row shows its value or a skeleton in its place, and any other row waits, so it appears with the
 * one settle instead of on its own. The album walk reads every album and can take long, so it holds only its
 * own row and the rest of the page settles without it.
 */
internal fun detailsCell(
    value: String?,
    source: DetailsInput?,
    pending: Set<DetailsInput>,
    seen: Set<DetailsInput>,
    expected: Boolean,
    shownBefore: Boolean = false,
): DetailsCell? {
    val holding = if (source == DetailsInput.ALBUMS) pending.filter { it == DetailsInput.ALBUMS } else pending - DetailsInput.ALBUMS
    return when {
        value != null && shownBefore -> DetailsCell.Shown(value)
        source == null || source !in seen || holding.isEmpty() -> value?.let { DetailsCell.Shown(it) }
        expected -> value?.let { DetailsCell.Shown(it) } ?: DetailsCell.Loading
        else -> null
    }
}

/**
 * Where the shown coordinates come from: the place lookup, or, once it has ended without a fix of its own
 * ([placeFound] false), the file's own GPS still to be read.
 */
internal fun coordinateSource(placeFound: Boolean, pending: Set<DetailsInput>): DetailsInput =
    if (!placeFound && DetailsInput.PLACE !in pending) DetailsInput.FILE else DetailsInput.PLACE

/**
 * The rows of one details page: [pending] the inputs still loading, [seen] every input seen loading since the
 * page opened, and [shown] the rows that showed a value, kept by the page so a shown row never goes back.
 */
internal class DetailsRows(
    val pending: Set<DetailsInput>,
    private val seen: Set<DetailsInput>,
    private val shown: MutableSet<String>,
) {
    /** The row named [id], as [detailsCell] places it. */
    fun cell(id: String, value: String?, source: DetailsInput?, expected: Boolean = false): DetailsCell? =
        detailsCell(value, source, pending, seen, expected, id in shown)
            .also { if (it is DetailsCell.Shown) shown += id }
}
