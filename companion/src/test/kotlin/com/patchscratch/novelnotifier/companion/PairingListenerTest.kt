package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.Pairing
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The desktop's end of pairing by code, over a real socket: the window's QR
 * scans back to the code, the listener says who is asking, takes one phone
 * with the code shown, and refuses everything else — a wrong code, a
 * malformed request, an oversized one, a second phone, an expired code.
 */
class PairingListenerTest {

    private val http: HttpClient = HttpClient.newBuilder().build()

    /** GET [url]: the status and the JSON reply, as a phone reads them. */
    private fun get(url: String): Pair<Int, JSONObject> {
        val r = http.send(HttpRequest.newBuilder(URI.create(url)).GET().build(), HttpResponse.BodyHandlers.ofString())
        return r.statusCode() to JSONObject(r.body())
    }

    /** POST [body] to [url] as UTF-8 JSON — the charset a request must name. */
    private fun post(url: String, body: String): Pair<Int, JSONObject> {
        val r = http.send(
            HttpRequest.newBuilder(URI.create(url)).header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build(),
            HttpResponse.BodyHandlers.ofString()
        )
        return r.statusCode() to JSONObject(r.body())
    }

    /** POST /pair's body as a phone sends it. */
    private fun pairingBody(code: String, token: String = Pairing.randomToken()): String =
        Pairing.pairRequest(code, Pairing.Phone("d-123", "SM-G986B", 8790), token).toString()

    @Test
    fun theWindowsCodeScansBackToWhatItNames() {
        val listener = PairingListener("Test computer", "0.0.0")
        val made = listener.start("192.168.0.5", listOf("10.0.0.2"))
        listener.close()
        assertEquals("192.168.0.5", made.address)
        assertEquals(listOf("10.0.0.2"), made.otherAddresses)
        val scanned = QrCode.read(QrCode.image(made.text, size = 240))
        assertEquals(made.text, scanned)
        assertEquals(made.code, Pairing.parse(scanned!!))
        assertNull("a blank image reads as nothing", QrCode.read(java.awt.image.BufferedImage(240, 240, java.awt.image.BufferedImage.TYPE_INT_RGB)))
    }

    @Test
    fun onePhonePairsWithTheCodeShownAndNothingElseDoes() {
        val clock = AtomicLong(1_000_000L)
        val paired = CountDownLatch(1)
        var got: PairedDevice? = null
        PairingListener("Wayne's Mint", "0.3.0") { clock.get() }.use { listener ->
            listener.onPaired = { device -> got = device; paired.countDown() }
            var knocks = 0
            val knock = CountDownLatch(1)
            listener.onKnock = { knocks++; knock.countDown() }
            val offer = listener.start("127.0.0.1")
            val base = "http://127.0.0.1:${offer.port}"
            val token = Pairing.randomToken()

            val (infoStatus, info) = get("$base/info")
            assertEquals(200, infoStatus)
            assertEquals(Pairing.Desktop("Wayne's Mint", "0.3.0"), Pairing.readInfo(info))
            assertTrue(knock.await(5, TimeUnit.SECONDS))

            assertEquals(404 to false, get("$base/elsewhere").let { it.first to it.second.getBoolean("ok") })

            val wrong = post("$base/pair", pairingBody(Pairing.randomToken(), token))
            assertEquals(403, wrong.first)
            assertEquals("wrong code", wrong.second.getString("error"))

            assertEquals(400, post("$base/pair", "{\"code\":1}").first)
            assertEquals(400, post("$base/pair", "not json").first)
            assertEquals(413, post("$base/pair", "x".repeat(70_000)).first)

            // An hour on, the code is two minutes old: expired.
            clock.set(1_000_000L + Pairing.CODE_LIFE_MS + 1)
            val late = post("$base/pair", pairingBody(offer.code.code, token))
            assertEquals(403, late.first)
            assertTrue(late.second.getString("error").contains("expired"))
            // Back inside its life, the right code pairs.
            clock.set(1_000_000L + 60_000L)

            val right = post("$base/pair", pairingBody(offer.code.code, token))
            assertEquals(200, right.first)
            assertTrue(right.second.getBoolean("ok"))
            assertTrue(paired.await(5, TimeUnit.SECONDS))
            val device = got!!
            assertEquals("d-123", device.id)
            assertEquals("SM-G986B", device.name)
            assertEquals("127.0.0.1", device.host)
            assertEquals(8790, device.port)
            assertEquals(token, device.token)
            assertEquals(1_000_000L + 60_000L, device.addedAt)

            val again = post("$base/pair", pairingBody(offer.code.code))
            assertEquals(403, again.first)
            assertEquals("already paired", again.second.getString("error"))
            assertEquals("every request knocked: info, elsewhere, wrong, malformed x2, oversized, late, right, again", 9, knocks)
        }
    }

    @Test
    fun aCodeTheReaderCannotReadBackIsNeverShown() {
        // The first two codes "do not read back": neither is the one offered.
        val drawn = mutableListOf<String>()
        val listener = PairingListener("M", "1")
        val offer = listener.start("192.168.0.5") { text -> drawn.add(text); drawn.size > 2 }
        listener.close()
        assertEquals(3, drawn.size)
        assertEquals(drawn.last(), offer.text)
        // …and with the reader itself, the code offered reads back as drawn.
        val second = PairingListener("M", "1")
        val real = second.start("192.168.0.5")
        second.close()
        assertTrue(QrCode.reads(real.text))
    }

    @Test
    fun theCodeCountsDownAndTheListenerStops() {
        val clock = AtomicLong(5_000L)
        val listener = PairingListener("M", "1") { clock.get() }
        val offer = listener.start("127.0.0.1")
        assertEquals(120, listener.secondsLeft())
        clock.set(5_000L + 119_000L)
        assertEquals(1, listener.secondsLeft())
        clock.set(5_000L + Pairing.CODE_LIFE_MS + 500L)
        assertEquals(0, listener.secondsLeft())
        assertTrue(listener.expired())
        listener.close()
        val after = runCatching { get("http://127.0.0.1:${offer.port}/info") }
        assertTrue("nothing answers once the window is gone", after.isFailure)
    }

    @Test
    fun thisComputersAddressesLeaveTheVirtualOnesOut() {
        val all = PairingListener.otherAddresses(null)
        assertFalse(all.any { it.startsWith("127.") })
        // Where the default route is known, it is one of the real interfaces.
        val route = PairingListener.defaultRouteAddress()
        if (route != null) assertTrue(all.contains(route))
        assertNotNull(PairingListener("M", "1").start(route ?: "127.0.0.1", all).text)
    }
}
