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

package eu.akoos.photos.domain.entity

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/** What a public link lets its visitors do. Drive stores it as the link's permission bitmap. */
enum class LinkRole(val permissions: Long) {
    VIEWER(4L),
    EDITOR(6L);

    companion object {
        /** Anything but the editor bitmap reads as a viewer link, the narrower of the two. */
        fun fromPermissions(permissions: Long?): LinkRole = if (permissions == EDITOR.permissions) EDITOR else VIEWER
    }
}

/**
 * A photo's public link as the share sheet shows it. [url] is openable as is: it carries the
 * generated half of the link password in its fragment, never a custom password.
 */
data class PhotoPublicLink(
    val url: String,
    val hasCustomPassword: Boolean,
    /** When the link stops working, in epoch milliseconds; null when it never does. */
    val expiresAt: Long?,
    val role: LinkRole,
    /** False for a legacy link: any change to it gives it a new URL. */
    val canUpdate: Boolean = true,
)

/**
 * Drive's public-link password scheme, shared with the web client and the Drive SDK. The stored
 * password is the generated part (carried in the URL fragment) followed by the custom password,
 * if any. Flags: 0 legacy, 1 legacy custom (the whole password is typed), 2 generated,
 * 3 generated plus custom.
 */
object PublicLinkRules {
    const val GENERATED_PASSWORD_LENGTH = 12
    const val MAX_CUSTOM_PASSWORD_LENGTH = 50
    const val MAX_EXPIRY_DAYS = 90L

    const val FLAG_CUSTOM = 1L
    const val FLAG_GENERATED = 2L

    fun hasCustomPassword(flags: Long): Boolean = (flags and FLAG_CUSTOM) != 0L

    /** The part of [password] that rides in the URL fragment, or null for a bare URL. */
    fun fragmentOf(flags: Long, password: String): String? = when {
        (flags and FLAG_GENERATED) == 0L -> null
        hasCustomPassword(flags) -> password.take(GENERATED_PASSWORD_LENGTH)
        else -> password
    }

    /**
     * The generated part of a stored password worth keeping, or null when the link is a legacy one
     * and a change has to give it a new URL. Same test as the Drive SDK: exactly 12 characters.
     */
    fun generatedPartOf(flags: Long, password: String): String? {
        if ((flags and FLAG_GENERATED) == 0L) return null
        val part = if (hasCustomPassword(flags)) password.take(GENERATED_PASSWORD_LENGTH) else password
        return part.takeIf { it.length == GENERATED_PASSWORD_LENGTH }
    }

    /** The custom password a link already carries, or null. */
    fun customPartOf(flags: Long, password: String): String? = when {
        !hasCustomPassword(flags) -> null
        (flags and FLAG_GENERATED) != 0L -> password.drop(GENERATED_PASSWORD_LENGTH).ifEmpty { null }
        else -> password.ifEmpty { null }
    }

    /** The flags for a link whose stored password is a generated part plus [custom]. */
    fun flagsFor(custom: String?): Long = if (custom.isNullOrEmpty()) FLAG_GENERATED else FLAG_GENERATED or FLAG_CUSTOM

    fun isCustomPasswordAllowed(password: String): Boolean =
        password.isNotEmpty() && password.length <= MAX_CUSTOM_PASSWORD_LENGTH

    /** The first and the last day a link may be set to expire on: tomorrow, and 90 days ahead. */
    fun expiryRange(today: LocalDate): ClosedRange<LocalDate> = today.plusDays(1)..today.plusDays(MAX_EXPIRY_DAYS)

    /** A picked day, read as ending when that day does in [zone]: the link still works all through it. */
    fun expiryOf(day: LocalDate, zone: ZoneId): Long =
        day.atTime(LocalTime.MAX).atZone(zone).toInstant().toEpochMilli()

    /** The server's `ExpirationTime`, in whole epoch seconds. */
    fun toServerSeconds(expiresAt: Long?): Long? = expiresAt?.let { it / 1000L }

    fun fromServerSeconds(seconds: Long?): Long? = seconds?.takeIf { it > 0L }?.times(1000L)

    /** The day an expiry falls on in [zone], for the picker to start on. */
    fun dayOf(expiresAt: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(expiresAt).atZone(zone).toLocalDate()
}
