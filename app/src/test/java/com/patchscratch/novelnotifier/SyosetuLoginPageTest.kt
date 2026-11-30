package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sign-in flow's pages. The verification-code step is the one that
 * must never be taken for success: on 2026-11-29 the login screen closed on
 * it three times, before the code could be typed.
 */
class SyosetuLoginPageTest {

    @Test
    fun `the verification-code page is a step, not a success`() {
        // The page the S20+ was closed on three times, 2026-11-29 (the
        // token in the path is spent; same shape, placeholder value).
        val url = "https://syosetu.com/user2stepauth/input/authtoken/Ab3dEfGh1jKlMn0p/"
        assertEquals(SyosetuLoginPage.VERIFICATION, syosetuLoginPage(url))
        // …though it sits on the site's own domain and off /login — the
        // two facts the old rule went by, which is why it said "signed in".
        assertTrue("the old rule no longer explains the bug", url.contains("syosetu.com") && !url.contains("/login"))
    }

    @Test
    fun `the form and its POST target are the form`() {
        assertEquals(SyosetuLoginPage.FORM, syosetuLoginPage("https://syosetu.com/login/input/"))
        assertEquals(SyosetuLoginPage.FORM, syosetuLoginPage("https://syosetu.com/login/input/?redirectlink=%2Ffavnovelmain%2Flist%2F"))
        assertEquals(SyosetuLoginPage.FORM, syosetuLoginPage("https://syosetu.com/login/login/"))
    }

    @Test
    fun `every other page of the site is just a page`() {
        assertEquals(SyosetuLoginPage.OTHER, syosetuLoginPage("https://syosetu.com/"))
        assertEquals(SyosetuLoginPage.OTHER, syosetuLoginPage("https://syosetu.com/favnovelmain/list/"))
        assertEquals(SyosetuLoginPage.OTHER, syosetuLoginPage("https://ncode.syosetu.com/n2110nb/1/"))
    }

    @Test
    fun `the log never carries a verification token or a query`() {
        assertEquals(
            "https://syosetu.com/user2stepauth/input/authtoken/…/",
            syosetuLoginUrlForLog("https://syosetu.com/user2stepauth/input/authtoken/Ab3dEfGh1jKlMn0p/")
        )
        assertEquals(
            "https://syosetu.com/login/input/",
            syosetuLoginUrlForLog("https://syosetu.com/login/input/?redirectlink=%2Ffavnovelmain%2Flist%2F&redirecthash=abc")
        )
        val logged = syosetuLoginUrlForLog("https://syosetu.com/user2stepauth/input/authtoken/Ab3dEfGh1jKlMn0p/")
        assertFalse(logged.contains("Ab3dEfGh1jKlMn0p"))
        assertEquals("https://syosetu.com/favnovelmain/list/", syosetuLoginUrlForLog("https://syosetu.com/favnovelmain/list/"))
    }
}
