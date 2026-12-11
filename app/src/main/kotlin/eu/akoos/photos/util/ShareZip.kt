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

import android.content.Context
import android.net.Uri
import androidx.annotation.StringRes
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import eu.akoos.photos.R
import eu.akoos.photos.data.localcrypto.CacheFiles
import eu.akoos.photos.data.localcrypto.LocalKeyUnavailableException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.coroutineContext

/** One photo or video offered for a ZIP share; [resolve] gives its original the way Send to another app does. */
data class ZipShareItem(
    val name: String,
    val mimeType: String?,
    val capturedMs: Long,
    val sizeBytes: Long,
    val localUri: String?,
    val cloudLinkId: String?,
    val resolve: suspend () -> Uri,
)

/** A finished ZIP share: the ZIP's uri (null when nothing went in) and how many items went in, failed, or were hidden. */
data class ZipShareResult(val uri: Uri?, val added: Int, val failed: Int, val hidden: Int)

/** Above this the share sheet warns that some apps cannot send the ZIP. */
const val ZIP_LARGE_BYTES = 2L * 1024 * 1024 * 1024

private const val ZIP_PREFIX = "Photos_"
private const val ZIP_PART = ".part"

// 7-Zip refuses a ZIP AES password outside printable ASCII, so such a ZIP would open nowhere.
fun zipPasswordUsable(password: String): Boolean = password.isNotEmpty() && password.all { it in ' '..'~' }

/** Why a typed ZIP password cannot be used yet, as a string resource, or null when it can. */
@StringRes
fun zipPasswordProblem(password: String, repeat: String): Int? = when {
    password.isEmpty() -> R.string.zip_empty
    !zipPasswordUsable(password) -> R.string.zip_ascii
    password != repeat -> R.string.zip_mismatch
    else -> null
}

/** `name`, or `name (2).jpg` and on, so no two entries share a name in any letter case. */
fun uniqueEntryName(taken: Set<String>, name: String): String {
    if (name.lowercase() !in taken) return name
    val dot = name.lastIndexOf('.')
    val stem = if (dot > 0) name.substring(0, dot) else name
    val ext = if (dot > 0) name.substring(dot) else ""
    var i = 2
    while (true) {
        val candidate = "$stem ($i)$ext"
        if (candidate.lowercase() !in taken) return candidate
        i++
    }
}

/** A file name that stays a single entry at the top of the ZIP. */
internal fun zipEntryName(raw: String): String {
    val flat = raw.trim().replace('/', '_').replace('\\', '_')
    return when {
        flat.isEmpty() -> "photo"
        flat.all { it == '.' } -> flat.replace('.', '_')
        else -> flat
    }
}

/** The name the receiving app is told, the one the desktop app saves under. */
fun zipFileName(nowMs: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
    return String.format(
        Locale.ROOT, "Photos %04d-%02d-%02d.zip", cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH),
    )
}

/** The free space a ZIP of [totalBytes] needs: itself plus the largest share copy made on the way. */
fun zipNeededBytes(totalBytes: Long, largestBytes: Long): Long = totalBytes + largestBytes

/** Whether an item must stay out of a ZIP: a hidden Drive photo or a file in the app's private vault. */
fun zipShareRefuses(context: Context, item: ZipShareItem, hiddenLinkIds: Set<String>): Boolean {
    if (item.cloudLinkId != null && item.cloudLinkId in hiddenLinkIds) return true
    val local = item.localUri?.let { runCatching { it.toUri() }.getOrNull() } ?: return false
    if (local.scheme != "file") return false
    val path = File(local.path ?: return true).absolutePath
    val private = listOf(context.filesDir, context.cacheDir).map { it.absolutePath + File.separator }
    return private.any { path.startsWith(it) }
}

/** Deletes a share copy the strip made in the share folder, once its bytes are in the ZIP. */
internal fun deleteShareCopy(context: Context, uri: Uri) {
    if (uri.authority != "${context.packageName}.share.fileprovider") return
    val segments = uri.pathSegments
    if (segments.size != 2 || segments[0] != "stripped") return
    val name = segments[1]
    if (name.isBlank() || name == "." || name == ".." || name.contains('/')) return
    runCatching { File(strippedShareDir(context), name).delete() }
}

/** Opens the ZIP file encrypted like every other share copy; plain when no key answers, as [sealShareCopy] does. */
private fun openZipSink(context: Context, file: File): OutputStream = try {
    CacheFiles.encryptingStream(FileOutputStream(file), context)
} catch (e: LocalKeyUnavailableException) {
    FileOutputStream(file)
}

/** One ZIP of [items] in the share folder, each stripped as Send to another app does; a cancel or failed write deletes it. */
suspend fun writeShareZip(
    context: Context,
    items: List<ZipShareItem>,
    password: String?,
    hiddenLinkIds: Set<String>,
    stripConfig: MetadataStripConfig?,
    onProgress: (done: Int) -> Unit,
    strip: suspend (Uri, ZipShareItem) -> Uri = { uri, item ->
        stripForShareOrOriginal(context, uri, item.mimeType, item.name, stripConfig)
    },
    nowMs: Long = System.currentTimeMillis(),
    shareUri: (File) -> Uri = { FileProvider.getUriForFile(context, "${context.packageName}.share.fileprovider", it) },
): ZipShareResult {
    require(password == null || zipPasswordUsable(password)) { "unusable zip password" }
    val allowed = items.filterNot { zipShareRefuses(context, it, hiddenLinkIds) }
    val hidden = items.size - allowed.size
    val dir = strippedShareDir(context).apply { mkdirs() }
    withContext(Dispatchers.IO) { deletePreviousZips(dir) }
    if (allowed.isEmpty()) return ZipShareResult(null, 0, 0, hidden)

    val target = File(dir, ZIP_PREFIX + zipFileName(nowMs).removePrefix("Photos ").replace(' ', '_'))
    val part = File(dir, target.name + ZIP_PART)
    var sink: OutputStream? = null
    try {
        sink = BufferedOutputStream(withContext(Dispatchers.IO) { openZipSink(context, part) }, 64 * 1024)
        val zip = ZipStreamWriter(sink, password)
        val taken = HashSet<String>()
        var failed = 0
        for ((index, item) in allowed.withIndex()) {
            coroutineContext.ensureActive()
            val added = try {
                addItem(context, zip, item, taken, stripConfig, strip, nowMs)
                true
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (zip.broken) throw e
                android.util.Log.w(TAG, "zip entry left out: ${e.javaClass.simpleName}")
                false
            }
            if (!added) failed++
            onProgress(index + 1)
        }
        if (zip.count == 0) {
            withContext(Dispatchers.IO) { runCatching { sink.close() } }
            part.delete()
            return ZipShareResult(null, 0, failed, hidden)
        }
        withContext(Dispatchers.IO) {
            zip.finish()
            sink.close()
            if (!part.renameTo(target)) throw IOException("zip not moved into place")
        }
        val uri = shareUri(target)
        ShareFileProvider.putDisplayName(uri, zipFileName(nowMs))
        android.util.Log.i(TAG, "zip ready: ${zip.count} of ${items.size}${if (password != null) ", encrypted" else ""}")
        return ZipShareResult(uri, zip.count, failed, hidden)
    } catch (e: Throwable) {
        withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) {
            runCatching { sink?.close() }
            part.delete()
            target.delete()
        }
        throw e
    }
}

private suspend fun addItem(
    context: Context,
    zip: ZipStreamWriter,
    item: ZipShareItem,
    taken: MutableSet<String>,
    stripConfig: MetadataStripConfig?,
    strip: suspend (Uri, ZipShareItem) -> Uri,
    nowMs: Long,
) {
    val original = item.resolve()
    val shared = strip(original, item)
    try {
        val sharedName = if (shared != original) ShareFileProvider.displayNameOf(shared) else null
        val name = uniqueEntryName(taken, zipEntryName(sharedName ?: item.name))
        // A stripped date must not come back through the entry's own time stamp.
        val stamp = if (stripConfig?.stripTimestamp == true || item.capturedMs <= 0L) nowMs else item.capturedMs
        withContext(Dispatchers.IO) {
            zip.add(
                name,
                stamp,
                { context.contentResolver.openInputStream(shared) ?: throw IOException("source not readable") },
                { ensureActive() },
            )
        }
        taken += name.lowercase()
    } finally {
        if (shared != original) withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { deleteShareCopy(context, shared) }
    }
}

private fun deletePreviousZips(dir: File) {
    for (f in dir.listFiles().orEmpty()) {
        if (f.isFile && f.name.startsWith(ZIP_PREFIX) && (f.name.endsWith(".zip") || f.name.endsWith(".zip$ZIP_PART"))) {
            runCatching { f.delete() }
        }
    }
}

private const val TAG = "ShareZip"
