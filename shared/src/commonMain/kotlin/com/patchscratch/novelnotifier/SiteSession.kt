package com.patchscratch.novelnotifier

/**
 * Did a request for a logged-in page come back as the site's login screen?
 *
 * A saved "logged in" flag only says that a login once succeeded. The site
 * decides: its session cookie expires on its own schedule and nothing in
 * the cookie jar announces it. So every sync that needs the session asks
 * this of the URL it actually landed on, and a "yes" retires the flag —
 * the rule Kakuyomu already lived by, now the others' too.
 *
 * (Tablet, 2026-11-29: Syosetu's session had expired weeks earlier and the
 * app kept showing "Log out of Syosetu" over an empty library, because the
 * bookmark sync fetched the login page and read it as "no bookmarks".)
 */
object SiteSession {

    /** Syosetu: the bookmark pages (syosetu.com/favnovelmain/…) 302 to /login/input/. */
    fun syosetuLoginBounce(url: String): Boolean = isLoginPath(url, "syosetu.com")

    /** AlphaPolis: /mypage/… 302s to /login when the session is gone. */
    fun alphapolisLoginBounce(url: String): Boolean = isLoginPath(url, "alphapolis.co.jp")

    /**
     * [url] is a page of [domain] (itself or a subdomain) under /login —
     * the page itself or something beneath it (/login/input/). A path that
     * merely starts with the word (/loginhelp) is not a login page.
     */
    private fun isLoginPath(url: String, domain: String): Boolean {
        val m = Regex("""^[a-z][a-z0-9+.-]*://([^/?#]+)([^?#]*)""", RegexOption.IGNORE_CASE).find(url)
            ?: return false
        val host = m.groupValues[1].lowercase()
        val path = m.groupValues[2].trimEnd('/')
        val onSite = host == domain || host.endsWith(".$domain")
        return onSite && (path == "/login" || path.startsWith("/login/"))
    }
}
