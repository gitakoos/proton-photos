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

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.CancellationException
import java.util.zip.CRC32
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

private const val MAX32 = 0xFFFFFFFFL
private const val MAX16 = 0xFFFF
private const val UTF8_NAMES = 0x0800
private const val ENCRYPTED = 0x0001
private const val STORED = 0
private const val AES_METHOD = 99
private const val AES_SALT = 16
private const val AES_VERIFIER = 2
private const val AES_AUTH = 10
private const val AES_OVERHEAD = AES_SALT + AES_VERIFIER + AES_AUTH
private const val ZIP64_EXTRA = 20
private const val AES_EXTRA = 11
private const val BUFFER = 64 * 1024

/** MS-DOS time and date fields of [millis] in local time, clamped to the years they can hold. */
internal fun dosDateTime(millis: Long, zone: TimeZone = TimeZone.getDefault()): Pair<Int, Int> {
    val cal = Calendar.getInstance(zone).apply { timeInMillis = millis }
    val year = cal.get(Calendar.YEAR)
    if (year < 1980) return 0 to ((1 shl 5) or 1)
    if (year > 2107) return ((23 shl 11) or (59 shl 5) or 29) to ((127 shl 9) or (12 shl 5) or 31)
    val time = (cal.get(Calendar.HOUR_OF_DAY) shl 11) or (cal.get(Calendar.MINUTE) shl 5) or (cal.get(Calendar.SECOND) / 2)
    val date = ((year - 1980) shl 9) or ((cal.get(Calendar.MONTH) + 1) shl 5) or cal.get(Calendar.DAY_OF_MONTH)
    return time to date
}

/** PBKDF2 with HMAC-SHA1 over the UTF-8 bytes of the password, the derivation WinZip AES uses. */
internal fun pbkdf2HmacSha1(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
    val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(password, "HmacSHA1")) }
    val out = ByteArray(length)
    var block = 1
    var at = 0
    while (at < length) {
        mac.update(salt)
        mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
        var u = mac.doFinal()
        val t = u.copyOf()
        repeat(iterations - 1) {
            u = mac.doFinal(u)
            for (i in t.indices) t[i] = (t[i].toInt() xor u[i].toInt()).toByte()
        }
        val n = minOf(t.size, length - at)
        System.arraycopy(t, 0, out, at, n)
        at += n
        block++
    }
    return out
}

/** One entry's WinZip AE-2 encryption: the salt and verifier that lead it, AES-256 in counter mode, the trailing MAC. */
private class AesEntry(password: String, random: SecureRandom) {
    val head: ByteArray
    private val ecb: Cipher
    private val mac: Mac
    private var counter = 0L
    private var keystream = ByteArray(0)
    private var used = 0

    init {
        val salt = ByteArray(AES_SALT).also(random::nextBytes)
        val keys = pbkdf2HmacSha1(password.toByteArray(Charsets.UTF_8), salt, 1000, 32 + 32 + AES_VERIFIER)
        // ECB only builds the keystream: WinZip's little-endian counter cannot be fed to AES/CTR.
        @Suppress("GetInstance")
        val aes = Cipher.getInstance("AES/ECB/NoPadding")
        ecb = aes.apply {
            init(Cipher.ENCRYPT_MODE, SecretKeySpec(keys, 0, 32, "AES"))
        }
        mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(keys, 32, 32, "HmacSHA1")) }
        head = salt + keys.copyOfRange(64, 64 + AES_VERIFIER)
    }

    /** Encrypts the first [length] bytes of [data] in place. */
    fun encrypt(data: ByteArray, length: Int) {
        var i = 0
        while (i < length) {
            if (used >= keystream.size) refill(length - i)
            val n = minOf(keystream.size - used, length - i)
            for (j in 0 until n) data[i + j] = (data[i + j].toInt() xor keystream[used + j].toInt()).toByte()
            i += n
            used += n
        }
        mac.update(data, 0, length)
    }

    fun tail(): ByteArray = mac.doFinal().copyOf(AES_AUTH)

    // WinZip's counter is little-endian and starts at 1.
    private fun refill(wanted: Int) {
        val blocks = (minOf(wanted, BUFFER) + 15) / 16
        val counters = ByteBuffer.allocate(blocks * 16).order(ByteOrder.LITTLE_ENDIAN)
        for (b in 0 until blocks) {
            counter++
            counters.putLong(b * 16, counter)
        }
        keystream = ecb.update(counters.array())
        used = 0
    }
}

/** A stored, UTF-8 named ZIP streamed into [out] with no seek back, ZIP64 where needed, with a password WinZip AE-2. */
class ZipStreamWriter(
    private val out: OutputStream,
    password: String?,
    private val zip64Limit: Long = MAX32,
    private val random: SecureRandom = SecureRandom(),
) {
    private class Entry(
        val name: ByteArray,
        val time: Int,
        val date: Int,
        val offset: Long,
        val crc: Long,
        val size: Long,
        val stored: Long,
        val zip64Local: Boolean,
    )

    private val password = password?.takeIf { it.isNotEmpty() }
    private val entries = ArrayList<Entry>()
    private var at = 0L
    private var finished = false

    /** True once a write to the output failed, after which the ZIP cannot be finished. */
    var broken = false
        private set

    val count: Int get() = entries.size

    /** Adds entry [name] from two reads of [open]; a source that fails mid-write is padded and left out of the directory. */
    fun add(name: String, modifiedMs: Long, open: () -> InputStream, checkCancelled: () -> Unit = {}) {
        check(!finished && !broken) { "zip closed" }
        val nameBytes = name.toByteArray(Charsets.UTF_8)
        require(nameBytes.size <= MAX16) { "name too long" }
        val (size, crc) = measure(open, checkCancelled)
        val aes = password?.let { AesEntry(it, random) }
        val stored = if (aes != null) size + AES_OVERHEAD else size
        val zip64 = size >= zip64Limit || stored >= zip64Limit
        val (time, date) = dosDateTime(modifiedMs)
        val start = at
        val head = localHeader(nameBytes, time, date, if (aes != null) 0L else crc, size, stored, zip64, aes != null)
        put(head, 0, head.size)
        var written = 0L
        try {
            aes?.let { put(it.head, 0, it.head.size) }
            val check = if (aes == null) CRC32() else null
            open().use { input ->
                val buffer = ByteArray(BUFFER)
                while (true) {
                    checkCancelled()
                    val n = input.read(buffer)
                    if (n < 0) break
                    if (written + n > size) throw IOException("entry grew while it was written")
                    check?.update(buffer, 0, n)
                    aes?.encrypt(buffer, n)
                    put(buffer, 0, n)
                    written += n
                }
            }
            if (written != size) throw IOException("entry shrank while it was written")
            if (check != null && check.value != crc) throw IOException("entry changed while it was written")
            aes?.tail()?.let { put(it, 0, it.size) }
        } catch (e: Exception) {
            if (!broken && e !is CancellationException) fill(start + head.size + stored - at)
            throw e
        }
        entries += Entry(nameBytes, time, date, start, if (aes != null) 0L else crc, size, stored, zip64)
    }

    /** Writes the central directory and the end records; the caller closes the stream. */
    fun finish() {
        if (finished) return
        val cdStart = at
        for (entry in entries) centralHeader(entry).let { put(it, 0, it.size) }
        val cdSize = at - cdStart
        val count = entries.size.toLong()
        if (count >= MAX16 || cdStart >= zip64Limit || cdSize >= zip64Limit) {
            val record = le(56)
                .putInt(0x06064b50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
                .putLong(count).putLong(count).putLong(cdSize).putLong(cdStart)
            val locator = le(20).putInt(0x07064b50).putInt(0).putLong(at).putInt(1)
            put(record.array(), 0, 56)
            put(locator.array(), 0, 20)
        }
        val end = le(22)
            .putInt(0x06054b50).putShort(0).putShort(0)
            .putShort(minOf(count, MAX16.toLong()).toInt().toShort())
            .putShort(minOf(count, MAX16.toLong()).toInt().toShort())
            .putInt((if (cdSize >= zip64Limit) MAX32 else cdSize).toInt())
            .putInt((if (cdStart >= zip64Limit) MAX32 else cdStart).toInt())
            .putShort(0)
        put(end.array(), 0, 22)
        out.flush()
        finished = true
    }

    private fun measure(open: () -> InputStream, checkCancelled: () -> Unit): Pair<Long, Long> {
        val crc = if (password == null) CRC32() else null
        var size = 0L
        open().use { input ->
            val buffer = ByteArray(BUFFER)
            while (true) {
                checkCancelled()
                val n = input.read(buffer)
                if (n < 0) break
                crc?.update(buffer, 0, n)
                size += n
            }
        }
        return size to (crc?.value ?: 0L)
    }

    private fun fill(count: Long) {
        val zeros = ByteArray(BUFFER)
        var left = count
        while (left > 0) {
            val n = minOf(left, zeros.size.toLong()).toInt()
            put(zeros, 0, n)
            left -= n
        }
    }

    private fun put(bytes: ByteArray, offset: Int, length: Int) {
        try {
            out.write(bytes, offset, length)
        } catch (e: IOException) {
            broken = true
            throw e
        }
        at += length
    }

    private fun localHeader(
        name: ByteArray, time: Int, date: Int, crc: Long, size: Long, stored: Long, zip64: Boolean, aes: Boolean,
    ): ByteArray {
        val extra = (if (zip64) ZIP64_EXTRA else 0) + (if (aes) AES_EXTRA else 0)
        val head = le(30 + name.size + extra)
            .putInt(0x04034b50)
            .putShort((if (aes) 51 else if (zip64) 45 else 20).toShort())
            .putShort((UTF8_NAMES or (if (aes) ENCRYPTED else 0)).toShort())
            .putShort((if (aes) AES_METHOD else STORED).toShort())
            .putShort(time.toShort())
            .putShort(date.toShort())
            .putInt(crc.toInt())
            .putInt((if (zip64) MAX32 else stored).toInt())
            .putInt((if (zip64) MAX32 else size).toInt())
            .putShort(name.size.toShort())
            .putShort(extra.toShort())
            .put(name)
        if (zip64) head.putShort(0x0001).putShort(16).putLong(size).putLong(stored)
        if (aes) putAesExtra(head)
        return head.array()
    }

    private fun centralHeader(entry: Entry): ByteArray {
        val wide = booleanArrayOf(
            entry.zip64Local || entry.size >= zip64Limit,
            entry.zip64Local || entry.stored >= zip64Limit,
            entry.offset >= zip64Limit,
        )
        val zip64Length = wide.count { it } * 8
        val aes = password != null
        val extra = (if (zip64Length > 0) 4 + zip64Length else 0) + (if (aes) AES_EXTRA else 0)
        val head = le(46 + entry.name.size + extra)
            .putInt(0x02014b50)
            .putShort(63)
            .putShort((if (aes) 51 else if (zip64Length > 0) 45 else 20).toShort())
            .putShort((UTF8_NAMES or (if (aes) ENCRYPTED else 0)).toShort())
            .putShort((if (aes) AES_METHOD else STORED).toShort())
            .putShort(entry.time.toShort())
            .putShort(entry.date.toShort())
            .putInt(entry.crc.toInt())
            .putInt((if (wide[1]) MAX32 else entry.stored).toInt())
            .putInt((if (wide[0]) MAX32 else entry.size).toInt())
            .putShort(entry.name.size.toShort())
            .putShort(extra.toShort())
            .putShort(0).putShort(0).putShort(0).putInt(0)
            .putInt((if (wide[2]) MAX32 else entry.offset).toInt())
            .put(entry.name)
        if (zip64Length > 0) {
            head.putShort(0x0001).putShort(zip64Length.toShort())
            if (wide[0]) head.putLong(entry.size)
            if (wide[1]) head.putLong(entry.stored)
            if (wide[2]) head.putLong(entry.offset)
        }
        if (aes) putAesExtra(head)
        return head.array()
    }

    /** The 0x9901 field: AE-2, vendor "AE", AES-256, the entry's real method stored. */
    private fun putAesExtra(head: ByteBuffer) {
        head.putShort(0x9901.toShort()).putShort(7).putShort(2)
            .put('A'.code.toByte()).put('E'.code.toByte()).put(3).putShort(STORED.toShort())
    }

    private fun le(size: Int): ByteBuffer = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
}
