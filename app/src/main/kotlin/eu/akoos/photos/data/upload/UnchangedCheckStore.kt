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
import eu.akoos.photos.domain.usecase.UNCHANGED_CHECKS_MAX
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/** The `size:modified` of each backed-up file the same-size check hashed and found unchanged, kept across restarts. */
@Singleton
class UnchangedCheckStore internal constructor(private val file: File, private val max: Int = UNCHANGED_CHECKS_MAX) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, FILE_NAME))

    /** Every stored check; an unreadable file reads as none. */
    fun read(): Map<String, String> = synchronized(this) {
        runCatching {
            if (!file.exists()) return emptyMap()
            file.readLines().mapNotNull { line ->
                val key = line.substringBefore('\t')
                val uri = line.substringAfter('\t', "")
                if (key.isEmpty() || uri.isEmpty()) null else uri to key
            }.toMap()
        }.getOrDefault(emptyMap())
    }

    /** Replaces the stored checks with [checks]; past [max] entries none are kept, so later passes hash again. */
    fun write(checks: Map<String, String>) = synchronized(this) {
        runCatching {
            val kept = if (checks.size > max) emptyMap() else checks
            file.parentFile?.mkdirs()
            val temp = File(file.parentFile, "${file.name}.tmp")
            temp.writeText(kept.entries.joinToString("") { "${it.value}\t${it.key}\n" })
            if (!temp.renameTo(file)) {
                file.delete()
                temp.renameTo(file)
            }
        }
        Unit
    }

    companion object {
        private const val FILE_NAME = "unchanged_device_checks"
    }
}
