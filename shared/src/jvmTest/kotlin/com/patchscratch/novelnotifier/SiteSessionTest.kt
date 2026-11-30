package com.patchscratch.novelnotifier

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The login-bounce verdict ends a "logged in" state, so a false "yes" logs
 * a working user out and a false "no" leaves them stuck on an empty list.
 * Both directions are pinned per site.
 */
class SiteSessionTest {

    // --- Syosetu -------------------------------------------------------------------

    @Test
    fun `syosetu - the bookmark page's login redirect is a bounce`() {
        // The exact landing seen on the tablet, 2026-11-29.
        assertTrue(
            SiteSession.syosetuLoginBounce(
                "https://syosetu.com/login/input/?redirectlink=%2Ffavnovelmain%2Flist%2F&redirecthash=abc"
            )
        )
        assertTrue(SiteSession.syosetuLoginBounce("https://syosetu.com/login"))
        assertTrue(SiteSession.syosetuLoginBounce("https://syosetu.com/login/"))
        assertTrue(SiteSession.syosetuLoginBounce("https://novel18.syosetu.com/login/input/"))
    }

    @Test
    fun `syosetu - a bookmark page that answered is not a bounce`() {
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com/favnovelmain/list/"))
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com/favnovelmain/list/?nowcategory=1&order=updated_at"))
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com/favnovelmain/updateinput/useridfavncode/12_34/"))
    }

    @Test
    fun `syosetu - content pages and look-alike paths are not a bounce`() {
        assertFalse(SiteSession.syosetuLoginBounce("https://ncode.syosetu.com/n2110nb/1/"))
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com/loginhelp/"))
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com/novel/login-success-story/"))
    }

    // --- AlphaPolis ----------------------------------------------------------------

    @Test
    fun `alphapolis - the mypage login redirect is a bounce`() {
        // Verified logged out, 2026-11-29: 302 → https://www.alphapolis.co.jp/login
        assertTrue(SiteSession.alphapolisLoginBounce("https://www.alphapolis.co.jp/login"))
        assertTrue(SiteSession.alphapolisLoginBounce("https://www.alphapolis.co.jp/login?back=1"))
        assertTrue(SiteSession.alphapolisLoginBounce("https://alphapolis.co.jp/login/"))
    }

    @Test
    fun `alphapolis - the bookshelf itself is not a bounce`() {
        assertFalse(SiteSession.alphapolisLoginBounce("https://www.alphapolis.co.jp/mypage/favorite/index/novel"))
        assertFalse(SiteSession.alphapolisLoginBounce("https://www.alphapolis.co.jp/mypage/favorite/index"))
        assertFalse(SiteSession.alphapolisLoginBounce("https://www.alphapolis.co.jp/novel/195605754/55093625"))
    }

    // --- both: hosts and shapes ----------------------------------------------------

    @Test
    fun `a login page on some other site is not ours to judge`() {
        // A cross-site redirect carries no verdict — and must never retire
        // a session over a page the site did not serve.
        assertFalse(SiteSession.syosetuLoginBounce("https://example.com/login/input/"))
        assertFalse(SiteSession.alphapolisLoginBounce("https://example.com/login"))
        // A domain that merely ends in the same letters is another site.
        assertFalse(SiteSession.syosetuLoginBounce("https://notsyosetu.com/login/input/"))
        assertFalse(SiteSession.alphapolisLoginBounce("https://evil-alphapolis.co.jp/login"))
        // …and a subdomain of an attacker's registration is too.
        assertFalse(SiteSession.syosetuLoginBounce("https://syosetu.com.example.org/login/input/"))
    }

    @Test
    fun `host case is ignored`() {
        assertTrue(SiteSession.syosetuLoginBounce("https://SYOSETU.COM/login/input/"))
        assertTrue(SiteSession.alphapolisLoginBounce("HTTPS://WWW.ALPHAPOLIS.CO.JP/login"))
    }

    @Test
    fun `anything that is not a URL says nothing`() {
        for (bad in listOf("", "login", "/login/input/", "syosetu.com/login", "https://", "content://x/login")) {
            assertFalse("'$bad'", SiteSession.syosetuLoginBounce(bad))
            assertFalse("'$bad'", SiteSession.alphapolisLoginBounce(bad))
        }
    }

    // --- the two sites do not answer for each other ---------------------------------

    @Test
    fun `each site judges only its own pages`() {
        assertFalse(SiteSession.syosetuLoginBounce("https://www.alphapolis.co.jp/login"))
        assertFalse(SiteSession.alphapolisLoginBounce("https://syosetu.com/login/input/"))
    }
}
