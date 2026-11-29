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
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A blob cached under the extension an older version gave its type is found again, not downloaded twice. */
class CachedBlobFileTest {

    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("fullres").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    @Test
    fun `the old extensions are the subtype, with the few names the cache always mapped`() {
        assertEquals("x-adobe-dng", legacyCacheExtension("image/x-adobe-dng"))
        assertEquals("3gpp", legacyCacheExtension("video/3gpp"))
        assertEquals("mp2t", legacyCacheExtension("video/mp2t"))
        assertEquals("mov", legacyCacheExtension("video/quicktime"))
        assertEquals("mpg", legacyCacheExtension("video/mpeg"))
        assertEquals("mp3", legacyCacheExtension("audio/mpeg"))
    }

    @Test
    fun `a blob cached under the old extension is taken over with its bytes`() {
        File(dir, "link1.x-adobe-dng").writeBytes(byteArrayOf(1, 2, 3))

        val file = cachedBlobFile(dir, "link1", "image/x-adobe-dng")

        assertEquals("link1.dng", file.name)
        assertArrayEquals(byteArrayOf(1, 2, 3), file.readBytes())
        assertFalse(File(dir, "link1.x-adobe-dng").exists())
    }

    @Test
    fun `a blob already under the new extension wins over an old copy`() {
        File(dir, "link2.ts").writeBytes(byteArrayOf(9))
        File(dir, "link2.mp2t").writeBytes(byteArrayOf(1))

        val file = cachedBlobFile(dir, "link2", "video/mp2t")

        assertArrayEquals(byteArrayOf(9), file.readBytes())
        assertTrue(File(dir, "link2.mp2t").exists())
    }

    @Test
    fun `a type whose extension never changed names the same file`() {
        File(dir, "link3.jpg").writeBytes(byteArrayOf(5))

        val file = cachedBlobFile(dir, "link3", "image/jpeg")

        assertEquals(File(dir, "link3.jpg"), file)
        assertArrayEquals(byteArrayOf(5), file.readBytes())
    }

    @Test
    fun `nothing cached gives the new name without creating a file`() {
        val file = cachedBlobFile(dir, "link4", "video/3gpp")

        assertEquals("link4.3gp", file.name)
        assertFalse(file.exists())
    }
}
