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

package eu.akoos.photos.data.api.dto

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Test

/** The public-link update as it goes on the wire, with the API client's `encodeDefaults = false`. */
class UpdateShareUrlRequestTest {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = false }

    private fun request(expirationTime: Long?) = UpdateShareUrlRequest(
        flags = 2L,
        permissions = 4L,
        expirationTime = expirationTime,
        maxAccesses = 0L,
        sharePassphraseKeyPacket = "kp",
        encryptedUrlPassword = "pw",
        urlPasswordSalt = "us",
        sharePasswordSalt = "ss",
        srpVerifier = "v",
        srpModulusId = "m",
    )

    @Test
    fun clearing_the_expiry_sends_an_explicit_null() {
        val body = Json.parseToJsonElement(json.encodeToString(request(null))).jsonObject
        assertEquals(JsonNull, body["ExpirationTime"])
    }

    @Test
    fun a_set_expiry_is_sent_in_seconds_with_the_role_and_access_limit() {
        val body = Json.parseToJsonElement(json.encodeToString(request(1796511599L))).jsonObject
        assertEquals(1796511599L, body.getValue("ExpirationTime").jsonPrimitive.long)
        assertEquals(4L, body.getValue("Permissions").jsonPrimitive.long)
        assertEquals(0L, body.getValue("MaxAccesses").jsonPrimitive.long)
        assertEquals(2L, body.getValue("Flags").jsonPrimitive.long)
    }
}
