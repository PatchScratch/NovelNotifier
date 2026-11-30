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

    /** The User-Agent to load [url] with — desktop Chrome on those hosts, the cleaned mobile one elsewhere. */
    fun uaFor(url: String, current: String): String =
        if (wantsDesktopChrome(url)) CHROME_DESKTOP_UA else chromeMobileUserAgent(current)

    /** True for a host on the never-load list, or a subdomain of one. */
    fun isProhibited(host: String): Boolean =
        host.isNotBlank() && PROHIBITED_HOSTS.any { host == it || host.endsWith(".$it") }
}
