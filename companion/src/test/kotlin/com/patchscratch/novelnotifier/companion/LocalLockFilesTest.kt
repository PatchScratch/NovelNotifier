package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.LockFiles
import com.patchscratch.novelnotifier.RemovedLines
import com.patchscratch.novelnotifier.SeriesNameIndex
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The lock files of this computer's library: the phone's files, in the
 * phone's layout, under the companion's home.
 */
class LocalLockFilesTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun lockFilesLiveUnderTheHomeInThePhonesLayoutAndSurviveASession() {
        val home = temporaryFolder.newFolder("home")
        val locks = LocalLockFiles(home)
        val key = LocalLockFiles.keyOf(LocalLibrary.Series("abc123", "Slayers", emptyList(), ""))

        // the phone's own key scheme, so a layer reads the same on both
        assertEquals("locallib://series/abc123", key)
        // a look creates nothing
        assertEquals("", locks.read(key, LockFiles.PROMPT))
        assertFalse(File(home, "xlate").exists())

        assertTrue(locks.write(key, LockFiles.GLOSSARY, "アナベル = Anabel"))
        // the same text is no write, and no bump for the editor to reload on
        assertFalse(locks.write(key, LockFiles.GLOSSARY, "アナベル = Anabel"))
        assertEquals(1, locks.revision)
        // xlate/<hash of the key>/glossary.txt, and the global layer at the root
        assertEquals(File(home, "xlate/${SeriesNameIndex.hashOf(key)}/glossary.txt"), locks.file(key, LockFiles.GLOSSARY))
        assertEquals(File(home, "xlate/${LockFiles.PROMPT}"), locks.file("", LockFiles.PROMPT))
        locks.write("", LockFiles.PROMPT, "persona")

        // the next session over the same home reads them back
        val again = LocalLockFiles(home)
        assertEquals("アナベル = Anabel", again.read(key, LockFiles.GLOSSARY))
        assertEquals("persona", again.read("", LockFiles.PROMPT))

        // what a deleted glossary line was is remembered beside the file, as on the phone
        locks.write(key, LockFiles.GLOSSARY, "アナベル = Anabel\nヨハン = Johanna")
        locks.write(key, LockFiles.GLOSSARY, "ヨハン = Johanna")
        assertEquals(setOf("アナベル = Anabel"), RemovedLines.read(locks.file(key, LockFiles.GLOSSARY)))

        // and a conflict copy in the layer is found
        assertTrue(locks.conflictCopies(key).isEmpty())
        File(locks.file(key, LockFiles.GLOSSARY).parentFile, "prompt.conflict-20261130-120000.txt").writeText("older")
        assertEquals(1, locks.conflictCopies(key).size)
        assertTrue(locks.conflictCopies("").isEmpty())
    }

    @Test
    fun aConflictCopyIsNamedByItsFileAndTimeAndMergesByTheRules() {
        val home = temporaryFolder.newFolder("home")
        val locks = LocalLockFiles(home)
        // the name says which file, and when
        assertEquals("prompt.txt", LocalLockFiles.fileOf("prompt.conflict-20261130-120000.txt"))
        assertEquals("glossary.txt", LocalLockFiles.fileOf("glossary.conflict-20261130-120000-2.txt"))
        val kept = LocalLockFiles.keptAt("glossary.conflict-20261130-120000-2.txt")
        assertEquals("2026-11-30 12:00:00", java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.ROOT).format(java.util.Date(kept!!)))
        assertEquals(null, LocalLockFiles.keptAt("glossary.txt"))

        // a glossary: the copy's lines that ours lacks join at the end — and a line deleted here stays out
        locks.write("", LockFiles.GLOSSARY, "a\nb")
        locks.write("", LockFiles.GLOSSARY, "a")
        val copy = File(home, "xlate/glossary.conflict-20261130-120000.txt").apply { writeText("a\nb\nc") }
        assertEquals("a\nc", locks.mergedText("", LockFiles.GLOSSARY, copy))
        // a prompt is a whole file: the current text is what stands
        locks.write("", LockFiles.PROMPT, "ours")
        val older = File(home, "xlate/prompt.conflict-20261130-120000.txt").apply { writeText("theirs") }
        assertEquals("ours", locks.mergedText("", LockFiles.PROMPT, older))
    }

    @Test
    fun resolvingACopyWritesTheResultOrKeepsTheFileAndTheCopyGoes() {
        val home = temporaryFolder.newFolder("home")
        val locks = LocalLockFiles(home)
        locks.write("", LockFiles.GLOSSARY, "a")
        val glossary = File(home, "xlate/glossary.conflict-20261130-120000.txt").apply { writeText("a\nz") }
        locks.write("", LockFiles.PROMPT, "ours")
        val prompt = File(home, "xlate/prompt.conflict-20261130-120000.txt").apply { writeText("theirs") }
        assertEquals(2, locks.conflictCopies("").size)

        // the result as written, then the copy is gone and the write was noted (the revision moved)
        val before = locks.revision
        locks.resolve("", LockFiles.GLOSSARY, glossary, "a\nz")
        assertEquals("a\nz", locks.read("", LockFiles.GLOSSARY))
        assertFalse(glossary.exists())
        // noted, so an open editor reloads and the sync hands the result to the phone
        assertTrue(locks.revision > before)
        // null keeps the file as it stands
        locks.resolve("", LockFiles.PROMPT, prompt, null)
        assertEquals("ours", locks.read("", LockFiles.PROMPT))
        assertFalse(prompt.exists())
        assertTrue(locks.conflictCopies("").isEmpty())
    }
}
