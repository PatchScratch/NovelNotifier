package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Which identity a load presents. The phone's WebView keeps its own (the
 * pages the scrapers were written against); a desktop engine's is replaced
 * by the same kind of mobile Chrome, since the desktop pages broke the
 * scrapers (measured 2026-11-30).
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
    fun `a desktop engine's identity becomes the mobile Chrome`() {
        assertEquals(SitePolicy.MOBILE_CHROME_UA, SitePolicy.uaFor(nu, desktopEngine))
        // and stays there once set: the cleaned mobile identity is a phone's
        assertEquals(SitePolicy.MOBILE_CHROME_UA, SitePolicy.uaFor(nu, SitePolicy.MOBILE_CHROME_UA))
    }

    @Test
    fun `the hosts that check for desktop Chrome still get it`() {
        assertEquals(SitePolicy.CHROME_DESKTOP_UA, SitePolicy.uaFor("https://www.literaturecity.com/series/x/", webView))
        assertEquals(SitePolicy.CHROME_DESKTOP_UA, SitePolicy.uaFor("https://literaturecity.com/", desktopEngine))
    }

    @Test
    fun `an empty identity still falls back to a mobile one`() {
        val ua = SitePolicy.uaFor(nu, "")
        assertTrue(ua.contains("Mobile"))
        assertTrue(ua.contains("Android"))
    }
}
