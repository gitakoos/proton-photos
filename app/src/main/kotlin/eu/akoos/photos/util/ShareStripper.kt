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
import androidx.core.content.FileProvider
import eu.akoos.photos.R
import eu.akoos.photos.data.localcrypto.CacheFiles
import eu.akoos.photos.data.localcrypto.LocalKeyUnavailableException
import eu.akoos.photos.data.localcrypto.VaultFiles
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Which strip path a share takes. UNSUPPORTED means share the original untouched. */
enum class ShareStripKind { IMAGE, VIDEO, UNSUPPORTED }

/**
 * Media kind for a share strip, decided from [mimeType] and falling back to the [uri]'s extension
 * only when the mime is absent or blank. A parameter list (`video/mp4; codecs=avc1`) and mixed case
 * both resolve to the base type. Pure, so a plain JVM test can pin the mapping without Android.
 */
internal fun shareStripKind(mimeType: String?, uri: String): ShareStripKind {
    val mime = mimeType?.substringBefore(';')?.trim()?.lowercase()?.takeIf { it.isNotBlank() }
        ?: mimeFromPath(uri).takeIf { it.isNotBlank() }
    return when {
        mime == null -> ShareStripKind.UNSUPPORTED
        mime.startsWith("image/") -> ShareStripKind.IMAGE
        mime.startsWith("video/") -> ShareStripKind.VIDEO
        else -> ShareStripKind.UNSUPPORTED
    }
}

/** Where stripped share copies live: the scratch folder emptied at every start, never the full-size cache. */
internal fun strippedShareDir(context: Context): File = File(context.cacheDir, VaultFiles.SHARE_DIR)

/** How long a share copy is kept for the receiving app to read, across restarts too. */
internal const val SHARE_COPY_KEEP_MS = VaultFiles.SHARE_KEEP_MS

private const val SHARE_WORK_DIR = VaultFiles.SHARE_WORK_DIR
private const val STRIPPED_PREFIX = "stripped_"

/**
 * Removes the stripped share copies an earlier version wrote in plain into the full-size cache folder, made before
 * [before] (the start of this process).
 */
fun sweepLegacyShareCopies(context: Context, before: Long) {
    for (f in File(context.cacheDir, "fullres").listFiles().orEmpty()) {
        if (f.isFile && f.name.startsWith(STRIPPED_PREFIX) && f.lastModified() < before) runCatching { f.delete() }
    }
}

/**
 * Turns the stripped [plain] copy into the share copy in [dir], encrypted like the other caches, and removes
 * [plain]. When no key can be had now the copy stays as it is, in the scratch folder the next start empties.
 */
internal fun sealShareCopy(context: Context, plain: File, dir: File): File {
    // A name of its own, so a copy another app may still be reading is never written over.
    val target = uniqueIn(dir, plain.name)
    try {
        val sealed = CacheFiles.encryptingStream(java.io.FileOutputStream(target), context)
        sealed.use { out -> plain.inputStream().use { it.copyTo(out) } }
        plain.delete()
        return target
    } catch (e: LocalKeyUnavailableException) {
        target.delete()
        if (!plain.renameTo(target)) throw java.io.IOException("share copy not moved")
        return target
    } catch (e: Exception) {
        target.delete()
        plain.delete()
        throw e
    }
}

/** A new, empty file in [dir] named after [name], with a part of its own so no two shares ever share one. */
private fun uniqueIn(dir: File, name: String): File {
    val dot = name.lastIndexOf('.')
    val base = (if (dot > 0) name.substring(0, dot) else name).padEnd(3, '_')
    val ext = if (dot > 0) name.substring(dot) else ".bin"
    return File.createTempFile("${base}_", ext, dir)
}

/**
 * A copy made only to be shared, written by [write], kept as [sealShareCopy] keeps a stripped one (encrypted, in
 * the share folder). Its file name is unique; [name] is what the receiving app is told.
 */
internal fun makeShareCopy(context: Context, name: String, write: (java.io.OutputStream) -> Unit): File {
    val dir = strippedShareDir(context).apply { mkdirs() }
    val work = File(dir, SHARE_WORK_DIR).apply { mkdirs() }
    val plain = uniqueIn(work, name)
    try {
        java.io.FileOutputStream(plain).use(write)
    } catch (e: Exception) {
        plain.delete()
        throw e
    }
    return sealShareCopy(context, plain, dir)
}

/** [makeShareCopy] as a share-provider uri that reports [name] as the file name. */
fun shareCopyUri(context: Context, name: String, write: (java.io.OutputStream) -> Unit): Uri {
    val copy = makeShareCopy(context, name, write)
    return FileProvider.getUriForFile(context, "${context.packageName}.share.fileprovider", copy).also {
        ShareFileProvider.putDisplayName(it, name)
    }
}

/** An encrypted, stripped share copy of [sourceUri]; null when the original holds nothing to strip; throws [ShareStripBlockedException] otherwise. */
fun stripForShare(
    context: Context,
    sourceUri: String,
    mimeType: String?,
    displayName: String?,
    config: MetadataStripConfig,
): Uri? {
    if (config.isNoOp) return null
    val kind = shareStripKind(mimeType, sourceUri)
    if (kind == ShareStripKind.UNSUPPORTED) return null
    // A video strip has nothing to remove without the location drop.
    if (kind == ShareStripKind.VIDEO && !config.stripGps) return null

    return try {
        val shareDir = strippedShareDir(context).apply { mkdirs() }
        VaultFiles.sweepShareCopies(shareDir, System.currentTimeMillis() - SHARE_COPY_KEEP_MS)
        val work = File(shareDir, SHARE_WORK_DIR).apply { mkdirs() }
        val stripped = when (kind) {
            ShareStripKind.IMAGE -> ShareImageStrip.strip(context, sourceUri, displayName, config, work)
            ShareStripKind.VIDEO -> stripVideoLocation(context, sourceUri, displayName, work)
            ShareStripKind.UNSUPPORTED -> null
        } ?: return null
        val temp = sealShareCopy(context, stripped.file, shareDir)

        FileProvider.getUriForFile(context, "${context.packageName}.share.fileprovider", temp).also {
            if (!stripped.name.isNullOrBlank()) ShareFileProvider.putDisplayName(it, stripped.name)
        }
    } catch (e: Exception) {
        android.util.Log.w("ShareStripper", "share strip failed: ${e.javaClass.simpleName} ${e.message}")
        throw ShareStripBlockedException(context.getString(R.string.strip_metadata_failed)).apply { initCause(e) }
    }
}

/** [sourceUri] without its location (remux, else atoms blanked on a copy); null when it has none; throws [ShareStripBlockedException] when it may. */
internal fun stripVideoLocation(
    context: Context,
    sourceUri: String,
    displayName: String?,
    work: File,
    remux: (String, File) -> Boolean = { source, out -> VideoMetadataStripper.remuxWithoutLocation(context, source, out) },
): ShareCopy? {
    val remuxed = File.createTempFile(STRIPPED_PREFIX, ".mp4", work)
    if (remux(sourceUri, remuxed) && Mp4LocationAtoms.readIso6709(remuxed) == null) {
        return ShareCopy(remuxed, displayName?.let(::mp4Name))
    }
    remuxed.delete()
    val copy = File.createTempFile(STRIPPED_PREFIX, ".mp4", work)
    val copied = runCatching {
        context.contentResolver.openInputStream(VaultFiles.readableUri(context, Uri.parse(sourceUri)))!!
            .use { input -> copy.outputStream().use { input.copyTo(it) } }
    }.isSuccess
    if (copied && Mp4LocationAtoms.erase(copy)) return ShareCopy(copy, displayName)
    val isoMedia = copied && Mp4LocationAtoms.isIsoMedia(copy)
    copy.delete()
    val owed = eu.akoos.photos.domain.usecase.videoLocationStripOwed(copied, isoMedia) {
        PhotoGpsResolver.videoGps(context, sourceUri) != null
    }
    if (owed) throw ShareStripBlockedException("video location left")
    return null
}

/** [name] with a `.mp4` extension, for a video remuxed into an MP4. */
internal fun mp4Name(name: String): String = name.substringBeforeLast('.', name) + ".mp4"

/** [stripForShare] on [Dispatchers.IO], [original] when [config] is null or nothing is stripped; a blocked file throws for the caller to leave out. */
suspend fun stripForShareOrOriginal(
    context: Context,
    original: Uri,
    mimeType: String?,
    displayName: String?,
    config: MetadataStripConfig?,
): Uri {
    if (config == null) return original
    return withContext(Dispatchers.IO) {
        stripForShare(context, original.toString(), mimeType, displayName, config)
    } ?: original
}
