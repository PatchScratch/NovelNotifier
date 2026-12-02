package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.Pairing
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject

/**
 * The desktop's end of pairing by code (Wayne, 2026-12-01: "desktop shows
 * QR Code, android devices have cameras, not all desktops do"). The window
 * shows a code — this computer's LAN address, a temporary port and a
 * one-time code — and this listener answers on that port for two minutes:
 * `GET /info` says who is asking, `POST /pair` takes the phone's address
 * and the token it made for this computer, once, and only for the code
 * shown. The JDK's own [HttpServer] (the module `jdk.httpserver`).
 *
 * A request's body is never read past 64 KiB, and nothing of it is logged
 * but its shape.
 */
class PairingListener(
    private val computerName: String,
    private val version: String,
    private val clock: () -> Long = System::currentTimeMillis
) : AutoCloseable {

    /** What the window shows: the address the code names, the port it listens on, the code. */
    data class Offer(val address: String, val port: Int, val code: Pairing.Code, val otherAddresses: List<String>) {
        /** The code as one text: what the QR image holds, and what a phone may type instead. */
        val text: String get() = code.uri
    }

    /** The listener, while a code is shown; null when none is. */
    private var server: HttpServer? = null
    private val pool = Executors.newFixedThreadPool(2)
    // Read on the Swing thread and on the listener's own: the code shown, the
    // first pairing through the gate, and when the code's life began.
    private val code = AtomicReference<Pairing.Code?>(null)
    private val paired = AtomicBoolean(false)
    private val openedAt = AtomicReference(0L)

    /** Called once, on the Swing thread, with the phone that paired. */
    var onPaired: ((PairedDevice) -> Unit)? = null

    /** Called on the Swing thread whenever anything asks — the window's "a phone is knocking". */
    var onKnock: (() -> Unit)? = null

    /** True once the code's two minutes are over: the listener no longer takes a pairing. */
    fun expired(now: Long = clock()): Boolean = now - openedAt.get() > Pairing.CODE_LIFE_MS

    /** Seconds left of the code's life; 0 once it is over. */
    fun secondsLeft(now: Long = clock()): Int =
        ((Pairing.CODE_LIFE_MS - (now - openedAt.get())) / 1000L).coerceAtLeast(0L).toInt()

    /**
     * Listen on every interface at a free port with a new one-time code.
     * [address] is the one the code names — the address of this computer's
     * default route, where the phone is most likely to reach it — and
     * [otherAddresses] the rest, for the window to offer when that is wrong.
     */
    fun start(
        address: String,
        otherAddresses: List<String> = emptyList(),
        reads: (String) -> Boolean = QrCode::reads
    ): Offer {
        close()
        val srv = HttpServer.create(InetSocketAddress("0.0.0.0", 0), 0)
        srv.executor = pool
        srv.createContext("/") { exchange -> handle(exchange) }
        srv.start()
        server = srv
        val port = srv.address.port
        // A code the reader cannot read back is never shown: drawn again, a few
        // milliseconds each, until one reads (about once in 190 does not).
        var made = Pairing.newCode(address, port)
        var drawn = 1
        while (!reads(made.uri) && drawn < MAX_DRAWS) {
            made = Pairing.newCode(address, port)
            drawn++
        }
        if (drawn > 1) DebugLog.log("PAIRING", "a code the reader could not read back was drawn again ($drawn draws)")
        code.set(made)
        paired.set(false)
        openedAt.set(clock())
        return Offer(address, port, made, otherAddresses)
    }

    /** Stop listening and forget the code: the code shown before is no good any more. */
    override fun close() {
        server?.stop(0)
        server = null
        code.set(null)
    }

    /** Every request: the knock is noted, then answered — `GET /info` says who is asking, `POST /pair` is the pairing, anything else is not found. */
    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path.trimEnd('/')
        javax.swing.SwingUtilities.invokeLater { onKnock?.invoke() }
        try {
            when {
                exchange.requestMethod == "GET" && path == "/info" ->
                    reply(exchange, HttpURLConnection.HTTP_OK, Pairing.infoReply(computerName, version).toString())
                exchange.requestMethod == "POST" && path == "/pair" -> pair(exchange)
                else -> reply(exchange, HttpURLConnection.HTTP_NOT_FOUND, Pairing.reply(false, "not found").toString())
            }
        } catch (e: Exception) {
            DebugLog.log("PAIRING", "a request went wrong (${e.javaClass.simpleName})", e)
            runCatching { reply(exchange, HttpURLConnection.HTTP_INTERNAL_ERROR, Pairing.reply(false, "error").toString()) }
        } finally {
            exchange.close()
        }
    }

    /**
     * `POST /pair`. The refusals come in the order a phone meets them: a code
     * already used, a code expired, a body too large or not a pairing, and
     * the code offered against the one shown. Past all of them the pairing is
     * taken — once.
     */
    private fun pair(exchange: HttpExchange) {
        val shown = code.get()
        if (paired.get()) {
            reply(exchange, HttpURLConnection.HTTP_FORBIDDEN, Pairing.reply(false, "already paired").toString())
            return
        }
        if (shown == null || expired()) {
            reply(exchange, HttpURLConnection.HTTP_FORBIDDEN, Pairing.reply(false, "the code has expired - show a new one").toString())
            return
        }
        val bytes = exchange.requestBody.readNBytes(MAX_BODY_BYTES + 1)
        if (bytes.size > MAX_BODY_BYTES) {
            reply(exchange, HttpURLConnection.HTTP_ENTITY_TOO_LARGE, Pairing.reply(false, "body too large").toString())
            return
        }
        val request = try {
            Pairing.readPairRequest(JSONObject(String(bytes, Charsets.UTF_8)))
        } catch (_: Exception) {
            null
        }
        if (request == null) {
            reply(exchange, HttpURLConnection.HTTP_BAD_REQUEST, Pairing.reply(false, "not a pairing").toString())
            return
        }
        if (!Pairing.matches(shown.code, request.code)) {
            DebugLog.log("PAIRING", "a pairing was offered without the code shown")
            reply(exchange, HttpURLConnection.HTTP_FORBIDDEN, Pairing.reply(false, "wrong code").toString())
            return
        }
        // Two phones at once: the first through the gate pairs; the other is told.
        if (!paired.compareAndSet(false, true)) {
            reply(exchange, HttpURLConnection.HTTP_CONFLICT, Pairing.reply(false, "already paired").toString())
            return
        }
        // Where the phone is: where its request came from, not what it says of itself.
        val host = exchange.remoteAddress.address.hostAddress.removePrefix("::ffff:")
        val device = PairedDevice(
            id = request.phone.id,
            name = request.phone.name.ifBlank { "Android" },
            host = host,
            port = request.phone.apiPort,
            token = request.token,
            addedAt = clock()
        )
        DebugLog.log("PAIRING", "paired with ${device.name} at $host:${device.port}")
        javax.swing.SwingUtilities.invokeLater { onPaired?.invoke(device) }
        reply(exchange, HttpURLConnection.HTTP_OK, Pairing.reply(true).toString())
    }

    /** Answer with JSON, UTF-8, and close the exchange. */
    private fun reply(exchange: HttpExchange, status: Int, body: String) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        exchange.responseHeaders.set("Content-Type", "application/json; charset=utf-8")
        exchange.sendResponseHeaders(status, bytes.size.toLong())
        exchange.responseBody.use { it.write(bytes) }
    }

    companion object {
        /** A pairing's body is a few hundred bytes; this leaves room for nothing much else. */
        private const val MAX_BODY_BYTES = 64 * 1024

        /** The most codes drawn for one window: each has about a 1-in-190 chance of being unreadable. */
        private const val MAX_DRAWS = 12

        // Interfaces that are a machine's own business, not a phone's way in.
        private val VIRTUAL = listOf("docker", "br-", "veth", "virbr", "tun", "tap", "utun", "zt", "vmnet", "lo")

        /**
         * This computer's address on the network it reaches the internet
         * through — where a phone on the same network finds it. Asked of a
         * socket that is never sent on: no packet leaves.
         */
        fun defaultRouteAddress(): String? = try {
            Socket().use { socket ->
                socket.connect(InetSocketAddress("8.8.8.8", 53), 1_500)
                socket.localAddress.hostAddress
            }
        } catch (_: Exception) {
            null
        }

        /** Every other IPv4 address of an interface that is up, virtual ones left out. */
        fun otherAddresses(besides: String?): List<String> = try {
            NetworkInterface.getNetworkInterfaces().asSequence()
                .filter { it.isUp && !it.isLoopback && VIRTUAL.none { v -> it.name.startsWith(v) } }
                .flatMap { it.inetAddresses.asSequence() }
                .filterIsInstance<Inet4Address>()
                .map { it.hostAddress }
                .filter { it != besides }
                .distinct()
                .toList()
        } catch (_: Exception) {
            emptyList()
        }
    }
}
