package com.patchscratch.novelnotifier

import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Unit tests for [SiteChapterExtractor] over a fake [WebSession]:
 * direct extraction + permalink learning, WAIT retry, 2-shot confirmed cover hop,
 * Cloudflare title detection -> clearance, image-only fallback, and prohibited hosts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class SiteChapterExtractorTest {

    @get:Rule val tmp = TemporaryFolder()

    private val fastTimings = SiteChapterExtractor.Timings(
        firstShotDelayMs = 10L,
        secondShotDelayMs = 10L,
        retryShotDelayMs = 10L,
        maxRetries = 3,
        walkerStepMs = 20L,
        walkerMaxSteps = 5,
        cfDetourWaitMs = 10L
    )

    private class FakeSession(
        private val onEval: (script: String, url: String) -> String
    ) : WebSession {
        override var listener: WebSession.Listener? = null
        override var userAgent: String = "TestUA"
        var url: String = ""
        val loaded = mutableListOf<String>()

        override fun load(url: String) {
            this.url = url
            loaded += url
            listener?.onPageStarted(url)
            listener?.onPageFinished(url)
        }

        override fun evaluateJavascript(script: String, callback: (String?) -> Unit) {
            callback(onEval(script, url))
        }

        override fun currentUrl(): String = url
        override fun destroy() { listener = null }
    }

    private fun validExtractJson(title: String = "Ch 1"): String =
        JSONObject.quote(
            JSONObject()
                .put("title", title)
                .put("paragraphs", JSONArray(listOf("First paragraph.", "Second paragraph.", "Third paragraph.")))
                .toString()
        )

    @Test
    fun directExtractionLearnsExtnuPermalink() = runTest {
        val files = tmp.newFolder("files")
        val seriesUrl = "https://www.novelupdates.com/series/test-novel/"
        val extnu = "https://www.novelupdates.com/extnu/12345/"
        val finalUrl = "https://translator.example/test-novel/ch-1/"
        val session = FakeSession { script, _ ->
            if (script == "document.title || ''") JSONObject.quote("Chapter 1")
            else validExtractJson("Chapter 1")
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", seriesUrl, this, fastTimings)
        val ch = Release(chapter = "c1", group = "TL", date = "01/01/26", url = extnu)

        extractor.load(ch)
        // Simulate redirect from /extnu/ to translator's permalink.
        session.url = finalUrl
        session.listener?.onPageFinished(finalUrl)
        advanceUntilIdle()

        val st = extractor.state.value
        assertTrue("expected Extracted, got $st", st is SiteChapterExtractor.State.Extracted)
        assertEquals("Chapter 1", (st as SiteChapterExtractor.State.Extracted).chapter.title)
        assertEquals(finalUrl, ReaderTocStore.mappedUrl(seriesUrl, extnu, files))
        extractor.close()
    }

    @Test
    fun waitThenExtractSucceedsOnSecondShot() = runTest {
        val files = tmp.newFolder("files")
        var calls = 0
        val session = FakeSession { script, _ ->
            if (script == "document.title || ''") JSONObject.quote("Ch 2")
            else {
                calls++
                if (calls == 1) JSONObject.quote("WAIT") else validExtractJson("Ch 2")
            }
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c2", "TL", "", "https://translator.example/ch-2/"))
        advanceUntilIdle()

        val st = extractor.state.value
        assertTrue("expected Extracted, got $st", st is SiteChapterExtractor.State.Extracted)
        assertEquals(2, calls)
        extractor.close()
    }

    @Test
    fun coverDirectRequiresTwoShotsBeforeHopping() = runTest {
        val files = tmp.newFolder("files")
        val indexUrl = "https://translator.example/index/"
        val chapterUrl = "https://translator.example/ch-3/"
        val session = FakeSession { script, url ->
            when {
                script == "document.title || ''" -> JSONObject.quote("Index")
                url == indexUrl -> JSONObject.quote("COVER-DIRECT:$chapterUrl|w=thin")
                else -> validExtractJson("Ch 3")
            }
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c3", "TL", "", indexUrl))
        advanceUntilIdle()

        val st = extractor.state.value
        assertTrue("expected Extracted after hop, got $st", st is SiteChapterExtractor.State.Extracted)
        assertEquals(listOf(indexUrl, chapterUrl), session.loaded)
        extractor.close()
    }

    @Test
    fun cloudflareTitleReportsCloudflareThenExtractsAfterClearance() = runTest {
        val files = tmp.newFolder("files")
        var cfActive = true
        val session = FakeSession { script, _ ->
            if (script == "document.title || ''") {
                JSONObject.quote(if (cfActive) "Just a moment..." else "Chapter 4")
            } else {
                validExtractJson("Chapter 4")
            }
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c4", "TL", "", "https://translator.example/ch-4/"))
        testScheduler.advanceTimeBy(15L)
        testScheduler.runCurrent()

        assertTrue("expected Cloudflare, got ${extractor.state.value}", extractor.state.value is SiteChapterExtractor.State.Cloudflare)

        cfActive = false
        advanceUntilIdle()
        assertTrue("expected Extracted after CF cleared, got ${extractor.state.value}", extractor.state.value is SiteChapterExtractor.State.Extracted)
        extractor.close()
    }

    @Test
    fun imageOnlyChapterFallsBackWithImageFlag() = runTest {
        val files = tmp.newFolder("files")
        val session = FakeSession { script, _ ->
            when {
                script == "document.title || ''" -> JSONObject.quote("Ch 5")
                script.contains("IMAGES:") -> JSONObject.quote("IMAGES:6")
                else -> JSONObject.quote("FAIL")
            }
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c5", "TL", "", "https://translator.example/ch-5/"))
        advanceUntilIdle()

        val st = extractor.state.value
        assertTrue("expected Fallback, got $st", st is SiteChapterExtractor.State.Fallback)
        assertTrue((st as SiteChapterExtractor.State.Fallback).isImageChapter)
        extractor.close()
    }

    @Test
    fun prohibitedHostIsBlockedWithoutLoading() = runTest {
        val files = tmp.newFolder("files")
        val session = FakeSession { _, _ -> JSONObject.quote("FAIL") }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c6", "Qidian", "", "https://www.webnovel.com/book/123/456"))
        advanceUntilIdle()

        val st = extractor.state.value
        assertTrue("expected Prohibited, got $st", st is SiteChapterExtractor.State.Prohibited)
        assertTrue("must not load prohibited host", session.loaded.isEmpty())
        extractor.close()
    }

    @Test
    fun cloudflareChallengeOnExtnuIsNeverReloadedByWalkerOrTurnedIntoFallback() = runTest {
        val files = tmp.newFolder("files")
        val extnu = "https://www.novelupdates.com/extnu/99999/"
        val session = FakeSession { script, _ ->
            if (script == "document.title || ''") JSONObject.quote("Just a moment...")
            else JSONObject.quote("FAIL")
        }
        val extractor = SiteChapterExtractor(session, files, "Test Novel", "https://www.novelupdates.com/series/a/", this, fastTimings)
        extractor.load(Release("c7", "TL", "", extnu))
        advanceUntilIdle()

        assertEquals("must load only once while CF is up", listOf(extnu), session.loaded)
        assertTrue("must stay in Cloudflare, not Fallback, got ${extractor.state.value}", extractor.state.value is SiteChapterExtractor.State.Cloudflare)
        extractor.close()
    }
}
