package com.patchscratch.novelnotifier.spike

import java.awt.Canvas
import java.awt.Container
import java.awt.Rectangle
import java.awt.Robot
import java.awt.Window
import java.awt.event.KeyEvent
import java.awt.event.MouseEvent
import java.awt.event.MouseWheelEvent
import java.io.File
import javax.imageio.ImageIO
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.swing.Swing
import kotlinx.coroutines.async
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.awaitAll
import org.json.JSONObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext

enum class Mode(val label: String) {
    WINDOWED("Windowed: a native window inside the Compose window (mis-scaled here, and takes no input)"),
    OFFSCREEN("Off-screen: Chromium hands frames to JCEF, whose component shows them"),
    AWT_TEST("Plain AWT in a SwingPanel: a light panel and a native canvas, no Chromium"),
    OSR_COMPOSE("Off-screen, painted by Compose: frames drawn as an image, input through DevTools"),
}

class Options(val auto: Boolean, val cloudflare: Boolean, val exitAfterSeconds: Long, val jcefArgs: List<String>, val verbose: Boolean, val layoutsOnly: Boolean, val only: String?) {
    companion object {
        fun parse(args: List<String>): Options {
            fun value(name: String) = args.firstOrNull { it.startsWith("--$name=") }?.substringAfter('=')
            return Options(
                auto = "--auto" in args,
                cloudflare = "--cloudflare" in args,
                exitAfterSeconds = value("exit-after")?.toLongOrNull() ?: 0L,
                // `--jcef=--no-sandbox,--disable-gpu`: switches passed to Chromium itself.
                jcefArgs = value("jcef")?.split(',')?.filter { it.isNotBlank() } ?: emptyList(),
                verbose = "--verbose" in args,
                layoutsOnly = "--layouts-only" in args,
                // `--only=cloudflare`: nothing but the Novel Updates check.
                only = value("only"),
            )
        }
    }
}

/** Everything the window and the experiments share. */
/** What a page says it is: the script's view of itself, and the headers its own fetch sends. */
private const val SELF_REPORT = """(function () {
  var brands = navigator.userAgentData ? navigator.userAgentData.brands.map(function (b) { return b.brand + '/' + b.version; }).join(', ') : 'none';
  return fetch('/echo').then(function (r) { return r.json(); }).then(function (j) {
    return 'navigator.userAgent = ' + navigator.userAgent + '; brands ' + brands +
      '; headers sent: User-Agent = ' + j.headers['User-agent'] + ', Sec-CH-UA = ' + j.headers['Sec-CH-UA'];
  });
})()"""

private const val DEVTOOLS_UA = "NovelNotifierSpike/1.0 (Linux; UA set through DevTools)"

class Spike(val options: Options) {
    val log = Log()
    val navigator = NavigatorHost(log)
    lateinit var engine: Engine
        private set
    val echo = EchoServer()
    lateinit var windowed: Engine.Tab
        private set
    lateinit var offscreen: Engine.Tab
        private set

    val results = MutableStateFlow<List<String>>(emptyList())
    // Off-screen by default: the one of JCEF's two modes that takes input under Compose.
    val mode = MutableStateFlow(Mode.OFFSCREEN)
    val overlay = MutableStateFlow(false)
    val busy = MutableStateFlow(false)

    /** Chromium is up and the two tabs exist. */
    val ready = MutableStateFlow(false)

    /** Novel Updates is loaded at most once per run. */
    var cloudflareLoads = 0
        private set

    private val cacheDir = File(System.getProperty("user.home"), ".cache/novelnotifier/desktop-spike")

    fun section(title: String) {
        results.value = results.value + "" + "== $title"
    }

    fun result(text: String) {
        results.value = results.value + text
        log.add(text)
    }

    /** The last request that fetched [path] as a document from [host], for reading back what the server saw. */
    fun doc(path: String, host: String): String =
        echo.requestsTo(path, host).lastOrNull { it.dest == "document" }?.toString() ?: "nothing"

    fun tab(mode: Mode): Engine.Tab = when (mode) {
        Mode.WINDOWED -> windowed
        Mode.OFFSCREEN -> offscreen
        Mode.AWT_TEST -> offscreen
        Mode.OSR_COMPOSE -> composePainted
    }

    /** The browser whose frames Compose paints itself. Created at start. */
    lateinit var composePainted: Engine.Tab
        private set


    suspend fun ensureStarted() {
        if (::engine.isInitialized) return
        busy.value = true
        try {
            echo.start()
            engine = Engine(log, navigator, cacheDir, options.jcefArgs, options.verbose)
            val ms = withContext(Dispatchers.IO) { engine.start() }
            result("Chromium ${engine.app.version} started in $ms ms (natives and cache under $cacheDir)")
            result("echo server on ${echo.on127} and ${echo.onLocalhost}")
            windowed = engine.Tab("windowed", offscreen = false)
            offscreen = engine.Tab("offscreen", offscreen = true)
            composePainted = engine.Tab("compose-painted", offscreen = true).also { it.browser.createImmediately() }
            ready.value = true
            delay(1000)
        } finally {
            busy.value = false
        }
    }

    /** The whole list, as `--auto` runs it. */
    suspend fun runAll(onDone: suspend () -> Unit) {
        try {
            if (options.only == "cloudflare") {
                ensureStarted()
                cloudflareOnce()
                return
            }
            result("JVM before Chromium: ${Memory.sample()}")
            result("this JVM was started with: ${java.lang.management.ManagementFactory.getRuntimeMXBean().inputArguments.filter { !it.startsWith("-Dfile") && !it.startsWith("-Duser") && !it.startsWith("-Djava.io.tmpdir") && !it.startsWith("-Xmx") && !it.startsWith("-Xms") && !it.startsWith("--add-") }.joinToString(" ").ifEmpty { "no options of note" }}; uiScale=${System.getProperty("sun.java2d.uiScale")} enabled=${System.getProperty("sun.java2d.uiScale.enabled")}; screen ${java.awt.Toolkit.getDefaultToolkit().screenResolution} dpi, AWT transform ${java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX}")
            ensureStarted()
            result("after start, two blank tabs: ${Memory.sample()}")
            for (m in listOf(Mode.AWT_TEST, Mode.OFFSCREEN, Mode.WINDOWED, Mode.OSR_COMPOSE)) {
                mode.value = m
                delay(2500)
                // The publication page has a blue heading, which shows at once whether red and blue are swapped.
                val url = if (m == Mode.OSR_COMPOSE) "https://${NavigatorHost.PACKAGE_HOST}/ch1.xhtml" else echo.on127 + "/page"
                val outcome = if (m == Mode.AWT_TEST) null else tab(m).load(url, timeoutMs = 8_000)
                delay(2000)
                capture(m.name.lowercase())
                result("${m.label}: $outcome")
                if (m == Mode.OSR_COMPOSE) {
                    result("  ${tab(m).osrFrames.get()} frames arrived in Compose, last ${tab(m).osrSize.value}")
                    result("  JCEF's canvas: ${where(tab(m).uiComponent)}")
                    result("  ${tab(m).hostState()}")
                    result("  the page measures itself: ${tab(m).eval("window.innerWidth + 'x' + window.innerHeight + ', devicePixelRatio ' + window.devicePixelRatio")}")
                }
                if (m != Mode.AWT_TEST && m != Mode.OSR_COMPOSE) {
                    result("  JCEF's component: ${describe(tab(m).uiComponent)}")
                    result("  ${where(tab(m).uiComponent)}; render handler ${tab(m).browser.renderHandler?.javaClass?.simpleName}")
                    result("  the page measures itself: ${tab(m).eval("window.innerWidth + 'x' + window.innerHeight + ', devicePixelRatio ' + window.devicePixelRatio + ', screen ' + screen.width + 'x' + screen.height")}")
                    result("  the AWT scale of this screen, as Java sees it: ${java.awt.Toolkit.getDefaultToolkit().screenResolution} dpi; default transform scale ${java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX}")
                }
                overlay.value = true
                delay(1500)
                capture(m.name.lowercase() + "-overlay")
                overlay.value = false

                if (m == Mode.OSR_COMPOSE) {
                    // The echo page reports the events it is given.
                    tab(m).load(echo.on127 + "/page")
                    delay(1500)
                    val before = engine.pageEvents.value.size
                    tab(m).click(120, 90)
                    tab(m).key(65, "a", "a")
                    tab(m).wheel(120, 300, 100)
                    delay(1500)
                    result("  input through DevTools, a click, a key and a wheel turn; the page received: ${engine.pageEvents.value.drop(before).joinToString("  |  ").ifEmpty { "nothing" }}")
                }
            }
            if (!options.layoutsOnly) {
                scrapeSurface()
                hiddenBrowsers()
                offscreenInput()
                navigatorHost()
                memory()
            }
            if (options.cloudflare) cloudflareOnce()
        } catch (e: Throwable) {
            result("FAILED: $e")
            e.printStackTrace()
        } finally {
            File("run").mkdirs()
            File("run/results.txt").writeText(results.value.joinToString("\n"))
            onDone()
        }
    }

    fun exit() {
        File("run").mkdirs()
        File("run/results.txt").writeText(results.value.joinToString("\n"))
        if (::engine.isInitialized) engine.shutdown()
        echo.stop()
    }

    /** A picture of the window as it stands on the screen, native parts included. */
    suspend fun capture(name: String) = withContext(Dispatchers.Swing) {
        // The spike's own window, not the small ones that come and go.
        val onScreen = Window.getWindows().filter { it.isShowing }.maxByOrNull { it.width.toLong() * it.height } ?: return@withContext
        val dir = File("run").apply { mkdirs() }
        val image = Robot().createScreenCapture(Rectangle(onScreen.locationOnScreen, onScreen.size))
        ImageIO.write(image, "png", File(dir, "$name.png"))
        log.add("screenshot run/$name.png  (${image.width}x${image.height})")
    }

    /** Size, and whether the component is in a window's hierarchy, which is what a native canvas needs. */
    suspend fun where(component: java.awt.Component): String = withContext(Dispatchers.Swing) {
        var c: java.awt.Container? = component.parent
        val chain = mutableListOf<String>()
        while (c != null) { chain += c.javaClass.simpleName.ifEmpty { "<anonymous>" }; c = c.parent }
        val where = runCatching { "at ${component.locationOnScreen}" }.getOrElse { "nowhere on screen" }
        "${component.width}x${component.height} $where, displayable=${component.isDisplayable}, showing=${component.isShowing}, up: ${chain.joinToString(" > ").ifEmpty { "no parent" }}"
    }

    private fun describe(component: java.awt.Component): String {
        var native = false
        fun walk(c: java.awt.Component) {
            if (c is Canvas) native = true
            if (c is Container) c.components.forEach(::walk)
        }
        walk(component)
        val name = component.javaClass.simpleName.ifEmpty { component.javaClass.superclass.simpleName + " (anonymous)" }
        return "$name${if (native) ", holds a native Canvas" else ", lightweight"}"
    }

    /** Puts the local echo page into the view on screen, to try the mouse and keyboard on it. */
    suspend fun echoInView() {
        val tab = tab(mode.value)
        val outcome = tab.load(echo.on127 + "/page")
        delay(1500)
        result("the echo page is in the ${mode.value.name.lowercase()} view: $outcome")
        result("  ${where(tab.uiComponent)}")
    }

    suspend fun waitUntil(ms: Long = 8_000, check: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) {
            if (check()) return true
            delay(150)
        }
        return check()
    }

    /** Navigate, JavaScript with a result, a user agent per host, interception, blocking, cookies. */
    suspend fun scrapeSurface() {
        section("Scrape surface: what the WebView queue does on Android")
        val w = windowed

        result("navigate: ${w.load(echo.on127 + "/page")}")
        delay(1500)
        result("  the server saw: ${doc("/page", "127.0.0.1")}")

        for ((label, js) in listOf(
            "a number" to "1 + 1",
            "a string" to "document.title",
            "an object" to "({a: [1, 2], b: null})",
            "page text" to "document.getElementById('cookie').textContent",
            "a promise" to "fetch('/echo').then(function (r) { return r.json(); }).then(function (j) { return j.host; })",
            "a throw" to "(function () { throw new Error('boom'); })()",
            "undefined" to "undefined",
        )) {
            val started = System.nanoTime()
            val r = w.eval(js)
            result("evaluateJavascript, $label -> $r  (${(System.nanoTime() - started) / 1_000_000} ms)")
        }

        fun ua(path: String, host: String, dest: String) =
            echo.requestsTo(path, host).lastOrNull { it.dest == dest }?.userAgent
        val custom = engine.rules.userAgentByHost["127.0.0.1"]
        result("user agent set for host 127.0.0.1 only. Main document of 127.0.0.1/page: ${ua("/page", "127.0.0.1", "document")}")
        result("  its image /image.png: ${ua("/image.png", "127.0.0.1", "image")}")
        result("  its fetch of /echo:   ${ua("/echo", "127.0.0.1", "empty")}")
        w.load(echo.onLocalhost + "/page")
        delay(1500)
        result("  main document of localhost/page, no rule: ${ua("/page", "localhost", "document")}")
        result("  a fetch from it to 127.0.0.1/echo: ${w.eval("fetch('" + echo.on127 + "/echo').then(function (r) { return r.json(); }).then(function (j) { return j.host + ' saw ' + j.headers['User-agent']; })")}")
        result("  the engine's own user agent, as the page sees it: ${w.eval("navigator.userAgent")}")
        w.load(echo.on127 + "/page")
        delay(500)
        result("  what a page on 127.0.0.1 says of itself under the header rule: ${w.eval(SELF_REPORT)}")

        // The other way: DevTools, which is a browser's own "set the user agent".
        val d = engine.Tab("devtools-ua", offscreen = true, applyUserAgentRule = false).also { it.browser.createImmediately() }
        d.load(echo.onLocalhost + "/page")
        val devtools = withContext(Dispatchers.Swing) { d.browser.devToolsClient }
        val answer = runCatching {
            devtools?.executeDevToolsMethod("Emulation.setUserAgentOverride", JSONObject().put("userAgent", DEVTOOLS_UA).toString())?.get(5, TimeUnit.SECONDS)
        }.getOrElse { "failed: ${it.javaClass.simpleName}: ${it.message}" }
        d.load(echo.on127 + "/page")
        delay(500)
        result("user agent set through DevTools on one tab ($answer):")
        result("  what the page says of itself: ${d.eval(SELF_REPORT)}")
        result("  its image request carried: ${echo.requestsTo("/image.png", "127.0.0.1").lastOrNull()?.userAgent}")
        d.close()
        w.load(echo.on127 + "/page")
        delay(1000)

        var before = echo.requestsTo("/intercept-me").size
        val cancelled = w.load(echo.on127 + "/intercept-me", timeoutMs = 3_000)
        result("loadURL of a URL the app intercepts -> ${if (cancelled.finished) "a load event came" else "no load event in 3 s"}, status ${cancelled.status}, still at ${cancelled.address}; the server got ${echo.requestsTo("/intercept-me").size - before} requests for it")
        w.eval("document.getElementById('intercept').click()")
        delay(2000)
        result("a click on the same link -> the server got ${echo.requestsTo("/intercept-me").size - before} requests for it; still at ${w.address.value}")

        w.eval("document.getElementById('popup').click()")
        val popped = waitUntil { w.address.value.endsWith("/popup-target") }
        delay(800)
        result("window.open from the page -> onBeforePopup called ${w.popups.value} time(s); ${if (popped) "loaded in the same browser" else "not loaded"}: ${w.address.value} «${w.title.value}»")

        w.load(echo.on127 + "/page")
        delay(1500)
        result("blocked: /ad.png naturalWidth ${w.eval("document.getElementById('ad').naturalWidth")}, tracker ${w.eval("typeof window.tracked")}; the server got ${echo.requestsTo("/ad.png").size} requests for /ad.png and ${echo.requestsTo("/tracker.js").size} for /tracker.js")
        result("allowed: /image.png naturalWidth ${w.eval("document.getElementById('ok').naturalWidth")}")

        val b = offscreen
        windowed.load(echo.on127 + "/set?k=fromA=v1")
        b.load(echo.on127 + "/page")
        result("cookies: a second tab (its own client) on the same host sees ${b.eval("document.cookie")}")
        b.load(echo.onLocalhost + "/page")
        result("  on the other host name: ${b.eval("document.cookie")}; the server was shown Cookie: ${doc("/page", "localhost").substringAfterLast("cookie=")}")
        val c = engine.Tab("third", offscreen = true).also { it.browser.createImmediately() }
        val third = c.load(echo.on127 + "/page")
        result("  a third client, new and never shown: ${c.eval("document.cookie")}   ($third)")
        c.close()
        result("  the one jar: ${engine.cookies().joinToString(" | ")}")
    }

    /** Browsers with no window of their own, which is what a scrape queue needs: a page is
     *  loaded and read without anything on screen. */
    suspend fun hiddenBrowsers() {
        section("Browsers without a window, as the scrape queue needs them")
        val osr = engine.Tab("hidden-osr", offscreen = true).also { it.browser.createImmediately() }
        val outcome = osr.load(echo.on127 + "/page")
        result("off-screen, created at once, never shown: $outcome")
        result("  read back: title ${osr.eval("document.title")}; a fetch answered ${osr.eval("fetch('/echo').then(function (r) { return r.json(); }).then(function (j) { return j.host; })")}; frames painted ${osr.osrFrames.get()}")
        osr.close()

        val n = engine.Tab("hidden-windowed", offscreen = false).also { it.browser.createImmediately() }
        val windowed = runCatching { n.load(echo.on127 + "/page", timeoutMs = 10_000).toString() }.getOrElse { "threw ${it.javaClass.simpleName}: ${it.message}" }
        val title = runCatching { n.eval("document.title") }.getOrElse { "threw ${it.javaClass.simpleName}" }
        result("windowed, created at once, never shown: $windowed")
        result("  read back: title $title")
        n.close()
    }

    /**
     * Input into an off-screen browser, without touching anyone's mouse: AWT events are
     * delivered to JCEF's component, which is what turns them into Chromium's. The echo page
     * reports what it was given.
     */
    suspend fun offscreenInput() {
        section("Input into the off-screen browser")
        mode.value = Mode.OFFSCREEN
        delay(2000)
        val tab = offscreen
        tab.load(echo.on127 + "/page")
        delay(1500)
        val before = engine.pageEvents.value.size
        var sentTo = ""
        withContext(Dispatchers.Swing) {
            var leaf: java.awt.Component = tab.uiComponent
            while (leaf is Container && leaf.componentCount > 0) leaf = leaf.getComponent(0)
            sentTo = "${tab.uiComponent.javaClass.simpleName}, leaf ${leaf.javaClass.simpleName}, ${leaf.width}x${leaf.height}"
            val now = System.currentTimeMillis()
            leaf.dispatchEvent(MouseEvent(leaf, MouseEvent.MOUSE_PRESSED, now, 0, 120, 90, 1, false, MouseEvent.BUTTON1))
            leaf.dispatchEvent(MouseEvent(leaf, MouseEvent.MOUSE_RELEASED, now + 40, 0, 120, 90, 1, false, MouseEvent.BUTTON1))
            leaf.dispatchEvent(KeyEvent(leaf, KeyEvent.KEY_PRESSED, now + 100, 0, KeyEvent.VK_A, 'a'))
            leaf.dispatchEvent(KeyEvent(leaf, KeyEvent.KEY_TYPED, now + 110, 0, KeyEvent.VK_UNDEFINED, 'a'))
            leaf.dispatchEvent(MouseWheelEvent(leaf, MouseEvent.MOUSE_WHEEL, now + 200, 0, 120, 300, 0, false, MouseWheelEvent.WHEEL_UNIT_SCROLL, 3, 3))
        }
        delay(1500)
        val got = engine.pageEvents.value.drop(before).joinToString("  |  ")
        result("sent a click, a key and a wheel turn to $sentTo; the page received: ${got.ifEmpty { "nothing" }}")
        result("frames painted so far in this browser: ${tab.osrFrames.get()}, last size ${tab.osrSize.value}")
    }

    /** Readium's navigator as a host would give it: resources from memory, and the bridge. */
    suspend fun navigatorHost() {
        section("Navigator host: Readium's publication server and bridge")
        val w = windowed
        navigator.bridgeCalls.clear()
        navigator.served.clear()
        result("publication page: ${w.load("https://${NavigatorHost.PACKAGE_HOST}/ch1.xhtml")}")
        delay(1500)
        result("served from memory, no network: ${navigator.served.joinToString(", ")}")
        result("styled by the publication's own CSS: ${w.eval("getComputedStyle(document.body).backgroundColor")}; image naturalWidth ${w.eval("document.getElementById('cover').naturalWidth")}")
        result("the page saw: " + w.eval("document.getElementById('out').textContent").replace("\\n", " / "))
        val names = navigator.bridgeCalls.map { it.substringBefore('(') }.toSet()
        result("bridge: Java received ${names.size} of 11 methods; missing: ${NavigatorHost.BRIDGE_METHODS - names}")
        result("Kotlin to the page, readium.findFirstVisibleLocator(): ${w.eval("readium.findFirstVisibleLocator()")}")
        w.eval("document.getElementById('next').click()")
        waitUntil { w.address.value.endsWith("/ch2.xhtml") }
        delay(500)
        result("a link inside the publication -> ${w.address.value} «${w.title.value}»")
        result("browser user agent as a publication sees it: ${w.eval("navigator.userAgent")}")
    }

    suspend fun memory() {
        section("Memory")
        result("with two tabs: ${Memory.sample()}")
        val extra = (1..6).map { n ->
            engine.Tab("tab$n", offscreen = true).also { it.browser.createImmediately() }
        }
        coroutineScope { extra.map { t -> async { t.load(echo.on127 + "/page") } }.awaitAll() }
        delay(2500)
        result("with six more tabs on the echo page: ${Memory.sample()}")
        Memory.children().forEach { result("   $it") }
        extra.forEach { it.close() }
        delay(2500)
        result("after closing them: ${Memory.sample()}")
    }

    /**
     * Novel Updates, loaded once. Nothing here retries, reloads or clicks anything: the page
     * is shown, watched for [seconds], photographed, and whatever it shows is written down.
     *
     * It is the off-screen browser, because that is the one that takes input under Compose:
     * Compose's surface is above a native window and hands it pointer events as Java events,
     * which JCEF's windowed browser does not listen for, and its own window never sees them.
     */
    suspend fun cloudflareOnce(seconds: Long = 180) {
        section("Novel Updates: one load, no retry")
        val w = offscreen
        cloudflareLoads += 1
        // On screen and visible: a challenge page may wait while its browser is hidden.
        mode.value = Mode.OFFSCREEN
        delay(1500)
        result("the browser is on screen: ${where(w.uiComponent)}")
        val started = System.nanoTime()
        fun elapsed() = (System.nanoTime() - started) / 1_000_000_000
        result("first load: ${w.load("https://www.novelupdates.com/", timeoutMs = 45_000)}")
        result("user agent of the browser, as its page sees it: ${w.eval("navigator.userAgent")}")
        var last = ""
        while (elapsed() < seconds) {
            val title = w.eval("document.title")
            val visibility = w.eval("document.visibilityState")
            val challenge = w.eval("/just a moment|checking your browser|challenge-platform|cf-chl|turnstile/i.test(document.documentElement.outerHTML)")
            val widget = w.eval("document.querySelectorAll('iframe[src*=\"challenges.cloudflare.com\"], [class*=turnstile], input[type=checkbox]').length")
            val text = w.eval("(document.body ? document.body.innerText : '').replace(/\\s+/g, ' ').slice(0, 220)")
            val state = "challenge marker $challenge, widget count $widget, title $title, visibility $visibility; at ${w.address.value}; text: $text"
            if (state != last) {
                result("  +${elapsed()} s  $state")
                last = state
            }
            if (challenge == "false" && !title.contains("Just a moment", ignoreCase = true)) break
            delay(5_000)
        }
        capture("novelupdates")
    }
}
