package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.SitePolicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The client hints that go with the mobile identity a hidden or painted session presents. */
class JcefIdentityTest {

    @Test
    fun `the mobile identity carries matching client hints`() {
        val meta = JcefSession.mobileMetadata(SitePolicy.MOBILE_CHROME_UA)!!
        assertEquals("Android", meta.getString("platform"))
        assertTrue(meta.getBoolean("mobile"))
        assertEquals("Pixel 8", meta.getString("model"))
        assertEquals("157", meta.getJSONArray("brands").getJSONObject(1).getString("version"))
        val chrome = Regex("""Chrome/(\d+(?:\.\d+)*)""").find(SitePolicy.MOBILE_CHROME_UA)!!.groupValues[1]
        assertEquals(chrome, meta.getJSONArray("fullVersionList").getJSONObject(2).getString("version"))
        assertEquals("8", meta.getJSONArray("brands").getJSONObject(0).getString("version")) // the GREASE brand first
    }

    @Test
    fun `any other identity has none`() {
        assertNull(JcefSession.mobileMetadata("Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"))
        assertNull(JcefSession.mobileMetadata(""))
    }

    @Test
    fun `the policy sends a desktop engine to the mobile identity and keeps a phone's`() {
        val phone = "Mozilla/5.0 (Linux; Android 13; SM-G986B) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/157.0.8103.50 Mobile Safari/537.36"
        val engine = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"
        assertEquals(SitePolicy.MOBILE_CHROME_UA, SitePolicy.uaFor("https://www.novelupdates.com/", engine))
        assertEquals(phone, SitePolicy.uaFor("https://www.novelupdates.com/", phone))
        assertFalse(SitePolicy.MOBILE_CHROME_UA.contains("; wv"))
    }
}
