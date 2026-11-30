package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Test

/** The search term's URL encoding — what Android's Uri.encode(String) gave the search. */
class EncodeQueryTest {

    @Test
    fun `letters, digits and the unreserved marks stay`() {
        assertEquals("Slayers-vol_3!.~'()*", encodeQuery("Slayers-vol_3!.~'()*"))
    }

    @Test
    fun `everything else is its UTF-8 bytes`() {
        assertEquals("Failure%20to%20Transition%3F", encodeQuery("Failure to Transition?"))
        assertEquals("%26%3D%2B%2C%23", encodeQuery("&=+,#"))
        assertEquals("%E7%95%B0%E8%BB%A2", encodeQuery("異転"))
        assertEquals("%F0%9F%93%96", encodeQuery("📖"))
        assertEquals("", encodeQuery(""))
    }
}
