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
}
