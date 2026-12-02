package com.patchscratch.novelnotifier

import java.io.File
import java.net.URI
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Shared web-chapter extraction state machine over any [WebSession] (desktop
 * JCEF or Android WebView) and [ReaderTocStore].
 *
 * Drives a single chapter load through:
 * 1. [SitePolicy.prohibitedHostOf] guard (e.g. qidian/webnovel).
 * 2. [effectiveChapterUrl] resolution (learned `extnu -> permalink` mapping
 *    or harvested ToC match before hitting `novelupdates.com/extnu/`).
 * 3. `/extnu/` redirect and FoxTeller `/rss/` resolution walker.
 * 4. `chapterExtractJs()` retry ladder with 2-shot cover-hop confirmation,
 *    Cloudflare title detection, and `imageChapterJs()` fallback classification.
 * 5. Permalink learning back into [ReaderTocStore] on successful extraction.
 *
 * All UI/browser interaction stays behind [WebSession]; no Android or Swing
 * types appear here.
 */
class SiteChapterExtractor(
    private val session: WebSession,
    private val files: File,
    private val seriesTitle: String,
    private val seriesUrl: String,
    private val scope: CoroutineScope,
    private val timings: Timings = Timings()
) {

    /** Tunable delays for the retry ladder and redirect walker; tests pass small values. */
    data class Timings(
        val firstShotDelayMs: Long = 1_200L,
        val secondShotDelayMs: Long = 2_600L,
        val retryShotDelayMs: Long = 3_000L,
        val maxRetries: Int = 10,
        val walkerStepMs: Long = 2_500L,
        val walkerMaxSteps: Int = 44,
        val cfDetourWaitMs: Long = 7_000L
    )

    /** Extraction outcome observed by the reader UI. */
    sealed interface State {
        /** Loading the page or running the extraction ladder. */
        data class Loading(val url: String) : State

        /** A Cloudflare / bot-check page is active; show the web pane so the user can pass it. */
        data class Cloudflare(val url: String) : State

        /** Clean chapter text (and optional inline images) extracted. */
        data class Extracted(val chapter: ChapterExtract, val resolvedUrl: String) : State

        /** Extraction could not produce readable text; show the website in the web pane. */
        data class Fallback(val reason: String, val isImageChapter: Boolean, val url: String) : State

        /** Host is on [SitePolicy.prohibitedHostOf]; do not load or extract. */
        data class Prohibited(val host: String, val url: String) : State
    }

    private val _state = MutableStateFlow<State>(State.Loading(""))
    val state: StateFlow<State> = _state

    private var currentChapter: Release? = null
    private var loadedUrl: String = ""
    private var generation: Int = 0
    private var ladderJob: Job? = null
    private var walkerJob: Job? = null
    private var coverHops: Int = 0
    private var lastCoverDirective: String = ""
    private var foxRssStage: Int = 0
    private var cfDetourDone: Boolean = false

    init {
        session.listener = object : WebSession.Listener {
            override fun onPageStarted(url: String) {
                if (url.isNotBlank() && url != "about:blank") {
                    loadedUrl = url
                }
            }

            override fun onPageFinished(url: String) {
                if (url.isBlank() || url == "about:blank") return
                loadedUrl = url
                val gen = generation
                val ch = currentChapter ?: return
                if (_state.value is State.Extracted || _state.value is State.Prohibited) return
                startLadder(ch, gen)
            }

            override fun onError(errorCode: Int, description: String?) {
                DebugLog.log("READER", "page error $errorCode on $loadedUrl: $description")
            }
        }
    }

    /**
     * Begin loading and extracting [chapter]. Cancels any in-flight ladder or
     * redirect walker from a previous chapter.
     */
    fun load(chapter: Release) {
        cancelJobs()
        generation++
        currentChapter = chapter
        coverHops = 0
        lastCoverDirective = ""
        foxRssStage = 0
        cfDetourDone = false

        val blocked = SitePolicy.prohibitedHostOf(chapter.url)
        if (blocked != null) {
            _state.value = State.Prohibited(blocked, chapter.url)
            return
        }

        val targetUrl = effectiveChapterUrl(chapter)
        loadedUrl = targetUrl
        _state.value = State.Loading(targetUrl)
        session.load(targetUrl)
        if (isExtnuUrl(chapter.url) && chapterNum(chapter.chapter) > 0) {
            startExtnuWalker(chapter, generation)
        }
    }

    /** Re-run extraction on the currently loaded page without reloading the URL. */
    fun retryExtract() {
        val ch = currentChapter ?: return
        if (_state.value is State.Prohibited) return
        _state.value = State.Loading(loadedUrl.ifBlank { ch.url })
        startLadder(ch, generation)
    }

    /** Stop any running coroutines and detach the session listener. */
    fun close() {
        cancelJobs()
        generation++
        session.listener = null
    }

    /**
     * Resolve the best starting URL for [chapter]: prefer a learned
     * `extnu -> permalink` mapping in [ReaderTocStore], then a matching entry
     * in a harvested site ToC, falling back to `chapter.url`.
     */
    internal fun effectiveChapterUrl(chapter: Release): String {
        val mapped = ReaderTocStore.mappedUrl(seriesUrl, chapter.url, files)
        if (!mapped.isNullOrBlank()) return mapped
        val toc = ReaderTocStore.chaptersOf(seriesUrl, files)
        if (!toc.isNullOrEmpty()) {
            val wantedKey = chapterKey(chapter.chapter)
            if (wantedKey != null) {
                val hit = toc.firstOrNull { chapterKey(it.chapter) == wantedKey && it.url.isNotBlank() }
                if (hit != null) return hit.url
            }
        }
        return chapter.url
    }

    private fun cancelJobs() {
        ladderJob?.cancel()
        ladderJob = null
        walkerJob?.cancel()
        walkerJob = null
    }

    /**
     * Retry ladder after `onPageFinished`: waits for DOM layout to settle,
     * probes for Cloudflare titles, runs `chapterExtractJs()`, confirms
     * cover-page hops on two consecutive shots, and classifies fallback via
     * `imageChapterJs()`.
     */
    private fun startLadder(chapter: Release, gen: Int) {
        ladderJob?.cancel()
        ladderJob = scope.launch {
            delay(timings.firstShotDelayMs)
            if (gen != generation) return@launch
            if (attemptOnce(chapter, gen)) return@launch

            delay(timings.secondShotDelayMs)
            if (gen != generation) return@launch
            if (attemptOnce(chapter, gen)) return@launch

            repeat(timings.maxRetries) {
                delay(timings.retryShotDelayMs)
                if (gen != generation) return@launch
                if (attemptOnce(chapter, gen)) return@launch
            }

            if (gen != generation || _state.value is State.Extracted) return@launch
            val imgRaw = evalAsync(imageChapterJs())
            val isImg = unwrapJsResult(imgRaw).startsWith("IMAGES:")
            val reason = if (isImg) {
                "This chapter is images — showing the website"
            } else {
                "Couldn't extract — showing the website"
            }
            _state.value = State.Fallback(reason, isImg, loadedUrl.ifBlank { chapter.url })
        }
    }

    /**
     * One extraction shot. Returns true when extraction succeeded or triggered
     * a navigation hop (so the current ladder stops and waits for the next
     * `onPageFinished`).
     */
    private suspend fun attemptOnce(chapter: Release, gen: Int): Boolean {
        if (gen != generation) return true
        val cur = session.currentUrl()?.ifBlank { loadedUrl } ?: loadedUrl
        if (cur.isNotBlank()) loadedUrl = cur

        // Never extract while FoxTeller /rss/ resolver is navigating or on NU landing pages.
        if (foxRssStage == 1 || isRssOverview(cur)) return false
        if (isNuLanding(chapter.url, cur)) {
            _state.value = State.Cloudflare(cur)
            return false
        }

        // Probe document.title for Cloudflare / challenge pages.
        val title = unwrapJsResult(evalAsync("document.title || ''")).lowercase()
        if (isChallengeTitle(title)) {
            _state.value = State.Cloudflare(cur)
            return false
        }

        val raw = evalAsync(chapterExtractJs(chapter.chapter, seriesTitle))
        if (gen != generation) return true
        val unwrapped = unwrapJsResult(raw)
        if (unwrapped.isBlank() || unwrapped == "WAIT") return false

        // Cover/index hop directives require two identical shots to avoid unsettled-DOM mis-hops.
        if (unwrapped.startsWith("COVER-DIRECT:") || unwrapped.startsWith("COVER-TOC:")) {
            val hopUrl = unwrapped.substringAfter(":").substringBefore("|").trim()
            if (hopUrl.startsWith("http") && coverHops < 2) {
                if (lastCoverDirective == unwrapped) {
                    coverHops++
                    lastCoverDirective = ""
                    DebugLog.log("READER", "following confirmed cover hop #$coverHops -> $hopUrl")
                    session.load(hopUrl)
                    return true
                }
                lastCoverDirective = unwrapped
            }
            return false
        }
        lastCoverDirective = ""

        val parsed = parseChapterExtract(raw)
        if (parsed != null) {
            if (isExtnuUrl(chapter.url) && cur.isNotBlank() && !isNuHost(cur) && !isRssOverview(cur)) {
                ReaderTocStore.mapUrl(files, seriesUrl, chapter.url, cur)
            }
            walkerJob?.cancel()
            _state.value = State.Extracted(parsed, cur)
            return true
        }
        return false
    }

    /**
     * Walker for `novelupdates.com/extnu/` redirects and FoxTeller `/rss/`
     * overview pages, mirroring Android's `ReaderScreen` walker.
     */
    private fun startExtnuWalker(chapter: Release, gen: Int) {
        walkerJob?.cancel()
        walkerJob = scope.launch {
            var nuRetries = 0
            var rssStall = 0
            val ordinal = chapterNum(chapter.chapter)
            for (step in 1..timings.walkerMaxSteps) {
                delay(timings.walkerStepMs)
                if (gen != generation || _state.value is State.Extracted) return@launch
                val cur = session.currentUrl()?.ifBlank { loadedUrl } ?: loadedUrl
                when {
                    isExtnuUrl(cur) -> {
                        if (step in setOf(3, 6, 9, 12)) {
                            session.load(effectiveChapterUrl(chapter))
                        }
                    }
                    isNuHost(cur) -> {
                        if (nuRetries < 6) {
                            nuRetries++
                            session.load(effectiveChapterUrl(chapter))
                        }
                    }
                    isRssOverview(cur) -> {
                        foxRssStage = 1
                        val res = unwrapJsResult(evalAsync(foxtellerRssResolveJs(ordinal)))
                        when {
                            res.startsWith("DIRECT:") -> {
                                foxRssStage = 2
                                session.load(res.removePrefix("DIRECT:").trim())
                            }
                            res.startsWith("BASE:") -> {
                                foxRssStage = 2
                                session.load(res.removePrefix("BASE:").trim())
                            }
                            else -> {
                                rssStall++
                                if (rssStall >= 5 && !cfDetourDone) {
                                    cfDetourDone = true
                                    val host = hostOf(cur)
                                    if (host.isNotBlank()) {
                                        session.load("https://$host/")
                                        delay(timings.cfDetourWaitMs)
                                        if (gen == generation) session.load(cur)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private suspend fun evalAsync(script: String): String = kotlinx.coroutines.suspendCancellableCoroutine { cont ->
        session.evaluateJavascript(script) { result ->
            if (cont.isActive) cont.resumeWith(Result.success(result ?: ""))
        }
    }

    companion object {
        /** True for a Novel Updates redirect link (`/extnu/`). */
        internal fun isExtnuUrl(url: String): Boolean =
            url.contains("novelupdates.com/extnu/", ignoreCase = true)

        /** True when [url] is on `novelupdates.com`. */
        internal fun isNuHost(url: String): Boolean =
            hostOf(url).let { it == "novelupdates.com" || it.endsWith(".novelupdates.com") }

        /** True for FoxTeller-style `/rss/` overview pages that need chapter resolution. */
        internal fun isRssOverview(url: String): Boolean =
            url.contains("/rss/", ignoreCase = true)

        /** True when an `/extnu/` chapter bounced back to a Novel Updates page instead of the translator's host. */
        internal fun isNuLanding(chapterUrl: String, loadedUrl: String): Boolean =
            isExtnuUrl(chapterUrl) && isNuHost(loadedUrl)

        /** True when the page title indicates a Cloudflare or bot-check interstitial. */
        internal fun isChallengeTitle(titleLower: String): Boolean =
            titleLower.contains("just a moment") ||
                titleLower.contains("attention required") ||
                titleLower.contains("challenge")

        private fun hostOf(url: String): String = try {
            URI(url).host?.lowercase().orEmpty()
        } catch (_: Exception) {
            ""
        }
    }
}
