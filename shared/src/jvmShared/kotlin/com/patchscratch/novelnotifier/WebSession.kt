package com.patchscratch.novelnotifier

/**
 * What the scrape surface needs from a browser, and nothing more (Batch 6).
 * Android's implementation is a headless WebView; the desktop's will be
 * JCEF. Everything above it — the request queue, pacing, Cloudflare
 * cooldowns and the probe that tells a challenge from a page (SiteClient) —
 * is platform-free.
 *
 * One [Listener] stands for one page-load behaviour, as a WebViewClient did:
 * set it, [load], and its callbacks fire from then on for every page the
 * browser loads, until it is replaced or cleared.
 */
interface WebSession {

    /** Receives every page load's events from now on; null clears it. */
    var listener: Listener?

    /** Navigate to [url]. */
    fun load(url: String)

    /**
     * Evaluate JavaScript on the page that is loaded now; the callback gets
     * the result as JavaScript would print it — a string comes back quoted.
     */
    fun evaluateJavascript(script: String, callback: (String?) -> Unit)

    /** The page that is loaded now, if any. */
    fun currentUrl(): String?

    /** The browser's User-Agent, as sites see it. */
    var userAgent: String

    /** Release the browser for good. */
    fun destroy()

    /** What a session reports about the pages it loads; every method has a no-op default, so a listener implements only what it needs. */
    interface Listener {
        fun onPageStarted(url: String) {}
        fun onPageFinished(url: String) {}

        /** The page failed to load (Android's error code and description). */
        fun onError(errorCode: Int, description: String?) {}

        /**
         * Redirect a URL before it loads: the replacement, or null to let it
         * through. Called for every navigation the page itself starts.
         */
        fun intercept(url: String): String? = null
    }
}

/**
 * The platform SiteClient runs on: the thread a browser must be used from,
 * and where a new one comes from. The app gives it once, at start.
 */
interface WebPlatform {
    /** Run [block] on the browser's thread (Android: the main thread). */
    fun post(block: () -> Unit)

    /** Run [block] there after [delayMs]. */
    fun postDelayed(delayMs: Long, block: () -> Unit)

    /**
     * A browser for a site's headless work: JavaScript and DOM storage on,
     * cookies accepted, and the User-Agent the visible screens use —
     * Cloudflare fingerprints the UA, so a scraper must not differ from what
     * the user solves a challenge with.
     */
    fun newSession(): WebSession
}
