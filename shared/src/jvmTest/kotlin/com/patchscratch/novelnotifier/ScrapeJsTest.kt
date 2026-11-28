package com.patchscratch.novelnotifier

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertTrue

private const val SYOSETU_TEXT =
    ".js-novel-text:not(.p-novel__text--preface):not(.p-novel__text--afterword)"

/**
 * The reader's extractor names JP-native containers in three places that
 * must agree. On 2026-11-29 Syosetu served its renewed template and a real
 * chapter came back a bare FAIL until all three held.
 */
class ScrapeJsTest {
    private val js = chapterExtractJs(wanted = "第1話", seriesTitle = "テスト")

    /** KNOWN_SELECTORS keeps the FIRST accepted match, and Syosetu wraps
     * its text in an `article`: the platform's own container must be tried
     * first, or the generic one takes the page. */
    @Test
    fun `a platform's own container is tried before the generic article`() {
        val generic = js.indexOf("'.entry-content', 'article'")
        assertTrue(generic > 0, "the generic tail of KNOWN_SELECTORS moved — re-check this test")
        for ((name, selector) in listOf(
            "Syosetu's renewed text" to SYOSETU_TEXT,
            "the former #novel_honbun" to "#novel_honbun",
            "Kakuyomu's body" to "div.widget-episodeBody"
        )) {
            val at = js.indexOf("'$selector'")
            assertTrue(at in 0 until generic, "$name must precede 'article' in KNOWN_SELECTORS")
        }
    }

    /** The text, its preface and its afterword all carry js-novel-text, and
     * a preface sits ABOVE the text. */
    @Test
    fun `the renewed Syosetu text is taken without its preface or afterword`() {
        assertContains(js, "'$SYOSETU_TEXT'")
    }

    /** A dialogue-heavy chapter is mostly short lines, not a listing. */
    @Test
    fun `the catalog guard exempts the same containers`() {
        assertContains(
            js,
            "!best.matches('#novel_honbun, .js-novel-text, .widget-episodeBody, div.js-episode-body')"
        )
    }
}
