package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * One set of lock files per series, whichever door it was opened through.
 * Before this, a library volume read from its own page and the same volume
 * translated from its series page kept two different prompt/glossary files.
 */
class TranslationKeysTest {

    @Test
    fun `a volume that belongs to a series takes the series lock key`() {
        val volume = TranslationKeys.libraryVolume("b1")
        val series = TranslationKeys.librarySeries("s1")
        assertEquals(series, TranslationKeys.lockKey(volume, series))
    }

    @Test
    fun `a volume that belongs to no series keeps its own key`() {
        val volume = TranslationKeys.libraryVolume("b1")
        assertEquals(volume, TranslationKeys.lockKey(volume, ""))
    }

    @Test
    fun `a site series is its own key`() {
        val url = "https://ncode.syosetu.com/n2110n/"
        assertEquals(url, TranslationKeys.lockKey(url, ""))
        assertEquals(url, TranslationKeys.lockKey(url, url))
    }

    @Test
    fun `a series key is never mistaken for a volume key`() {
        assertTrue(TranslationKeys.isLibrarySeries(TranslationKeys.librarySeries("s1")))
        assertFalse(TranslationKeys.isLibrarySeries(TranslationKeys.libraryVolume("b1")))
        assertTrue(TranslationKeys.isLibrary(TranslationKeys.libraryVolume("b1")))
        assertFalse(TranslationKeys.isLibrary("https://kakuyomu.jp/works/1"))
    }
}
