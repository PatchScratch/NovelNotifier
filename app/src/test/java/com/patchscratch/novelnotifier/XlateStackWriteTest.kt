package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a lock file loses is remembered beside it — for the files that merge
 * by lines; the prompt is a whole file and gets nothing.
 */
class XlateStackWriteTest {

    private fun withDir(test: (File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-xlate-" + System.nanoTime()).apply { mkdirs() }
        try { test(dir) } finally { dir.deleteRecursively() }
    }

    @Test
    fun aGlossaryRemembersTheLinesItLoses() = withDir { dir ->
        val glossary = File(dir, "glossary.txt")
        assertTrue(XlateStack.write(glossary, "a\nb\nc"))
        assertTrue(File(dir, "glossary.txt").isFile)
        // the same text again is no write, and no memory
        assertFalse(XlateStack.write(glossary, "a\nb\nc"))
        assertTrue(XlateStack.write(glossary, "a\nc"))
        assertEquals(setOf("b"), RemovedLines.read(glossary))
        XlateStack.appendDeduped(glossary, listOf("c", "d"))
        assertEquals("a\nc\nd", glossary.readText())
        assertEquals(setOf("b"), RemovedLines.read(glossary))
    }

    @Test
    fun aPromptIsAWholeFileAndRemembersNothing() = withDir { dir ->
        val prompt = File(dir, "prompt.txt")
        XlateStack.write(prompt, "line one\nline two")
        XlateStack.write(prompt, "line one")
        assertEquals("line one", prompt.readText())
        assertTrue(RemovedLines.read(prompt).isEmpty())
        assertFalse(File(dir, "prompt.txt.removed").exists())
    }
}
