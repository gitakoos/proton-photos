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

package eu.akoos.photos.data.repository

import android.content.Context
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.akoos.photos.data.localcrypto.CacheFiles
import eu.akoos.photos.domain.entity.CloudPhoto
import eu.akoos.photos.domain.entity.GalleryItem
import eu.akoos.photos.domain.entity.LocalMediaItem
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import javax.inject.Inject
import javax.inject.Singleton

private const val TAG = "TimelineScreenCache"

private const val SCREEN_CACHE_FILE = "timeline_screen.bin"

/** Settings whose name holds one of these change which photos the timeline shows or whether it may show at all. */
private val SHOWN_SETTING_NAME = Regex("hid|hide|exclud|lock", RegexOption.IGNORE_CASE)

/** The top of the timeline as last shown, so a cold start can paint it before any library read. */
class TimelineScreen(
    val items: List<GalleryItem>,
    val onThisDay: List<GalleryItem>,
    val hiddenCloudLinkIds: Set<String>,
    val albumHideCloudIds: Set<String>,
)

/** What a [TimelineScreen] was shown under: the account, the media grants and volumes, and the settings that hide photos or lock the app. */
fun timelineScreenKey(userId: String?, mediaEnvironment: String, settings: Map<String, Any?>): String {
    val shown = settings.filterKeys { SHOWN_SETTING_NAME.containsMatchIn(it) }.toSortedMap()
        .entries.joinToString("\n") { (name, value) -> "$name=${if (value is Set<*>) value.map(Any?::toString).sorted() else value}" }
    val digest = MessageDigest.getInstance("SHA-256").digest(shown.toByteArray()).joinToString("") { "%02x".format(it) }
    return "${userId ?: "-"}|$mediaEnvironment|$digest"
}

/** The [TimelineScreen] file, encrypted like the other app caches; see [timelineScreenKey]. */
@Singleton
class TimelineScreenCache internal constructor(
    private val file: File,
    private val writeBytes: (File, ByteArray) -> Unit,
    private val readBytes: (File) -> ByteArray?,
) {
    @Inject constructor(@ApplicationContext context: Context) : this(
        File(context.noBackupFilesDir, SCREEN_CACHE_FILE),
        { target, bytes -> CacheFiles.write(target, bytes, tempPrefix = ".screen_", context = context) },
        { source -> CacheFiles.readBytesOrNull(source, context) },
    )

    private val lock = Any()

    /** The screen kept under [key], or null; a file kept under another key is deleted. */
    fun read(key: String): TimelineScreen? = synchronized(lock) {
        if (!file.isFile) return null
        val bytes = runCatching { readBytes(file) }.getOrNull() ?: return null
        TimelineScreenCodec.decode(bytes, key) ?: run {
            file.delete()
            null
        }
    }

    fun write(key: String, screen: TimelineScreen) {
        val bytes = TimelineScreenCodec.encode(key, screen)
        synchronized(lock) {
            runCatching { writeBytes(file, bytes) }.onFailure { Log.w(TAG, "screen not kept: ${it.message}") }
        }
    }

    fun drop() {
        synchronized(lock) { file.delete() }
    }
}

internal object TimelineScreenCodec {
    private const val MAGIC = 0x50465453 // "PFTS"

    /** Bumped on any change to what [encode] stores. */
    internal const val VERSION = 1

    private const val MAX_ITEMS = 10_000
    private const val MAX_SET = 64
    private const val LOCAL_ONLY = 0
    private const val CLOUD_ONLY = 1
    private const val SYNCED = 2

    fun encode(key: String, screen: TimelineScreen): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC)
            out.writeInt(VERSION)
            out.writeUTF(key)
            writeItems(out, screen.items)
            writeItems(out, screen.onThisDay)
            writeStrings(out, screen.hiddenCloudLinkIds)
            writeStrings(out, screen.albumHideCloudIds)
        }
        return bytes.toByteArray()
    }

    /** The screen in [bytes], or null when it is of another format or [key], or damaged. */
    fun decode(bytes: ByteArray, key: String): TimelineScreen? = try {
        val input = DataInputStream(ByteArrayInputStream(bytes))
        if (input.readInt() != MAGIC || input.readInt() != VERSION || input.readUTF() != key) {
            null
        } else {
            TimelineScreen(readItems(input), readItems(input), readStrings(input), readStrings(input))
        }
    } catch (e: IOException) {
        null
    } catch (e: IllegalArgumentException) {
        null
    }

    private fun writeItems(out: DataOutputStream, items: List<GalleryItem>) {
        out.writeInt(items.size)
        for (item in items) {
            when (item) {
                is GalleryItem.LocalOnly -> {
                    out.writeByte(LOCAL_ONLY)
                    writeLocal(out, item.local)
                }
                is GalleryItem.CloudOnly -> {
                    out.writeByte(CLOUD_ONLY)
                    writeCloud(out, item.cloud)
                }
                is GalleryItem.Synced -> {
                    out.writeByte(SYNCED)
                    writeCloud(out, item.cloud)
                    writeLocal(out, item.local)
                }
            }
        }
    }

    private fun readItems(input: DataInputStream): List<GalleryItem> {
        val count = input.readInt()
        if (count < 0 || count > MAX_ITEMS) throw IOException("bad count")
        return List(count) {
            when (input.readUnsignedByte()) {
                LOCAL_ONLY -> GalleryItem.LocalOnly(readLocal(input))
                CLOUD_ONLY -> GalleryItem.CloudOnly(readCloud(input))
                SYNCED -> GalleryItem.Synced(readCloud(input), readLocal(input))
                else -> throw IOException("bad kind")
            }
        }
    }

    private fun writeLocal(out: DataOutputStream, item: LocalMediaItem) {
        out.writeUTF(item.uri)
        out.writeLong(item.dateTaken)
        out.writeUTF(item.displayName)
        out.writeUTF(item.mimeType)
        out.writeLong(item.sizeBytes)
        writeOptional(out, item.bucketName)
        out.writeInt(item.width)
        out.writeInt(item.height)
        out.writeLong(item.duration)
        out.writeLong(item.dateModified)
        writeInts(out, item.tags)
        writeInts(out, item.userTags)
        out.writeBoolean(item.dateTakenIsExplicit)
        writeOptionalLong(out, item.dateExpiresSec)
    }

    private fun readLocal(input: DataInputStream) = LocalMediaItem(
        uri = input.readUTF(),
        dateTaken = input.readLong(),
        displayName = input.readUTF(),
        mimeType = input.readUTF(),
        sizeBytes = input.readLong(),
        bucketName = readOptional(input),
        width = input.readInt(),
        height = input.readInt(),
        duration = input.readLong(),
        dateModified = input.readLong(),
        tags = readInts(input),
        userTags = readInts(input),
        dateTakenIsExplicit = input.readBoolean(),
        dateExpiresSec = readOptionalLong(input),
    )

    private fun writeCloud(out: DataOutputStream, photo: CloudPhoto) {
        out.writeUTF(photo.linkId)
        out.writeUTF(photo.shareId)
        out.writeUTF(photo.volumeId)
        out.writeLong(photo.captureTime)
        out.writeUTF(photo.displayName)
        out.writeUTF(photo.mimeType)
        out.writeLong(photo.sizeBytes)
        writeOptional(out, photo.thumbnailUrl)
        out.writeUTF(photo.revisionId)
        writeOptional(out, photo.contentHash)
        writeInts(out, photo.tags)
        writeOptionalLong(out, photo.durationMs)
    }

    private fun readCloud(input: DataInputStream) = CloudPhoto(
        linkId = input.readUTF(),
        shareId = input.readUTF(),
        volumeId = input.readUTF(),
        captureTime = input.readLong(),
        displayName = input.readUTF(),
        mimeType = input.readUTF(),
        sizeBytes = input.readLong(),
        thumbnailUrl = readOptional(input),
        revisionId = input.readUTF(),
        contentHash = readOptional(input),
        tags = readInts(input),
        durationMs = readOptionalLong(input),
    )

    private fun writeOptional(out: DataOutputStream, value: String?) {
        out.writeBoolean(value != null)
        if (value != null) out.writeUTF(value)
    }

    private fun readOptional(input: DataInputStream): String? = if (input.readBoolean()) input.readUTF() else null

    private fun writeOptionalLong(out: DataOutputStream, value: Long?) {
        out.writeBoolean(value != null)
        if (value != null) out.writeLong(value)
    }

    private fun readOptionalLong(input: DataInputStream): Long? = if (input.readBoolean()) input.readLong() else null

    private fun writeInts(out: DataOutputStream, values: Set<Int>) {
        val kept = values.take(MAX_SET)
        out.writeByte(kept.size)
        for (v in kept) out.writeInt(v)
    }

    private fun readInts(input: DataInputStream): Set<Int> {
        val n = input.readUnsignedByte()
        if (n > MAX_SET) throw IOException("bad set")
        return if (n == 0) emptySet() else HashSet<Int>(n * 2).apply { repeat(n) { add(input.readInt()) } }
    }

    private fun writeStrings(out: DataOutputStream, values: Set<String>) {
        out.writeInt(values.size)
        for (v in values) out.writeUTF(v)
    }

    private fun readStrings(input: DataInputStream): Set<String> {
        val n = input.readInt()
        if (n < 0 || n > MAX_ITEMS) throw IOException("bad strings")
        return HashSet<String>(n * 2).apply { repeat(n) { add(input.readUTF()) } }
    }
}
