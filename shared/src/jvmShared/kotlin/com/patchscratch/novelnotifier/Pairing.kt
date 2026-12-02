package com.patchscratch.novelnotifier

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import org.json.JSONObject

/**
 * Pairing a desktop by QR code (Wayne, 2026-12-01: "desktop shows QR Code,
 * android devices have cameras, not all desktops do"). The desktop shows a
 * code — its LAN address, a temporary port and a one-time code — and
 * listens there for two minutes; the phone scans it with its camera, asks
 * who is asking (`/info`), and, once the user agrees, sends its own address
 * and a fresh token for that desktop (`/pair`). The listener closes after
 * one success. Both apps build and read the same shapes from here.
 *
 * The code travels as a URI, so it is short enough to scan from a screen:
 *
 *     nnpair://<ip>:<port>/<code>
 *
 * The one-time code is 32 random bytes, base64url, the same shape as a
 * LAN token; it is compared in constant time and used once. An address is
 * four decimal octets and nothing else — a scanned text can name no other
 * host, and no path — and a private one at that (10/8, 172.16/12,
 * 192.168/16, 127/8, 169.254/16): the phone sends its token over plain
 * HTTP, which only a desktop on its own network deserves.
 */
object Pairing {

    /** The code's URI scheme: this app's own, not the web's. */
    const val SCHEME = "nnpair"

    /** What a phone may pair at most: the one-time code's life. */
    const val CODE_LIFE_MS = 2 * 60_000L

    /**
     * The whole code, anchored at both ends — four decimal octets, a port,
     * the one-time code — so a scanned text carries no path, no query and no
     * user part. The ranges of the octets are checked apart, in [parse].
     */
    private val SHAPE = Regex("^$SCHEME://(\\d{1,3}(?:\\.\\d{1,3}){3}):(\\d{1,5})/([A-Za-z0-9_-]{43})$")

    /** What a token looks like: 32 random bytes as base64url, no padding. */
    private val TOKEN = Regex("^[A-Za-z0-9_-]{43}$")

    /** A code as the desktop shows it. */
    data class Code(val address: String, val port: Int, val code: String) {
        /** The code as one text: what the QR image holds, and what a phone may type instead. */
        val uri: String get() = "$SCHEME://$address:$port/$code"
    }

    /** A new one-time code for [address] and [port]. */
    fun newCode(address: String, port: Int, random: SecureRandom = SecureRandom()): Code =
        Code(address, port, randomToken(random))

    /** A token's shape: 32 random bytes, base64url, no padding — 43 characters. */
    fun randomToken(random: SecureRandom = SecureRandom()): String {
        val bytes = ByteArray(32)
        random.nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    /** True of anything shaped like a token — a LAN token or a one-time code, the same shape. */
    fun isToken(token: String): Boolean = TOKEN.matches(token)

    /** The scanned text as a code, or null unless it is exactly this app's code and nothing else. */
    fun parse(text: String): Code? {
        val m = SHAPE.matchEntire(text.trim()) ?: return null
        val address = m.groupValues[1]
        val port = m.groupValues[2].toIntOrNull() ?: return null
        val code = m.groupValues[3]
        if (port !in 1..65535) return null
        val octets = address.split('.').map { it.toIntOrNull() ?: return null }
        if (octets.size != 4 || octets.any { it !in 0..255 }) return null
        if (!isPrivate(octets)) return null
        return Code(address, port, code)
    }

    /** True of an address on a private network: a loopback, a link-local one, or one of the three home ranges. */
    fun isPrivateAddress(address: String): Boolean {
        val o = address.split('.').map { it.toIntOrNull() ?: return false }
        return o.size == 4 && o.all { it in 0..255 } && isPrivate(o)
    }

    /** The ranges a home network uses — 10/8, 172.16/12 and 192.168/16 — and loopback and link-local, for two apps on one machine. */
    private fun isPrivate(o: List<Int>): Boolean =
        o[0] == 10 || o[0] == 127 || (o[0] == 172 && o[1] in 16..31) ||
            (o[0] == 192 && o[1] == 168) || (o[0] == 169 && o[1] == 254)

    /** True of the code offered against the one shown — compared in constant time. */
    fun matches(shown: String, offered: String): Boolean =
        isToken(shown) && isToken(offered) &&
            MessageDigest.isEqual(shown.toByteArray(Charsets.UTF_8), offered.toByteArray(Charsets.UTF_8))

    // --- what the two devices say to each other --------------------------------

    /** The phone as it tells the desktop about itself: its install id, its name, the port its own API listens on. */
    data class Phone(val id: String, val name: String, val apiPort: Int)

    /** The desktop as it tells the phone who is asking. */
    data class Desktop(val name: String, val version: String)

    /** GET /info's reply: who is asking. */
    fun infoReply(name: String, version: String): JSONObject =
        JSONObject().put("ok", true).put("name", name).put("version", version)

    /** GET /info's reply as read: null unless it says ok and names a desktop — a reply that names no one is no one. */
    fun readInfo(json: JSONObject): Desktop? {
        if (!json.optBoolean("ok", false)) return null
        val name = json.optString("name").trim()
        return if (name.isEmpty()) null else Desktop(name.take(80), json.optString("version").take(40))
    }

    /** POST /pair's body: the one-time code, the phone, and the token this desktop will use. */
    fun pairRequest(code: String, phone: Phone, token: String): JSONObject = JSONObject()
        .put("code", code)
        .put("device", JSONObject().put("id", phone.id).put("name", phone.name).put("port", phone.apiPort))
        .put("token", token)

    /** POST /pair's body as read: the code offered, the phone, and the token it made for this desktop. */
    data class Request(val code: String, val phone: Phone, val token: String)

    /** POST /pair's body as sent, or null unless every part of it is well formed. */
    fun readPairRequest(json: JSONObject): Request? {
        val code = json.optString("code")
        val token = json.optString("token")
        val device = json.optJSONObject("device") ?: return null
        val id = device.optString("id").trim()
        val port = device.optInt("port", 0)
        if (!isToken(code) || !isToken(token)) return null
        if (id.isEmpty() || id.length > 64 || !id.all { it.isLetterOrDigit() || it == '-' || it == '_' }) return null
        if (port !in 1..65535) return null
        return Request(code, Phone(id, device.optString("name").trim().take(80), port), token)
    }

    /** POST /pair's reply. */
    fun reply(ok: Boolean, error: String? = null): JSONObject =
        JSONObject().put("ok", ok).put("error", error ?: JSONObject.NULL)
}
