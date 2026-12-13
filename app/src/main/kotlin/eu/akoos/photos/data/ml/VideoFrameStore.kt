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

package eu.akoos.photos.data.ml

import eu.akoos.photos.data.localcrypto.CacheFiles
import java.io.File
import java.security.MessageDigest

/** The on-device walks that read a frame of a Drive video's original. */
enum class MlWalkKind(val tag: String) { FACES("faces"), SEARCH("search") }

/** How long a kept video frame waits for the other walk before it goes. */
const val VIDEO_FRAME_MAX_AGE_MS = 24L * 60L * 60L * 1000L

/** The name a kept frame goes by: the account, the video and its Drive revision, hashed. */
fun videoFrameKey(account: String, linkId: String, revision: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$account\n$linkId\n$revision".toByteArray())
    return digest.joinToString("") { "%02x".format(it) }
}

/**
 * The frames taken from Drive video originals, kept so the other walk reads the same frame instead of
 * downloading the original again. Each frame is a small JPEG written as app cache ([CacheFiles], encrypted
 * at rest) beside one empty mark per walk that has used it. It goes once every walk has used it, after
 * [VIDEO_FRAME_MAX_AGE_MS], or when [clear] runs on a sign-out or a wipe.
 */
class VideoFrameStore(
    private val dir: File,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val write: (File, ByteArray) -> Unit = { file, bytes -> CacheFiles.write(file, bytes) },
    private val read: (File) -> ByteArray? = { CacheFiles.readBytesOrNull(it) },
) {
    private fun frameFile(key: String) = File(dir, "$key.frame")

    private fun markFile(key: String, by: MlWalkKind) = File(dir, "$key.${by.tag}")

    /** Keeps [jpeg] under [key], already used by [by]. A write that fails keeps nothing. */
    @Synchronized
    fun put(key: String, jpeg: ByteArray, by: MlWalkKind) {
        prune()
        runCatching {
            dir.mkdirs()
            write(frameFile(key), jpeg)
            markFile(key, by).createNewFile()
        }.onFailure { drop(key) }
    }

    /** The frame kept under [key], marked used by [by]; the frame goes once every walk has used it. */
    @Synchronized
    fun take(key: String, by: MlWalkKind): ByteArray? {
        prune()
        val frame = frameFile(key)
        if (!frame.isFile) return null
        val bytes = read(frame) ?: run {
            drop(key)
            return null
        }
        runCatching { markFile(key, by).createNewFile() }
        if (MlWalkKind.entries.all { markFile(key, it).isFile }) drop(key)
        return bytes
    }

    /** Drops every frame older than [VIDEO_FRAME_MAX_AGE_MS], and every mark whose frame is gone. */
    @Synchronized
    fun prune() {
        val files = dir.listFiles() ?: return
        val now = nowMs()
        val frames = HashSet<String>()
        for (file in files) {
            if (!file.name.endsWith(".frame")) continue
            if (now - file.lastModified() > VIDEO_FRAME_MAX_AGE_MS) file.delete() else frames += file.name.substringBefore('.')
        }
        for (file in files) {
            if (!file.name.endsWith(".frame") && file.name.substringBefore('.') !in frames) file.delete()
        }
    }

    /** Drops every kept frame. */
    @Synchronized
    fun clear() {
        dir.listFiles()?.forEach { it.delete() }
    }

    private fun drop(key: String) {
        frameFile(key).delete()
        MlWalkKind.entries.forEach { markFile(key, it).delete() }
    }
}
