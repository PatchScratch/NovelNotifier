package com.patchscratch.novelnotifier

import java.io.File
import java.security.SecureRandom
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pairing a desktop by QR code: the code the desktop shows and the phone
 * scans, and what the two say to each other — one definition for both apps.
 */
class PairingTest {

    @get:Rule val tmp = TemporaryFolder()

    private val token = Pairing.randomToken(seeded(7))

    @Test
    fun aCodeRoundTripsAndScansBack() {
        val code = Pairing.newCode("192.168.0.5", 43112, seeded(1))
        assertEquals("nnpair://192.168.0.5:43112/${code.code}", code.uri)
        assertEquals(code, Pairing.parse(code.uri))
        assertEquals("a scanner hands back white space around it", code, Pairing.parse("  ${code.uri}\n"))
    }

    @Test
    fun aScannedTextNamesNoOtherHostAndNoPath() {
        val good = Pairing.newCode("10.0.0.2", 8791, seeded(2))
        val c = good.code
        val rejected = listOf(
            "nnpair://10.0.0.2:8791/../etc/passwd",
            "nnpair://evil.example:8791/$c",
            "nnpair://10.0.0.2:8791/$c/extra",
            "nnpair://10.0.0.2:8791/$c?x=1",
            "nnpair://10.0.0.2:0/$c",
            "nnpair://10.0.0.2:70000/$c",
            "nnpair://300.0.0.2:8791/$c",
            "nnpair://8.8.8.8:8791/$c",
            "nnpair://172.32.0.1:8791/$c",
            "nnpair://192.169.0.1:8791/$c",
            "nnpair://10.0.0.2:8791/${c.dropLast(1)}",
            "nnpair://10.0.0.2:8791/${c}=",
            "nnpair://user@10.0.0.2:8791/$c",
            "http://10.0.0.2:8791/$c",
            "",
            c
        )
        rejected.forEach { assertNull("must not scan: $it", Pairing.parse(it)) }
        assertNotNull(Pairing.parse("nnpair://10.1.2.3:1/$c"))
        assertNotNull(Pairing.parse("nnpair://172.16.0.1:8791/$c"))
        assertNotNull(Pairing.parse("nnpair://172.31.255.254:65535/$c"))
        assertNotNull(Pairing.parse("nnpair://169.254.7.7:8791/$c"))
        assertTrue(Pairing.isPrivateAddress("192.168.0.5"))
        assertFalse(Pairing.isPrivateAddress("192.168.0.256"))
        assertFalse(Pairing.isPrivateAddress("example.com"))
    }

    @Test
    fun aCodeMatchesOnlyItself() {
        val shown = Pairing.newCode("192.168.0.5", 40000, seeded(3)).code
        assertTrue(Pairing.matches(shown, shown))
        assertFalse(Pairing.matches(shown, Pairing.randomToken(seeded(4))))
        assertFalse(Pairing.matches(shown, ""))
        assertFalse(Pairing.matches("", shown))
        assertFalse(Pairing.matches("short", "short"))
    }

    @Test
    fun theProtocolRoundTrips() {
        val desktop = Pairing.readInfo(Pairing.infoReply("Wayne's Mint", "0.3.0"))
        assertEquals(Pairing.Desktop("Wayne's Mint", "0.3.0"), desktop)

        val phone = Pairing.Phone("d-123", "SM-S928B", 8790)
        val request = Pairing.readPairRequest(Pairing.pairRequest(token, phone, token))
        assertEquals(Pairing.Request(token, phone, token), request)

        assertNull("a reply that is not ok names no one", Pairing.readInfo(JSONObject().put("ok", false).put("name", "x")))
        assertNull("no name, no one", Pairing.readInfo(JSONObject().put("ok", true)))
    }

    @Test
    fun aRequestMustBeWellFormed() {
        val phone = Pairing.Phone("d-123", "SM-S928B", 8790)
        fun req(code: String = token, id: String = phone.id, port: Int = 8790, tok: String = token) =
            Pairing.readPairRequest(JSONObject().put("code", code).put("token", tok)
                .put("device", JSONObject().put("id", id).put("name", "SM").put("port", port)))
        assertNotNull(req())
        assertNull("a code of the wrong shape", req(code = "nope"))
        assertNull("a token of the wrong shape", req(tok = "short"))
        assertNull("no id", req(id = ""))
        assertNull("an id that is not an id", req(id = "../../x"))
        assertNull("no port", req(port = 0))
        assertNull("a port too many", req(port = 70000))
        assertNull("no device at all", Pairing.readPairRequest(JSONObject().put("code", token).put("token", token)))
        assertEquals(true, Pairing.reply(true).getBoolean("ok"))
        assertEquals("bad code", Pairing.reply(false, "bad code").getString("error"))
    }

}

private fun seeded(seed: Int): SecureRandom = SecureRandom().apply { setSeed(seed.toLong()) }
