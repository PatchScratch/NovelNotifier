package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which identity a load presents: the browser's own, cleaned of the WebView
 * token — the Android WebView's on the phone, the engine's on the desktop —
 * except the hosts that insist on desktop Chrome.
 */
class SitePolicyTest {

    private val nu = "https://www.novelupdates.com/reading-list/"
    private val webView =
        "Mozilla/5.0 (Linux; Android 13; SM-G986B) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/157.0.8103.50 Mobile Safari/537.36"
    private val desktopEngine =
        "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"

    @Test
    fun `the phone's WebView identity is kept, cleaned`() {
        assertEquals(webView, SitePolicy.uaFor(nu, webView))
        assertEquals(webView, SitePolicy.uaFor(nu, webView.replace("SM-G986B)", "SM-G986B; wv)")))
    }

    @Test
    fun `the desktop engine's identity is kept as it is`() {
        assertEquals(desktopEngine, SitePolicy.uaFor(nu, desktopEngine))
        assertEquals(desktopEngine, SitePolicy.uaFor(nu, desktopEngine.replace("x86_64)", "x86_64; wv)")))
    }

    @Test
    fun `the hosts that check for desktop Chrome still get it`() {
        assertEquals(SitePolicy.CHROME_DESKTOP_UA, SitePolicy.uaFor("https://www.literaturecity.com/series/x/", webView))
        assertEquals(SitePolicy.CHROME_DESKTOP_UA, SitePolicy.uaFor("https://literaturecity.com/", desktopEngine))
    }

    @Test
    fun `an empty identity falls back to a mobile one`() {
        val ua = SitePolicy.uaFor(nu, "")
        assertTrue(ua.contains("Mobile"))
        assertTrue(ua.contains("Android"))
    }
}
