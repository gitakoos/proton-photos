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

import java.io.File

/** The app's one table of photo and video types by lowercase extension, with the MIME strings the Drive SDK uses. */
object MediaTypes {

    /** RAW camera formats. `srw` is not in the SDK's list and keeps the type Android gives it. */
    private val RAW: Map<String, String> = linkedMapOf(
        "dng" to "image/x-adobe-dng",
        "cr2" to "image/x-canon-cr2",
        "cr3" to "image/x-canon-cr3",
        "crw" to "image/x-canon-crw",
        "nef" to "image/x-nikon-nef",
        "nrw" to "image/x-nikon-nrw",
        "arw" to "image/x-sony-arw",
        "sr2" to "image/x-sony-sr2",
        "srf" to "image/x-sony-srf",
        "raf" to "image/x-fuji-raf",
        "orf" to "image/x-olympus-orf",
        "rw2" to "image/x-panasonic-rw2",
        "raw" to "image/x-panasonic-raw",
        "pef" to "image/x-pentax-pef",
        "ptx" to "image/x-pentax-ptx",
        "srw" to "image/x-samsung-srw",
        "erf" to "image/x-epson-erf",
        "dcr" to "image/x-kodak-dcr",
        "k25" to "image/x-kodak-k25",
        "kdc" to "image/x-kodak-kdc",
        "mrw" to "image/x-minolta-mrw",
        "x3f" to "image/x-sigma-x3f",
        "iiq" to "image/x-phaseone-iiq",
        "3fr" to "image/x-hasselblad-3fr",
        "fff" to "image/x-hasselblad-fff",
        "mef" to "image/x-mamiya-mef",
        "rwl" to "image/x-leica-rwl",
    )

    private val STILLS: Map<String, String> = linkedMapOf(
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "jpe" to "image/jpeg",
        "png" to "image/png",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "avif" to "image/avif",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "hif" to "image/heif",
        "tif" to "image/tiff",
        "tiff" to "image/tiff",
        "bmp" to "image/bmp",
        "jxl" to "image/jxl",
    )

    private val VIDEOS: Map<String, String> = linkedMapOf(
        "mp4" to "video/mp4",
        "m4v" to "video/x-m4v",
        "mov" to "video/quicktime",
        "qt" to "video/quicktime",
        "webm" to "video/webm",
        "mkv" to "video/x-matroska",
        "3gp" to "video/3gpp",
        "3gpp" to "video/3gpp",
        "3g2" to "video/3gpp2",
        "avi" to "video/x-msvideo",
        "wmv" to "video/x-ms-wmv",
        "asf" to "video/x-ms-asf",
        "mpg" to "video/mpeg",
        "mpeg" to "video/mpeg",
        "mpe" to "video/mpeg",
        "flv" to "video/x-flv",
        "ogv" to "video/ogg",
        "ts" to "video/mp2t",
        "mts" to "video/mp2t",
        "m2ts" to "video/mp2t",
    )

    /** Extension to MIME type, for every photo and video format. */
    val BY_EXTENSION: Map<String, String> = STILLS + RAW + VIDEOS

    val IMAGE_EXTENSIONS: Set<String> = STILLS.keys + RAW.keys
    val VIDEO_EXTENSIONS: Set<String> = VIDEOS.keys
    val RAW_EXTENSIONS: Set<String> = RAW.keys

    /** Older spellings of table types that Android or earlier uploads used; Drive still holds files under them. */
    private val ALIASES: Map<String, String> = mapOf(
        "image/jpg" to "image/jpeg",
        "image/pjpeg" to "image/jpeg",
        "image/x-ms-bmp" to "image/bmp",
        "image/dng" to "image/x-adobe-dng",
        "video/avi" to "video/x-msvideo",
        "video/msvideo" to "video/x-msvideo",
        "video/mp2ts" to "video/mp2t",
        "video/x-mpeg" to "video/mpeg",
    )

    /**
     * Extensions other files share, taken only when the first bytes match: `.ts` and `.mts` are also
     * TypeScript source, and `.raw` is also the raw dump of many devices besides Panasonic cameras.
     */
    private val SNIFFED: Set<String> = setOf("ts", "mts", "raw")

    /** How many first bytes [contentFits] reads: two 192-byte packets, the most any check needs. */
    const val SIGNATURE_BYTES = 392

    /** Generic RAW types some apps write when they know no better. */
    private val GENERIC_RAW_MIMES = setOf("image/x-raw", "image/x-dcraw")

    val RAW_MIMES: Set<String> = RAW.values.toSet() + GENERIC_RAW_MIMES

    /** The extension each type is written with: the first one the table lists for it. */
    private val EXTENSION_BY_MIME: Map<String, String> = buildMap {
        for ((ext, mime) in BY_EXTENSION) putIfAbsent(mime, ext)
    }

    const val GENERIC_BINARY = "application/octet-stream"

    /** The lowercase extension of [path] (a path, uri string or bare name), or empty when it has none or no name before it. */
    fun extensionOf(path: String): String {
        val name = path.substringAfterLast('/')
        val dot = name.lastIndexOf('.')
        return if (dot <= 0) "" else name.substring(dot + 1).lowercase()
    }

    /** The table type of [path]'s extension, or null for an extension this app has no type for. */
    fun forPath(path: String): String? = BY_EXTENSION[extensionOf(path)]

    /** [mime] lowercased, without parameters, with an alias resolved to the table's own string. */
    fun canonical(mime: String): String {
        val plain = mime.substringBefore(';').trim().lowercase()
        return ALIASES[plain] ?: plain
    }

    /** The extension a file of [mime] is written with, or null for a type outside the table. */
    fun extensionFor(mime: String): String? = EXTENSION_BY_MIME[canonical(mime)]

    /** Whether a file named [name] with type [mime] is a RAW camera file. */
    fun isRaw(mime: String, name: String = ""): Boolean =
        canonical(mime) in RAW_MIMES || extensionOf(name).let { it in RAW_EXTENSIONS && it !in SNIFFED }

    /** Whether a file named [name] is a photo or video only when its first bytes say so ([contentFits]). */
    fun needsContentCheck(name: String): Boolean = extensionOf(name) in SNIFFED

    /** Whether [header], the first bytes of a file named [name], fit the photo or video type its extension names. */
    fun contentFits(name: String, header: ByteArray): Boolean = when (extensionOf(name)) {
        "raw" -> isPanasonicRawHead(header)
        "ts", "mts" -> isMpegTsHead(header)
        else -> true
    }

    /** Whether [head] starts a Panasonic RAW: the TIFF header variant `IIU` and a zero byte. */
    fun isPanasonicRawHead(head: ByteArray): Boolean =
        head.size >= 4 && head[0] == 0x49.toByte() && head[1] == 0x49.toByte() && head[2] == 0x55.toByte() && head[3] == 0.toByte()

    /**
     * Whether [head] starts an MPEG transport stream: the 0x47 sync byte on every packet the head holds
     * whole, at least two, 188 bytes apart, or 192 apart behind the 4-byte timestamp an M2TS packet carries.
     */
    fun isMpegTsHead(head: ByteArray): Boolean {
        fun synced(from: Int, step: Int): Boolean {
            val packets = (head.size - from) / step
            if (packets < 2) return false
            return (0 until packets).all { head[from + it * step] == 0x47.toByte() }
        }
        return synced(0, 188) || synced(4, 192)
    }

    /** The MIME strings of the table. */
    private val TABLE_MIMES: Set<String> = BY_EXTENSION.values.toSet()

    /**
     * Whether a file named [name] of type [mime] is a photo or video type of the table, by its extension,
     * or by its type when the name has no extension. The first bytes of a [needsContentCheck] name are
     * checked apart, by [contentFits].
     */
    fun isTableType(name: String, mime: String): Boolean {
        val ext = extensionOf(name)
        return if (ext.isNotEmpty()) ext in BY_EXTENSION else canonical(mime) in TABLE_MIMES
    }

    /**
     * The media index's type for a device row, or the table type of its name when the index gives no photo
     * or video type (none, octet-stream, or another kind's, as `application/x-director` for a DCR).
     */
    fun forDeviceRow(displayName: String, mediaStoreMime: String): String {
        val plain = mediaStoreMime.trim()
        val media = plain.startsWith("image/", ignoreCase = true) || plain.startsWith("video/", ignoreCase = true)
        if (media) return plain
        return forPath(displayName) ?: plain.takeUnless { it.equals(GENERIC_BINARY, ignoreCase = true) }.orEmpty()
    }

    /** The table type of [displayName] for Drive, or [localMime] for an extension outside the table. */
    fun forUpload(displayName: String, localMime: String): String = forPath(displayName) ?: localMime
}

/** The extension a cached blob of [mimeType] is named with; writers and readers of the cache both call this. */
fun mimeToFileExtension(mimeType: String): String {
    MediaTypes.extensionFor(mimeType)?.let { return it }
    val sub = mimeType.substringAfterLast('/').lowercase()
    return if (sub == "mpeg") "mp3" else sub
}

/** The extension the cache gave a blob of [mimeType] before the type table, so a blob cached then is still found. */
fun legacyCacheExtension(mimeType: String): String {
    val sub = mimeType.substringAfterLast('/').lowercase()
    return when (sub) {
        "jpeg" -> "jpg"
        "quicktime" -> "mov"
        "x-matroska" -> "mkv"
        "x-msvideo" -> "avi"
        "x-ms-wmv" -> "wmv"
        "mpeg" -> if (mimeType.startsWith("video/")) "mpg" else "mp3"
        else -> sub
    }
}

/** The cache file [stem] of [mimeType] in [dir], taking over a blob an older version cached under its old extension. */
fun cachedBlobFile(dir: File, stem: String, mimeType: String): File {
    val ext = mimeToFileExtension(mimeType)
    val current = File(dir, "$stem.$ext")
    val legacy = legacyCacheExtension(mimeType)
    if (legacy != ext && !current.exists()) {
        val old = File(dir, "$stem.$legacy")
        if (old.isFile) old.renameTo(current)
    }
    return current
}

/**
 * The MIME type a file at [path] holds, read from its extension alone, or the empty string for an
 * extension this app has no photo or video type for.
 *
 * The other direction of [mimeToFileExtension], and the answer for a file the content resolver has
 * nothing to say about: `getType` resolves a `content://` uri through its provider and returns null
 * for a plain `file://` one, so an app-private file (a vault copy, a cache blob) needs its type
 * derived from what it is named. Takes a full path, a uri string or a bare file name; only the part
 * after the last dot is read. Pure.
 */
fun mimeFromPath(path: String): String = MediaTypes.forPath(path) ?: ""
