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

package eu.akoos.photos.data.details

import eu.akoos.photos.util.MediaTypes
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.text.NumberFormat
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

// What Drive proves about one photo, for the details sheet: who made its key, its name and its content
// and whether each signature held, its sizes, times and digest, and the same facts as a JSON file, whole
// or without names and addresses, in the shape the desktop app writes.

/** A signer as checked: the verified address (null for an anonymous one), or the address claimed when the check failed. */
sealed interface AuthorCheck {
    data class Verified(val address: String?) : AuthorCheck
    /** [reason] is the check's own message, which can name the address; it goes only into the full JSON. */
    data class Failed(val claimed: String?, val reason: String?) : AuthorCheck
}

/** The address a signer gave: the verified one, or the one claimed when the check failed; null for an anonymous one. */
internal fun AuthorCheck.shownAddress(): String? = when (this) {
    is AuthorCheck.Verified -> address
    is AuthorCheck.Failed -> claimed
}

data class DriveRevisionFacts(
    val uid: String? = null,
    val creationTimeMs: Long? = null,
    /** Null when the revision's signer was not read. */
    val contentAuthor: AuthorCheck? = null,
    /** The bytes Drive stores, encrypted. */
    val storageSize: Long? = null,
    /** The size before encryption, as the uploader claims it. */
    val claimedSize: Long? = null,
    val claimedModificationTimeMs: Long? = null,
    /** Lowercase hex. */
    val sha1: String? = null,
    val sha1Verified: Boolean = false,
    /** Brought in by Easy Switch on the account's behalf; null when Drive's answer did not say. */
    val isImported: Boolean? = null,
)

/** One Drive photo's facts. The signers are null when they were not read, so nothing is claimed either way. */
data class DriveNodeFacts(
    val uid: String,
    val parentUid: String? = null,
    val name: String? = null,
    val keyAuthor: AuthorCheck? = null,
    val nameAuthor: AuthorCheck? = null,
    val directRole: String? = null,
    val type: String? = null,
    val mediaType: String? = null,
    val isShared: Boolean? = null,
    val isSharedByUrl: Boolean? = null,
    val creationTimeMs: Long? = null,
    val modificationTimeMs: Long? = null,
    val totalStorageSize: Long? = null,
    val activeRevision: DriveRevisionFacts? = null,
)

internal enum class SignaturePart { KEY, NAME, CONTENT }

internal sealed interface SignatureState {
    data class Verified(val by: String?) : SignatureState
    data class Unverified(val failed: List<SignaturePart>) : SignatureState
}

/**
 * Verified only when every signature the photo carries held: its key, its name and its content. A photo
 * with no content signer read is not verified. Null when the key and name signers were not read at all.
 */
internal fun signatureState(facts: DriveNodeFacts): SignatureState? {
    val key = facts.keyAuthor ?: return null
    val name = facts.nameAuthor ?: return null
    val content = facts.activeRevision?.contentAuthor
    val failed = buildList {
        if (key !is AuthorCheck.Verified) add(SignaturePart.KEY)
        if (name !is AuthorCheck.Verified) add(SignaturePart.NAME)
        if (content !is AuthorCheck.Verified) add(SignaturePart.CONTENT)
    }
    if (failed.isNotEmpty()) return SignatureState.Unverified(failed)
    return SignatureState.Verified((content as AuthorCheck.Verified).address)
}

/** A byte count in full, grouped as the [locale] groups digits: "2,048,576 B". */
internal fun exactBytes(n: Long, locale: Locale): String = "${NumberFormat.getIntegerInstance(locale).format(n)} B"

private val UNSAFE_FILE_NAME_CHARS = Regex("[<>:\"/\\\\|?*\\u0000-\\u001f]")

/** The name the save dialog offers: the photo's own, or only its kind for the copy without names. */
internal fun detailsFileName(name: String?, sensitive: Boolean): String {
    val base = if (sensitive) name.orEmpty().replace(UNSAFE_FILE_NAME_CHARS, "_").trim().ifEmpty { "item" } else "file"
    return "$base-details.json"
}

private val ISO_MILLIS: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'").withZone(ZoneOffset.UTC)

/** A moment written the way JavaScript's `toISOString` writes it, always with three millisecond digits. */
internal fun isoTime(ms: Long): String = ISO_MILLIS.format(Instant.ofEpochMilli(ms))

private fun authorJson(author: AuthorCheck, sensitive: Boolean): JsonObject = jsonOf(
    "ok" to JsonPrimitive(author is AuthorCheck.Verified),
    when {
        !sensitive -> null
        author is AuthorCheck.Verified -> "value" to (author.address?.let(::JsonPrimitive) ?: JsonNull)
        else -> (author as AuthorCheck.Failed).let { failed ->
            "error" to jsonOf(
                failed.claimed?.let { "claimedAuthor" to JsonPrimitive(it) },
                failed.reason?.let { "error" to JsonPrimitive(it) },
            )
        }
    },
)

/** The keys given, in order, without the ones left null, so the JSON lists only what Drive gave. */
private fun jsonOf(vararg entries: Pair<String, JsonElement>?): JsonObject =
    JsonObject(entries.filterNotNull().toMap(LinkedHashMap()))

private fun Long?.json(): JsonPrimitive? = this?.let(::JsonPrimitive)
private fun Boolean?.json(): JsonPrimitive? = this?.let(::JsonPrimitive)
private fun String?.json(): JsonPrimitive? = this?.let(::JsonPrimitive)

/**
 * The photo as a JSON object, by a list of its fields, in the order the desktop writes them. Without
 * [sensitive], the name, every address, every author and the digest are left out; the signature results,
 * uid, type, sizes and times stay.
 */
internal fun detailsJson(facts: DriveNodeFacts, sensitive: Boolean): JsonObject {
    val revision = facts.activeRevision
    return jsonOf(
        "uid" to JsonPrimitive(facts.uid),
        facts.parentUid.json()?.let { "parentUid" to it },
        if (sensitive) facts.name.json()?.let { "name" to it } else null,
        facts.keyAuthor?.let { "keyAuthor" to authorJson(it, sensitive) },
        facts.nameAuthor?.let { "nameAuthor" to authorJson(it, sensitive) },
        facts.directRole.json()?.let { "directRole" to it },
        facts.type.json()?.let { "type" to it },
        facts.mediaType.json()?.let { "mediaType" to it },
        facts.isShared.json()?.let { "isShared" to it },
        facts.isSharedByUrl.json()?.let { "isSharedByUrl" to it },
        facts.creationTimeMs?.let { "creationTime" to JsonPrimitive(isoTime(it)) },
        facts.modificationTimeMs?.let { "modificationTime" to JsonPrimitive(isoTime(it)) },
        facts.totalStorageSize.json()?.let { "totalStorageSize" to it },
        revision?.let { rev ->
            "activeRevision" to jsonOf(
                rev.uid.json()?.let { "uid" to it },
                rev.creationTimeMs?.let { "creationTime" to JsonPrimitive(isoTime(it)) },
                rev.contentAuthor?.let { "contentAuthor" to authorJson(it, sensitive) },
                rev.storageSize.json()?.let { "storageSize" to it },
                rev.claimedSize.json()?.let { "claimedSize" to it },
                rev.claimedModificationTimeMs?.let { "claimedModificationTime" to JsonPrimitive(isoTime(it)) },
                if (sensitive && rev.sha1 != null) {
                    "claimedDigests" to jsonOf("sha1" to JsonPrimitive(rev.sha1), "sha1Verified" to JsonPrimitive(rev.sha1Verified))
                } else null,
                rev.isImported.json()?.let { "isImported" to it },
            )
        },
    )
}

@OptIn(ExperimentalSerializationApi::class)
private val DETAILS_JSON = Json { prettyPrint = true; prettyPrintIndent = "  " }

/** [detailsJson] as the text of the saved file: two-space indent and a closing newline, as the desktop writes it. */
internal fun detailsJsonText(facts: DriveNodeFacts, sensitive: Boolean): String =
    DETAILS_JSON.encodeToString(JsonObject.serializer(), detailsJson(facts, sensitive)) + "\n"

/**
 * The media type a file is shown with: the stored one when it names a kind, else Drive's, else the one its
 * extension stands for, so a file stored as plain bytes still says what it is. Null when nothing names it.
 */
internal fun mediaTypeShown(stored: String?, drive: String?, name: String): String? =
    stored.namingAKind() ?: drive.namingAKind() ?: MediaTypes.forPath(name)

private fun String?.namingAKind(): String? = this?.takeIf { it.isNotBlank() && it != MediaTypes.GENERIC_BINARY }
