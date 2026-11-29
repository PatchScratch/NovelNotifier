/*
 * Written for the JVM port (see PORT.md), not part of Readium's own tests.
 *
 * Readium ships no test for its search algorithms. On Android `IcuAlgorithm` was ICU's
 * `StringSearch`; on the JVM it is re-implemented (see PORT.md), so these pin what it does.
 */

package org.readium.r2.shared.publication.services.search

import java.util.Locale
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.readium.r2.shared.publication.services.search.SearchService.Options

class IcuAlgorithmTest {

    private val algorithm = StringSearchService.IcuAlgorithm()

    /** The matched substrings of [text], as the ranges point them out. */
    private fun matches(
        query: String,
        text: String,
        options: Options = Options(),
        locale: Locale = Locale.ENGLISH,
    ): List<String> =
        runBlocking { algorithm.findRanges(query, options, text, locale) }
            .map { text.substring(it) }

    @Test
    fun `the defaults ignore case and diacritics`() {
        assertEquals(
            Options(caseSensitive = false, diacriticSensitive = false, wholeWord = false),
            algorithm.options
        )
    }

    @Test
    fun `case is ignored by default`() {
        assertEquals(listOf("Alice", "ALICE", "aLiCe"), matches("alice", "Alice met ALICE and aLiCe."))
        assertEquals(emptyList(), matches("bob", "Alice met ALICE."))
    }

    @Test
    fun `diacritics are ignored by default`() {
        assertEquals(listOf("école", "ÉCOLE"), matches("ecole", "une école, l'ÉCOLE."))
        assertEquals(listOf("ecole"), matches("école", "l'ecole"))
        assertEquals(listOf("café"), matches("cafe", "café"))
    }

    @Test
    fun `a case-sensitive search tells upper from lower case`() {
        val options = Options(caseSensitive = true)
        val text = "école École ECOLE ecole"
        // The case must match; accents are still ignored, so `école` and `ecole` both do.
        assertEquals(listOf("école", "ecole"), matches("école", text, options))
        assertEquals(listOf("École"), matches("École", text, options))
        assertEquals(listOf("ECOLE"), matches("ecole".uppercase(Locale.ENGLISH), text, options))
        // With accents significant too, it is exact.
        assertEquals(listOf("école"), matches("école", text, Options(caseSensitive = true, diacriticSensitive = true)))
    }

    @Test
    fun `a diacritic-sensitive search tells e from é`() {
        val options = Options(diacriticSensitive = true)
        assertEquals(listOf("École", "école"), matches("école", "École, école, ecole, ECOLE.", options))
    }

    @Test
    fun `ranges point into the original text`() {
        val text = "The riddle is here. Another riddle there."
        val ranges = runBlocking { algorithm.findRanges("riddle", Options(), text, Locale.ENGLISH) }
        assertEquals(listOf(text.indexOf("riddle"), text.lastIndexOf("riddle")), ranges.map { it.first })
        assertEquals(listOf("riddle", "riddle"), ranges.map { text.substring(it) })
        // A range is half-open: its length is the match's.
        assertEquals(listOf(6, 6), ranges.map { it.last - it.first + 1 })
    }

    @Test
    fun `a match covers a character written as a base letter and combining marks`() {
        // `é` decomposed is `e` followed by a combining acute accent.
        val decomposed = "e\u0301cole"
        assertEquals(listOf(decomposed), matches("école", "$decomposed est là"))
        assertEquals(listOf(decomposed), matches("ecole", "voilà $decomposed"))
        // An accent after the match belongs to it when accents are significant.
        assertEquals(
            listOf("cafe\u0301", "cafe"),
            matches("cafe", "cafe\u0301 bar cafe", Options(diacriticSensitive = true))
        )
    }

    @Test
    fun `whole words only`() {
        val text = "cat catalog concat cat."
        assertEquals(listOf("cat", "cat", "cat", "cat"), matches("cat", text))
        assertEquals(listOf("cat", "cat"), matches("cat", text, Options(wholeWord = true)))
        // A phrase must begin and end on word boundaries.
        assertEquals(listOf("fat cat"), matches("fat cat", "the fat cat sat", Options(wholeWord = true)))
        assertEquals(emptyList(), matches("at cat", "the fat cat sat", Options(wholeWord = true)))
    }

    @Test
    fun `matches may overlap`() {
        assertEquals(listOf("aa", "aa"), matches("aa", "aaa"))
    }

    @Test
    fun `a character outside the BMP is matched whole`() {
        // U+2000B is two UTF-16 chars; folding must not split it.
        val query = "\uD840\uDC0B"
        assertEquals(2, query.length)
        val text = "x${query}語 y${query} z${query}"
        val ranges = runBlocking { algorithm.findRanges(query, Options(), text, Locale.JAPANESE) }
        assertEquals(listOf(1, 6, 10), ranges.map { it.first })
        assertEquals(List(3) { query }, ranges.map { text.substring(it) })
    }

    @Test
    fun `a character whose lower-case form is two characters keeps its own extent`() {
        // `İ` is lower-cased to `i` and a combining dot above. With accents significant the
        // dot stays in the folded text, so the folded `İstanbul` is one character longer than
        // the original. The range must still cover exactly the original word.
        assertEquals(2, "\u0130".lowercase(Locale.ENGLISH).length)
        val text = "\u0130stanbul istanbul"
        val options = Options(diacriticSensitive = true)
        assertEquals(listOf("\u0130stanbul"), matches("\u0130stanbul", text, options))
        assertEquals(listOf("stanbul", "stanbul"), matches("stanbul", text, options))
        // With accents ignored, the default, the dot goes and the two words are the same.
        assertEquals(listOf("\u0130stanbul", "istanbul"), matches("istanbul", text))
    }

    @Test
    fun `an empty query matches nothing`() {
        assertEquals(emptyList(), matches("", "anything"))
    }

    @Test
    fun `with everything significant it is an exact search`() {
        val options = Options(caseSensitive = true, diacriticSensitive = true)
        val text = "Riddle riddle RIDDLE"
        val expected = generateSequence(text.indexOf("riddle")) { text.indexOf("riddle", it + 1) }
            .takeWhile { it >= 0 }
            .map { it until it + "riddle".length }
            .toList()
        assertEquals(expected, runBlocking { algorithm.findRanges("riddle", options, text, Locale.ENGLISH) })
    }
}
