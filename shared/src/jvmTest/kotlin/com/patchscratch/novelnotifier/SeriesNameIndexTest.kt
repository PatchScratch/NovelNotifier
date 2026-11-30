package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The notes that tell a hash-named file or folder whose it is: noted once,
 * read back by the next process over the same folder, and never taken for a
 * series when the file is not one.
 */
class SeriesNameIndexTest {

    private fun withIndex(test: (SeriesNameIndex, File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-series-names-" + System.nanoTime()).apply { mkdirs() }
        try {
            test(SeriesNameIndex(dir), dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aSeriesIsNotedOnceHoweverOftenItIsResolved() = withIndex { index, dir ->
        val url = "https://www.novelupdates.com/series/slayers/"
        assertTrue(index.remember(url))
        assertFalse(index.remember(url))
        // Another reader of the same folder — the next app start — knows it too.
        assertFalse(SeriesNameIndex(dir).remember(url))
        assertEquals(mapOf(SeriesNameIndex.hashOf(url) to url), index.all())
    }

    @Test
    fun theHashIsTheStoresOwnNaming() {
        // A negative hash prints as the unsigned 32-bit number, as the stored books' names do.
        val key = "locallib://series/1"
        assertEquals(key.hashCode().toUInt().toString(), SeriesNameIndex.hashOf(key))
        assertEquals("hello".hashCode().toUInt().toString(), SeriesNameIndex.hashOf("hello"))
    }

    @Test
    fun anEmptyOrForeignFileIsNoSeries() = withIndex { index, dir ->
        File(dir, "123").writeText("")
        File(dir, "456").writeText("some key whose hash is not 456")
        File(dir, "sub").mkdir()
        assertTrue(index.all().isEmpty())
    }
}
