package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.SiteClient
import com.patchscratch.novelnotifier.WebSession
import com.patchscratch.novelnotifier.finderPageJs
import com.patchscratch.novelnotifier.listPageJs
import com.patchscratch.novelnotifier.parseFinderResults
import com.patchscratch.novelnotifier.parseSeriesPage
import com.patchscratch.novelnotifier.searchFireJs
import com.patchscratch.novelnotifier.seriesPageJs
import com.patchscratch.novelnotifier.unwrapJsResult
import com.patchscratch.novelnotifier.SEARCH_READ_JS
import java.io.File
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull

/**
 * A development probe of Novel Updates' DESKTOP pages, with no window: what
 * does the site serve the engine's own identity, and do the shared scrapers
 * read it? Public pages only (a ranking, one series page, the search, the
 * reading-list page as a visitor sees it), on a profile that Cloudflare has
 * already cleared for this identity. Not a test: run it with
 * `./gradlew nuDesktopProbe --args="<cache dir>"` and read what it prints.
 * It prints counts and page outlines, never a page.
 */
fun main(args: Array<String>) {
    val engine = BrowserEngine(File(args.getOrElse(0) { error("the cache directory, please") }))
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        System.out.println("UNCAUGHT in ${t.name}: ${e.javaClass.name}: ${e.message}")
        e.printStackTrace(System.out)
    }
    Timer(250) { }.apply { start() }
    Thread({
        Thread.sleep(180_000)
        System.out.println("no answer in 180 s — stopping")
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
    System.out.println("identity: the engine's own — ${engine.defaultUserAgent}")
    val platform = JcefPlatform(engine)
    SiteClient.initialize(platform)

    runBlocking {
        val probe = Probe(platform, engine)
        // 1. A public ranking through the finder scraper.
        val ranked = probe.scrape("https://www.novelupdates.com/series-ranking/?rank=popmonth", finderPageJs(), ::parseFinderResults)
        System.out.println("1. ranking: ${ranked.results.size} rows, maxPage ${ranked.maxPage}; first: " +
            ranked.results.take(3).joinToString(" | ") { "${it.title.take(36)} ${it.seriesUrl.take(60)}" })
        // 2. One series page through the series scraper.
        val seriesUrl = ranked.results.firstOrNull { it.seriesUrl.isNotBlank() }?.seriesUrl
        if (seriesUrl != null) {
            val page = probe.scrape(seriesUrl.trimEnd('/') + "/", seriesPageJs(), ::parseSeriesPage)
            System.out.println("2. series page: title=${page.title.take(50)} author=${page.author.take(30)} releases=${page.releases.size} " +
                "maxPage=${page.maxPage} sid=${page.sid.isNotBlank()} lists=${page.lists.size} currentList=${page.currentList.take(30)}")
        } else {
            System.out.println("2. series page: no series URL from the ranking to follow")
        }
        // 3. The reading-list page as a visitor sees it, through the list scraper and as an outline.
        val listRaw = probe.scrape("https://www.novelupdates.com/reading-list/", listPageJs()) { raw -> raw }
        val listResult = com.patchscratch.novelnotifier.parseListPageResult(listRaw)
        System.out.println("3. reading-list/ (a visitor): lists=${listResult.lists.size} rows=${listResult.novels.size}; " +
            "dbg " + listRaw.substringAfter(":::DBG:::", "none").take(120))
        System.out.println("   outline: " + probe.outline())
        // 4. The search, as the search screen does it, with the request it makes recorded.
        val search = probe.search("slayer")
        System.out.println("4. search 'slayer' → ${search.first} suggestions; ${search.second}")
        probe.close()
    }
    engine.shutdown()
    Thread.sleep(500)
    kotlin.system.exitProcess(0)
}

private class Probe(private val platform: JcefPlatform, engine: BrowserEngine) {
    private val ws: WebSession = platform.newSession()
    private var finished = ""
    private val done = MutableStateFlow(false)

    init {
        ws.listener = object : WebSession.Listener {
            override fun onPageFinished(url: String) {
                finished = url
                done.value = true
            }
        }
    }

    /** Load [url] with the engine's own identity and run [js]; [parse] turns the result into a summary. */
    suspend fun <T> scrape(url: String, js: String, parse: (String) -> T): T {
        val result = withTimeoutOrNull(60_000) {
            done.value = false
            platform.post { ws.load(url) }
            done.first { it }
            var answer: String? = null
            val got = MutableStateFlow(false)
            platform.post {
                ws.evaluateJavascript(js) { raw ->
                    answer = unwrapJsResult(raw ?: "null")
                    got.value = true
                }
            }
            got.first { it }
            answer
        }
        Thread.sleep(1500) // politeness between loads
        val text = result ?: return parse("CF")
        if (text == "CF" || text.contains("Just a moment")) {
            System.out.println("   (Cloudflare check on $url — stopping this probe)")
            kotlin.system.exitProcess(1)
        }
        return parse(text)
    }

    /** What a page holds, as one line: its title, its headings, its tables and forms. */
    suspend fun outline(): String {
        val js = """(function(){
            var h = []; document.querySelectorAll('h1,h2,h3').forEach(function(e){ var t=(e.textContent||'').replace(/\s+/g,' ').trim(); if(t) h.push(t.slice(0,40)); });
            return JSON.stringify({
              title: document.title.slice(0,60), url: location.href.slice(0,80),
              tables: document.querySelectorAll('table').length, rows: document.querySelectorAll('tr').length,
              chk: document.querySelectorAll("input[id^='chklist']").length,
              selects: document.querySelectorAll('select').length,
              forms: document.forms.length, inputs: document.querySelectorAll('input').length,
              login: /log ?in|sign in/i.test(document.body.innerText),
              headings: h.slice(0,6),
              body: (document.body.innerText||'').replace(/\s+/g,' ').trim().slice(0,220)
            });})()"""
        var answer: String? = null
        val got = MutableStateFlow(false)
        platform.post { ws.evaluateJavascript(js) { raw -> answer = unwrapJsResult(raw ?: "null"); got.value = true } }
        withTimeoutOrNull(10_000) { got.first { it } }
        return answer ?: "no answer"
    }

    /** Fire the live search as the screen does, recording the request it makes and what came back. */
    suspend fun search(term: String): Pair<Int, String> {
        done.value = false
        platform.post { ws.load("https://www.novelupdates.com/") }
        done.first { it }
        val hook = MutableStateFlow<String?>(null)
        platform.post {
            ws.evaluateJavascript("""(function(){ window.__nnXhr=[]; var o=XMLHttpRequest.prototype.open; XMLHttpRequest.prototype.open=function(m,u){ window.__nnXhr.push(m+' '+u); return o.apply(this,arguments); }; 'ok'; })()""") { }
            ws.evaluateJavascript(searchFireJs(term)) { }
        }
        var raw = "pending"
        var tries = 0
        while (raw == "pending" && tries < 20) {
            kotlinx.coroutines.delay(400)
            tries += 1
            val got = MutableStateFlow(false)
            platform.post { ws.evaluateJavascript(SEARCH_READ_JS) { r -> raw = unwrapJsResult(r ?: "null"); got.value = true } }
            withTimeoutOrNull(5_000) { got.first { it } }
        }
        var urls = ""
        val got = MutableStateFlow(false)
        platform.post { ws.evaluateJavascript("JSON.stringify(window.__nnXhr||[])") { r -> urls = unwrapJsResult(r ?: "null"); got.value = true } }
        withTimeoutOrNull(5_000) { got.first { it } }
        val found = parseSearchResultsSafe(raw)
        return found to "xhr=$urls; after $tries polls; head: " + raw.take(260).replace("\n", " ")
    }

    fun close() = platform.post { ws.destroy() }
}

private fun parseSearchResultsSafe(raw: String): Int = runCatching { com.patchscratch.novelnotifier.parseSearchResults(raw).size }.getOrDefault(-1)
