package com.patchscratch.novelnotifier

/**
 * Platform-neutral cookie bridge for headless HTTP clients (`HttpURLConnection`)
 * that need to share session cookies with the embedded browser (`WebView` on
 * Android, JCEF `CefCookieManager` on Desktop).
 *
 * Each platform registers [reader] and [clearer] once at startup. Calling [get]
 * before registration (for example in unit tests without a browser) safely
 * returns `null`.
 */
object SiteCookies {
    /** Blocking cookie header reader for a URL (returns `"a=1; b=2"` or `null`). */
    @Volatile
    var reader: (String) -> String? = { null }

    /** Clears stored cookies for a URL (used on sign-out). */
    @Volatile
    var clearer: (String) -> Unit = {}

    /** Returns the `Cookie` header value for [url], or `null` if none / unavailable. */
    fun get(url: String): String? = runCatching { reader(url) }.getOrNull()?.takeIf { it.isNotBlank() }

    /** Removes cookies for [url] in the platform's cookie jar. */
    fun clear(url: String) {
        runCatching { clearer(url) }
    }
}
