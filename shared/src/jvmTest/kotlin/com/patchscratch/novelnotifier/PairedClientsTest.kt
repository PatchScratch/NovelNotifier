package com.patchscratch.novelnotifier

import java.io.File
import java.security.SecureRandom
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The desktops paired with a phone: one token each, kept whole-or-nothing,
 * revoked one at a time, their presence noted no oftener than a minute.
 */
class PairedClientsTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var file: File
    private val random = SecureRandom().apply { setSeed(11L) }

    @org.junit.Before
    fun setUp() {
        file = File(tmp.newFolder(), "lan_clients.json")
    }

    @Test
    fun anIssuedClientIsKeptWithATokenOfItsOwn() {
        val mint = PairedClients(file).issue("Wayne's Mint", now = 1000L, random = random)
        val laptop = PairedClients(file).issue("Laptop", now = 2000L, random = random)

        assertNotEquals("one desktop, one token", mint.token, laptop.token)
        assertTrue(Pairing.isToken(mint.token))
        // Another instance on the same file — the app's next start — sees both.
        assertEquals(listOf(mint, laptop), PairedClients(file).all())
    }

    @Test
    fun revokeRemovesOneAndLeavesTheOthers() {
        val clients = PairedClients(file)
        val mint = clients.issue("Mint", random = random)
        val laptop = clients.issue("Laptop", random = random)

        clients.remove(mint.id)

        assertEquals(listOf(laptop.id), PairedClients(file).all().map { it.id })
    }

    @Test
    fun aTokenFindsItsDesktopAndNothingElse() {
        val clients = PairedClients(file)
        val mint = clients.issue("Mint", random = random)
        assertEquals(mint, clients.byToken(mint.token))
        assertNull(clients.byToken(Pairing.randomToken(random)))
        assertNull("a token of the wrong shape", clients.byToken("nope"))

        clients.remove(mint.id)
        assertNull("a revoked desktop is no one", PairedClients(file).byToken(mint.token))
    }

    @Test
    fun seenIsNotedAtMostOnceAMinute() {
        val clients = PairedClients(file)
        val mint = clients.issue("Mint", now = 0L, random = random)

        clients.touch(mint.id, now = 1000L)
        assertEquals(1000L, PairedClients(file).all().single().lastSeen)
        clients.touch(mint.id, now = 30_000L)
        assertEquals("half a minute on: the file was not rewritten", 1000L, PairedClients(file).all().single().lastSeen)
        clients.touch(mint.id, now = 70_000L)
        assertEquals(70_000L, PairedClients(file).all().single().lastSeen)
    }

    @Test
    fun aCorruptFileReadsAsEmptyAndIsReplacedByTheNextWrite() {
        file.writeText("{not json")
        assertTrue(PairedClients(file).all().isEmpty())
        PairedClients(file).issue("Mint", random = random)
        assertEquals(1, PairedClients(file).all().size)
    }

    @Test
    fun instancesOnOneFileWriteAtOnceAndLoseNothing() {
        PairedClients(file).issue("Mint", random = random)
        // A fresh instance per request, as the phone's LAN server makes them:
        // pairings and notes of presence at the same time.
        val pool = Executors.newFixedThreadPool(8)
        try {
            // The type parameter matters: a bare lambda resolves to submit(Runnable), whose future reads null.
            val pairings = (0 until 24).map { i -> pool.submit<PairedClients.Client> { PairedClients(file).issue("Desktop $i", random = random) } }
            val notes = (0 until 24).map { pool.submit<Boolean> {
                val fresh = PairedClients(file)
                fresh.byToken(PairedClients(file).all().first().token)?.let { fresh.touch(it.id, now = 1_000L) }
                true
            } }
            assertEquals(24, pairings.count { it.get() != null })
            assertTrue(notes.all { it.get() })
        } finally {
            pool.shutdownNow()
        }
        // Every desktop landed, and no temp file is left behind.
        assertEquals(25, PairedClients(file).all().size)
        assertNull(file.parentFile.resolve(file.name + ".tmp").takeIf { it.exists() })
    }

    @Test
    fun anEntryWithoutATokenIsNotAClient() {
        file.writeText("""[{"id":"a","name":"A","token":"","pairedAt":1},{"id":"b","name":"B","token":"${Pairing.randomToken(random)}","pairedAt":2}]""")
        assertEquals(listOf("b"), PairedClients(file).all().map { it.id })
    }
}
