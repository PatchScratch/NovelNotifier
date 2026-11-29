package com.patchscratch.novelnotifier.spike

import java.awt.Component
import java.io.File
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.function.Consumer
import kotlinx.coroutines.swing.Swing
import org.json.JSONObject
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter
import org.cef.CefApp
import org.cef.CefClient
import org.cef.CefSettings
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefDisplayHandlerAdapter
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRenderHandler
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.handler.CefResourceRequestHandler
import org.cef.handler.CefResourceRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.cef.network.CefCookieManager
import org.cef.network.CefRequest
import org.cef.network.CefResponse

/** One log for the window and the results file, fed from any thread. */
/** One frame as Chromium painted an off-screen browser: BGRA bytes, premultiplied, which is
 *  what Skia's N32 bitmaps hold on this machine. */
class BgraFrame(val width: Int, val height: Int, val bytes: ByteArray)

class Log {
    val lines = MutableStateFlow<List<String>>(emptyList())

    fun add(text: String) {
        val stamp = java.time.LocalTime.now().format(java.time.format.DateTimeFormatter.ofPattern("HH:mm:ss"))
        val line = "$stamp  $text"
        lines.value = (lines.value + line).takeLast(800)
        // Kept on disk too: what happened in a run by hand should outlive its window.
        runCatching {
            File("run").mkdirs()
            File("run/spike.log").appendText(line + "\n")
        }
    }
}

/**
 * The rules an Android app puts in `WebViewClient` and `WebSettings`, in one place, so that
 * each has its counterpart below.
 */
class Rules {
    /** `shouldInterceptRequest` returning an empty response: never fetched at all. */
    val blocked = setOf("/ad.png", "/tracker.js")

    /** `shouldOverrideUrlLoading` returning true. */
    val intercepted = setOf("/intercept-me")

    /** `WebSettings.setUserAgentString`, per host. A host left out keeps the engine's own. */
    val userAgentByHost = mapOf(
        "127.0.0.1" to "NovelNotifierSpike/1.0 (Linux; UA set for host 127.0.0.1)",
    )

    fun userAgentFor(url: String): String? = runCatching { URI(url).host }.getOrNull()?.let { userAgentByHost[it] }
    fun pathOf(url: String): String? = runCatching { URI(url).path }.getOrNull()
    fun shouldBlock(url: String) = pathOf(url) in blocked
    fun shouldCancelNavigation(url: String) = pathOf(url) in intercepted
}

/**
 * Chromium for this process, and what a tab needs around it.
 *
 * One `CefApp` per process: all its clients share the global request context, and with it the
 * cookie jar. Browser methods are called on the Swing thread, as JCEF's own examples do; its
 * callbacks arrive on Chromium's threads and only touch thread-safe state.
 */
class Engine(val log: Log, val navigator: NavigatorHost, val cacheDir: File, private val jcefArgs: List<String>, private val verbose: Boolean) {
    val rules = Rules()

    lateinit var app: CefApp
        private set

    private val evalPending = ConcurrentHashMap<Long, CompletableDeferred<String>>()
    private val ids = AtomicLong()

    /** Input events the echo page received, newest last. */
    val pageEvents = MutableStateFlow<List<String>>(emptyList())

    /** Every message any page sends, from any tab. */
    private val queryHandler = object : CefMessageRouterHandlerAdapter() {
        override fun onQuery(
            browser: CefBrowser,
            frame: CefFrame,
            queryId: Long,
            request: String,
            persistent: Boolean,
            callback: CefQueryCallback,
        ): Boolean {
            val json = runCatching { JSONObject(request) }.getOrNull() ?: return false
            when {
                json.has("__eval") -> {
                    val value = json.opt("value")
                    val text = when (value) {
                        null, JSONObject.NULL -> "null"
                        is String -> JSONObject.quote(value)
                        else -> value.toString()
                    }
                    evalPending.remove(json.getLong("__eval"))?.complete(text)
                }
                json.has("__bridge") -> {
                    val args = json.getJSONArray("args")
                    navigator.received(json.getString("__bridge"), (0 until args.length()).map { args.optString(it) })
                }
                json.has("__pageEvent") -> {
                    pageEvents.value = (pageEvents.value + "${json.getString("__pageEvent")} ${json.optString("data")}").takeLast(40)
                }
                else -> return false
            }
            callback.success("")
            return true
        }
    }

    /** Starts Chromium. On the first run this unpacks the natives, so it can take a while. */
    fun start(): Long {
        val started = System.nanoTime()
        val builder = CefAppBuilder().apply {
            setInstallDir(File(cacheDir, "jcef"))
            // With a profile on disk Chromium runs its own first-run flow, and when there is no
            // one to show it to, the browser process exits with code 28 (EULA_REFUSED).
            addJcefArgs("--no-first-run")
            // A WebView with multiple windows switched off opens a window.open() in itself,
            // gesture or not. The second switch is what lifts Chromium's gesture requirement,
            // so that onBeforePopup sees the popup at all.
            addJcefArgs("--disable-popup-blocking")
            if (jcefArgs.isNotEmpty()) log.add("Chromium switches: ${jcefArgs.joinToString(" ")}")
            addJcefArgs(*jcefArgs.toTypedArray())
            if (verbose) {
                getCefSettings().log_severity = CefSettings.LogSeverity.LOGSEVERITY_INFO
                addJcefArgs("--enable-logging=stderr", "--v=1")
            }
            getCefSettings().apply {
                // Off-screen rendering must be on for any browser drawn that way; a browser
                // drawn into its own window works with it on too.
                windowless_rendering_enabled = true
                cache_path = File(cacheDir, "cache").absolutePath
                persist_session_cookies = true
                locale = "en-US"
                log_file = File(cacheDir, "cef.log").absolutePath
            }
            setAppHandler(object : MavenCefAppHandlerAdapter() {
                override fun stateHasChanged(state: CefApp.CefAppState) = log.add("Chromium: $state")
            })
        }
        app = builder.build()
        return (System.nanoTime() - started) / 1_000_000
    }

    fun shutdown() {
        runCatching { app.dispose() }
    }

    /**
     * Runs JavaScript in the main frame and returns its result as JSON text, the way
     * `WebView.evaluateJavascript` does. JCEF's `executeJavaScript` returns nothing, so the
     * result travels back as a message.
     */
    suspend fun eval(browser: CefBrowser, js: String, timeoutMs: Long = 8_000): String = withContext(Dispatchers.Swing) {
        val id = ids.incrementAndGet()
        val answer = CompletableDeferred<String>()
        evalPending[id] = answer
        // A promise is resolved first, so a fetch can be read back the same way.
        val wrapped = """(function(){Promise.resolve().then(function(){return ($js);}).then(function(r){
if(r===undefined)r=null;
cefQuery({request:JSON.stringify({__eval:${id},value:r}),persistent:false,onSuccess:function(){},onFailure:function(){}});
},function(e){cefQuery({request:JSON.stringify({__eval:${id},value:{__evalError:String(e)}}),persistent:false,
onSuccess:function(){},onFailure:function(){}});});})()"""
        browser.executeJavaScript(wrapped, browser.url, 0)
        val result = withTimeoutOrNull(timeoutMs) { answer.await() }
        evalPending.remove(id)
        result ?: "<<no answer in $timeoutMs ms>>"
    }

    /** Cookies in the shared jar, as `CookieManager` would list them on Android. The visit
     *  is asynchronous, and an empty jar calls back not at all, so it is waited for. */
    suspend fun cookies(): List<String> {
        val out = mutableListOf<String>()
        val done = CompletableDeferred<Unit>()
        CefCookieManager.getGlobalManager().visitAllCookies(object : org.cef.callback.CefCookieVisitor {
            override fun visit(cookie: CefCookie, count: Int, total: Int, deleteNext: BoolRef): Boolean {
                // A name is evidence enough; a value is a credential, and a Cloudflare
                // clearance cookie showed up here on the first Novel Updates load.
                out += "${cookie.name}  domain=${cookie.domain} path=${cookie.path}"
                if (count == total - 1) done.complete(Unit)
                return true
            }
        })
        withTimeoutOrNull(3_000) { done.await() }
        return out
    }

    /** A browser with the handlers an app gives a WebView, plus what the experiments observe. */
    inner class Tab(val name: String, offscreen: Boolean, val applyUserAgentRule: Boolean = true) {

        /** Popups the page asked for that reached the handler. */
        val popups = MutableStateFlow(0)
        val client: CefClient = app.createClient()
        val browser: CefBrowser

        val title = MutableStateFlow("")
        val address = MutableStateFlow("about:blank")
        val loading = MutableStateFlow(false)
        val lastStatus = MutableStateFlow<Int?>(null)
        private var lastError: String? = null
        private val mainFrameDone = Channel<Unit>(Channel.UNLIMITED)

        /** The URL a load is waiting for, and whether its main frame started loading. A new
         *  browser's own first load is its blank page, which is not what was asked for. */
        @Volatile private var awaiting: String? = null
        @Volatile private var awaitedLoadStarted = false

        /** Off-screen only: frames painted, and the last size painted. */
        val osrFrames = AtomicLong()
        val osrSize = MutableStateFlow("")

        /** Off-screen, painted by Compose: the last frame, and how many came before it. */
        @Volatile var lastFrame: BgraFrame? = null
        val frames = MutableStateFlow(0L)

        /** JCEF's own component: a native canvas when windowed, a Swing panel when off-screen. */
        val uiComponent: Component by lazy { browser.uiComponent }

        init {
            client.addDisplayHandler(object : CefDisplayHandlerAdapter() {
                override fun onTitleChange(b: CefBrowser, title: String) { this@Tab.title.value = title }

                override fun onAddressChange(b: CefBrowser, frame: CefFrame, url: String) {
                    if (frame.isMain) address.value = url
                }

                override fun onConsoleMessage(b: CefBrowser, level: CefSettings.LogSeverity, message: String, source: String, line: Int): Boolean {
                    log.add("  console [$name] $message (${source.substringAfterLast('/')}:$line)")
                    return false
                }
            })

            client.addLoadHandler(object : CefLoadHandlerAdapter() {
                override fun onLoadingStateChange(b: CefBrowser, isLoading: Boolean, canGoBack: Boolean, canGoForward: Boolean) {
                    loading.value = isLoading
                }

                override fun onLoadStart(b: CefBrowser, frame: CefFrame, transitionType: CefRequest.TransitionType) {
                    if (frame.isMain && awaiting != null && frame.url != "about:blank") awaitedLoadStarted = true
                }

                override fun onLoadEnd(b: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                    if (frame.isMain) {
                        lastStatus.value = httpStatusCode
                        val want = awaiting
                        if (awaitedLoadStarted || (want != null && sameDocument(frame.url, want))) mainFrameDone.trySend(Unit)
                    }
                }

                override fun onLoadError(b: CefBrowser, frame: CefFrame, errorCode: CefLoadHandler.ErrorCode, errorText: String, failedUrl: String) {
                    if (frame.isMain) {
                        lastError = "$errorCode"
                        log.add("  [$name] load error $errorCode $errorText at $failedUrl")
                        mainFrameDone.trySend(Unit)
                    }
                }
            })

            client.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
                /** `target="_blank"` and `window.open`. A WebView with multiple windows off
                 *  loads the target in itself, and so does this. */
                override fun onBeforePopup(b: CefBrowser, frame: CefFrame, targetUrl: String, targetFrameName: String): Boolean {
                    popups.value += 1
                    log.add("onBeforePopup $targetUrl -> cancelled, loaded in the same browser")
                    javax.swing.SwingUtilities.invokeLater { b.loadURL(targetUrl) }
                    return true
                }
            })

            val perRequest = object : CefResourceRequestHandlerAdapter() {
                override fun onBeforeResourceLoad(b: CefBrowser, frame: CefFrame, request: CefRequest): Boolean {
                    val url = request.url
                    if (rules.shouldBlock(url)) {
                        log.add("onBeforeResourceLoad blocked $url")
                        return true
                    }
                    if (applyUserAgentRule) rules.userAgentFor(url)?.let { ua ->
                        val headers = HashMap<String, String>()
                        request.getHeaderMap(headers)
                        headers["User-Agent"] = ua
                        request.setHeaderMap(headers)
                    }
                    return false
                }

                override fun getResourceHandler(b: CefBrowser, frame: CefFrame, request: CefRequest) = navigator.handlerFor(request.url)

                override fun onResourceResponse(b: CefBrowser, frame: CefFrame, request: CefRequest, response: CefResponse): Boolean {
                    if (request.resourceType == CefRequest.ResourceType.RT_MAIN_FRAME) lastStatus.value = response.status
                    return false
                }
            }

            client.addRequestHandler(object : CefRequestHandlerAdapter() {
                override fun onBeforeBrowse(b: CefBrowser, frame: CefFrame, request: CefRequest, userGesture: Boolean, hasRedirect: Boolean): Boolean {
                    val cancel = rules.shouldCancelNavigation(request.url)
                    log.add("onBeforeBrowse ${request.url}  main=${frame.isMain} gesture=$userGesture -> ${if (cancel) "CANCELLED" else "allowed"}")
                    return cancel
                }

                override fun onOpenURLFromTab(b: CefBrowser, frame: CefFrame, targetUrl: String, userGesture: Boolean): Boolean {
                    log.add("onOpenURLFromTab $targetUrl -> cancelled, loaded in the same browser")
                    javax.swing.SwingUtilities.invokeLater { b.loadURL(targetUrl) }
                    return true
                }

                override fun getResourceRequestHandler(
                    b: CefBrowser,
                    frame: CefFrame,
                    request: CefRequest,
                    isNavigation: Boolean,
                    isDownload: Boolean,
                    requestInitiator: String,
                    disableDefaultHandling: BoolRef,
                ): CefResourceRequestHandler = perRequest
            })

            // Messages from this tab's pages arrive on the engine's query handler.
            val router = CefMessageRouter.create()
            client.addMessageRouter(router)
            router.addHandler(queryHandler, true)

            browser = client.createBrowser("about:blank", offscreen, false)
            browser.renderHandler?.setOnPaintListener(Consumer { event ->
                osrFrames.incrementAndGet()
                osrSize.value = "${event.width}x${event.height}"
                val bytes = ByteArray(event.renderedFrame.remaining()).also { event.renderedFrame.duplicate().get(it) }
                lastFrame = BgraFrame(event.width, event.height, bytes)
                frames.value = osrFrames.get()
            })
        }

        suspend fun eval(js: String): String = this@Engine.eval(browser, js)

        /** The window that holds JCEF's canvas for a browser Compose paints itself. */
        private var offScreenHost: javax.swing.JWindow? = null

        /**
         * Gives an off-screen browser its size for Compose to paint. JCEF only creates and
         * resizes such a browser through its own canvas, which has to be showing somewhere.
         * So the canvas sits in a popup-type window parked outside the screen: a window the
         * window manager does not manage, as Swing's own popup menus are. A window of an
         * ordinary type was pulled back to (0,0) on this desktop.
         */
        suspend fun sizeUnshown(width: Int, height: Int) = withContext(Dispatchers.Swing) {
            val main = java.awt.Window.getWindows().firstOrNull { it is javax.swing.JFrame && it.isShowing }
            val host = offScreenHost ?: javax.swing.JWindow(main).also { window ->
                offScreenHost = window
                @Suppress("USELESS_PROPERTY_ACCESSOR")
                window.setType(java.awt.Window.Type.POPUP)
                window.setFocusableWindowState(false)
                window.layout = java.awt.BorderLayout()
                window.add(uiComponent, java.awt.BorderLayout.CENTER)
            }
            host.setSize(width, height)
            host.location = java.awt.Point(-(width + 200), -(height + 200))
            host.isVisible = true
        }

        /** Where the host window of a Compose-painted browser is, for the record. */
        suspend fun hostState(): String = withContext(Dispatchers.Swing) {
            val host = offScreenHost ?: return@withContext "no host window"
            val onScreen = runCatching { host.locationOnScreen.toString() }.getOrElse { "nowhere" }
            val canvas = uiComponent
            "host window ${host.width}x${host.height} at $onScreen, showing=${host.isShowing}, visible=${host.isVisible}; canvas ${canvas.width}x${canvas.height} showing=${canvas.isShowing} displayable=${canvas.isDisplayable}"
        }

        /** An input event sent through DevTools, which is a public API. The result is not
         *  waited for: JCEF's futures here did not complete, yet the commands took effect. */
        fun devtools(method: String, paramsJson: String) {
            runCatching { browser.devToolsClient?.executeDevToolsMethod(method, paramsJson) }
        }

        fun click(x: Int, y: Int) {
            devtools("Input.dispatchMouseEvent", """{"type":"mousePressed","x":$x,"y":$y,"button":"left","buttons":1,"clickCount":1,"pointerType":"mouse"}""")
            devtools("Input.dispatchMouseEvent", """{"type":"mouseReleased","x":$x,"y":$y,"button":"left","buttons":0,"clickCount":1,"pointerType":"mouse"}""")
        }

        fun wheel(x: Int, y: Int, deltaY: Int) =
            devtools("Input.dispatchMouseEvent", """{"type":"mouseWheel","x":$x,"y":$y,"deltaX":0,"deltaY":$deltaY,"pointerType":"mouse"}""")

        fun key(code: Int, key: String, text: String) {
            devtools("Input.dispatchKeyEvent", """{"type":"keyDown","code":"Key$key","key":"$key","windowsVirtualKeyCode":$code,"nativeVirtualKeyCode":$code,"text":"$text"}""")
            devtools("Input.dispatchKeyEvent", """{"type":"keyUp","code":"Key$key","key":"$key","windowsVirtualKeyCode":$code,"nativeVirtualKeyCode":$code}""")
        }

        /** Loads [url] and waits for the main frame to finish or fail. */
        suspend fun load(url: String, timeoutMs: Long = 30_000): Outcome {
            while (mainFrameDone.tryReceive().isSuccess) { /* drained */ }
            lastStatus.value = null
            val before = osrFrames.get()
            val started = System.nanoTime()
            awaiting = url
            awaitedLoadStarted = false
            lastError = null
            withContext(Dispatchers.Swing) { browser.loadURL(url) }
            val done = withTimeoutOrNull(timeoutMs) { mainFrameDone.receive() } != null
            awaiting = null
            return Outcome(
                requested = url,
                finished = done,
                status = lastStatus.value,
                address = address.value,
                title = title.value,
                ms = (System.nanoTime() - started) / 1_000_000,
                framesPainted = osrFrames.get() - before,
                error = lastError,
            )
        }

        fun close() {
            browser.close(true)
            client.dispose()
        }
    }

    private fun sameDocument(a: String, b: String): Boolean =
        a.substringBefore('#').trimEnd('/') == b.substringBefore('#').trimEnd('/')

    data class Outcome(
        val requested: String,
        val finished: Boolean,
        val status: Int?,
        val address: String,
        val title: String,
        val ms: Long,
        val framesPainted: Long,
        /** The load handler's error code, when the main frame reported one. */
        val error: String?,
    ) {
        override fun toString() =
            "HTTP $status in $ms ms, finished=$finished${error?.let { ", load error $it" } ?: ""}, ${framesPainted} frames painted, now at $address, «$title»"
    }
}
