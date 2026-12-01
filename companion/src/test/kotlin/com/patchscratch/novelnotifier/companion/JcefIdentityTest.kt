package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.SitePolicy
import org.junit.Assert.assertEquals
import org.junit.Test

class JcefIdentityTest {

    @Test
    fun `the desktop presents the engine's own identity, the one the check has let through`() {
        val engine = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"
        assertEquals(engine, SitePolicy.uaFor("https://www.novelupdates.com/", engine))
        assertEquals(engine, SitePolicy.uaFor("https://www.novelupdates.com/", engine.replace("x86_64)", "x86_64; wv)")))
    }
}
