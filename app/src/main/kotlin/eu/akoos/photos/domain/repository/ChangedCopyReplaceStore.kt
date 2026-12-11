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

package eu.akoos.photos.domain.repository

/** A changed device file whose new bytes take [oldLinkId]'s place; [stalledLinkIds] are its earlier uploads they supersede. */
data class PendingChangedCopy(
    val deviceUri: String,
    val oldLinkId: String,
    val deviceSha1: String,
    val stalledLinkIds: Set<String> = emptySet(),
)

/** The Drive copies waiting to be replaced by the changed device file they were backed up from, kept across restarts. */
interface ChangedCopyReplaceStore {
    suspend fun all(): List<PendingChangedCopy>

    suspend fun pendingFor(deviceUri: String): PendingChangedCopy?

    /** Records [entry], taking the place of one recorded for the same device file. */
    suspend fun add(entry: PendingChangedCopy)

    suspend fun remove(deviceUri: String)

    /** The Drive copies held for a replace, which no pairing may give to another device file. */
    suspend fun heldLinkIds(): Set<String> = all().flatMapTo(HashSet()) { it.stalledLinkIds + it.oldLinkId }

    /** When this account first looked for changed files: the stored moment, or [nowMs], stored now. */
    suspend fun baselineMs(nowMs: Long): Long
}
