package com.patchscratch.novelnotifier

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URL
import kotlin.time.Duration.Companion.seconds

/** Download the personal RSS XML off the main thread. */
suspend fun fetchRssXml(rssUrl: String): String = withContext(Dispatchers.IO) {
    val connection = URL(rssUrl).openConnection()
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
    connection.getInputStream().bufferedReader().use { it.readText() }
}

/**
 * NU-library state (Phase 4b): RSS feed rows, read markers, covers, list
 * options, login state — and the mutators that persist them to prefs.
 * Previously `remember` blocks + local functions inside NovelApp.
 *
 * Persisted prefs stay the source of truth; the store is the live in-memory
 * mirror, exactly like the composition state it replaces.
 *
 * Shared by both apps since Batch 7f: the state itself is [NuState], which
 * the store implements and the phone's NuViewModel forwards to from its
 * ViewModelStore. What is the platform's — resuming the sync engine after a
 * login, clearing cookies, scheduling checks — comes in through [NuHost].
 */
interface NuState {
    val novels: List<Novel>
    var statusMessage: String
    val selected: Novel?
    val readingLists: List<ReadingList>
    val readTitles: Set<String>
    val lastRead: Map<String, Pair<String, String>>
    var coverCache: Map<String, String>
    val notifyOff: Set<String>
    val updateOff: Set<String>
    val seriesNotifyOff: Set<String>
    val rssUrl: String
    val checkHours: Int
    val isRefreshing: Boolean
    val chapterFetchQueue: List<Novel>
    val loginState: String

    fun refresh()
    fun onChapterFetchFinished(title: String, ok: Boolean)
    fun rememberCover(title: String, url: String)
    fun openDetail(novel: Novel)
    fun closeDetail()
    /** A deep link names the series: enough to construct the entry Novel; the
     *  detail screen loads everything else (lists, releases, cover) itself. */
    fun openSeries(title: String, chapter: String, url: String)
    fun markAsRead(title: String)
    fun setLastRead(title: String, chapter: String, url: String, read: Boolean)
    fun mergeIncomingLastReads(incoming: Map<String, Pair<String, String>>)
    fun toggleSeriesNotify(title: String)
    fun onListsLoaded(parsed: List<ReadingList>)
    fun onRssUrlFound(url: String)
    fun onReadFeedFound(url: String)
    fun saveListOptions(newNotifyOff: Set<String>, newUpdateOff: Set<String>)
    fun saveSettings(newUrl: String, newHours: Int)
    /** True when the first-run guide should show (fresh login, empty library). */
    suspend fun needsOnboarding(): Boolean
    fun isOnboardingDone(): Boolean
    fun onLoggedIn(cookieHeader: String)
    fun onLoggedOut()
}

/**
 * What the NU state needs from its app. The phone answers all three — its
 * sync engine, its WebView cookies, its scheduled checks — and a platform
 * without them does nothing: every member has a no-op default.
 */
interface NuHost {
    /** The site session came back (a login): resume what was parked without one, if anything. */
    suspend fun onSessionRestored() {}
    /** The user signed out of Novel Updates: forget the site's cookies in the browser. */
    fun onSignedOut() {}
    /** The app started, or the check interval changed: schedule the periodic checks, where there are any. */
    fun scheduleChecks(checkHours: Int) {}

    companion object {
        /** No engine behind the state. */
        val NONE: NuHost = object : NuHost {}
    }
}

class NuStore(
    private val prefs: KeyValueStore,
    private val files: File,
    private val host: NuHost = NuHost.NONE
) : NuState {

    /** Its own scope, as a ViewModel's is: the main thread's, cancelled whole in [close]. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override var novels by mutableStateOf(emptyList<Novel>())
        private set
    override var statusMessage by mutableStateOf("Log in from Settings, then pull down to load your lists")
    override var selected by mutableStateOf<Novel?>(null)
        private set
    override var readingLists by mutableStateOf(emptyList<ReadingList>())
        private set

    override var readTitles by mutableStateOf(prefs.getStringSet("read_titles", emptySet()) ?: emptySet())
        private set
    override var lastRead by mutableStateOf(loadLastRead(prefs))
        private set
    override var coverCache by mutableStateOf(loadCoverCache(prefs))
    override var notifyOff by mutableStateOf(loadIdSet(prefs, "list_notify_off"))
        private set
    override var updateOff by mutableStateOf(loadIdSet(prefs, "list_update_off"))
        private set
    override var seriesNotifyOff by mutableStateOf(loadIdSet(prefs, "series_notify_off"))
        private set

    override var rssUrl by mutableStateOf(prefs.getString("rss_url", "") ?: "")
        private set
    override var checkHours by mutableIntStateOf(prefs.getInt("check_hours", 12))
        private set

    private var rssRetries by mutableIntStateOf(0)
    override var isRefreshing by mutableStateOf(false)
        private set
    override var chapterFetchQueue by mutableStateOf(emptyList<Novel>())
        private set

    override var loginState by mutableStateOf(
        if (prefs.getString("nu_cookies", "").isNullOrBlank()) "Not logged in"
        else "Logged in to Novel Updates"
    )
        private set

    init {
        // The engine downloads covers in its own process context; the home
        // grid re-reads the prefs mirror every 2 s (kept from NovelApp).
        scope.launch {
            while (true) {
                delay(2.seconds)
                coverCache = loadCoverCache(prefs)
            }
        }
        scope.launch { refreshRss() }
        host.scheduleChecks(checkHours)
    }

    // --- home list -----------------------------------------------------------

    /** Pull-to-refresh / "Check now": re-run the RSS pipeline. */
    override fun refresh() {
        scope.launch { refreshRss() }
    }

    private suspend fun refreshRss() {
        if (rssUrl.isBlank()) {
            // No RSS feed configured — the home list loads from the site
            // cache and background checks walk the reading lists instead.
            novels = emptyList()
            isRefreshing = false
            return
        }
        isRefreshing = true
        statusMessage = "Loading Novel Updates feed..."
        try {
            val xml = withContext(Dispatchers.IO) {
                val connection = URL(rssUrl).openConnection()
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0"
                )
                connection.getInputStream().bufferedReader().use { it.readText() }
            }
            val titles = parseRssTitles(xml)
            DebugLog.log("RSS", "fetched ${titles.size} items")
            rssRetries = 0
            if (titles.isNotEmpty()) {
                novels = titles.take(20).map { rawTitle ->
                    val parsed = novelFromRssTitle(rawTitle)
                    parsed.copy(coverUrl = coverCache[parsed.title].orEmpty())
                }
                val due = withContext(Dispatchers.IO) { rssUpdatesToFetch(files, novels) }
                chapterFetchQueue = due
                // Cross-device read sync: apply the read-activity feed alongside.
                val readUrl = prefs.getString("rss_read_url", "").orEmpty()
                if (readUrl.isNotBlank()) {
                    try {
                        val applied = withContext(Dispatchers.IO) {
                            applyReadFeed(
                                prefs,
                                parseRssItems(fetchRssXml(readUrl)).map { novelFromRssTitle(it.title) to it.pubDateMillis }
                            )
                        }
                        if (applied > 0) {
                            lastRead = loadLastRead(prefs)
                            DebugLog.log("READSYNC", "app-open applied $applied read chapters")
                        }
                    } catch (e: Exception) {
                        DebugLog.log("READSYNC", "app-open read feed failed", e)
                    }
                }
                statusMessage = if (due.isEmpty()) {
                    "Loaded Novel Updates feed (${titles.size} items)"
                } else {
                    "Feed loaded · ${due.size} series have new chapters"
                }
            } else {
                statusMessage = "Feed loaded, but no titles found"
            }
        } catch (e: Exception) {
            DebugLog.log("RSS", "fetch failed", e)
            statusMessage = "Could not load feed: ${e.message}"
            // Cold starts can outrun the network (Wi-Fi still waking with the
            // screen off). Back off and try again, up to three times.
            if (rssRetries < 3) {
                rssRetries += 1
                delay((5L * rssRetries).seconds)
                refreshRss()
            }
        }
        isRefreshing = false
    }

    override fun onChapterFetchFinished(title: String, ok: Boolean) {
        chapterFetchQueue = chapterFetchQueue.filterNot { it.title == title }
        if (ok) statusMessage = "Merged new chapters for $title"
    }

    // --- covers --------------------------------------------------------------

    override fun rememberCover(title: String, url: String) {
        if (url.isBlank() || isPlaceholderCover(url)) return
        val updated = coverCache + (title to url)
        coverCache = updated
        saveCoverCache(prefs, updated)
        selected = selected?.let {
            if (it.title == title) it.copy(coverUrl = url) else it
        }
    }

    // --- detail + markers ----------------------------------------------------

    override fun openDetail(novel: Novel) {
        selected = novel
    }

    override fun closeDetail() {
        selected = null
    }

    override fun openSeries(title: String, chapter: String, url: String) {
        selected = Novel(title = title, latestChapter = chapter, seriesUrl = url, coverUrl = coverCache[title].orEmpty())
    }

    override fun markAsRead(title: String) {
        val updated = readTitles + title
        readTitles = updated
        prefs.edit { putStringSet("read_titles", updated) }
    }

    override fun setLastRead(title: String, chapter: String, url: String, read: Boolean) {
        lastRead = if (read) lastRead + (title to (chapter to url)) else lastRead - title
        saveLastRead(prefs, lastRead)
    }

    override fun mergeIncomingLastReads(incoming: Map<String, Pair<String, String>>) {
        lastRead = mergeLastReads(lastRead, incoming)
        saveLastRead(prefs, lastRead)
    }

    override fun toggleSeriesNotify(title: String) {
        seriesNotifyOff = if (title in seriesNotifyOff) seriesNotifyOff - title else seriesNotifyOff + title
        prefs.edit { putStringSet("series_notify_off", seriesNotifyOff) }
    }

    // --- list options + feed capture ------------------------------------------

    override fun onListsLoaded(parsed: List<ReadingList>) {
        if (parsed.isNotEmpty()) readingLists = parsed
    }

    override fun onRssUrlFound(url: String) {
        rssUrl = url
        prefs.edit { putString("rss_url", url) }
        statusMessage = "RSS feed connected — chapter checks enabled"
    }

    override fun onReadFeedFound(url: String) {
        prefs.edit { putString("rss_read_url", url) }
        statusMessage = "Read sync enabled — marks carry between devices"
    }

    override fun saveListOptions(newNotifyOff: Set<String>, newUpdateOff: Set<String>) {
        notifyOff = newNotifyOff
        updateOff = newUpdateOff
        prefs.edit {
            putStringSet("list_notify_off", newNotifyOff)
            putStringSet("list_update_off", newUpdateOff)
        }
    }

    // --- login + sync ---------------------------------------------------------

    override fun saveSettings(newUrl: String, newHours: Int) {
        rssUrl = newUrl.trim()
        checkHours = newHours
        prefs.edit {
            putString("rss_url", rssUrl)
            putInt("check_hours", checkHours)
        }
        host.scheduleChecks(checkHours)
    }

    /** True when the first-run guide should show (fresh login, empty library). */
    override suspend fun needsOnboarding(): Boolean {
        val (hasLists, hasRows, onboarded) = withContext(Dispatchers.IO) {
            val snap = loadListSnapshot(files)
            Triple(
                snap.lists.isNotEmpty(),
                snap.novelsByList.values.any { it.isNotEmpty() },
                prefs.getBoolean("onboarding_done", false)
            )
        }
        val loggedOut = prefs.getString("nu_cookies", "").isNullOrBlank()
        return !loggedOut && !onboarded && !(hasLists && hasRows)
    }

    override fun isOnboardingDone(): Boolean = prefs.getBoolean("onboarding_done", false)

    override fun onLoggedIn(cookieHeader: String) {
        loginState = "Logged in to Novel Updates"
        prefs.edit { putString("nu_cookies", cookieHeader) }
        // What was parked on a missing session (the phone's sync queue) resumes with the fresh one.
        scope.launch { host.onSessionRestored() }
    }

    override fun onLoggedOut() {
        loginState = "Not logged in"
        prefs.edit { remove("nu_cookies") }
        host.onSignedOut()
    }

    /** Release the scope (its cover poll runs for the app's life): the store is gone for good. */
    fun close() {
        scope.cancel()
    }
}
