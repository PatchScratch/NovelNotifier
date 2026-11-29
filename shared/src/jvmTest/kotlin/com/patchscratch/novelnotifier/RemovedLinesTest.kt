package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * What a device deleted from a line-merged lock file is remembered beside it,
 * so a merge can leave it out.
 */
class RemovedLinesTest {

    private val original = "keep\nfirst\nsecond"

    private fun withDir(test: (File, File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-removed-" + System.nanoTime()).apply { mkdirs() }
        try {
            val lock = File(dir, "glossary.txt").apply { writeText(original) }
            RemovedLines.update(lock, "", original)   // the file's first write deletes nothing
            assertTrue(RemovedLines.read(lock).isEmpty())
            test(dir, lock)
        } finally {
            dir.deleteRecursively()
        }
    }

    /** The file is rewritten as [next] says, and that is told. */
    private fun rewrite(lock: File, next: String) {
        val previous = lock.readText()
        lock.writeText(next)
        RemovedLines.update(lock, previous, next)
    }

    @Test
    fun aDeletedLineIsRememberedBesideTheFile() = withDir { dir, lock ->
        rewrite(lock, "keep\nsecond")
        assertEquals(setOf("first"), RemovedLines.read(lock))
        assertTrue(File(dir, "glossary.txt.removed").isFile)
        // appending deletes nothing
        rewrite(lock, "keep\nsecond\nthird")
        assertEquals(setOf("first"), RemovedLines.read(lock))
    }

    @Test
    fun aRunOfBackspacesRemembersTheLinesTheRunStartedFrom() = withDir { _, lock ->
        // The user holds backspace until only the first line is left: one
        // character less with every keystroke, each one a rewrite.
        while (lock.readText() != "keep") rewrite(lock, lock.readText().dropLast(1))
        // the two lines whole — not the remnants the run left on the way
        assertEquals(setOf("first", "second"), RemovedLines.read(lock))
    }

    @Test
    fun aLineEditedAwayIsRememberedToo() = withDir { _, lock ->
        rewrite(lock, "keep\nfirst!\nsecond")
        assertEquals(setOf("first"), RemovedLines.read(lock))
    }

    @Test
    fun aLineWrittenAgainIsForgotten() = withDir { dir, lock ->
        rewrite(lock, "keep\nsecond")
        assertEquals(setOf("first"), RemovedLines.read(lock))
        rewrite(lock, original)
        assertTrue(RemovedLines.read(lock).isEmpty())
        assertFalse(File(dir, "glossary.txt.removed").exists())
    }

    @Test
    fun theMemoryIsBounded() = withDir { _, lock ->
        repeat(RemovedLines.CAP + 50) { i -> rewrite(lock, "keep\nline $i") }
        assertEquals(RemovedLines.CAP, RemovedLines.read(lock).size)
    }
}
