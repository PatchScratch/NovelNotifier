package com.patchscratch.novelnotifier.companion

import java.io.File
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The check that keeps a second copy of the companion from starting a second
 * Chromium on the first one's profile: Chromium's profile lock, read as "a
 * live process other than this one" — and as nothing when the lock is this
 * process's own, a dead process's, or not a lock at all.
 */
class BrowserEngineTest {

    @get:Rule val temporaryFolder = TemporaryFolder()

    private fun lock(target: String): File {
        val cache = File(temporaryFolder.root, "cache").apply { mkdirs() }
        return Files.createSymbolicLink(File(cache, "SingletonLock").toPath(), Paths.get(target)).toFile()
    }

    private fun linuxOnly() = assumeTrue(!System.getProperty("os.name").lowercase().contains("win"))

    @Test
    fun noProfileNoOneHoldsIt() {
        assertNull(BrowserEngine.profileHeldByAnother(temporaryFolder.root))
        temporaryFolder.newFolder("cache")
        assertNull("a profile without a lock", BrowserEngine.profileHeldByAnother(temporaryFolder.root))
    }

    @Test
    fun aLockThatIsNotALinkIsNoLock() {
        linuxOnly()
        val cache = File(temporaryFolder.root, "cache").apply { mkdirs() }
        File(cache, "SingletonLock").writeText("wayney-Aspire-A515-45-1929511")
        assertNull(BrowserEngine.profileHeldByAnother(temporaryFolder.root))
    }

    @Test
    fun thisProcesssOwnLockIsNoOneElses() {
        linuxOnly()
        val me = ProcessHandle.current().pid()
        lock("some-host-with-dashes-$me")
        assertNull(BrowserEngine.profileHeldByAnother(temporaryFolder.root))
    }

    @Test
    fun aLiveProcesssLockNamesItAndADeadOnesNamesNoOne() {
        linuxOnly()
        val other = ProcessBuilder("sleep", "30").start()
        try {
            // The host's name may hold dashes of its own: the pid is what follows the last one.
            lock("wayney-Aspire-A515-45-${other.pid()}")
            assertEquals(other.pid(), BrowserEngine.profileHeldByAnother(temporaryFolder.root))
        } finally {
            other.destroy()
            other.waitFor()
        }
        assertNull("a lock left behind by a process that is gone", BrowserEngine.profileHeldByAnother(temporaryFolder.root))
    }

    @Test
    fun aLinkNamingNoPidIsNoOne() {
        linuxOnly()
        lock("wayney-Aspire-A515-no-pid")
        assertNull(BrowserEngine.profileHeldByAnother(temporaryFolder.root))
    }
}
