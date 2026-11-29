package com.patchscratch.novelnotifier.spike

import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import javax.imageio.ImageIO
import org.cef.callback.CefCallback
import org.cef.handler.CefResourceHandler
import org.cef.handler.CefResourceHandlerAdapter
import org.cef.misc.IntRef
import org.cef.misc.StringRef
import org.cef.network.CefRequest
import org.cef.network.CefResponse

/**
 * What Readium's navigator needs from its host on Android, done the JCEF way.
 *
 * Two host names are served straight out of memory, as Readium's `WebViewServer` serves them
 * on Android: `https://readium_package/` holds the publication's resources, and
 * `https://readium_assets/` holds the app's own scripts. Requests for them never leave the
 * process, so there is no certificate to present.
 *
 * The bridge is the second half. On Android the page calls a global `Android` object with 11
 * methods, and six of those return a value at once (`shouldPreventDefault = Android.onTap(..)`).
 * JCEF has no synchronous call from a page to Java, so the shim served here gives the page an
 * `Android` object that answers at once from what it already knows, and reports the call to
 * Java as a message.
 */
class NavigatorHost(private val log: Log) {
    companion object {
        const val PACKAGE_HOST = "readium_package"
        const val ASSETS_HOST = "readium_assets"

        /** Readium's `R2BasicWebView` in 3.4.0, every `@JavascriptInterface` method. */
        val BRIDGE_METHODS = listOf(
            "onTap", "onDecorationActivated", "onDragStart", "onDragMove", "onDragEnd", "onKey",
            "onSelectionStart", "onSelectionEnd", "getViewportWidth", "logError", "log",
        )

        private const val SHIM_URL = "https://$ASSETS_HOST/android-shim.js"
        private const val SHIM_TAG = "<script src=\"$SHIM_URL\"></script>"
    }

    private class Entry(val mime: String, val bytes: () -> ByteArray)

    /** Resources by absolute URL, as a publication's container holds them. */
    private val files = LinkedHashMap<String, Entry>()

    /** What was served, in order: `url (bytes)`. */
    val served = CopyOnWriteArrayList<String>()

    /** What the page sent through the bridge, in order: `method(args)`. */
    val bridgeCalls = CopyOnWriteArrayList<String>()

    init {
        fun put(url: String, mime: String, bytes: () -> ByteArray) { files[url] = Entry(mime, bytes) }
        put("https://$PACKAGE_HOST/ch1.xhtml", "application/xhtml+xml") { chapter(1, withTest = true) }
        put("https://$PACKAGE_HOST/ch2.xhtml", "application/xhtml+xml") { chapter(2, withTest = false) }
        put("https://$PACKAGE_HOST/styles.css", "text/css") { "body { background: #eef4ff; font: 18px serif; margin: 24px } h1 { color: #1547a8 }".toByteArray() }
        put("https://$PACKAGE_HOST/cover.png", "image/png") { png() }
        put(SHIM_URL, "application/javascript") { SHIM.toByteArray() }
        put("https://$ASSETS_HOST/bridge-test.js", "application/javascript") { TEST.toByteArray() }
    }

    /** A handler for a URL under one of the two host names, or null for any other. */
    fun handlerFor(url: String): CefResourceHandler? {
        val entry = files[url.substringBefore('#')] ?: return null
        // An HTML document gets the shim script in its head, as Readium's HtmlInjector adds
        // its scripts to every HTML resource it serves.
        val inject = if (entry.mime.contains("html")) SHIM_TAG else null
        served += url.substringBefore('#')
        return BytesHandler(entry.bytes(), entry.mime, inject)
    }

    /** A message from the page through the bridge. */
    fun received(method: String, args: List<String>) {
        bridgeCalls += "$method(${args.joinToString()})"
        log.add("bridge <- $method(${args.joinToString()})")
    }

    private fun chapter(n: Int, withTest: Boolean): ByteArray {
        val test = if (withTest) """<script src="https://$ASSETS_HOST/bridge-test.js"></script>""" else ""
        val next = if (n == 1) """<p><a id="next" href="ch2.xhtml">Next chapter</a></p>""" else """<p><a id="back" href="ch1.xhtml">Back</a></p>"""
        return """<?xml version="1.0" encoding="utf-8"?>
<!DOCTYPE html>
<html xmlns="http://www.w3.org/1999/xhtml" lang="en"><head><meta charset="utf-8"/><title>Chapter $n</title>
<link rel="stylesheet" type="text/css" href="styles.css"/></head>
<body><h1 id="title">Chapter $n</h1>
<img id="cover" src="cover.png" width="60" height="40" alt=""/>
<p id="p1">The first paragraph of chapter $n, served from memory over https.</p>
<p id="p2">The second paragraph is here so the page has some length to scroll.</p>
$next
<pre id="out"></pre>
$test
</body></html>""".toByteArray()
    }

    /** Gives the page the `Android` object Readium's scripts call. */
    private val SHIM = """
(function () {
  var width = window.innerWidth;
  window.addEventListener('resize', function () { width = window.innerWidth; });

  // Reports a call to Java. Nothing waits for the answer.
  function send(method, args) {
    cefQuery({ request: JSON.stringify({ __bridge: method, args: args || [] }), persistent: false,
                onSuccess: function () {}, onFailure: function () {} });
  }

  // These six return true on Android when the app itself handled the event. Here nothing is
  // handled natively, so they say so at once and still report.
  function handled(method) {
    return function (json) { send(method, [String(json)]); return false; };
  }

  window.Android = {
    onTap: handled('onTap'),
    onDecorationActivated: handled('onDecorationActivated'),
    onDragStart: handled('onDragStart'),
    onDragMove: handled('onDragMove'),
    onDragEnd: handled('onDragEnd'),
    onKey: handled('onKey'),
    onSelectionStart: function () { send('onSelectionStart'); },
    onSelectionEnd: function () { send('onSelectionEnd'); },
    getViewportWidth: function () { send('getViewportWidth'); return width; },
    logError: function (message, filename, line) { send('logError', [String(message), String(filename), String(line)]); },
    log: function (message) { send('log', [String(message)]); },
  };

  // The other direction, Java to the page: what Readium's own `index.js` exposes as
  // `window.readium`. Two of its functions, enough to show both ways work.
  window.readium = {
    findFirstVisibleLocator: function () {
      return { href: location.pathname.replace(/^\//, ''), progression: 0.25, text: { highlight: 'first paragraph' } };
    },
    scrollToPosition: function (progression) { send('readium.scrollToPosition', [String(progression)]); return true; },
  };
})();
"""

    /** Calls all eleven bridge methods and shows what came back. */
    private val TEST = """
(function () {
  var out = document.getElementById('out');
  function line(s) { out.textContent += s + '\n'; }
  line('getViewportWidth() -> ' + Android.getViewportWidth());
  line('onTap(..) -> ' + Android.onTap(JSON.stringify({ x: 10, y: 20 })));
  line('onDecorationActivated(..) -> ' + Android.onDecorationActivated('{"id":"d1"}'));
  line('onDragStart(..) -> ' + Android.onDragStart('{"x":1,"y":2}'));
  line('onDragMove(..) -> ' + Android.onDragMove('{"x":3,"y":4}'));
  line('onDragEnd(..) -> ' + Android.onDragEnd('{"x":5,"y":6}'));
  line('onKey(..) -> ' + Android.onKey(JSON.stringify({ type: 'keydown', key: 'ArrowRight', code: 39 })));
  Android.onSelectionStart();
  Android.onSelectionEnd();
  Android.logError('an error from the page', 'bridge-test.js', 15);
  Android.log('a log line from the page');
  line('readium.findFirstVisibleLocator() -> ' + JSON.stringify(readium.findFirstVisibleLocator()));
  line('readium.scrollToPosition(0.5) -> ' + readium.scrollToPosition(0.5));
  fetch('cover.png', { headers: { Range: 'bytes=0-9' } }).then(function (r) {
    line('range fetch of cover.png -> HTTP ' + r.status + ', Content-Range: ' + r.headers.get('Content-Range'));
  });
})();
"""

    private fun png(): ByteArray {
        val image = BufferedImage(60, 40, BufferedImage.TYPE_INT_RGB)
        for (x in 0 until 60) for (y in 0 until 40) image.setRGB(x, y, if ((x / 10 + y / 10) % 2 == 0) 0x1547A8 else 0xFFFFFF)
        return ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
    }
}

/** Serves one resource from memory, with byte ranges as a publication's audio and video need. */
class BytesHandler(
    private val data: ByteArray,
    private val mime: String,
    private val inject: String? = null,
) : CefResourceHandlerAdapter() {
    private var bytes: ByteArray = data
    private var status = 200
    private var contentRange: String? = null
    private var offset = 0

    override fun processRequest(request: CefRequest, callback: CefCallback): Boolean {
        bytes = if (inject != null && data.isNotEmpty()) inject(data, inject) else data
        val headers = HashMap<String, String>()
        request.getHeaderMap(headers)
        val range = headers.entries.firstOrNull { it.key.equals("Range", ignoreCase = true) }?.value
        val m = Regex("bytes=(\\d*)-(\\d*)").matchEntire(range ?: "")
        val fullSize = bytes.size
        if (m != null) {
            val start = m.groupValues[1].toIntOrNull() ?: 0
            val end = if (m.groupValues[2].isEmpty()) bytes.size - 1 else minOf(m.groupValues[2].toInt(), bytes.size - 1)
            if (start <= end) {
                bytes = bytes.copyOfRange(start, end + 1)
                status = 206
                contentRange = "bytes $start-$end/$fullSize"
            }
        }
        callback.Continue()
        return true
    }

    override fun getResponseHeaders(response: CefResponse, responseLength: IntRef, redirectUrl: StringRef) {
        response.status = status
        response.statusText = if (status == 206) "Partial Content" else "OK"
        response.mimeType = mime
        response.setHeaderMap(
            mapOf("Access-Control-Allow-Origin" to "*", "Accept-Ranges" to "bytes") +
                (contentRange?.let { mapOf("Content-Range" to it) } ?: emptyMap())
        )
        responseLength.set(bytes.size)
        redirectUrl.set(null)
    }

    override fun readResponse(dataOut: ByteArray, bytesToRead: Int, bytesRead: IntRef, callback: CefCallback): Boolean {
        val count = minOf(bytesToRead, bytes.size - offset)
        if (count <= 0) return false
        bytes.copyInto(dataOut, 0, offset, offset + count)
        offset += count
        bytesRead.set(count)
        return true
    }

    private fun inject(html: ByteArray, tag: String): ByteArray {
        val text = html.toString(Charsets.UTF_8)
        val at = text.indexOf("<head>") + "<head>".length
        if (at < "<head>".length) return html
        return (text.substring(0, at) + tag + text.substring(at)).toByteArray()
    }
}
