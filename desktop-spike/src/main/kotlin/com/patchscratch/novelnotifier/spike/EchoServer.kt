package com.patchscratch.novelnotifier.spike

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.net.InetSocketAddress
import org.json.JSONObject
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO

/** One request as the server saw it. */
data class Seen(
    val method: String,
    val host: String,
    val path: String,
    /** `Sec-Fetch-Dest`: document, image, script, empty for a fetch. Null if the client sent none. */
    val dest: String?,
    val userAgent: String?,
    val cookie: String?,
) {
    override fun toString() = "$method $host$path  dest=$dest  ua=$userAgent  cookie=$cookie"
}

/**
 * A local stand-in for a web site, so that every question about requests is answered by
 * looking at what actually arrived: method, host, fetch destination, user agent, cookies.
 *
 * It answers on two host names at once, `127.0.0.1` and `localhost`, so that a rule per host
 * can be told apart. The page it serves exercises each behaviour: an image that is allowed,
 * an image and a script that are to be blocked, a link to be intercepted, a popup, a link to
 * the same page under the other host name, and a text field. The page reports the input
 * events it receives, so that input can be checked without moving anyone's mouse.
 */
class EchoServer {
    private val server: HttpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val seen = CopyOnWriteArrayList<Seen>()
    private val cookies = HashMap<String, String>()

    val port: Int get() = server.address.port
    val on127: String get() = "http://127.0.0.1:$port"
    val onLocalhost: String get() = "http://localhost:$port"

    fun start() {
        server.createContext("/") { exchange -> handle(exchange) }
        server.start()
    }

    fun stop() = server.stop(0)

    fun requestsTo(path: String, host: String? = null): List<Seen> =
        seen.filter { it.path.substringBefore('?') == path && (host == null || it.host == host) }

    private fun handle(exchange: HttpExchange) {
        val path = exchange.requestURI.path ?: "/"
        val query = exchange.requestURI.rawQuery ?: ""
        val headers = exchange.requestHeaders
        fun header(name: String) = headers.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }?.value?.firstOrNull()
        val host = header("Host")?.substringBefore(':') ?: "?"
        seen += Seen(
            method = exchange.requestMethod,
            host = host,
            path = exchange.requestURI.rawPath + (if (query.isEmpty()) "" else "?$query"),
            dest = header("Sec-Fetch-Dest"),
            userAgent = header("User-Agent"),
            cookie = header("Cookie"),
        )

        var status = 200
        var type = "text/html; charset=utf-8"
        var extra = listOf("Set-Cookie: jar=${host.replace('.', '-')}-from-server; Path=/")
        val body: ByteArray = when {
            path == "/set" -> {
                val k = query.substringAfter("k=", "").substringBefore('&')
                val v = query.substringAfter("v=", "").substringBefore('&')
                extra = listOf("Set-Cookie: $k=$v; Path=/")
                type = "text/plain"
                "set $k=$v for host $host".toByteArray()
            }
            path == "/echo" -> {
                type = "application/json"
                val h = headers.entries.joinToString(",\n") { "  \"${it.key}\": ${JSONObject.quote(it.value.joinToString("; "))}" }
                ("""{"method":"${exchange.requestMethod}","host":"$host","path":"$path","headers":{
${h}
}}""").toByteArray()
            }
            path == "/image.png" || path == "/ad.png" || path == "/cover.png" -> {
                type = "image/png"
                png()
            }
            path == "/tracker.js" -> {
                type = "application/javascript"
                "window.tracked = true;".toByteArray()
            }
            path == "/intercept-me" || path == "/popup-target" -> {
                val name = path.trimStart('/')
                "<!doctype html><html><head><meta charset='utf-8'><title>$name</title></head><body><h1>Loaded $name</h1></body></html>".toByteArray()
            }
            else -> page().toByteArray()
        }
        extra.forEach { exchange.responseHeaders.add("Set-Cookie", it.substringAfter("Set-Cookie: ")) }
        // The same page under the other host name must be able to fetch /echo.
        exchange.responseHeaders.add("Access-Control-Allow-Origin", "*")
        exchange.responseHeaders.add("Content-Type", type)
        exchange.responseHeaders.add("Cache-Control", "no-store")
        exchange.sendResponseHeaders(status, body.size.toLong())
        exchange.responseBody.use { it.write(body) }
    }

    private fun page(): String {
        val other = "$onLocalhost/page"
        return """<!doctype html><html><head><meta charset="utf-8"><title>echo page</title>
<style>body{font:16px sans-serif;margin:12px} #log{background:#eee;white-space:pre-wrap;min-height:5em} pre{margin:4px 0}</style>
</head><body>
<h1>Echo page</h1>
<p>Allowed image, then a blocked one: <img id="ok" src="/image.png" width="60" height="40" alt=""> <img id="ad" src="/ad.png" width="60" height="40" alt=""></p>
<script src="/tracker.js"></script>
<p><a id="intercept" href="/intercept-me">a link to intercept</a> &nbsp;|&nbsp;
 <a id="other" href="$other">the same page under the other host name</a> &nbsp;|&nbsp;
 <button id="popup" onclick="window.open('/popup-target','_blank')">open a popup</button></p>
<p><input id="typing" placeholder="type here" size="40"></p>
<pre id="ua"></pre><pre id="cookie"></pre>
<div id="log"></div>
<script>
function report(kind, data) {
  document.getElementById('log').textContent += kind + ' ' + data + '\n';
  try { cefQuery({request: JSON.stringify({__pageEvent: kind, data: String(data)}), persistent: false,
                  onSuccess: function(){}, onFailure: function(){}}); } catch (e) {}
}
['click', 'keydown', 'wheel'].forEach(function (k) {
  window.addEventListener(k, function (e) {
    report(k, JSON.stringify({x: e.clientX, y: e.clientY, deltaY: e.deltaY, key: e.key}));
  }, {passive: true});
});
fetch('/echo').then(function (r) { return r.json(); }).then(function (j) {
  document.getElementById('ua').textContent = 'UA seen for fetch: ' + j.headers['User-agent'];
  report('fetchUA', j.headers['User-agent']);
});
document.getElementById('cookie').textContent = 'document.cookie: ' + document.cookie;
</script></body></html>"""
    }

    private fun png(): ByteArray {
        val image = BufferedImage(60, 40, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 60) for (y in 0 until 40) image.setRGB(x, y, if ((x / 10 + y / 10) % 2 == 0) 0x2E7D32 else 0xC8E6C9)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}
