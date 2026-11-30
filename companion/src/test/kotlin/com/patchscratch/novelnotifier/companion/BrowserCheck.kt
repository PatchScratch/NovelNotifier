package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.WebSession
import java.io.File
import javax.swing.SwingUtilities

/**
 * A development check of the hidden browser with no window at all — the way
 * a scrape queue uses it. Not a test (it needs Chromium's natives, which the
 * app's first start fetches): run it with
 * `./gradlew browserCheck --args="<cache dir> <url>"` and read what the page
 * gave back. It loads once, prints, and exits 0; an error loading exits 1.
 */
fun main(args: Array<String>) {
    val engine = BrowserEngine(File(args[0]))
    val url = args.getOrElse(1) { "http://127.0.0.1:8765/" }

    // Whatever any thread throws is named here, with its trace.
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        System.out.println("UNCAUGHT in ${t.name}: ${e.javaClass.name}: ${e.message}")
        e.printStackTrace(System.out)
    }
    // No window anywhere: left alone, AWT can let its event thread go, and
    // JCEF's news of Chromium arrives through it. A repeating no-op keeps the
    // thread alive, as a window would.
    javax.swing.Timer(250) { }.apply { start() }

    engine.prepare()
    while (engine.state.value !is BrowserState.Ready) {
        println("browser: ${engine.state.value}")
        if (engine.state.value is BrowserState.Failed) kotlin.system.exitProcess(2)
        Thread.sleep(200)
    }
    println("browser: ready; Chromium's own User-Agent: ${engine.defaultUserAgent}")

    val platform = JcefPlatform(engine)
    val started = System.currentTimeMillis()
    fun since() = System.currentTimeMillis() - started
    platform.post {
        val session = platform.newSession()
        session.userAgent = session.userAgent   // what the shared policy does before a load
        session.listener = object : WebSession.Listener {
            override fun onPageStarted(u: String) = println("page started: $u (${since()} ms)")
            override fun onPageFinished(u: String) {
                println("page finished: $u (${since()} ms); current: ${session.currentUrl()}")
                session.evaluateJavascript("document.title") { println("title = $it") }
                session.evaluateJavascript("navigator.userAgent") { println("navigator.userAgent = $it") }
                session.evaluateJavascript("var a = 40; var b = 2; a + b") { println("a script's last value = $it") }
                session.evaluateJavascript("undefined") { println("undefined reads back as $it") }
                session.evaluateJavascript("fetch('/probe').then(function(r){return r.text()})") {
                    println("fetch = $it")
                    session.destroy()
                    engine.shutdown()
                    Thread.sleep(500)
                    kotlin.system.exitProcess(0)
                }
            }
            override fun onError(code: Int, description: String?) {
                println("error $code $description (${since()} ms)")
                engine.shutdown()
                Thread.sleep(500)
                kotlin.system.exitProcess(1)
            }
        }
        session.load(url)
    }
    // The Swing thread is alive; the check ends through the page's answer or the timeout below.
    SwingUtilities.invokeAndWait { }
    Thread.sleep(60_000)
    println("browser: no answer in 60 s")
    kotlin.system.exitProcess(3)
}
