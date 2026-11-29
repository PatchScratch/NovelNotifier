package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * SiteClient's queue, pacing and Cloudflare rules, on a fake platform: what
 * runs when, what waits, what a challenge does to a site, and what a session
 * may do. The browser itself is the platform's (a WebView on Android).
 */
class SiteClientTest {

    /** A platform with no threads: what would run on the browser's thread waits in a line. */
    private class FakePlatform : WebPlatform {
        var now = 100_000L
        val posted = ArrayDeque<() -> Unit>()
        val delayed = mutableListOf<Pair<Long, () -> Unit>>()
        var factory: () -> FakeSession = { FakeSession() }
        val sessions = mutableListOf<FakeSession>()

        override fun post(block: () -> Unit) { posted.addLast(block) }
        override fun postDelayed(delayMs: Long, block: () -> Unit) { delayed.add(delayMs to block) }
        override fun newSession(): WebSession = factory().also { sessions.add(it) }

        /** The browser's thread runs the next thing queued for it. */
        fun runOne() { posted.removeFirst().invoke() }

        /** …and then everything else. */
        fun runPosted() { while (posted.isNotEmpty()) posted.removeFirst().invoke() }

        /** The clock moves [ms] and the waits that came due fire. */
        fun advance(ms: Long) {
            now += ms
            val due = delayed.filter { it.first <= ms }
            delayed.removeAll { it.first <= ms }
            due.forEach { it.second() }
        }
    }

    /** What the queue's probe and a page's own scripts get back. */
    private class FakeSession : WebSession {
        override var listener: WebSession.Listener? = null
        override var userAgent = "Mozilla/5.0 (Linux; Android 13) Chrome/120 Mobile"
        val loaded = mutableListOf<String>()
        val evals = mutableListOf<String>()
        var title = "Novel Updates"
        var body = "<div id=\"mylist\">rows</div>"
        var destroyed = false

        override fun load(url: String) { loaded.add(url) }

        override fun evaluateJavascript(script: String, callback: (String?) -> Unit) {
            evals.add(script)
            when {
                script == "document.title" -> callback("\"$title\"")
                script == SiteClient.PROBE_AND_EXTRACT_JS -> callback(body)
                // a custom payload carrying the content probe
                script.contains("return 'CF'") -> callback("CF")
                else -> callback("\"custom\"")
            }
        }

        override fun currentUrl(): String? = loaded.lastOrNull()
        override fun destroy() { destroyed = true }
    }

    private val platform = FakePlatform()
    private val nu = SiteClient.Site.NU
    private val home = "https://www.novelupdates.com/"
    private val slayers = "https://www.novelupdates.com/series/slayers/"

    private fun reset() {
        SiteClient.sites.values.forEach { state ->
            state.queue.clear()
            state.processing = false
            state.lastRequestAt = 0L
            state.cloudflareUntil = 0L
            state.sessionActive = false
            state.session = null
        }
        SiteClient.Site.entries.forEach { SiteClient.clearCloudflare(it) }
        platform.factory = { FakeSession() }
        SiteClient.clock = { platform.now }
        SiteClient.initialize(platform)
    }

    /** Enqueue, let the page load and finish, and take the result the caller was handed. */
    private fun scrape(url: String = home, js: String? = null, timeoutMs: Long = 30_000): SiteClient.ScrapeRequest.Result {
        val latch = CountDownLatch(1)
        val got = AtomicReference<SiteClient.ScrapeRequest.Result>()
        SiteClient.enqueue(nu, SiteClient.ScrapeRequest(url, js, timeoutMs) { got.set(it); latch.countDown() })
        platform.runPosted()
        if (timeoutMs >= 1_000) platform.sessions.lastOrNull()?.listener?.onPageFinished(url)
        assertTrue("the caller was never told", latch.await(10, TimeUnit.SECONDS))
        return got.get()
    }

    @Test
    fun aRequestRunsAtOnceAndHandsBackThePage() {
        reset()
        assertEquals(SiteClient.ScrapeRequest.Result.Success("<div id=\"mylist\">rows</div>"), scrape())
        val browser = platform.sessions.single()
        assertEquals(listOf(home), browser.loaded)
        // one round-trip when no custom JS is asked for: the title, then the probe
        assertEquals(listOf("document.title", SiteClient.PROBE_AND_EXTRACT_JS), browser.evals)
        assertFalse(SiteClient.isBusy(nu))
        // the site's browser is made once and kept
        platform.advance(10_000)
        scrape(slayers)
        assertEquals(1, platform.sessions.size)
        assertEquals(listOf(home, slayers), browser.loaded)
    }

    @Test
    fun aCustomScriptReplacesTheProbe() {
        reset()
        assertEquals(SiteClient.ScrapeRequest.Result.Success("\"custom\""), scrape(js = "document.querySelectorAll('tr').length"))
        assertEquals(listOf("document.title", "document.querySelectorAll('tr').length"), platform.sessions.single().evals)
    }

    @Test
    fun theNextRequestWaitsForThePacingGap() {
        reset()
        scrape()
        val browser = platform.sessions.single()
        // three seconds on, a second request is not due yet…
        platform.advance(3_000)
        val latch = CountDownLatch(1)
        SiteClient.enqueue(nu, SiteClient.ScrapeRequest(slayers) { latch.countDown() })
        platform.runPosted()
        assertEquals(1, browser.loaded.size)
        assertTrue(SiteClient.isBusy(nu))
        // …it waits the rest of the ten seconds, and no longer
        assertEquals(7_000L, platform.delayed.single().first)
        platform.advance(7_000)
        platform.runPosted()
        assertEquals(2, browser.loaded.size)
        browser.listener!!.onPageFinished(slayers)
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertFalse(SiteClient.isBusy(nu))
    }

    @Test
    fun aChallengeCoolsTheSiteDownAndEscalatesWhenItRepeats() {
        reset()
        platform.factory = { FakeSession().apply { title = "Just a moment..." } }
        assertEquals(SiteClient.ScrapeRequest.Result.Cloudflare(home), scrape())
        val browser = platform.sessions.single()
        // one hit: a twenty-second cooldown, and no challenge pane yet
        assertEquals(platform.now + 20_000, SiteClient.sites[nu]!!.cloudflareUntil)
        assertNull(SiteClient.cfNeeded.value)
        // the next request waits the cooldown out — and hits the challenge again
        val latch = CountDownLatch(1)
        SiteClient.enqueue(nu, SiteClient.ScrapeRequest(home) { latch.countDown() })
        platform.runPosted()
        assertEquals(20_000L, platform.delayed.single().first)
        platform.advance(20_000)
        platform.runPosted()
        browser.listener!!.onPageFinished(home)
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        // a repeat within a minute: a minute's cooldown, and the user is asked
        assertEquals(platform.now + 60_000, SiteClient.sites[nu]!!.cloudflareUntil)
        assertEquals(SiteClient.CfChallenge(nu, home), SiteClient.cfNeeded.value)
        // the user passes the check: the cooldown drops and the queue resumes
        SiteClient.clearCloudflare(nu)
        assertEquals(0L, SiteClient.sites[nu]!!.cloudflareUntil)
        assertNull(SiteClient.cfNeeded.value)
    }

    @Test
    fun theContentProbeReportsAChallengeToo() {
        reset()
        // the payload returns 'CF' itself, as the custom scrapers' do
        val payload = "(function(){\n$CF_DETECT_JS\nreturn 'CF';\n})()"
        assertEquals(SiteClient.ScrapeRequest.Result.Cloudflare(home), scrape(js = payload))
        assertEquals(platform.now + 20_000, SiteClient.sites[nu]!!.cloudflareUntil)
    }

    @Test
    fun aFailedLoadAndATimeoutAreErrors() {
        reset()
        val browser = FakeSession()
        platform.factory = { browser }
        val latch = CountDownLatch(1)
        val got = AtomicReference<SiteClient.ScrapeRequest.Result>()
        SiteClient.enqueue(nu, SiteClient.ScrapeRequest(home) { got.set(it); latch.countDown() })
        platform.runPosted()
        browser.listener!!.onError(-2, "net::ERR_NAME_NOT_RESOLVED")
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertEquals(SiteClient.ScrapeRequest.Result.Error("HTTP -2: net::ERR_NAME_NOT_RESOLVED"), got.get())
        // a page that never finishes (past the pacing gap, so it is due)
        platform.advance(10_000)
        val result = scrape(timeoutMs = 80)
        assertTrue(result.toString(), result is SiteClient.ScrapeRequest.Result.Error)
        assertFalse(SiteClient.isBusy(nu))
    }

    @Test
    fun nothingLoadsBeforeThePlatformIsGiven() {
        reset()
        SiteClient.platform = null
        // as when a service came back before the UI did: every request is told so, none is left hanging
        assertEquals(SiteClient.ScrapeRequest.Result.Error("no app context"), scrape())
        assertEquals(SiteClient.ScrapeRequest.Result.Error("no app context"), scrape())
        assertFalse(SiteClient.isBusy(nu))
    }

    @Test
    fun aSessionOwnsTheBrowserAndPausesTheQueue() {
        reset()
        val session = SiteClient.openSession(nu)
        assertTrue(SiteClient.isBusy(nu))
        val seen = mutableListOf<String>()
        session.onPageLoaded = { seen.add(it) }
        val got = AtomicReference<String>()
        session.loadUrl(slayers) { got.set(it) }
        platform.runPosted()
        val browser = platform.sessions.single()
        assertEquals(listOf(slayers), browser.loaded)
        // the UA is the one SitePolicy picks for the host
        assertEquals(SitePolicy.uaFor(slayers, "Mozilla/5.0 (Linux; Android 13) Chrome/120 Mobile"), browser.userAgent)
        assertNull(got.get())   // nothing until the page finishes
        browser.listener!!.onPageFinished(slayers)
        // the ToC-harvest observer first, then the result
        assertEquals(listOf(slayers), seen)
        assertEquals(browser.body, got.get())
        assertEquals(slayers, session.currentUrl())

        // while the session is open, a queued request waits
        val latch = CountDownLatch(1)
        SiteClient.enqueue(nu, SiteClient.ScrapeRequest(home) { latch.countDown() })
        platform.runPosted()
        assertEquals(1L, latch.count)

        // an interceptor redirects what a page navigates to
        session.urlInterceptor = { if (it.contains("tracker")) home else null }
        val listener = browser.listener!!
        assertEquals(home, listener.intercept("https://x.example/tracker/pixel"))
        assertNull(listener.intercept(home))

        // a challenge in a session is reported, and cools the site down too
        browser.title = "Attention Required! | Cloudflare"
        session.loadUrl(slayers) { got.set(it) }
        platform.runPosted()
        browser.listener!!.onPageFinished(slayers)
        assertEquals("CF", got.get())
        assertEquals(platform.now + 20_000, SiteClient.sites[nu]!!.cloudflareUntil)

        // close: the session's listener goes first, then — once the cooldown the
        // session's challenge started has passed — the queue runs
        session.close()
        platform.runOne()
        assertNull(browser.listener)
        assertEquals(20_000L, platform.delayed.single().first)
        platform.advance(20_000)
        platform.runPosted()
        assertEquals(listOf(slayers, slayers, home), browser.loaded)
        browser.listener!!.onPageFinished(home)
        assertTrue(latch.await(10, TimeUnit.SECONDS))
        assertFalse(SiteClient.isBusy(nu))
        // and a closed session loads nothing more
        session.loadUrl(slayers) { got.set("late") }
        platform.runPosted()
        assertEquals(3, browser.loaded.size)
    }

    @Test
    fun aSessionEvaluatesScriptOnTheLoadedPage() {
        reset()
        val session = SiteClient.openSession(nu)
        val got = AtomicReference<String>()
        session.evaluateJavascript("fetch('/api/')") { got.set(it) }
        platform.runPosted()
        assertEquals("\"custom\"", got.get())
        assertEquals(listOf("fetch('/api/')"), platform.sessions.single().evals)
        session.close()
    }

    @Test
    fun shutdownReleasesTheBrowsers() {
        reset()
        scrape()
        val browser = platform.sessions.single()
        SiteClient.shutdown()
        platform.runPosted()
        assertTrue(browser.destroyed)
        assertNull(SiteClient.sites[nu]!!.session)
    }
}
