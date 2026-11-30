package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** The lock files at the file level, as the phone and the desktop both use them. */
class LockFilesTest {

    private fun withDir(test: (File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-lockfiles-" + System.nanoTime()).apply { mkdirs() }
        try { test(dir) } finally { dir.deleteRecursively() }
    }

    /** What a line-merged file loses is remembered beside it; the prompt is a whole file and gets nothing. */
    @Test
    fun aGlossaryRemembersTheLinesItLoses() = withDir { dir ->
        val glossary = File(dir, LockFiles.GLOSSARY)
        assertTrue(LockFiles.write(glossary, "a\nb\nc"))
        // the same text again is no write, and no memory
        assertFalse(LockFiles.write(glossary, "a\nb\nc"))
        assertTrue(LockFiles.write(glossary, "a\nc"))
        assertEquals(setOf("b"), RemovedLines.read(glossary))
        LockFiles.appendDeduped(glossary, listOf("c", "d"))
        assertEquals("a\nc\nd", glossary.readText())
        assertEquals(setOf("b"), RemovedLines.read(glossary))
    }

    @Test
    fun aPromptIsAWholeFileAndRemembersNothing() = withDir { dir ->
        val prompt = File(dir, LockFiles.PROMPT)
        LockFiles.write(prompt, "line one\nline two")
        LockFiles.write(prompt, "line one")
        assertEquals("line one", prompt.readText())
        assertTrue(RemovedLines.read(prompt).isEmpty())
        assertFalse(File(dir, "prompt.txt.removed").exists())
    }

    @Test
    fun appendDedupedSkipsTheLinesAlreadyThere() = withDir { dir ->
        val f = File(dir, LockFiles.GLOSSARY)
        f.writeText("アナベル = Anabel")
        LockFiles.appendDeduped(f, listOf("アナベル = Anabel", "ヨハン = Johanna", ""))
        assertEquals("アナベル = Anabel\nヨハン = Johanna", f.readText().trim())
        assertEquals(0, LockFiles.appendDeduped(f, listOf("ヨハン = Johanna")))
        assertEquals("アナベル = Anabel\nヨハン = Johanna", f.readText().trim())
    }

    @Test
    fun aWriteIsWholeAndSkipsWhatIsAlreadyThere() = withDir { dir ->
        val f = File(dir, LockFiles.PROMPT)
        assertTrue(LockFiles.write(f, "persona"))
        // the same text is not a change: nothing to journal, nothing to bump
        assertFalse(LockFiles.write(f, "persona"))
        assertTrue(LockFiles.write(f, "persona two"))
        assertEquals("persona two", f.readText())
        // atomic: the temp file is gone afterwards
        assertEquals(listOf("prompt.txt"), f.parentFile!!.list()!!.toList())
        assertEquals(2, LockFiles.appendDeduped(f, listOf("a", "b")))
    }

    @Test
    fun aLayerLivesUnderItsKeysHashAndTheGlobalOneUnderTheRoot() = withDir { dir ->
        val key = "locallib://series/abc"
        assertEquals(File(dir, SeriesNameIndex.hashOf(key)), LockFiles.layerDir(dir, key))
        assertEquals(dir, LockFiles.layerDir(dir, ""))
        // a look creates nothing
        assertTrue(LockFiles.present(LockFiles.layerDir(dir, key)).isEmpty())
        assertFalse(LockFiles.layerDir(dir, key).exists())
        // a write makes the layer, and the look names what it holds
        LockFiles.write(File(LockFiles.layerDir(dir, key), LockFiles.VOICES), "ヨハン: gruff")
        assertEquals(listOf(LockFiles.VOICES), LockFiles.present(LockFiles.layerDir(dir, key)))
        assertEquals("", LockFiles.read(File(LockFiles.layerDir(dir, key), LockFiles.PROMPT)))
    }

    @Test
    fun aConflictCopyIsNamedByItsTimeAndNeverOverAnEarlierLoser() = withDir { dir ->
        val at = 1_700_000_000_000L
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(at))
        val first = LockFiles.conflictName("prompt.txt", at) { !File(dir, it).exists() }
        assertEquals("prompt.conflict-$stamp.txt", first)
        assertTrue(LockFiles.isConflictCopy(first))
        // the same second again: a number, never the earlier loser's name
        LockFiles.write(File(dir, first), "older")
        assertEquals("prompt.conflict-$stamp-2.txt", LockFiles.conflictName("prompt.txt", at) { !File(dir, it).exists() })
        // among a layer's files only the copies are
        LockFiles.write(File(dir, LockFiles.PROMPT), "winner")
        assertEquals(listOf(first), LockFiles.conflictCopies(dir).map { it.name })
        assertFalse(LockFiles.isConflictCopy(LockFiles.PROMPT))
    }
}
