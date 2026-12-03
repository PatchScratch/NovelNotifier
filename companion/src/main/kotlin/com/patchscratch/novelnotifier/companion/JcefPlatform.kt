package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.SitePolicy
import com.patchscratch.novelnotifier.VisiblePage
import com.patchscratch.novelnotifier.WebPlatform
import com.patchscratch.novelnotifier.WebSession
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import javax.swing.SwingUtilities
import javax.swing.Timer
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefFrame
import org.cef.browser.CefMessageRouter
import org.cef.callback.CefCookieVisitor
import org.cef.callback.CefQueryCallback
import org.cef.handler.CefLifeSpanHandlerAdapter
import org.cef.handler.CefLoadHandler
import org.cef.handler.CefLoadHandlerAdapter
import org.cef.handler.CefMessageRouterHandlerAdapter
import org.cef.handler.CefRequestHandlerAdapter
import org.cef.misc.BoolRef
import org.cef.network.CefCookie
import org.cef.network.CefCookieManager
import org.cef.network.CefRequest
import org.json.JSONObject

/**
 * SiteClient's platform on the desktop (Batch 7e): one hidden, off-screen
 * Chromium per site's work, driven from the Swing thread, every one sharing
 * the engine's cookie jar. It stands where Android's headless WebView does,
 * with the same behaviour at each point, so the queue, the pacing and the
 * Cloudflare logic above it — SiteClient, in the shared module — cannot
 * tell the two apart.
 *
 * The browser is made the way the spike found a hidden one must be
 * (desktop-spike/RESULTS.md): off-screen, created at once, and never shown —
 * that loads pages and runs JavaScript with nothing on the screen, where a
 * windowed browser that was never shown does not load at all.
 *
 * A page Compose paints itself comes from here too ([newPaintedSession],
 * Batch 7f): the same off-screen browser with its frames kept, handed to
 * PaintedPage.
 */
class JcefPlatform(internal val engine: BrowserEngine) : WebPlatform {

    /** JCEF's browser methods are called on the Swing thread, as its own examples do. */
    override fun post(block: () -> Unit) = SwingUtilities.invokeLater(block)

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        Timer(delayMs.coerceAtLeast(0L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) { block() }
            .apply { isRepeats = false }
            .start()
    }

    /** A browser for a site's headless work. The engine must be up: see [BrowserEngine.prepare]. */
    override fun newSession(): WebSession = JcefSession(engine, engine.client())

    /**
     * Blocking read of the global CEF cookie jar for [url] (including HttpOnly
     * cookies), safe to call from any background IO thread so headless HTTP
     * clients (Syosetu, Kakuyomu, AlphaPolis) share sessions with visible
     * [PaintedPage] logins. Never logs cookie values.
     */
    fun cookiesBlocking(url: String, timeoutMs: Long = 350L): String? {
        if (engine.state.value !is BrowserState.Ready) return null
        val manager = runCatching { CefCookieManager.getGlobalManager() }.getOrNull() ?: return null
        val pairs = Collections.synchronizedList(mutableListOf<String>())
        val latch = CountDownLatch(1)
        runCatching {
            manager.visitUrlCookies(url, true, object : CefCookieVisitor {
                override fun visit(cookie: CefCookie?, count: Int, total: Int, delete: BoolRef?): Boolean {
                    val name = cookie?.name ?: return true
                    pairs.add("$name=${cookie.value}")
                    if (count == total - 1) latch.countDown()
                    return true
                }
            })
        }.onFailure {
            DebugLog.log("BROWSER", "cookiesBlocking failed", it)
            latch.countDown()
        }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        return synchronized(pairs) { pairs.takeIf { it.isNotEmpty() }?.joinToString("; ") }
    }

    /** Clears cookies for [url] from the global CEF cookie jar (used on sign-out). */
    fun clearCookies(url: String) {
        if (engine.state.value !is BrowserState.Ready) return
        runCatching { CefCookieManager.getGlobalManager()?.deleteCookies(url, "") }
    }

    /**
     * A browser for a page Compose paints itself (PaintedPage): off-screen
     * like a hidden one, its frames kept for it. The engine must be up.
     */
    fun newPaintedSession(): VisiblePage = JcefSession(engine, engine.client(), painted = true)
}

/**
 * One off-screen Chromium as a session: one forwarding handler set, whoever
 * the listener is — SiteClient's hidden browser, or a page on screen.
 */
internal class JcefSession(
    private val engine: BrowserEngine,
    private val client: CefClient,
    /** True for a page Compose paints itself: every frame is kept for it (see [Frame]). */
    painted: Boolean = false
) : VisiblePage, AutoCloseable {

    /** One frame as Chromium painted it: BGRA bytes, premultiplied — what Skia's N32 bitmaps hold here. */
    class Frame(val width: Int, val height: Int, val bytes: ByteArray)

    /** The last frame painted, and a counter that moves with each: PaintedPage recomposes on the counter. */
    @Volatile var frame: Frame? = null
        private set
    private val framesSeen = AtomicLong()
    private val _frames = MutableStateFlow(0L)
    val frames: StateFlow<Long> = _frames

    /** The browser itself: PaintedPage's DevTools calls and its canvas come from it. */
    internal val browser: CefBrowser

    /** True for a page Compose paints: its loads are logged here, as SiteClient logs a hidden session's. */
    private val painted: Boolean = painted

    /**
     * A painted page's viewport when it is not the canvas's own (DevTools
     * params for Emulation.setDeviceMetricsOverride, at a density other than
     * 100%): applied again at every main-frame load, like the User-Agent, so
     * a browser still coming up misses nothing. Null for a hidden session —
     * and for a page at 100%, which is emulated in nothing, like the spike's.
     */
    @Volatile internal var metrics: String? = null

    /**
     * The density a painted page will be shown at, as PaintedPage knows it
     * before the first load. At 100% the page is emulated in nothing and
     * DevTools is not touched until input needs it — the desktop-spike's
     * configuration, the one Cloudflare's check has let through. At another
     * density the viewport is emulated, and for that the DevTools client has
     * to be in place before the page loads: a scaled page gets the engine's
     * own identity told as an override at that moment, which makes JCEF
     * create the client and changes nothing else.
     */
    @Volatile internal var plannedScale: Float = 1f

    /** True once the viewport emulation was applied at a load start — the only place a first one takes. */
    @Volatile internal var metricsApplied = false

    /**
     * Whether a page's viewport is emulated to the UI's density. False by
     * default (2026-12-01): Novel Updates let Cloudflare's check through
     * once more — on a fresh profile, with the engine's own identity and
     * nothing emulated — after looping on everything emulated, and the site's
     * pages are the only ones on screen. So every page reads at 100% under
     * a larger UI for now; emulating a page again is a line here, once a
     * page's scale can be had without DevTools in the loop.
     */
    @Volatile internal var emulated: Boolean = false

    /** Whether a load is under way. */
    internal val isLoading: Boolean get() = loading

    /**
     * Where a painted browser's canvas lives, once PaintedPage has given it
     * one: the window outlives the page's composition and goes with the
     * browser — after it closes.
     */
    @Volatile internal var canvasHost: CanvasHost? = null

    override var listener: WebSession.Listener? = null

    /**
     * The User-Agent this session presents when a load begins, or null for
     * the engine's own. A visible page's identity and a hidden one's must
     * agree — Cloudflare fingerprints the UA — so both take theirs from the
     * same policy, SitePolicy, through the same setter.
     */
    @Volatile private var uaOverride: String? = null

    /** The URL this session was asked to load itself: its navigation is not the page's, and is not intercepted. */
    @Volatile private var ownLoad: String? = null

    /** True once the first load was asked for: a new browser's own blank page is not reported, as a WebView's is not. */
    @Volatile private var loading = false

    // A browser made at once is only half there until its own blank page has loaded: a load or a
    // script asked for before that is dropped without a word (measured in the windowless check).
    // So everything asked of a new browser waits for that page, then goes — as a WebView queues
    // until its view is ready. Guarded by [readyLock]; the page's word arrives on Chromium's thread.
    private val readyLock = Any()
    private var blankDone = false
    private val waiting = mutableListOf<() -> Unit>()

    @Volatile private var destroyed = false

    private val evalCallbacks = ConcurrentHashMap<Long, (String?) -> Unit>()
    private val evalIds = AtomicLong()


    init {
        client.addLoadHandler(object : CefLoadHandlerAdapter() {
            // A callback's frame and browser are JCEF's proxies: valid on Chromium's
            // thread, during the callback, and null when asked later from another. So
            // everything they hold is read here, now, and only plain values travel on.
            override fun onLoadStart(b: CefBrowser, frame: CefFrame, transitionType: CefRequest.TransitionType) {
                if (!frame.isMain) return
                val url = frame.url
                // The browser's own blank page is not what was asked for, and a WebView does not report its own.
                if (!blankDone && url == "about:blank") return
                if (painted) DebugLog.log("PAGE", "a page on screen started: $url")
                // Applied again for every document: a navigation to another site runs in a new renderer.
                applyUserAgent(b)
                metrics?.let {
                    devtools("Emulation.setDeviceMetricsOverride", it, b)
                    metricsApplied = true
                }
                report { it.onPageStarted(url) }
            }

            override fun onLoadEnd(b: CefBrowser, frame: CefFrame, httpStatusCode: Int) {
                if (!frame.isMain) return
                val url = frame.url
                if (!blankDone && url == "about:blank") {
                    // The browser is ready now: what was waiting for it goes, from here, on Chromium's own thread.
                    val due = synchronized(readyLock) { blankDone = true; waiting.toList().also { waiting.clear() } }
                    due.forEach { it() }
                    return
                }
                if (painted) DebugLog.log("PAGE", "a page on screen finished: $url ($httpStatusCode)")
                report { it.onPageFinished(url) }
            }

            override fun onLoadError(b: CefBrowser, frame: CefFrame, errorCode: CefLoadHandler.ErrorCode, errorText: String, failedUrl: String) {
                // Sub-frames fail all the time and mean nothing to the page, and a navigation this
                // session cancelled itself is no failure: a WebView reports neither.
                if (frame.isMain && errorCode != CefLoadHandler.ErrorCode.ERR_ABORTED) {
                    if (painted) DebugLog.log("PAGE", "a page on screen failed: $failedUrl — $errorText (${errorCode})")
                    report { it.onError(androidCode(errorCode), "$errorText (${errorCode})") }
                }
            }
        })

        client.addLifeSpanHandler(object : CefLifeSpanHandlerAdapter() {
            /** target="_blank" and window.open(): a WebView with multiple windows switched off
             *  loads the target in itself, and so does this. */
            override fun onBeforePopup(b: CefBrowser, frame: CefFrame, targetUrl: String, targetFrameName: String): Boolean {
                navigate(targetUrl)
                return true
            }
        })

        client.addRequestHandler(object : CefRequestHandlerAdapter() {
            override fun onBeforeBrowse(b: CefBrowser, frame: CefFrame, request: CefRequest, userGesture: Boolean, hasRedirect: Boolean): Boolean {
                if (!frame.isMain) return false
                val target = request.url
                // The load this session asked for goes as asked; every navigation from then on — a link,
                // a script, a redirect — is the page's, and may be redirected before it loads.
                if (target == ownLoad) { ownLoad = null; return false }
                return navigate(target)
            }

            override fun onOpenURLFromTab(b: CefBrowser, frame: CefFrame, targetUrl: String, userGesture: Boolean): Boolean {
                navigate(targetUrl)
                return true
            }
        })

        // JavaScript with a result: JCEF's executeJavaScript returns nothing, so the value
        // travels back as a message.
        val router = CefMessageRouter.create()
        client.addMessageRouter(router)
        router.addHandler(object : CefMessageRouterHandlerAdapter() {
            override fun onQuery(b: CefBrowser, frame: CefFrame, queryId: Long, request: String, persistent: Boolean, callback: CefQueryCallback): Boolean {
                val json = runCatching { JSONObject(request) }.getOrNull() ?: return false
                if (!json.has("__eval")) return false
                val id = json.getLong("__eval")
                val value = if (json.isNull("value")) null else json.getString("value")
                // Delivered where the ask was made, as a WebView delivers it on the main thread.
                SwingUtilities.invokeLater { evalCallbacks.remove(id)?.invoke(value) }
                callback.success("")
                return true
            }
        }, true)

        browser = client.createBrowser("about:blank", true, false)
        // Off-screen, made at once and never shown: that is what loads with nothing on the screen.
        browser.createImmediately()
        if (painted) {
            // Frames arrive on Chromium's thread: copied there, and only thread-safe state is touched.
            browser.renderHandler?.setOnPaintListener { event ->
                // A <select>'s dropdown is painted as a popup over the page: it is not the page.
                if (event.popup) return@setOnPaintListener
                val bytes = ByteArray(event.renderedFrame.remaining()).also { event.renderedFrame.duplicate().get(it) }
                frame = Frame(event.width, event.height, bytes)
                // The flow is a StateFlow: a slow collector skips frames rather than queueing them.
                _frames.value = framesSeen.incrementAndGet()
            }
        }
    }

    /** A page's navigation: redirected before it loads when the listener says so. True when it was cancelled. */
    private fun navigate(target: String): Boolean {
        val replacement = listener?.intercept(target)
        if (replacement == null || replacement == target) return false
        browser.loadURL(replacement)
        return true
    }

    /** The listener's callbacks, on the Swing thread; none before the first load was asked for. */
    private fun report(block: (WebSession.Listener) -> Unit) {
        if (!loading) return
        SwingUtilities.invokeLater { if (!destroyed) listener?.let(block) }
    }

    /**
     * Run [action] on the browser now when it is ready, else the moment its
     * own blank page has loaded. Should that page never say so, a timer lets
     * the waiting go anyway: nothing waits on a browser for good.
     */
    private fun whenReady(action: () -> Unit) {
        val runNow = synchronized(readyLock) {
            if (blankDone) true else { waiting += action; false }
        }
        if (runNow) {
            action()
            return
        }
        Timer(READY_FALLBACK_MS) {
            val due = synchronized(readyLock) { if (blankDone) emptyList() else { blankDone = true; waiting.toList().also { waiting.clear() } } }
            if (due.isNotEmpty()) DebugLog.log("BROWSER", "a browser's blank page never finished; going on after $READY_FALLBACK_MS ms")
            due.forEach { it() }
        }.apply { isRepeats = false }.start()
    }

    override fun load(url: String) {
        loading = true
        // The policy's identity for the host, as SiteClient asks of its own loads: a page on
        // screen and the hidden sessions then agree, which is what Cloudflare's clearance is bound to.
        userAgent = SitePolicy.uaFor(url, userAgent)
        ownLoad = url
        whenReady { browser.loadURL(url) }
    }

    override fun evaluateJavascript(script: String, callback: (String?) -> Unit) {
        val id = evalIds.incrementAndGet()
        evalCallbacks[id] = callback
        // Evaluated as a WebView evaluates it — the script's completion value, as JSON text, and
        // "null" when it ends in nothing or throws; a promise is awaited first, so a fetch reads back.
        val wrapped = """(function(){Promise.resolve().then(function(){return eval(${JSONObject.quote(script)});}).then(function(r){
cefQuery({request:JSON.stringify({__eval:$id,value:(r===undefined)?null:JSON.stringify(r)}),persistent:false,onSuccess:function(){},onFailure:function(){}});
},function(e){cefQuery({request:JSON.stringify({__eval:$id,value:null}),persistent:false,onSuccess:function(){},onFailure:function(){}});});})()"""
        whenReady { if (!destroyed) browser.executeJavaScript(wrapped, browser.url, 0) }
        // A page that never answers must not hold the ask for good.
        Timer(EVAL_TIMEOUT_MS) {
            evalCallbacks.remove(id)?.let { left -> SwingUtilities.invokeLater { left(null) } }
        }.apply { isRepeats = false }.start()
    }

    /**
     * The cookies a request to [url] carries, as a Cookie header — the
     * HttpOnly ones included, since a login cookie usually is one (Novel
     * Updates' is; Android's CookieManager.getCookie includes them too, and
     * a visit without them never saw the sign-in). The jar is visited on
     * Chromium's thread and answers some time later: the read is answered
     * once, when the last cookie has been seen or shortly after, whichever
     * comes first — null when there are none. A cookie's value is never
     * logged.
     */
    override fun cookies(url: String, callback: (String?) -> Unit) {
        // Chromium's thread appends while the timer's reads: one list, locked by both.
        val pairs = Collections.synchronizedList(mutableListOf<String>())
        val answered = AtomicBoolean(false)
        fun answer() {
            if (answered.compareAndSet(false, true)) {
                val header = synchronized(pairs) { pairs.takeIf { it.isNotEmpty() }?.joinToString("; ") }
                callback(header)
            }
        }
        runCatching {
            val manager = CefCookieManager.getGlobalManager()
            if (manager == null) return answer()
            manager.visitUrlCookies(url, true, object : CefCookieVisitor {
                // count is the 0-based index of the cookie being visited, total their number.
                override fun visit(cookie: CefCookie?, count: Int, total: Int, copyOfIndexOrNext: BoolRef?): Boolean {
                    val name = cookie?.name ?: return true
                    pairs.add("$name=${cookie.value}")
                    // The last of the lot: answer once the visit is over, not from inside it.
                    if (count == total - 1) SwingUtilities.invokeLater { answer() }
                    return true
                }
            })
        }.onFailure { DebugLog.log("BROWSER", "could not read the cookies for a page", it) }
        // A visit with no cookie never calls back, and one that stalls must not hold the read for good.
        Timer(COOKIE_READ_MS) { answer() }.apply { isRepeats = false }.start()
    }

    override fun currentUrl(): String? = browser.url?.takeIf { it.isNotBlank() }

    /** True once a User-Agent override was told to this browser: it takes a DevTools call to undo. */
    @Volatile private var uaOverridden = false

    /** What the policy asked for, else the engine's own. Asking for the engine's own clears an override. */
    override var userAgent: String
        get() = uaOverride ?: engine.defaultUserAgent
        set(value) {
            uaOverride = value.trim().takeIf { it.isNotBlank() && it != engine.defaultUserAgent }
            // The next load applies it too, so a browser still coming up misses nothing.
            whenReady { applyUserAgent(browser) }
        }

    /**
     * Make the page's navigator agree with the identity asked for — through
     * DevTools, since a header rule alone leaves navigator.userAgent as it
     * was, which is how a site tells. Only when it differs from the engine's
     * own, or when the page is shown at another density and its viewport
     * emulation needs the client this creates: a page at 100% asked for the
     * engine's own identity gets no DevTools call at all. That matters for a
     * check like Cloudflare's, which reads what is emulated: the desktop-spike
     * passed it with nothing emulated.
     */
    private fun applyUserAgent(b: CefBrowser) {
        val ua = uaOverride
        if (ua == null && !uaOverridden && !(painted && plannedScale != 1f && emulated)) return
        uaOverridden = ua != null
        val params = JSONObject().put("userAgent", ua ?: engine.defaultUserAgent).put("acceptLanguage", "en-US,en")
        devtools("Emulation.setUserAgentOverride", params.toString(), b)
    }

    /**
     * A DevTools command, fire-and-forget: JCEF's futures here never
     * complete, yet the commands take effect (the spike's finding).
     */
    internal fun devtools(method: String, paramsJson: String, b: CefBrowser = browser) {
        runCatching {
            val client = b.devToolsClient
            if (client == null) DebugLog.log("BROWSER", "no DevTools client yet for $method")
            else client.executeDevToolsMethod(method, paramsJson)
        }.onFailure { DebugLog.log("BROWSER", "DevTools $method failed", it) }
    }

    override fun close() = destroy()

    override fun destroy() {
        destroyed = true
        listener = null
        synchronized(readyLock) { waiting.clear() }
        evalCallbacks.keys.toList().forEach { id -> evalCallbacks.remove(id)?.invoke(null) }
        runCatching { browser.close(true) }
        runCatching { client.dispose() }
        // The canvas's window goes last, with its browser gone: on the Swing thread, where it was made.
        canvasHost?.let { host -> canvasHost = null; SwingUtilities.invokeLater { host.release() } }
        DebugLog.log("BROWSER", "a hidden browser was released")
    }

    companion object {
        const val EVAL_TIMEOUT_MS = 20_000

        /** How long after a page finished its cookies are read back: the visit answers on Chromium's thread. */
        const val COOKIE_READ_MS = 250

        /** How long a new browser's blank page is given to load before what waits for it goes anyway. */
        const val READY_FALLBACK_MS = 3_000

        /**
         * A load error as Android numbers them (WebViewClient's constants),
         * as far as Chromium's names reach; the rest are "unknown".
         */
        fun androidCode(code: CefLoadHandler.ErrorCode): Int = when (code) {
            CefLoadHandler.ErrorCode.ERR_NAME_NOT_RESOLVED -> -2                    // ERROR_HOST_LOOKUP
            CefLoadHandler.ErrorCode.ERR_CONNECTION_REFUSED -> -6                   // ERROR_CONNECT
            CefLoadHandler.ErrorCode.ERR_TIMED_OUT -> -8                            // ERROR_TIMEOUT
            CefLoadHandler.ErrorCode.ERR_CONNECTION_RESET,
            CefLoadHandler.ErrorCode.ERR_CONNECTION_CLOSED -> -7                    // ERROR_IO
            CefLoadHandler.ErrorCode.ERR_INTERNET_DISCONNECTED -> -2                  // a WebView with no network says host lookup
            CefLoadHandler.ErrorCode.ERR_SSL_PROTOCOL_ERROR,
            CefLoadHandler.ErrorCode.ERR_CERT_COMMON_NAME_INVALID -> -11             // ERROR_FAILED_SSL_HANDSHAKE
            else -> -1                                                              // ERROR_UNKNOWN
        }
    }
}
