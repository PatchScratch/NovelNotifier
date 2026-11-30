package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.WebPlatform
import com.patchscratch.novelnotifier.WebSession

/**
 * A development check of the hidden browser: run when the app is started
 * with `-Dnovelnotifier.browserSmoke=<url>` (a verification launch only —
 * the init script of the empty home can set it on the run task). It loads
 * the page in a hidden session the way SiteClient would and writes what came
 * back — the page's events, a title, the User-Agent a page sees, a script's
 * last value, a fetch — to the log, then releases the browser.
 */
object BrowserSmoke {

    private const val PROPERTY = "novelnotifier.browserSmoke"

    fun maybeRun(platform: WebPlatform) {
        val url = System.getProperty(PROPERTY).orEmpty().trim()
        if (url.isEmpty()) return
        DebugLog.log("BROWSER-SMOKE", "loading $url in a hidden session")
        platform.post {
            val session = platform.newSession()
            val started = System.currentTimeMillis()
            fun since() = System.currentTimeMillis() - started
            session.listener = object : WebSession.Listener {
                override fun onPageStarted(u: String) = DebugLog.log("BROWSER-SMOKE", "page started: $u (${since()} ms)")

                override fun onPageFinished(u: String) {
                    DebugLog.log("BROWSER-SMOKE", "page finished: $u (${since()} ms); current ${session.currentUrl()}")
                    session.evaluateJavascript("document.title") { title -> DebugLog.log("BROWSER-SMOKE", "title = $title") }
                    session.evaluateJavascript("navigator.userAgent") { ua -> DebugLog.log("BROWSER-SMOKE", "navigator.userAgent = $ua") }
                    session.evaluateJavascript("var a = 40; var b = 2; a + b") { v ->
                        DebugLog.log("BROWSER-SMOKE", "a script's last value = $v")
                    }
                    session.evaluateJavascript("undefined") { v -> DebugLog.log("BROWSER-SMOKE", "undefined reads back as $v") }
                    session.evaluateJavascript("fetch('/probe').then(function(r){return r.text()})") { v ->
                        DebugLog.log("BROWSER-SMOKE", "fetch = $v")
                        session.destroy()
                        DebugLog.log("BROWSER-SMOKE", "done")
                    }
                }

                override fun onError(code: Int, description: String?) {
                    DebugLog.log("BROWSER-SMOKE", "error $code $description (${since()} ms)")
                    session.destroy()
                }

                override fun intercept(u: String): String? {
                    DebugLog.log("BROWSER-SMOKE", "intercept asked: $u")
                    return null
                }
            }
            DebugLog.log("BROWSER-SMOKE", "User-Agent before any load: ${session.userAgent}")
            session.load(url)
        }
    }
}
