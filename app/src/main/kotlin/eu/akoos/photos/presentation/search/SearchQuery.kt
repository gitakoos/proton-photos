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

/**
 * How a typed query reads quote marks and the `name:` prefix. A quoted span is one exact term: its spaces
 * stay and a comma inside it splits nothing. Any of the marks opens or closes a span, whatever the
 * keyboard paired it with, and a span left open runs to the end of the query. `name:` at the start of a
 * word outside quotes, in any case, makes the rest of that word, or a quoted span right after it, a term
 * only the file name answers; inside quotes it is plain text, and alone it is no term.
 */
internal object SearchQuery {

    private const val MARKS = "\"“”„«»"
    private const val NAME_PREFIX = "name:"

    fun isMark(c: Char): Boolean = c in MARKS

    fun hasQuote(q: String): Boolean = q.any(::isMark)

    /** [q] with the quote marks removed. */
    fun stripped(q: String): String = q.filterNot(::isMark)

    /**
     * One folded term of an alternative, [quoted] when it was typed inside quote marks and [nameOnly]
     * when `name:` limits it to the file name.
     */
    data class Term(val text: String, val quoted: Boolean, val nameOnly: Boolean = false)

    /**
     * The query's alternatives, each the folded terms that must all match: commas outside quotes
     * separate alternatives, spaces outside quotes separate words, and a quoted span is one term.
     */
    fun alternatives(q: String): List<List<String>> = terms(q).map { terms -> terms.map(Term::text) }

    /** The folded quoted terms of [q] that the text read off a photo may also answer: not a `name:` one. */
    fun quotedTerms(q: String): Set<String> =
        terms(q).asSequence().flatten().filter { it.quoted && !it.nameOnly }.map(Term::text).toSet()

    /** Whether [q] asks for exact text only, by a quote mark or the `name:` prefix: content search stays off. */
    fun isExact(q: String): Boolean = hasQuote(q) || scan(q).any(Span::nameOnly)

    /** [alternatives] with each term marked as quoted or not. */
    fun terms(q: String): List<List<Term>> {
        val out = ArrayList<List<Term>>()
        var terms = ArrayList<Term>()
        for (span in scan(q)) {
            when {
                span.kind == Kind.COMMA -> { if (terms.isNotEmpty()) out += terms; terms = ArrayList() }
                span.text.isNotBlank() -> terms += Term(SearchFilter.fold(span.text), span.kind == Kind.QUOTED, span.nameOnly)
            }
        }
        if (terms.isNotEmpty()) out += terms
        return out
    }

    /**
     * The part of [q] a date or category pill may read: all of it without quotes or `name:`, the words
     * after the last closing mark or `name:` term (less a word glued to it), and nothing while a quote is
     * still open. Always a suffix of [q].
     */
    fun pillText(q: String): String {
        val spans = scan(q)
        if (spans.any { it.kind == Kind.QUOTED && !it.closed }) return ""
        val last = spans.lastOrNull { it.kind == Kind.QUOTED || it.nameOnly } ?: return q
        val tail = q.substring(last.to)
        return if (tail.isEmpty() || tail[0].isWhitespace()) tail else tail.dropWhile { !it.isWhitespace() }
    }

    /** [q] without its `name:` terms, prefix included, single-spaced: the text the people, album and
     *  destination rows match, since a file name is no name of theirs. */
    fun withoutNameTerms(q: String): String {
        val spans = scan(q).filter(Span::nameOnly)
        if (spans.isEmpty()) return q
        val out = StringBuilder()
        var at = 0
        for (span in spans) {
            out.append(q, at, span.from)
            at = span.to
        }
        out.append(q, at, q.length)
        return out.toString().replace(RUNS_OF_SPACES, " ").trim { it == ' ' || it == ',' }
    }

    /**
     * A complete `name:` term [q] ends with, ready to become a file-name pill: [text] is its term as typed,
     * without the prefix and quotes, [rest] everything typed before the term, untouched, and [ended] whether
     * a space after it already closes it. Null for an empty term, an unclosed quote or a term not at the end.
     */
    data class TrailingName(val rest: String, val text: String, val ended: Boolean)

    fun trailingName(q: String): TrailingName? {
        val last = scan(q).lastOrNull() ?: return null
        if (!last.nameOnly || !last.closed || last.text.isBlank()) return null
        return TrailingName(q.substring(0, last.from), last.text, ended = last.to < q.length)
    }

    /** [q] without its last [count] words, read from the end so a quoted span before them stays exactly
     *  as typed. */
    fun dropTrailingWords(q: String, count: Int): String {
        var end = q.trimEnd().length
        repeat(count) {
            while (end > 0 && !q[end - 1].isWhitespace()) end--
            while (end > 0 && q[end - 1].isWhitespace()) end--
        }
        return q.substring(0, end)
    }

    private val RUNS_OF_SPACES = Regex(" {2,}")

    private enum class Kind { WORD, QUOTED, COMMA }

    /** A piece of the typed query from [from] to [to] (marks and prefix included), [text] its raw term. */
    private class Span(
        val from: Int,
        val to: Int,
        val text: String,
        val kind: Kind,
        val nameOnly: Boolean = false,
        val closed: Boolean = true,
    )

    private fun scan(q: String): List<Span> {
        val out = ArrayList<Span>()
        var i = 0
        while (i < q.length) {
            val c = q[i]
            if (c == ' ') { i++; continue }
            if (c == ',') { out += Span(i, i + 1, "", Kind.COMMA); i++; continue }
            val from = i
            val nameOnly = nameAt(q, i)
            if (nameOnly) i += NAME_PREFIX.length
            if (i < q.length && isMark(q[i])) {
                var close = i + 1
                while (close < q.length && !isMark(q[close])) close++
                val closed = close < q.length
                val to = if (closed) close + 1 else q.length
                out += Span(from, to, q.substring(i + 1, close).trim(), Kind.QUOTED, nameOnly, closed)
                i = to
            } else {
                val start = i
                while (i < q.length && q[i] != ' ' && q[i] != ',' && !isMark(q[i])) i++
                out += Span(from, i, q.substring(start, i), Kind.WORD, nameOnly)
            }
        }
        return out
    }

    private fun nameAt(q: String, i: Int): Boolean =
        (i == 0 || q[i - 1] == ' ' || q[i - 1] == ',') && q.regionMatches(i, NAME_PREFIX, 0, NAME_PREFIX.length, ignoreCase = true)
}
