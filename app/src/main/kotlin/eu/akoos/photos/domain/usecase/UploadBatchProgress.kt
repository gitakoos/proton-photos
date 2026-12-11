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

/** The batch's done share: each file weighs its size plus a fixed cost and moves through every phase it runs. */
internal class UploadBatchProgress(sizes: Map<String, Long>) {
    private val weights: Map<String, Double> =
        sizes.mapValues { (_, size) -> size.coerceAtLeast(0L).toDouble() + PER_FILE_BYTES }
    private val totalWeight = weights.values.sum()
    private val shares = HashMap<String, Double>()
    private val compressed = HashSet<String>()
    private var doneWeight = 0.0

    @Synchronized
    fun record(event: UploadProgress): Float {
        val weight = weights[event.uri]
        if (weight != null) {
            val before = shares[event.uri] ?: 0.0
            val after = maxOf(before, shareOf(event, before))
            shares[event.uri] = after
            doneWeight += weight * (after - before)
        }
        return if (totalWeight > 0.0) (doneWeight / totalWeight).toFloat().coerceIn(0f, 1f) else 0f
    }

    private fun shareOf(event: UploadProgress, before: Double): Double = when (event.status) {
        UploadStatus.Done, UploadStatus.Failed, UploadStatus.Cancelled -> 1.0
        UploadStatus.Compressing -> {
            compressed += event.uri
            START_SHARE + (COMPRESSED_START_SHARE - START_SHARE) * event.compressFraction.coerceIn(0f, 1f)
        }
        UploadStatus.Encrypting, UploadStatus.Uploading -> transferShare(event)
        else -> before
    }

    private fun transferShare(event: UploadProgress): Double {
        val start = if (event.uri in compressed) COMPRESSED_START_SHARE else START_SHARE
        val total = event.sizeBytes
        if (total <= 0L) return start
        val sending = event.status == UploadStatus.Uploading
        val sent = if (sending) event.doneBytes else 0L
        val prepared = maxOf(event.preparedBytes, if (sending) sent else event.doneBytes)
        val read = (prepared.toDouble() / total).coerceIn(0.0, 1.0)
        val out = (sent.toDouble() / total).coerceIn(0.0, 1.0)
        return start + (1.0 - COMMIT_SHARE - start) * (read + out) / 2.0
    }

    companion object {
        const val PER_FILE_BYTES = 4.0 * 1024 * 1024
        const val START_SHARE = 0.03
        const val COMPRESSED_START_SHARE = 0.45
        const val COMMIT_SHARE = 0.05
    }
}
