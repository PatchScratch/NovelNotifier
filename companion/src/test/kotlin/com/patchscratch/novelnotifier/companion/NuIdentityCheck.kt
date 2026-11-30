package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.SiteClient
import com.patchscratch.novelnotifier.listPageJs
import com.patchscratch.novelnotifier.parseListPageResult
import com.patchscratch.novelnotifier.parseSearchResults
import com.patchscratch.novelnotifier.parseSeriesPage
import com.patchscratch.novelnotifier.searchFireJs
import com.patchscratch.novelnotifier.SEARCH_READ_JS
import com.patchscratch.novelnotifier.seriesPageJs
import com.patchscratch.novelnotifier.unwrapJsResult
import java.io.File
import javax.swing.SwingUtilities
import javax.swing.Timer

/**
 * A development check of the identity question (Batch 7f): do the shared
 * parsers read Novel Updates' DESKTOP pages, which is what the site serves
 * the engine's own User-Agent? Not a test (it needs Chromium's natives and
 * the network): run it with
 * `./gradlew nuIdentityCheck --args="<cache dir> [--mobile] [--series <url>]"`
 * and read what it prints.
 *
 * Three loads, politely, one hidden session each with a gap between — the
 * reading-list page, one series page, one search — exactly the scripts and
 * parsers the app scrapes with. With `--mobile` the sessions present a
 * phone's mobile Chrome identity instead (a raw platform session, since
 * SiteClient applies the policy itself). It prints counts, never a page:
 * what matters is whether anything came back. A Cloudflare check cannot be
 * passed here (there is no window); it says so and stops.
 */
/** A phone's mobile Chrome, as the Android app's WebView presents itself (its `; wv` stripped). */
private const val MOBILE_UA =
    "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.7390.106 Mobile Safari/537.36"

/** How the check's sessions present themselves. */
private var mobile = false

fun main(args: Array<String>) {
    val cacheDir = args.first { !it.startsWith("--") }
    mobile = args.contains("--mobile")
    val seriesArg = args.indexOf("--series").takeIf { it >= 0 }?.let { args.getOrNull(it + 1) }
    val engine = BrowserEngine(File(cacheDir))
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        System.out.println("UNCAUGHT in ${t.name}: ${e.javaClass.name}: ${e.message}")
        e.printStackTrace(System.out)
    }
    // No window anywhere: AWT's event thread is kept alive for JCEF's news, as BrowserCheck does.
    Timer(250) { }.apply { start() }
    Thread({
        Thread.sleep(150_000)
        System.out.println("no answer in 150 s — stopping")
        kotlin.system.exitProcess(3)
    }, "watchdog").apply { isDaemon = true }.start()

    engine.prepare()
    while (engine.state.value !is BrowserState.Ready) {
        if (engine.state.value is BrowserState.Failed) {
            System.out.println("browser failed: ${engine.state.value}")
            kotlin.system.exitProcess(2)
        }
        Thread.sleep(200)
    }
    System.out.println("identity: " + (if (mobile) "MOBILE — $MOBILE_UA" else "the engine's own — ${engine.defaultUserAgent}"))
    val platform = JcefPlatform(engine)
    SiteClient.initialize(platform)
    SwingUtilities.invokeLater { listPage(platform, engine, seriesArg) }
    SwingUtilities.invokeAndWait { }
}

/** One hidden page under test: SiteClient's session with the engine's identity, or a raw one with the mobile identity. */
private class Page(private val platform: JcefPlatform) {
    private val client: SiteClient.Session? = if (mobile) null else SiteClient.openSession(SiteClient.Site.NU)
    private val raw: com.patchscratch.novelnotifier.WebSession? = if (mobile) platform.newSession() else null
    var finished = ""

    init {
        raw?.let { ws ->
            ws.userAgent = MOBILE_UA
            ws.listener = object : com.patchscratch.novelnotifier.WebSession.Listener {
                override fun onPageFinished(url: String) { finished = url }
            }
        }
        client?.let { it.onPageLoaded = { url -> finished = url } }
    }

    /** Load [url]; with a script, its result unwrapped once the page finished; without one, on page finish. */
    fun load(url: String, js: String?, callback: (String) -> Unit) {
        val started = System.currentTimeMillis()
        client?.let { c ->
            c.loadUrl(url, js) { raw ->
                System.out.println("   (${System.currentTimeMillis() - started} ms)")
                callback(if (raw == "CF") "CF" else if (js == null) "" else unwrapJsResult(raw))
            }
            return
        }
        val ws = raw!!
        ws.load(url)
        if (js == null) {
            waitFinished(ws, started) { callback("") }
        } else {
            waitFinished(ws, started) {
                ws.evaluateJavascript(js) { res ->
                    System.out.println("   (${System.currentTimeMillis() - started} ms)")
                    val text = unwrapJsResult(res ?: "null")
                    callback(text)
                }
            }
        }
    }

    private fun waitFinished(ws: com.patchscratch.novelnotifier.WebSession, started: Long, ready: () -> Unit) {
        fun poll(tries: Int) {
            platform.postDelayed(400) {
                if (finished.isNotBlank()) ready()
                else if (tries < 60) poll(tries + 1)
                else System.out.println("   the page never finished (${System.currentTimeMillis() - started} ms)")
            }
        }
        poll(0)
    }

    fun eval(js: String, callback: (String?) -> Unit) {
        client?.let { it.evaluateJavascript(js, callback); return }
        raw!!.evaluateJavascript(js, callback)
    }

    fun userAgent() = eval("navigator.userAgent") { ua -> System.out.println("   the page saw: ${ua?.trim('"')}") }

    fun close() {
        client?.close()
        raw?.destroy()
    }
}


private fun mask(text: String) = text.replace(Regex("(unq=)[A-Za-z0-9]+"), "$1…")

private fun verdict(name: String, url: String, raw: String): String? = when {
    raw == "CF" -> "$name: CLOUDFLARE CHECK — a person has to pass it in a window; stopping here"
    com.patchscratch.novelnotifier.isLoginRedirect(url) || raw.contains("wp-login.php") ->
        "$name: the site asked for a login ($url)"
    else -> null
}

private fun finish(engine: BrowserEngine, code: Int) {
    engine.shutdown()
    Thread.sleep(500)
    kotlin.system.exitProcess(code)
}

private fun next(platform: JcefPlatform, gapMs: Long, block: () -> Unit) {
    platform.postDelayed(gapMs) { platform.post(block) }
}

/** 1. The reading-list page. */
private fun listPage(platform: JcefPlatform, engine: BrowserEngine, seriesArg: String?) {
    val page = Page(platform)
    page.load("https://www.novelupdates.com/reading-list/", listPageJs()) { raw ->
        System.out.println("1. reading-list page (finished on ${page.finished})")
        page.userAgent()
        verdict("reading-list page", page.finished, raw)?.let { System.out.println("   $it"); page.close(); finish(engine, 1); return@load }
        val result = parseListPageResult(raw)
        System.out.println("   lists=${result.lists.size} rows=${result.novels.size} lastReads=${result.lastReads.size} " +
            "rss=${result.rssUrl.isNotBlank()} readRss=${result.readRssUrl.isNotBlank()} rssUrl=${mask(result.rssUrl.take(60))}")
        System.out.println("   first rows: " + result.novels.take(3).joinToString(" | ") { "${it.title.take(40)} [${it.latestChapter}] ${it.seriesUrl.take(70)}" })
        System.out.println("   dbg: " + raw.substringAfter(":::DBG:::", "none").take(200))
        System.out.println("   raw head: " + raw.take(240).replace("\n", " "))
        page.close()
        val first = seriesArg ?: result.novels.firstOrNull { it.seriesUrl.isNotBlank() }?.seriesUrl
        if (first == null) {
            System.out.println("   no series URL to follow — the series-page check is skipped")
            next(platform, 4_000) { search(platform, engine) }
        } else {
            next(platform, 4_000) { seriesPage(platform, engine, first) }
        }
    }
}

/** 2. One series page. */
private fun seriesPage(platform: JcefPlatform, engine: BrowserEngine, seriesUrl: String) {
    val url = seriesUrl.trimEnd('/') + "/"
    val page = Page(platform)
    page.load(url, seriesPageJs()) { raw ->
        System.out.println("2. series page ${url.take(80)} (finished on ${page.finished})")
        page.userAgent()
        verdict("series page", page.finished, raw)?.let { System.out.println("   $it"); page.close(); finish(engine, 1); return@load }
        val parsed = parseSeriesPage(raw)
        System.out.println("   title=${parsed.title.take(50)} author=${parsed.author.take(30)} rating=${parsed.rating} " +
            "releases=${parsed.releases.size} maxPage=${parsed.maxPage} sid=${parsed.sid.isNotBlank()} " +
            "currentList=${parsed.currentList.take(30)} lists=${parsed.lists.size} cover=${parsed.coverUrl.isNotBlank()}")
        System.out.println("   first releases: " + parsed.releases.take(3).joinToString(" | ") { "${it.chapter} / ${it.group.take(20)} / ${it.date}" })
        System.out.println("   raw head: " + raw.take(240).replace("\n", " "))
        page.close()
        next(platform, 4_000) { search(platform, engine) }
    }
}

/** 3. One search, as the search screen does it. */
private fun search(platform: JcefPlatform, engine: BrowserEngine) {
    val page = Page(platform)
    page.load("https://www.novelupdates.com/", null) {
        System.out.println("3. search (base page finished on ${page.finished})")
        page.userAgent()
        verdict("search", page.finished, "")?.let { System.out.println("   $it"); page.close(); finish(engine, 1); return@load }
        val term = "slayer"
        page.eval(searchFireJs(term)) { }
        var tries = 0
        fun read() {
            page.eval(SEARCH_READ_JS) { res ->
                val raw = unwrapJsResult(res ?: "null")
                if (raw == "pending" && tries < 16) {
                    tries += 1
                    platform.postDelayed(400) { read() }
                    return@eval
                }
                val found = parseSearchResults(raw)
                System.out.println("   '$term' → ${found.size} suggestions after $tries polls: " +
                    found.take(4).joinToString(" | ") { it.title.take(40) })
                System.out.println("   raw head: " + raw.take(160).replace("\n", " "))
                page.close()
                finish(engine, 0)
            }
        }
        read()
    }
}
