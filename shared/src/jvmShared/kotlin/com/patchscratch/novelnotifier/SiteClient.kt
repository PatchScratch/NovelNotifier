package com.patchscratch.novelnotifier

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Singleton owner of one headless browser per site — the Phase 4a debt
 * cleanup. Previously 13 separate WebView instances across screens and
 * services each managed their own cookie jar access and pacing; this
 * centralises them behind a request queue so:
 *
 * - Pacing is enforced globally per site (10s standard, 20s post-CF),
 *   not per-screen — two screens hitting NU can no longer double-tap.
 * - Cloudflare state is tracked per site: once CF fires, every pending
 *   and future request waits until the cooldown clears.
 * - The session cookies are shared automatically (Android's global
 *   CookieManager), but lifecycle is now owned here instead of leaked
 *   by whichever screen happened to create a WebView.
 *
 * Batch 6: the queue, the pacing and the Cloudflare logic live here in
 * :shared, as they were; the browser behind them is a [WebSession] the
 * platform provides through [WebPlatform] — on Android a headless WebView,
 * on the desktop JCEF.
 */
object SiteClient {

    /** One headless browser each. AlphaPolis needs none — it is served by headless cookie-jar HTTP. */
    enum class Site { NU, SYOSETU, KAKUYOMU }

    /** What a screen wants done and how to tell it the result. */
    data class ScrapeRequest(
        val url: String,
        val js: String? = null,          // optional JS to evaluate after load
        val timeoutMs: Long = 30_000,
        val onComplete: (Result) -> Unit
    ) {
        /** How a request ended. */
        sealed class Result {
            data class Success(val html: String) : Result()
            data class Cloudflare(val url: String) : Result()
            data class Error(val message: String) : Result()
        }
    }

    // --- per-site state ---------------------------------------------------

    internal class SiteState {
        val queue = ConcurrentLinkedQueue<ScrapeRequest>()
        @Volatile var processing = false
        @Volatile var lastRequestAt = 0L
        @Volatile var cloudflareUntil = 0L
        @Volatile var sessionActive = false
        var session: WebSession? = null      // lazy; the browser's thread only
    }

    internal val sites = Site.entries.associateWith { SiteState() }

    /** The platform, given once by the app at start ([initialize]). */
    @Volatile internal var platform: WebPlatform? = null

    /** Now, in milliseconds — replaced by the tests. */
    @Volatile internal var clock: () -> Long = System::currentTimeMillis

    /**
     * Non-null when a site's Cloudflare block is persistent (repeated within
     * the cooldown window) and needs the USER to solve the challenge. The
     * root-level ChallengeOverlay collects this; it clears via
     * [clearCloudflare] once the user passes the check.
     */
    data class CfChallenge(val site: Site, val url: String)

    private val _cfNeeded = MutableStateFlow<CfChallenge?>(null)
    val cfNeeded: StateFlow<CfChallenge?> = _cfNeeded

    // pacing (from the house rules in AGENTS.md)
    private const val STANDARD_GAP_MS = 10_000L
    private const val CF_GAP_MS = 20_000L

    // --- public API --------------------------------------------------------

    /**
     * Enqueue a scrape. The caller's [ScrapeRequest.onComplete] fires on
     * a background thread when the page is loaded (and JS evaluated if
     * provided). Pacing and Cloudflare cooldowns are applied automatically.
     */
    fun enqueue(site: Site, request: ScrapeRequest) {
        val state = sites[site] ?: return
        state.queue.add(request)
        DebugLog.log("SITE", "enqueued ${site.name} ${request.url.take(60)} (queue=${state.queue.size})")
        pump(site)
    }

    /** True when the site has pending or in-flight requests or an open session. */
    fun isBusy(site: Site): Boolean {
        val state = sites[site] ?: return false
        return state.processing || state.sessionActive || state.queue.isNotEmpty()
    }

    /**
     * Surface the challenge pane NOW for a user-initiated load (Wayne,
     * 2026-10-21: "where is my human intervention — it should happen and
     * not force the user to wait hours"). Pull-to-refresh hitting CF opens
     * the pane immediately instead of the repeat-within-60s gate.
     */
    fun surfaceChallenge(site: Site, blockedUrl: String? = null) {
        if (_cfNeeded.value == null) {
            _cfNeeded.value = CfChallenge(site, blockedUrl ?: site.homeUrl())
            DebugLog.log("SITE", "challenge pane surfaced for ${site.name} (user-initiated)")
        }
    }

    /** Cloudflare encountered — apply escalating cooldown. */
    fun reportCloudflare(site: Site, blockedUrl: String? = null) {
        val state = sites[site] ?: return
        val now = clock()
        val repeat = now - state.cloudflareUntil < 60_000
        val cooldown = if (repeat) {
            // Repeat CF within a minute → escalate
            CF_GAP_MS * 3   // 60s
        } else {
            CF_GAP_MS       // 20s
        }
        state.cloudflareUntil = now + cooldown
        // A repeat means pacing alone won't clear it — surface the challenge.
        if (repeat && _cfNeeded.value == null) {
            _cfNeeded.value = CfChallenge(site, blockedUrl ?: site.homeUrl())
            DebugLog.log("SITE", "persistent Cloudflare on ${site.name} — challenge needed")
        }
        DebugLog.log("SITE", "Cloudflare on ${site.name}, cooldown ${cooldown / 1000}s")
    }

    private fun Site.homeUrl(): String = when (this) {
        Site.NU -> "https://www.novelupdates.com/"
        Site.SYOSETU -> "https://syosetu.com/"
        Site.KAKUYOMU -> "https://kakuyomu.jp/"
    }

    /**
     * The user passed the Cloudflare challenge (detected by the root
     * ChallengeOverlay) — drop the cooldown so the queue resumes immediately
     * and clear the challenge flag.
     */
    fun clearCloudflare(site: Site) {
        val state = sites[site] ?: return
        state.cloudflareUntil = 0L
        if (_cfNeeded.value?.site == site) _cfNeeded.value = null
        DebugLog.log("SITE", "Cloudflare cleared for ${site.name}")
    }

    // --- queue pump ---------------------------------------------------------

    private fun pump(site: Site) {
        val state = sites[site] ?: return
        if (state.processing) return
        // A Session owns the browser exclusively — leave the queued requests
        // untouched; close() pumps again to resume.
        if (state.sessionActive) return
        val next = state.queue.poll() ?: return

        val now = clock()
        val waitMs = when {
            now < state.cloudflareUntil -> state.cloudflareUntil - now
            now - state.lastRequestAt < STANDARD_GAP_MS ->
                STANDARD_GAP_MS - (now - state.lastRequestAt)
            else -> 0L
        }

        // (With no platform there is nothing to wait on; the request then
        // fails at once below, as before.)
        if (waitMs > 0 && platform != null) {
            DebugLog.log("SITE", "${site.name} pacing wait ${waitMs / 1000}s")
            // Re-queue and retry after the wait
            state.queue.add(next)
            platform?.postDelayed(waitMs) { pump(site) }
            return
        }

        state.processing = true
        state.lastRequestAt = now
        execute(site, next) { result ->
            state.processing = false
            // Fire the callback on a background thread (callers may do I/O)
            Thread { next.onComplete(result) }.start()
            // Continue with the next request
            if (state.queue.isNotEmpty()) pump(site)
        }
    }

    // --- browser execution ---------------------------------------------------

    /** The site's browser, made on first use. The browser's thread only. */
    private fun session(site: Site): WebSession? {
        val state = sites[site] ?: return null
        state.session?.let { return it }
        val session = platform?.newSession() ?: return null
        state.session = session
        DebugLog.log("SITE", "created browser for ${site.name}")
        return session
    }

    /** The browser's thread: where a site's browser is loaded and read. */
    private fun post(block: () -> Unit) { platform?.post(block) }

    // Title heuristics: the shared helper plus the literal "cloudflare"
    // the older inline check used to catch.
    private fun isCfTitle(t: String) =
        isCloudflareTitle(t) || t.contains("cloudflare", ignoreCase = true)

    // One round-trip when no custom JS is requested: CF probe, then body
    // HTML. CF_DETECT_JS ends with a top-level `return 'CF'`, so it must
    // sit inside this wrapper's function scope to be valid JS.
    val PROBE_AND_EXTRACT_JS =
        "(function(){\n$CF_DETECT_JS\nreturn (document.body ? document.body.innerHTML : '');\n})()"

    private fun execute(site: Site, request: ScrapeRequest, done: (ScrapeRequest.Result) -> Unit) {
        // Before the platform is given — a service that came back before the
        // UI did — there is nothing to run a request on: say so, as the
        // missing app context used to.
        val p = platform ?: run {
            done(ScrapeRequest.Result.Error("no app context"))
            return
        }
        p.post {
            val session = session(site) ?: run {
                done(ScrapeRequest.Result.Error("no app context"))
                return@post
            }
            val deferred = CompletableDeferred<String>()

            session.listener = object : WebSession.Listener {
                override fun onPageFinished(url: String) {
                    DebugLog.log("SITE", "page finished: $url")

                    // Cloudflare detection: title/URL heuristics first, then
                    // the content probe (custom payloads embed CF_DETECT_JS
                    // and return 'CF' themselves).
                    session.evaluateJavascript("document.title") { title ->
                        val t = title?.trim('"') ?: ""
                        if (isCfTitle(t) || isCloudflareUrl(url)) {
                            reportCloudflare(site, request.url)
                            deferred.complete("")
                            return@evaluateJavascript
                        }
                        val runJs = request.js ?: PROBE_AND_EXTRACT_JS
                        session.evaluateJavascript(runJs) { jsResult ->
                            if (unwrapJsResult(jsResult) == "CF") {
                                reportCloudflare(site, request.url)
                                deferred.complete("")
                            } else {
                                deferred.complete(jsResult ?: "")
                            }
                        }
                    }
                }

                override fun onError(errorCode: Int, description: String?) {
                    DebugLog.log("SITE", "browser error $errorCode: $description")
                    deferred.completeExceptionally(Exception("HTTP $errorCode: $description"))
                }
            }

            session.load(request.url)

            // Timeout
            Thread {
                try {
                    val html = runBlocking {
                        withTimeout(request.timeoutMs) { deferred.await() }
                    }
                    if (html.isBlank()) {
                        done(ScrapeRequest.Result.Cloudflare(request.url))
                    } else {
                        done(ScrapeRequest.Result.Success(html))
                    }
                } catch (e: Exception) {
                    done(ScrapeRequest.Result.Error(e.message ?: "timeout"))
                }
            }.start()
        }
    }

    // --- session API (for multi-page scrapers) --------------------------------
    // EpubBulkService, NovelDetailScreen, NovelListScreen, and SiteSearch-
    // Screen need MULTIPLE loads on the SAME browser with a persistent
    // listener (URL interception, ToC harvesting across page loads,
    // interactive JS evaluation). The Session wraps the shared browser and
    // fires the caller's callbacks on every page load. While a session is
    // active, the queue-based enqueue() waits.

    /**
     * Open a scraping session on [site]. While active, the site's browser
     * is exclusively yours; the request queue is paused. Call [Session.close]
     * when done to release it back to the queue.
     */
    fun openSession(site: Site): Session {
        val state = sites[site] ?: error("unknown site $site")
        state.sessionActive = true
        if (state.processing) {
            // An in-flight queue request may still complete; its listener gets
            // replaced by the session's first load. Its own timeout still
            // settles its callback — log it so the overlap is visible.
            DebugLog.log("SITE", "session opened on ${site.name} while a request is in flight")
        }
        return Session(site, this)
    }

    /**
     * A multi-load scraping session on one site's browser. The caller
     * controls pacing between loads (typically the same 8–10s gap they
     * use today); SiteClient provides the browser, cookie jar, and CF state.
     */
    class Session internal constructor(
        private val site: Site,
        private val client: SiteClient
    ) {
        private var closed = false

        /** Optional: called on EVERY page finish with the loaded URL. Use for ToC harvesting. */
        var onPageLoaded: ((url: String) -> Unit)? = null

        /** Optional: intercept a URL before load; return the replacement URL or null to allow. */
        var urlInterceptor: ((url: String) -> String?)? = null

        /** The browser's current URL, or null if none yet (same read the old in-screen scrapers did). */
        fun currentUrl(): String? = client.sites[site]?.session?.currentUrl()

        /**
         * Load a URL. [callback] fires with the JS result (or page HTML if
         * [js] is null) when the page finishes. Cloudflare detection is
         * automatic — the callback receives "CF" if detected (title/URL
         * heuristics plus the CF_DETECT_JS content probe).
         */
        fun loadUrl(url: String, js: String? = null, callback: (String) -> Unit) {
            if (closed) return
            if (client.platform == null) return
            client.post {
                if (closed) return@post
                val session = client.session(site) ?: return@post
                // Per-host UA (SitePolicy): desktop-Chrome spoof for browser-
                // checking hosts (literaturecity), cleaned mobile elsewhere.
                session.userAgent = SitePolicy.uaFor(url, session.userAgent)
                session.listener = object : WebSession.Listener {
                    override fun onPageStarted(url: String) {
                        // A redirect may have committed on a spoof host —
                        // refresh the UA so retries/subresources match it.
                        session.userAgent = SitePolicy.uaFor(url, session.userAgent)
                    }

                    override fun onPageFinished(url: String) {
                        DebugLog.log("SITE", "session page finished: $url")

                        // Fire the ToC-harvest observer first
                        onPageLoaded?.invoke(url)

                        // CF detection: title/URL heuristics, then the
                        // content probe (custom payloads return 'CF' themselves).
                        session.evaluateJavascript("document.title") { title ->
                            val t = title?.trim('"') ?: ""
                            if (client.isCfTitle(t) || isCloudflareUrl(url)) {
                                client.reportCloudflare(site, url)
                                callback("CF")
                                return@evaluateJavascript
                            }
                            val runJs = js ?: client.PROBE_AND_EXTRACT_JS
                            session.evaluateJavascript(runJs) { result ->
                                if (unwrapJsResult(result) == "CF") {
                                    client.reportCloudflare(site, url)
                                    callback("CF")
                                } else {
                                    callback(result ?: "")
                                }
                            }
                        }
                    }

                    override fun intercept(url: String): String? {
                        val replacement = urlInterceptor?.invoke(url)
                        // An interceptor that hands back the same URL allows it.
                        return if (replacement != null && replacement != url) replacement else null
                    }
                }
                session.load(url)
            }
        }

        /**
         * Evaluate JS on the currently-loaded page (no navigation). Use
         * for AJAX calls through the same-origin policy (SiteSearchScreen).
         */
        fun evaluateJavascript(script: String, callback: (String) -> Unit) {
            if (closed) return
            if (client.platform == null) return
            client.post {
                if (closed) return@post
                client.session(site)?.evaluateJavascript(script) { result ->
                    callback(result ?: "")
                }
            }
        }

        /** Release the browser back to SiteClient. The queue resumes. */
        fun close() {
            if (closed) return
            closed = true
            onPageLoaded = null
            urlInterceptor = null
            val state = client.sites[site]
            state?.sessionActive = false
            // Clear the session's listener so queue-based loads work again
            client.post { state?.session?.listener = null }
            DebugLog.log("SITE", "session closed for ${site.name}")
            if (state != null && state.queue.isNotEmpty()) client.pump(site)
        }
    }

    /** The app gives its platform once, at start; nothing loads before that. */
    fun initialize(platform: WebPlatform) {
        this.platform = platform
    }

    /** Clean shutdown — release every browser. */
    fun shutdown() {
        post {
            sites.values.forEach { state ->
                state.session?.destroy()
                state.session = null
            }
        }
    }
}
