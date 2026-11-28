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

package eu.akoos.photos.presentation.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SearchQueryTest {

    @Test
    fun `straight, curly and angle marks are quotes, an apostrophe is not`() {
        for (q in listOf("\"a", "“a", "a”", "„a", "«a", "a»")) assertTrue(q, SearchQuery.hasQuote(q))
        assertFalse(SearchQuery.hasQuote("l'annee ’s beach, sunset"))
    }

    @Test
    fun `without quotes the terms split on commas then spaces as before`() {
        val q = "Beach  June, , Sunset "
        val before = SearchFilter.fold(q.trim()).split(',')
            .map { part -> part.split(' ').filter { it.isNotBlank() } }
            .filter { it.isNotEmpty() }
        assertEquals(before, SearchQuery.alternatives(q))
        assertEquals(listOf(listOf("beach", "june"), listOf("sunset")), before)
    }

    @Test
    fun `a quoted span is one folded term, commas and spaces kept`() {
        assertEquals(
            listOf(listOf("new york, ny", "june"), listOf("cafe")),
            SearchQuery.alternatives("“New York, NY” june, Café"),
        )
        assertEquals(listOf(listOf("beach", "summer party")), SearchQuery.alternatives("beach \"Summer party"))
        assertTrue(SearchQuery.alternatives("\"\" , « »").isEmpty())
    }

    @Test
    fun `pills read only the words after a closed quote`() {
        assertEquals("beach june", SearchQuery.pillText("beach june"))
        assertEquals(" 2023", SearchQuery.pillText("\"beach june\" 2023"))
        assertEquals("", SearchQuery.pillText("\"beach june 2023"))
        assertEquals(" 2023", SearchQuery.pillText("\"beach\"june 2023"))
    }

    @Test
    fun `stripping removes only the quote marks`() {
        assertEquals("Anna's trip", SearchQuery.stripped("“Anna's trip”"))
    }
    @Test
    fun `a quoted span is marked quoted and a bare word is not`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("smoked tofu", quoted = true), SearchQuery.Term("june", quoted = false))),
            SearchQuery.terms("\"Smoked Tofu\" june"),
        )
    }

    @Test
    fun `an unclosed quote marks the rest of the query quoted`() {
        assertEquals(listOf(listOf(SearchQuery.Term("tofu", quoted = true))), SearchQuery.terms("„tofu"))
    }

    @Test
    fun `the quoted terms of a query are folded and exclude its bare words`() {
        assertEquals(setOf("cafe", "smoked tofu"), SearchQuery.quotedTerms("\"Café\" beach, «Smoked Tofu»"))
        assertTrue(SearchQuery.quotedTerms("beach june").isEmpty())
    }

    @Test
    fun `name prefix in any case makes the rest of the word a file name term`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("img_2024", quoted = false, nameOnly = true))),
            SearchQuery.terms("NAME:IMG_2024"),
        )
        assertEquals(
            listOf(listOf(SearchQuery.Term("pfptest", quoted = false, nameOnly = true))),
            SearchQuery.terms("Name:pfptest"),
        )
    }

    @Test
    fun `name prefix before a quoted phrase makes the phrase one file name term`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("two words", quoted = true, nameOnly = true))),
            SearchQuery.terms("name:\"Two Words\""),
        )
    }

    @Test
    fun `name prefix inside quotes is plain quoted text`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("name:x", quoted = true, nameOnly = false))),
            SearchQuery.terms("\"name:x\""),
        )
    }

    @Test
    fun `name prefix inside a word is plain text`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("rename:x", quoted = false, nameOnly = false))),
            SearchQuery.terms("rename:x"),
        )
    }

    @Test
    fun `a bare name prefix is no term`() {
        assertTrue(SearchQuery.terms("name:").isEmpty())
        assertEquals(
            listOf(listOf(SearchQuery.Term("beach", quoted = false, nameOnly = false))),
            SearchQuery.terms("beach name:"),
        )
    }

    @Test
    fun `a name term joins the plain words beside it`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("beach", quoted = false), SearchQuery.Term("img", quoted = false, nameOnly = true))),
            SearchQuery.terms("beach name:IMG"),
        )
    }

    @Test
    fun `a comma separates a name term into its own alternative`() {
        assertEquals(
            listOf(listOf(SearchQuery.Term("beach", quoted = false)), listOf(SearchQuery.Term("img", quoted = false, nameOnly = true))),
            SearchQuery.terms("beach,name:IMG"),
        )
    }

    @Test
    fun `a quoted name term is not looked for in the text on a photo`() {
        assertEquals(setOf("cafe"), SearchQuery.quotedTerms("\"Café\" name:\"Smoked Tofu\""))
    }

    @Test
    fun `a name term or a quote asks for exact text, plain words do not`() {
        assertTrue(SearchQuery.isExact("beach name:IMG"))
        assertTrue(SearchQuery.isExact("beach name:"))
        assertTrue(SearchQuery.isExact("\"beach\""))
        assertFalse(SearchQuery.isExact("beach rename:x"))
        assertFalse(SearchQuery.isExact("beach june"))
    }

    @Test
    fun `pills read nothing when the last word is a name term`() {
        assertEquals("", SearchQuery.pillText("name:2024"))
        assertEquals("", SearchQuery.pillText("beach name:screenshot"))
        assertEquals("", SearchQuery.pillText("beach name:\"june 2024\""))
        assertEquals("", SearchQuery.pillText("beach name:"))
    }

    @Test
    fun `pills read the words after a name term`() {
        assertEquals(" 2024", SearchQuery.pillText("name:foo 2024"))
        assertEquals(" june", SearchQuery.pillText("NAME:\"a b\" june"))
    }

    @Test
    fun `the name rows read the query without its name terms`() {
        assertEquals("anna", SearchQuery.withoutNameTerms("name:IMG anna"))
        assertEquals("beach anna", SearchQuery.withoutNameTerms("beach name:\"two words\" anna"))
        assertEquals("", SearchQuery.withoutNameTerms("name:IMG"))
        assertEquals("\"name:x\" anna", SearchQuery.withoutNameTerms("\"name:x\" anna"))
    }

    @Test
    fun `a name term at the end is a pill-to-be, the text before it kept as typed`() {
        assertEquals(SearchQuery.TrailingName("beach  ", "IMG_2024", ended = false), SearchQuery.trailingName("beach  NAME:IMG_2024"))
    }

    @Test
    fun `a quoted name term at the end is a pill-to-be without its quotes`() {
        assertEquals(SearchQuery.TrailingName("", "My File", ended = false), SearchQuery.trailingName("name:“My File”"))
    }

    @Test
    fun `a space after the name term closes it`() {
        assertEquals(SearchQuery.TrailingName("", "IMG_2024", ended = true), SearchQuery.trailingName("name:IMG_2024 "))
        assertEquals(SearchQuery.TrailingName("beach ", "my file", ended = true), SearchQuery.trailingName("beach name:\"my file\" "))
    }

    @Test
    fun `a name term with an unclosed quote is no pill yet`() {
        assertNull(SearchQuery.trailingName("name:\"my file"))
    }

    @Test
    fun `an empty name term is no pill`() {
        assertNull(SearchQuery.trailingName("name:"))
        assertNull(SearchQuery.trailingName("beach name: "))
        assertNull(SearchQuery.trailingName("name:\"\""))
    }

    @Test
    fun `a name term with words after it is no pill`() {
        assertNull(SearchQuery.trailingName("name:IMG beach"))
        assertNull(SearchQuery.trailingName("name:IMG,"))
        assertNull(SearchQuery.trailingName("\"name:IMG\""))
    }
}
