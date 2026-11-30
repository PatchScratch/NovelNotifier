package com.patchscratch.novelnotifier

/**
 * Host-level access policies (Wayne's rulings, 2026-10-20). Shared by the
 * probe sweep, the bulk downloader, and the reader so a ruling is enforced
 * everywhere at once.
 */
object SitePolicy {
    /**
     * NEVER scraped by anything in this app — Qidian and Webnovel
     * actively seek out and ban apps that access their sites. No probe
     * fetch, no bulk fetch, no reader WebView load or extraction; the UI
     * shows a warning instead and reading stays possible only outside the
     * app (open in browser).
     */
    val PROHIBITED_HOSTS = setOf("qidian.com", "webnovel.com")

    /** Null when the URL's host is allowed (or unknowable, e.g. NU redirects). */
    fun prohibitedHostOf(url: String): String? {
        val h = runCatching { java.net.URI(url).host }.getOrNull() ?: return null
        return h.takeIf { isProhibited(it) }
    }

    /**
     * Wayne, 2026-10-20: literaturecity.com runs a non-CF BROWSER CHECK that
     * rejects WebView/mobile user agents — present desktop Chrome there.
     * Every other host keeps the cleaned mobile UA (JP sites rely on the
     * mobile layout).
     */
    val DESKTOP_CHROME_HOSTS = setOf("literaturecity.com")
    const val CHROME_DESKTOP_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Safari/537.36"

    /** Hosts that check the browser's identity: they are loaded as a desktop Chrome, not as the WebView. */
    fun wantsDesktopChrome(url: String): Boolean {
        val h = runCatching { java.net.URI(url).host }.getOrNull() ?: return false
        return DESKTOP_CHROME_HOSTS.any { h == it || h.endsWith(".$it") }
    }

    /**
     * The mobile Chrome the desktop app presents on every host but the
     * desktop-Chrome ones (Batch 7f). The phone presents its WebView's own
     * identity, and the scrape scripts were written against the pages that
     * identity is served; a desktop engine presenting its own is served
     * other pages — measured 2026-11-30, with the engine's own identity
     * Novel Updates' reading-list page has no table for listPageJs to read,
     * and its live search answers with a page instead of results. So an
     * identity that is not a phone's becomes this one on every host, and
     * Cloudflare's clearance is bound to it everywhere, hidden sessions and
     * on-screen pages alike. Bump the Chrome version when the phone's
     * WebView moves on.
     */
    const val MOBILE_CHROME_UA =
        "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/157.0.8103.50 Mobile Safari/537.36"

    /**
     * The User-Agent to load [url] with — desktop Chrome on those hosts, a
     * mobile one everywhere else. [current] is the browser's own: the
     * Android WebView's is kept (cleaned), since it already says Mobile;
     * a desktop engine's does not, and is replaced.
     */
    fun uaFor(url: String, current: String): String {
        if (wantsDesktopChrome(url)) return CHROME_DESKTOP_UA
        val cleaned = chromeMobileUserAgent(current)
        return if (cleaned.contains("Mobile")) cleaned else MOBILE_CHROME_UA
    }

    /** True for a host on the never-load list, or a subdomain of one. */
    fun isProhibited(host: String): Boolean =
        host.isNotBlank() && PROHIBITED_HOSTS.any { host == it || host.endsWith(".$it") }
}
