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

package eu.akoos.photos.util

/** The background jobs whose run time the hourly diagnostics line adds up, each under a short fixed name. */
enum class BackgroundJob(val label: String) {
    FACE_WALK("faces"),
    SEARCH_WALK("search"),
    TEXT_READING("text"),
    RECONCILE("reconcile"),
    SHARED_BACKUP("sharedBackup"),
    FOREGROUND_SERVICE("fgs"),
}

/** One job's totals over the open hour; battery and background hold the part of [runMs] spent so. */
data class BackgroundJobTotals(
    val runMs: Long = 0L,
    val runs: Int = 0,
    val items: Int = 0,
    val batteryMs: Long = 0L,
    val backgroundMs: Long = 0L,
)

/** Adds up each [BackgroundJob]'s runs per hour (counted in the hour they end, a clock gone back starts a new one). */
class BackgroundWorkLedger(private val now: () -> Long) {
    private var hourStartMs = -1L
    private val totals = HashMap<BackgroundJob, BackgroundJobTotals>()

    /** Adds one run of [job] and returns the line of the hour it closed, if the run ended past that hour. */
    @Synchronized
    fun record(job: BackgroundJob, runMs: Long, items: Int, onBattery: Boolean, inBackground: Boolean): String? {
        val closed = closeHourIfOver()
        if (hourStartMs < 0L) hourStartMs = now()
        val ms = runMs.coerceAtLeast(0L)
        val t = totals[job] ?: BackgroundJobTotals()
        totals[job] = t.copy(
            runMs = t.runMs + ms,
            runs = t.runs + 1,
            items = t.items + items.coerceAtLeast(0),
            batteryMs = t.batteryMs + if (onBattery) ms else 0L,
            backgroundMs = t.backgroundMs + if (inBackground) ms else 0L,
        )
        return closed
    }

    /** The line of the hour that ended, once it has, or null while it is still open or held nothing. */
    @Synchronized
    fun closeHourIfOver(): String? {
        if (hourStartMs < 0L) return null
        val t = now()
        if (t >= hourStartMs && t - hourStartMs < HOUR_MS) return null
        val line = lineOf(totals)
        totals.clear()
        hourStartMs = -1L
        return line
    }

    /** The open hour's line, or null when nothing ran in it. */
    @Synchronized
    fun openHourLine(): String? = lineOf(totals)

    private fun lineOf(byJob: Map<BackgroundJob, BackgroundJobTotals>): String? {
        if (byJob.isEmpty()) return null
        return BackgroundJob.entries.mapNotNull { job ->
            byJob[job]?.let { t ->
                "${job.label}=${t.runMs / 1000L}s/${t.runs}runs/${t.items}items" +
                    "(battery ${t.batteryMs / 1000L}s, background ${t.backgroundMs / 1000L}s)"
            }
        }.joinToString(" ")
    }

    companion object {
        const val HOUR_MS = 60L * 60_000L
    }
}

/** Hourly background run time per job, logged to [SyncDiagnostics] as job names and numbers only. */
object BackgroundWorkDiagnostics {
    private val ledger = BackgroundWorkLedger(System::currentTimeMillis)

    /** Whether the phone is on external power, kept current by the device health signals. */
    @Volatile
    var charging: Boolean = false

    /** Whether the app has a screen started, kept current by the process lifecycle. */
    @Volatile
    var foreground: Boolean = false

    fun record(job: BackgroundJob, runMs: Long, items: Int) {
        ledger.record(job, runMs, items, onBattery = !charging, inBackground = !foreground)
            ?.let { SyncDiagnostics.log("background hour: $it") }
    }

    /** The open hour's line for the copied diagnostics, after writing an hour that already ended to the log. */
    fun snapshot(): String {
        ledger.closeHourIfOver()?.let { SyncDiagnostics.log("background hour: $it") }
        val open = ledger.openHourLine() ?: "nothing ran"
        return "this hour: $open\nnow: ${if (charging) "charging" else "battery"}, ${if (foreground) "foreground" else "background"}"
    }
}
