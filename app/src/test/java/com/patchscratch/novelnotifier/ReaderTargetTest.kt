package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * A reading session's lock-file key follows the series it belongs to, which
 * is not always the key its chapters are stored under.
 */
class ReaderTargetTest {
    private val chapters = listOf(Release(chapter = "1", group = "", date = "", url = "locallib://b1/0"))

    @Test
    fun `a session with no separate lock key uses its own series`() {
        val target = ReaderTarget("T", "https://ncode.syosetu.com/n2110n/", chapters, 0)
        assertEquals("https://ncode.syosetu.com/n2110n/", target.lockKey)
    }

    @Test
    fun `a library volume keeps its storage key and takes its series lock key`() {
        val target = ReaderTarget("Vol 1", "locallib://b1", chapters, 0, lockSeriesKey = "locallib://series/s1")
        assertEquals("locallib://b1", target.seriesUrl)
        assertEquals("locallib://series/s1", target.lockKey)
    }
}
