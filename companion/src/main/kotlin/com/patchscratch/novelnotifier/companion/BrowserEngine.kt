package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.DebugLog
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import me.friwi.jcefmaven.CefAppBuilder
import me.friwi.jcefmaven.MavenCefAppHandlerAdapter
import org.cef.CefApp
import org.cef.CefClient
import org.cef.CefSettings

/** Where the embedded browser stands — the first-start banner's material. */
sealed interface BrowserState {
    /** Chromium is up; a session can be made. */
    data object Ready : BrowserState

    /**
     * The natives are being fetched and unpacked — a first start, or a new
     * Chromium version. [phase] names the step (downloading, extracting…);
     * [fraction] is 0..1, null when the step cannot say how far along it is.
     */
    data class Preparing(val phase: String, val fraction: Float?) : BrowserState

    /**
     * It could not be brought up; the app works without it until it can.
     * [again]: asking again may mend it in this process — a download that
     * failed. Once Chromium itself was started and failed, JCEF will not
     * start it again here ("Must be called before CefApp is initialized"),
     * and only starting the companion again can.
     */
    data class Failed(val reason: String, val again: Boolean = true) : BrowserState
}

/**
 * Chromium for this process (Batch 7e): the engine behind [JcefPlatform],
 * and the download that brings it in.
 *
 * The app ships without Chromium (Wayne, 2026-11-29): on the first start
 * the natives — about 100 MB — are fetched from Maven Central and unpacked
 * under [cacheDir], so the installer stays small and Chromium can be
 * updated without a new app release. That takes a while and needs the
 * network, so it is told as it happens through [state] and never blocks the
 * app: everything that needs no browser works meanwhile.
 *
 * One CefApp per process — every client shares the global request context
 * and, with it, the cookie jar. Browser methods are called on the Swing
 * thread, as JCEF's own examples do; callbacks arrive on Chromium's threads
 * and only touch thread-safe state.
 */
class BrowserEngine(private val cacheDir: File) {

    private val _state = MutableStateFlow<BrowserState>(BrowserState.Preparing("waiting", null))
    val state: StateFlow<BrowserState> = _state

    /** The engine's own User-Agent, read off a page once Chromium is up; the standing-in value until then. */
    @Volatile var defaultUserAgent: String = DEFAULT_USER_AGENT
        internal set

    private var app: CefApp? = null
    private val preparing = AtomicBoolean(false)

    /** Chromium's own word for where it is: NEW, INITIALIZING, INITIALIZED… — the app handler's news. */
    @Volatile var chromiumState: CefApp.CefAppState = CefApp.CefAppState.NONE
        private set

    /** The first client, made as Chromium comes up; the first session takes it. */
    @Volatile private var firstClient: CefClient? = null

    /** Chromium is up — it said so itself: this process's one client factory. */
    fun client(): CefClient {
        val running = app
        if (running == null || chromiumState != CefApp.CefAppState.INITIALIZED) {
            throw IllegalStateException("The embedded browser is not ready — Chromium $chromiumState, ${_state.value}")
        }
        return firstClient?.let { firstClient = null; it } ?: running.createClient()
    }

    /**
     * Bring Chromium up, downloading first when the natives are not here.
     * Idempotent: a second call while one is under way does nothing; after
     * a failure it is the retry. Returns at once — the outcome is in [state].
     *
     * [BrowserState.Ready] is set when Chromium says INITIALIZED, not when
     * the build returns: a browser made before that is only half there — it
     * loads its blank page and drops everything asked of it (measured in
     * the windowless check).
     */
    fun prepare(): Boolean {
        if (app != null || !preparing.compareAndSet(false, true)) return false
        _state.value = BrowserState.Preparing("checking", null)
        Thread({
            try {
                // Another copy of this app holds Chromium's profile. A second Chromium
                // started on the same profile hands its start-up to the first — a "New tab"
                // window appears there — and never comes up here (Wayne's 0.3.0, 2026-12-02).
                // Asked before anything is started, the answer is which copy to close.
                profileHeldByAnother(cacheDir)?.let { pid ->
                    fail("another copy of the companion (pid $pid) is already running and holds the browser's profile. " +
                        "Only one can run at a time — close it, then try again.")
                    return@Thread
                }
                val builder = CefAppBuilder().apply {
                    setInstallDir(File(cacheDir, "jcef"))
                    // With a profile on disk Chromium runs its own first-run flow, and
                    // when there is no one to show it to, the browser process exits
                    // with code 28 (EULA_REFUSED).
                    addJcefArgs("--no-first-run")
                    // A WebView with multiple windows switched off opens a window.open()
                    // in itself, gesture or not; this is what lifts Chromium's gesture
                    // requirement so the popup handler sees it at all.
                    addJcefArgs("--disable-popup-blocking")
                    getCefSettings().apply {
                        // Every browser here is drawn off-screen, hidden or painted by Compose.
                        windowless_rendering_enabled = true
                        cache_path = File(cacheDir, "cache").absolutePath
                        persist_session_cookies = true
                        locale = "en-US"
                        log_file = File(cacheDir, "cef.log").absolutePath
                    }
                    setProgressHandler { phase, fraction ->
                        _state.value = BrowserState.Preparing(
                            phase.name.lowercase(),
                            fraction.takeIf { it >= 0f && it <= 1f && it != me.friwi.jcefmaven.EnumProgress.NO_ESTIMATION }
                        )
                    }
                    setAppHandler(object : MavenCefAppHandlerAdapter() {
                        override fun stateHasChanged(state: CefApp.CefAppState) {
                            chromiumState = state
                            DebugLog.log("BROWSER", "Chromium: $state")
                            if (state == CefApp.CefAppState.INITIALIZED) _state.value = BrowserState.Ready
                        }
                    })
                }
                val running = builder.build()
                app = running
                // A client is what makes Chromium finish coming up: left without one, its state
                // stays NEW and nothing ever says INITIALIZED (measured in the windowless check).
                firstClient = running.createClient()
                val deadline = System.currentTimeMillis() + START_TIMEOUT_MS
                while (chromiumState != CefApp.CefAppState.INITIALIZED && System.currentTimeMillis() < deadline) {
                    if (_state.value is BrowserState.Failed) return@Thread
                    Thread.sleep(50)
                }
                // Should Chromium never say it is up — a broken install, a start that crashed —
                // say so, rather than "initializing" for good.
                if (chromiumState != CefApp.CefAppState.INITIALIZED) fail("Chromium did not finish starting (${chromiumState})")
            } catch (e: Exception) {
                DebugLog.log("BROWSER", "the embedded browser could not start", e)
                fail(e.message ?: e.javaClass.simpleName)
            }
        }, "browser-engine").start()
        return true
    }

    private fun fail(reason: String) {
        // Chromium was built in this process: whatever is asked of it, JCEF will not build it again here.
        val again = app == null && !reason.contains("CefApp is initialized")
        runCatching { firstClient?.dispose() }
        firstClient = null
        runCatching { app?.dispose() }
        app = null
        _state.value = BrowserState.Failed(reason, again)
        preparing.set(false)
    }

    /**
     * Chromium's own User-Agent, as a page sees it: read once, from a hidden
     * page that is released as soon as it has answered. Until it answers
     * [defaultUserAgent] stands in with the value Chromium is known to give.
     */
    fun readDefaultUserAgent() {
        val client = runCatching { client() }.getOrNull() ?: return
        try {
            val page = JcefSession(this, client)
            page.evaluateJavascript("navigator.userAgent") { ua ->
                ua?.trim('"')?.takeIf { it.isNotBlank() }?.let { defaultUserAgent = it }
                page.destroy()
            }
        } catch (e: Exception) {
            DebugLog.log("BROWSER", "could not read Chromium's User-Agent", e)
        }
    }

    /** Release every browser; the process is going away. */
    fun shutdown() {
        runCatching { app?.dispose() }
        app = null
    }

    companion object {
        /** Chromium 152 on Linux, as it names itself when nothing is asked of it. */
        const val DEFAULT_USER_AGENT =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/152.0.0.0 Safari/537.36"

        /** How long Chromium is given to say it is up after its build returned. */
        const val START_TIMEOUT_MS = 60_000L

        /**
         * The pid of another live process that holds Chromium's profile, or
         * null. On Linux the profile keeps `SingletonLock`, a link to
         * "<host>-<pid>". A lock left behind by a process that is gone is
         * Chromium's own to clear, and this process's own lock is no one else's.
         */
        fun profileHeldByAnother(cacheDir: File): Long? {
            val target = try {
                Files.readSymbolicLink(File(cacheDir, "cache/SingletonLock").toPath()).toString()
            } catch (_: Exception) {
                return null
            }
            val pid = target.substringAfterLast('-', "").toLongOrNull() ?: return null
            val mine = ProcessHandle.current().pid()
            return pid.takeIf { it != mine && ProcessHandle.of(it).isPresent }
        }
    }
}
