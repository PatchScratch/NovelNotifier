package com.patchscratch.novelnotifier

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * The desktop's own walk (Wayne, 2026-12-01: the NU section is to block
 * Scribble Hub series on the desktop as completely as on the phone, whose
 * sync engine caches every series page). The list holder itself, on a fake
 * platform standing for NU: after a list sync it walks the list's uncached
 * series one pacing gap apart, caches each page and drops a row whose page
 * links Scribble Hub the moment its verdict lands; a Cloudflare answer ends
 * the walk; and the phone — the flag off — never starts it.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ListStateHolderShWalkTest {

    /**
     * A platform with no threads of its own, as SiteClientTest's: what would
     * run on the browser's thread waits in a line — a thread-safe line here,
     * because the holder resumes its coroutines wherever an IO hop or a queue
     * callback left them, and those post too.
     */
    private class FakePlatform : WebPlatform {
        var now = 100_000L
        val posted = ConcurrentLinkedQueue<() -> Unit>()
        private val delayed = mutableListOf<Pair<Long, () -> Unit>>()
        val sessions = mutableListOf<FakeSession>()

        /** Each page's title; a challenge's title stands for Cloudflare in one test. */
        var titles: (String) -> String = { "Ongoing Favourites - Novel Updates" }

        override fun post(block: () -> Unit) { posted.add(block) }
        override fun postDelayed(delayMs: Long, block: () -> Unit) { synchronized(delayed) { delayed.add(delayMs to block) } }
        override fun newSession(): WebSession = FakeSession(this).also { sessions.add(it) }

        fun runPosted() { while (true) posted.poll()?.invoke() ?: break }
        fun hasPosted() = posted.isNotEmpty()
        fun hasDelayed() = synchronized(delayed) { delayed.isNotEmpty() }

        /** The clock moves [ms] and the waits that came due fire. */
        fun advance(ms: Long) {
            now += ms
            val due = synchronized(delayed) {
                delayed.filter { it.first <= ms }.also { delayed.removeAll(it) }
            }
            due.forEach { it.second() }
        }
    }

    /** NU as the holder meets it: the reading-list page, and a series page per series. */
    private class FakeSession(private val platform: FakePlatform) : WebSession {
        override var listener: WebSession.Listener? = null
        override var userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/152.0.0.0 Safari/537.36"
        val loaded = mutableListOf<String>()
        private var finished = 0

        override fun load(url: String) { loaded.add(url) }

        override fun evaluateJavascript(script: String, callback: (String?) -> Unit) {
            val url = loaded.lastOrNull().orEmpty()
            val value = when {
                script == "document.title" -> platform.titles(url)
                script == listPageJs() -> LIST_PAYLOAD
                script == seriesPageJs() -> seriesPage(url)
                else -> ""
            }
            callback(JSONObject.quote(value))
        }

        /** Every page loaded since the last call has finished, oldest first. */
        fun finishLoaded() {
            while (finished < loaded.size) listener?.onPageFinished(loaded[finished++])
        }

        override fun currentUrl(): String? = loaded.lastOrNull()
        override fun destroy() {}
    }

    @get:Rule val tmp = TemporaryFolder()
    private val platform = FakePlatform()
    private lateinit var home: File
    private lateinit var prefs: File
    private var holder: ListStateHolder? = null
    /** One store per test: the holder's, and what the assertions read. */
    private lateinit var store: KeyValueStore

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        home = tmp.newFolder()
        prefs = tmp.newFile("prefs.json").apply { writeText("{}") }
        store = JsonPrefs(prefs)
        SiteClient.sites.values.forEach { state ->
            state.queue.clear()
            state.processing = false
            state.lastRequestAt = 0L
            state.cloudflareUntil = 0L
            state.sessionActive = false
            state.session = null
        }
        SiteClient.Site.entries.forEach { SiteClient.clearCloudflare(it) }
        platform.sessions.clear()
        SiteClient.clock = { platform.now }
        SiteClient.initialize(platform)
    }

    @After
    fun tearDown() {
        holder?.close()
        Dispatchers.resetMain()
    }

    @Test
    fun aSyncedListsUncachedSeriesAreWalkedAndAScribbleHubRowDrops() {
        holder = ListStateHolder(store, home, walkSeriesPages = true)
        syncList()

        // One pacing gap after the other: the walk asks for a row's page and
        // caches it, and the Scribble Hub row drops the moment its page is read
        // — the drop is the signal waited for, not the write that precedes it.
        readNextSeriesPage(loadsBefore = 1) { titles() == listOf("Kept") }
        assertEquals("dropped as its verdict landed", listOf("Kept"), titles())
        assertEquals(1, cachedPages())

        readNextSeriesPage(loadsBefore = 2) { cachedPages() > 1 }
        assertEquals(listOf("Kept"), titles())
        assertEquals("both pages are cached", 2, cachedPages())
        assertEquals(listOf("Kept"), holder!!.novelsByList[LIST_ID]?.map { it.title })
        // …and it stays dropped: the snapshot on disk no longer knows it.
        assertTrue(
            "the snapshot kept the row",
            await { loadListSnapshot(home).novelsByList[LIST_ID]?.map { it.title } == listOf("Kept") }
        )
    }

    @Test
    fun thePhoneNeverStartsTheWalk() {
        holder = ListStateHolder(store, home)
        syncList()
        repeat(3) {
            platform.advance(PACING_GAP_MS + 1)
            platform.runPosted()
            session().finishLoaded()
        }
        Thread.sleep(300)
        platform.runPosted()
        assertEquals("only the list page was ever loaded", listOf(LIST_URL), session().loaded)
        assertEquals(0, cachedPages())
        assertEquals(listOf("SH Series", "Kept"), titles())
    }

    @Test
    fun aCloudflareAnswerEndsTheWalk() {
        holder = ListStateHolder(store, home, walkSeriesPages = true)
        platform.titles = { url ->
            if (url.contains("/series/sh-series/")) "Just a moment..." else "Ongoing Favourites - Novel Updates"
        }
        syncList()

        // The first page answers with a challenge: the walk stops there, so
        // the site is not asked again while it is asking.
        assertTrue("the page never loaded", await { pumpUntilLoaded(2) })
        assertTrue("the walk never ended", await { !SiteClient.isBusy(SiteClient.Site.NU) && !platform.hasDelayed() })
        Thread.sleep(300)
        platform.runPosted()
        assertEquals(listOf(LIST_URL, SH_URL), session().loaded)
        assertEquals("a challenged page is not cached", 0, cachedPages())
        assertEquals("an unread page tells nothing: both rows stay", listOf("SH Series", "Kept"), titles())
    }

    @Test
    fun noWalkInsideThreeHoursOfTheLastOne() {
        markWalked(store, System.currentTimeMillis() - WALK_MAX_AGE_MS / 3)
        holder = ListStateHolder(store, home, walkSeriesPages = true)
        syncList()
        repeat(3) {
            platform.advance(PACING_GAP_MS + 1)
            platform.runPosted()
            session().finishLoaded()
        }
        Thread.sleep(300)
        platform.runPosted()

        assertEquals("another device walked an hour ago: the site is asked for the list only", listOf(LIST_URL), session().loaded)
        assertEquals(0, cachedPages())
        assertEquals("the walk's time stays the other device's", listOf("SH Series", "Kept"), titles())
    }

    @Test
    fun theWalkReadsOnlyWhatHasNoPageHoweverOldTheOthersAre() {
        val now = System.currentTimeMillis()
        // A page read four hours ago: old, and left alone — refreshing it is the
        // engine's work, and its results arrive by sync.
        writeSeriesEntry(home, seriesCacheKey("$NU/series/kept/"),
            seriesEntryJson(SeriesPage(title = "Kept", description = "d"), 1, now - 4 * WALK_MAX_AGE_MS))
        holder = ListStateHolder(store, home, walkSeriesPages = true)
        syncList()

        // Only the row with no page is read — and its verdict lands as a drop.
        readNextSeriesPage(loadsBefore = 1) { titles() == listOf("Kept") }
        assertEquals(listOf(LIST_URL, SH_URL), session().loaded)
        assertEquals(listOf("Kept"), titles())
        assertTrue("a walk stamps the last walk", await { !walkIsStale(store) })

        // Three hours on, a scrape finds nothing without a page: the site is asked for the list only.
        markWalked(store, System.currentTimeMillis() - WALK_MAX_AGE_MS - 1_000)
        scrapeAgain(loadsBefore = 2)
        repeat(2) {
            platform.advance(PACING_GAP_MS + 1)
            platform.runPosted()
            session().finishLoaded()
        }
        Thread.sleep(300)
        platform.runPosted()
        assertEquals(listOf(LIST_URL, SH_URL, "$LIST_URL?list=$LIST_ID"), session().loaded)
    }

    @Test
    fun nothingStaleToReadStillStampsTheWalk() {
        val now = System.currentTimeMillis()
        writeSeriesEntry(home, seriesCacheKey(SH_URL), seriesEntryJson(SeriesPage(title = "SH Series", description = "d",
            releases = listOf(Release(chapter = "c1", group = "Original", date = "", url = "https://www.scribblehub.com/read/1/"))), 1, now))
        writeSeriesEntry(home, seriesCacheKey("$NU/series/kept/"), seriesEntryJson(SeriesPage(title = "Kept", description = "d"), 1, now))
        holder = ListStateHolder(store, home, walkSeriesPages = true)
        // The cached page says what the SH row is: it drops at the parse, before any walk.
        syncList(expected = listOf("Kept"))
        repeat(2) {
            platform.advance(PACING_GAP_MS + 1)
            platform.runPosted()
            session().finishLoaded()
        }
        Thread.sleep(300)
        platform.runPosted()

        assertEquals("nothing to ask the site", listOf(LIST_URL), session().loaded)
        assertTrue("…and the walk counts as made all the same", await { !walkIsStale(store) })
        assertEquals(listOf("Kept"), titles())
    }

    /** A later scrape of the same list (the walk's gate is asked again). */
    private fun scrapeAgain(loadsBefore: Int) {
        holder!!.scrape()
        assertTrue("the list page never loaded again", await { pumpUntilLoaded(loadsBefore + 1) })
    }

    /** The list sync: its one page loads, finishes and parses. */
    private fun syncList(expected: List<String> = listOf("SH Series", "Kept")) {
        holder!!.scrape()
        assertTrue("the list page never loaded", await { pumpUntilLoaded(1) })
        assertTrue("the list never parsed", await { titles() == expected })
    }

    /**
     * The walk's next series page: its request waits for the pacing gap unless
     * it is the walk's first; then it loads, is read and cached.
     */
    private fun readNextSeriesPage(loadsBefore: Int, landed: () -> Boolean) {
        assertTrue("the page never loaded", await { pumpUntilLoaded(loadsBefore + 1) })
        assertTrue("the page's verdict never landed", await(15_000, landed))
    }

    /**
     * Run what the browser's thread has queued — not only the request, also
     * whatever a finished load left behind — let a pacing wait end, and finish
     * every page it loaded: true once [loads] pages have been loaded in all.
     */
    private fun pumpUntilLoaded(loads: Int): Boolean {
        repeat(2) {
            platform.runPosted()
            platform.sessions.lastOrNull()?.finishLoaded()
            if (platform.hasDelayed()) platform.advance(PACING_GAP_MS + 1)
        }
        platform.runPosted()
        platform.sessions.lastOrNull()?.finishLoaded()
        return (platform.sessions.lastOrNull()?.loaded?.size ?: 0) >= loads
    }

    private fun session() = platform.sessions.single()
    private fun titles() = holder!!.listNovels.map { it.title }
    /** Entry files only: the folder holds the index beside them. */
    private fun cachedPages() = home.resolve("series_cache").listFiles().orEmpty().count { isSeriesKey(it.name.removeSuffix(".json")) }

    /** True once [cond] holds, waited for on this thread: the holder's work lands on others. */
    private fun await(timeoutMs: Long = 15_000, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (cond()) return true
            Thread.sleep(20)
        }
        return cond()
    }

    private companion object {
        const val NU = "https://www.novelupdates.com"
        const val LIST_URL = "$NU/reading-list/"
        const val LIST_ID = "7"
        const val SH_URL = "$NU/series/sh-series/"
        // SiteClient's standard gap between two requests to a site.
        const val PACING_GAP_MS = 10_000L

        /** Two rows of one list; nothing in either names Scribble Hub at parse time. */
        val LIST_PAYLOAD = "$LIST_ID===Ongoing Favourites:::NOVELS:::" +
            "SH Series===c3===$SH_URL===https://cdn.novelupdates.com/imgmid/series_1.jpg===" +
            "c1===$NU/readinglist/?rid=1===|||" +
            "Kept===c9===$NU/series/kept/===https://cdn.novelupdates.com/imgmid/series_2.jpg===" +
            "c2===$NU/readinglist/?rid=3===" +
            ":::RSS:::"

        /** A series page as seriesPageJs() reports one; the first series' one release is SH's. */
        fun seriesPage(url: String): String {
            val onSh = url.contains("/series/sh-series/")
            return JSONObject()
                .put("title", if (onSh) "SH Series" else "Kept")
                .put("description", "A series page.")
                .put("maxPage", 1)
                .put(
                    "releases",
                    JSONArray().put(
                        JSONObject()
                            .put("chapter", "c1")
                            .put("group", if (onSh) "Original" else "A Group")
                            .put("date", "")
                            .put(
                                "url",
                                if (onSh) "https://www.scribblehub.com/read/1/sh-series/chapter/1"
                                else "$NU/goto/chapter/1"
                            )
                            .put("rid", "")
                            .put("read", false)
                    )
                )
                .toString()
        }
    }
}
