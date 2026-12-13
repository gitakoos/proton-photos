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

package eu.akoos.photos.data.upload

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** Device files this app began to rewrite and whose record has not landed yet, kept across restarts. */
@Singleton
class OwnWriteJournal internal constructor(private val file: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, FILE_NAME))

    /** Notes that this app starts rewriting [uri] now, and returns the moment noted. */
    fun started(uri: String, nowMs: Long = System.currentTimeMillis()): Long = synchronized(LOCK) {
        write(read().filterKeys { it != uri }.filterValues { nowMs - it < KEEP_MS } + (uri to nowMs))
        nowMs
    }

    /** The rewrite of [uri] noted at [at] is recorded; a later one of the same file stays noted. */
    fun done(uri: String, at: Long) = synchronized(LOCK) {
        val notes = read()
        if (notes[uri] == at) write(notes - uri)
    }

    /** When a rewrite of [uri] still unrecorded began, or null. */
    fun startedAt(uri: String): Long? = synchronized(LOCK) { read()[uri] }

    private fun read(): Map<String, Long> = runCatching {
        if (!file.exists()) return emptyMap()
        file.readLines().mapNotNull { line ->
            val at = line.substringBefore('\t').toLongOrNull() ?: return@mapNotNull null
            line.substringAfter('\t', "").takeIf { it.isNotEmpty() }?.let { it to at }
        }.toMap()
    }.getOrDefault(emptyMap())

    private fun write(notes: Map<String, Long>) {
        runCatching {
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(notes.entries.joinToString("") { "${it.value}\t${it.key}\n" })
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
    }

    companion object {
        /** How long after a noted rewrite began a file's modified time still counts as that rewrite. */
        const val WINDOW_MS = 10 * 60_000L

        private const val KEEP_MS = 24 * 60 * 60_000L
        private const val FILE_NAME = "own_device_writes"
        private val LOCK = Any()
    }
}
