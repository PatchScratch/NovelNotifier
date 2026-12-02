package com.patchscratch.novelnotifier

import androidx.compose.runtime.getValue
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

/**
 * NU reading-list home state (Phase 4b) on a SiteClient Session — the
 * screen's hidden WebView and its `siteSync`/`listReloadKey` recomposition
 * machines are gone. Loads are explicit: one session per scrape burst,
 * opened and closed here, so the shared NU WebView returns to the pacer
 * queue the moment a scrape finishes.
 *
 * Paint order (unchanged from the flag era):
 *   1. list_cache.json paints instantly.
 *   2. A scrape runs when the cache is stale/empty, the drawer opens an
 *      uncached list, the user pulls to refresh, or a previous CF block
 *      asked for a re-check.
 *   3. Site rows merge into the cache; an empty scrape with real cached
 *      c-numbers is kept, not wiped (CF/bot pages return no series).
 *
 * Cloudflare during a scrape surfaces through SiteClient's escalating
 * cfNeeded → the root ChallengeOverlay (Stage 4); this screen no longer
 * has its own pane.
 *
 * Shared by both apps since Batch 7f: the state itself is [ListState],
 * which the holder implements and the phone's ListViewModel forwards to
 * from its ViewModelStore. The holder owns its scope — cancelled whole in
 * [close] — and reads and writes the app's key/value store and files root.
 */
interface ListState {
    /** Cross-holder side effects of a successful scrape, consumed once by the screen (RSS feed capture + read-marker merge live in the NU store). */
    data class SideEffects(val rssUrl: String, val readRssUrl: String, val lastReads: Map<String, Pair<String, String>>)

    data class ShScan(val done: Int, val total: Int, val running: Boolean)

    val lists: List<ReadingList>
    val selectedList: String
    val selectedListId: String
    val listNovels: List<Novel>
    val novelsByList: Map<String, List<Novel>>
    val listStatus: String
    val syncing: Boolean
    val coverQueue: List<Novel>
    var pendingSideEffects: SideEffects?
    val shScan: ShScan?

    fun initialize(checkHours: Int)
    fun selectList(list: ReadingList)
    fun pullToRefreshList()
    fun scrape()
    fun coverPrefetched(title: String, url: String)
    fun coverSkipped(title: String)
    fun noteStillWaiting()
    fun toggleShScan()
    /** Release the scraper's session and the scope: the screen is gone for good. */
    fun close()
}

class ListStateHolder(
    private val prefs: KeyValueStore,
    private val files: File,
    // True where no sync engine walks the series pages (the desktop): after a
    // list sync the holder walks the list's series that have no page here, so a
    // Scribble Hub series drops there as completely as on the phone. At most
    // once every three hours — another device's reads reach here by sync.
    private val walkSeriesPages: Boolean = false
) : ListState {

    /** Its own scope, as a ViewModel's is: the main thread's, cancelled whole in [close]. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override var lists by mutableStateOf(emptyList<ReadingList>())
        private set
    override var selectedList by mutableStateOf("My Reading List")
        private set
    override var selectedListId by mutableStateOf("")
        private set
    override var listNovels by mutableStateOf(emptyList<Novel>())
        private set
    override var novelsByList by mutableStateOf<Map<String, List<Novel>>>(emptyMap())
        private set
    /** Per list: when its rows were last read from the site. Carried into every snapshot written here. */
    private var listSyncedAt: Map<String, Long> = emptyMap()
    override var listStatus by mutableStateOf("")
        private set
    override var syncing by mutableStateOf(false)
        private set

    /** Rows missing covers — feeds the (already-migrated) CoverPrefetcher. */
    override var coverQueue by mutableStateOf(emptyList<Novel>())
        private set

    override var pendingSideEffects by mutableStateOf<ListState.SideEffects?>(null)

    private var initialized = false
    private var session: SiteClient.Session? = null
    /** URL the session last finished on — login-redirect detection. */
    private var lastFinishedUrl = ""

    /** First composition: paint from disk, then scrape if stale or CF-flagged. */
    override fun initialize(checkHours: Int) {
        if (initialized) return
        initialized = true
        scope.launch {
            val snap = withContext(Dispatchers.IO) { loadListSnapshot(files) }
            if (snap.lists.isNotEmpty()) {
                paintSnapshot(snap)
                val canUpdate = selectedListId.isBlank() || selectedListId !in loadIdSet(prefs, "list_update_off")
                if (canUpdate && listSyncIsStale(prefs, checkHours)) {
                    status("List older than $checkHours hours — checking site...")
                    scrape()
                }
            } else {
                status("Loading lists...")
                scrape()
            }
            if (siteCheckNeeded(prefs)) {
                status("Checking Novel Updates...")
                scrape()
            }
        }
    }

    private fun paintSnapshot(snap: ListSnapshot) {
        lists = snap.lists
        novelsByList = snap.novelsByList
        listSyncedAt = snap.listSyncedAt
        val pick = snap.lists.find { it.id == snap.selectedId } ?: snap.lists.first()
        selectedListId = pick.id
        selectedList = if (snap.selectedId == pick.id && snap.selectedName.isNotBlank()) {
            snap.selectedName
        } else {
            pick.name
        }
        listNovels = snap.novelsByList[pick.id].orEmpty()
        listStatus = if (listNovels.isEmpty()) {
            "Pull down to refresh $selectedList"
        } else {
            "Cached ${listNovels.size} series · ${lastListSyncLabel(prefs)}"
        }
    }

    /** Drawer tap on a list: cached rows paint now; uncached lists scrape. */
    override fun selectList(list: ReadingList) {
        selectedList = list.name
        selectedListId = list.id
        coverQueue = emptyList()
        val cached = novelsByList[list.id].orEmpty()
        listNovels = cached
        if (cached.isNotEmpty()) {
            status("Cached ${cached.size} series")
        } else if (list.id in loadIdSet(prefs, "list_update_off")) {
            status("Updates off for ${list.name}")
        } else {
            status("Loading ${list.name}...")
            scrape()
        }
        persistLists()
    }

    // One auto-retry after the user clears a challenge pane (the CF branch
    // of handleScrape arms it; the collector fires when the pane clears).
    private var retryAfterChallenge = false

    /**
     * Timestamped status (Wayne, 2026-10-21): every list-status message is
     * stamped "[HH:mm:ss]" so a quiet screen reads as "synced at 14:02" —
     * not "is this thing alive?". Single funnel; no raw listStatus writes.
     */
    private fun status(msg: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US)
            .format(java.util.Date())
        listStatus = "[$stamp] $msg"
    }

    init {
        scope.launch {
            SiteClient.cfNeeded.collect { challenge ->
                if (challenge == null && retryAfterChallenge) {
                    retryAfterChallenge = false
                    DebugLog.log("SYNC", "challenge cleared — retrying list scrape")
                    if (selectedListId.isNotBlank()) scrape()
                }
            }
        }
    }

    /** Pull-to-refresh on a site list (RSS-mode refresh is handled by the screen). */
    override fun pullToRefreshList() {
        if (selectedListId.isBlank()) return
        if (selectedListId in loadIdSet(prefs, "list_update_off")) return
        status("Checking $selectedList...")
        scrape()
    }

    /** Load the reading-list page (selected list if known) through a Session. */
    override fun scrape() {
        if (syncing) return
        syncing = true
        val target = "https://www.novelupdates.com/reading-list/" +
            if (selectedListId.isNotBlank()) "?list=$selectedListId" else ""
        val s = SiteClient.openSession(SiteClient.Site.NU)
        session = s
        lastFinishedUrl = ""
        s.onPageLoaded = { url -> lastFinishedUrl = url }
        // Hard timeout (live-caught 2026-10-20): a Cloudflare interstitial
        // that never completes fires no page-finish, the callback never
        // runs, and syncing stays true — every later pull silently no-ops
        // ("pull to refresh did nothing"). Bail out visibly instead.
        var delivered = false
        scope.launch {
            delay(45_000)
            if (!delivered && syncing) {
                DebugLog.log("SYNC", "list scrape timed out (challenge loop?)")
                markSiteCheckNeeded(prefs)
                // A never-completing load is a challenge loop (Wayne,
                // 2026-10-21: "the challenge window does not show") — the
                // pane must surface here too, with the auto-retry armed.
                retryAfterChallenge = true
                status("Cloudflare — complete the check to continue")
                SiteClient.surfaceChallenge(SiteClient.Site.NU, target)
                runCatching {
                    s.onPageLoaded = null
                    s.close()
                }
                session = null
                syncing = false
            }
        }
        s.loadUrl(target, listPageJs()) { raw ->
            delivered = true
            s.onPageLoaded = null
            s.close()
            session = null
            syncing = false
            handleScrape(raw)
        }
    }

    private fun handleScrape(rawQuoted: String) {
        val raw = if (rawQuoted == "CF") "CF" else unwrapJsResult(rawQuoted)
        when {
            raw == "CF" -> {
                markSiteCheckNeeded(prefs)
                // Human intervention FIRST (Wayne, 2026-10-21): a blocked
                // user-initiated refresh opens the challenge pane right
                // away, and the refresh auto-retries once it's cleared.
                retryAfterChallenge = true
                status("Cloudflare — complete the check to continue")
                SiteClient.surfaceChallenge(SiteClient.Site.NU, lastFinishedUrl.ifBlank { null })
                DebugLog.log("SYNC", "list scrape hit Cloudflare — pane surfaced")
            }
            isLoginRedirect(lastFinishedUrl) || raw.contains("wp-login.php") -> {
                status("Session expired — log in from Settings")
                DebugLog.log("SYNC", "list scrape hit login redirect")
            }
            else -> {
                // Never let a blank/placeholder site cover wipe one we had.
                val oldCoverByUrl = novelsByList[selectedListId].orEmpty()
                    .mapNotNull { n ->
                        n.seriesUrl.takeIf { it.isNotBlank() }
                            ?.let { it to usableCoverUrl(n.coverUrl) }
                    }
                    .toMap()
                val coverCache = loadCoverCache(prefs)
                DebugLog.log("SYNC", "scrape dbg: " + raw.substringAfter(":::DBG:::", "none").take(140))
                val result = parseListPageResult(raw, coverCache, oldCoverByUrl)

                // List names ride every page; the first paint discovers them.
                val parsedLists = raw.split(":::NOVELS:::").getOrNull(0).orEmpty()
                    .split("|||").mapNotNull { item ->
                        val bits = item.split("===", limit = 2)
                        if (bits.size == 2) ReadingList(bits[0], bits[1]) else null
                    }.distinctBy { it.name }
                if (parsedLists.isNotEmpty()) lists = parsedLists
                if (selectedListId.isBlank() && parsedLists.isNotEmpty()) {
                    val first = parsedLists.first()
                    selectedListId = first.id
                    selectedList = first.name
                }

                // The merge continues in a coroutine: the SH-hosted check
                // reads series caches (IO) for every row before anything
                // is written to the list state.
                scope.launch {
                val shTitles = withContext(Dispatchers.IO) {
                    result.novels.filter { seriesIsScribbleHosted(files, it.seriesUrl) }
                        .map { it.title }.toSet()
                }
                if (shTitles.isNotEmpty()) {
                    DebugLog.log("SYNC", "dropped ${shTitles.size} Scribble Hub-hosted rows (cached release links)")
                }
                val lastReads = result.lastReads.filterKeys { it !in shTitles }
                val parsedNovels = result.novels.filterNot { it.title in shTitles }
                // Row-capture visibility: what the scraper took from this page.
                DebugLog.log(
                    "SYNC",
                    "list '$selectedList' parsed ${parsedNovels.size} rows: " +
                        parsedNovels.take(30).joinToString { it.title.take(28) }
                )
                val cachedRows = novelsByList[selectedListId].orEmpty().ifEmpty { listNovels }
                val cachedLooksReal = cachedRows.any { chapterNum(it.latestChapter) > 0 }
                // Cloudflare / empty HTML must never wipe a real library.
                if (parsedNovels.isEmpty() && cachedLooksReal) {
                    listNovels = cachedRows
                    status("Site parse returned nothing — keeping ${cachedRows.size} cached series")
                    // Structural facts stay in the log (scoping forensics);
                    // the UI message stays human.
                    DebugLog.log("SYNC", "empty parse: " + raw.substringAfter(":::DBG:::", "no-dbg"))
                    return@launch
                }
                val stamped = stampChapterTimes(listNovels, parsedNovels)
                val changed = chapterChangeCount(listNovels, stamped)
                val replaced = withListReplaced(
                    ListSnapshot(novelsByList = novelsByList, listSyncedAt = listSyncedAt),
                    selectedListId,
                    stamped
                )
                listNovels = stamped
                novelsByList = replaced.novelsByList
                listSyncedAt = replaced.listSyncedAt
                val updateOff = loadIdSet(prefs, "list_update_off")
                coverQueue = if (selectedListId in updateOff) {
                    emptyList()
                } else {
                    parsedNovels.filter {
                        usableCoverUrl(it.coverUrl).isBlank() &&
                            it.seriesUrl.isNotBlank() &&
                            usableCoverUrl(coverCache[it.title]).isBlank()
                    }
                }
                if (parsedNovels.isNotEmpty()) {
                    markListSynced(prefs)
                    clearSiteCheckNeeded(prefs)
                    DebugLog.log(
                        "SYNC",
                        "list '$selectedList' rows=${parsedNovels.size} " +
                            "coversMissing=${parsedNovels.count { usableCoverUrl(it.coverUrl).isBlank() }}"
                    )
                }
                status(
                    when {
                        parsedNovels.isEmpty() -> "No series found in $selectedList"
                        changed > 0 -> "Updated $selectedList · ${parsedNovels.size} series · $changed chapter change" +
                            if (changed == 1) "" else "s"
                        else -> "Updated $selectedList · ${parsedNovels.size} series · no chapter changes"
                    }
                )
                persistLists()
                pendingSideEffects = ListState.SideEffects(result.rssUrl, result.readRssUrl, lastReads)
                // Where no sync engine walks the series pages for its own
                // reasons, the walk that tells a Scribble Hub series drops
                // them itself: over the rows just synced that have no page
                // here, only when the last walk is three hours old, and never
                // for a list whose updates are off. Pages already here are
                // left alone, however old: refreshing them is the engine's
                // work, and its results arrive by sync (a library of 1,271
                // rows is three hours and a half of paced reads — a walk that
                // re-read old pages would never end).
                if (walkSeriesPages && selectedListId !in updateOff && walkIsStale(prefs)) {
                    walkUnpagedRows(parsedNovels)
                }
                }
            }
        }
    }

    /** CoverPrefetcher delivered a cover: patch the row and drain the queue. */
    override fun coverPrefetched(title: String, url: String) {
        coverQueue = coverQueue.filterNot { it.title == title }
        listNovels = listNovels.map {
            if (it.title == title) it.copy(coverUrl = url) else it
        }
    }

    /** CoverPrefetcher skipped a host: rotate it to the back of the queue. */
    override fun coverSkipped(title: String) {
        val skipped = coverQueue.find { it.title == title }
        coverQueue = coverQueue.filterNot { it.title == title } + listOfNotNull(skipped)
    }

    /** 20 s slow-site hint (a slow page is NOT proof of a CF check). */
    override fun noteStillWaiting() {
        if (syncing) status("Still waiting on Novel Updates — the site is slow right now")
    }

    // --- Scribble Hub bulk purge (Wayne's rule: NU ignores SH) ---------------
    // Series-page caches are the SH-hostedness signal, but they only exist
    // for visited series. This scan walks every UNCACHED series through the
    // paced SiteClient queue (10 s gaps), saves each page-1 cache, and
    // purges SH-hosted rows from every list live as verdicts land. Progress
    // rides listStatus; tap the List-options row again to stop early.

    override var shScan by mutableStateOf<ListState.ShScan?>(null)
    private var shScanStop = false

    override fun toggleShScan() {
        if (shScan?.running == true) {
            shScanStop = true
            return
        }
        shScanStop = false
        scope.launch {
            val targets = unpagedRows(novelsByList.values.flatten())
            if (targets.isEmpty()) {
                status("No uncached series to scan")
                return@launch
            }
            shScan = ListState.ShScan(0, targets.size, running = true)
            status("Scanning for Scribble Hub series… 0/${targets.size}")
            DebugLog.log("SYNC", "sh scan start: ${targets.size} uncached series")
            val purged = walkForScribbleHub(targets, stop = { shScanStop }, stopOnChallenge = false) { done, purgedNow ->
                shScan = shScan?.copy(done = done)
                status("Scanning for Scribble Hub series… $done/${targets.size} · $purgedNow purged")
            }
            // A read of series pages is a walk, wherever it is made: the other
            // devices learn of it by sync. None read, none to tell.
            if ((shScan?.done ?: 0) > 0) markWalked(prefs)
            persistLists()
            listStatus = if (shScanStop) {
                "Scan stopped — purged $purged Scribble Hub series so far"
            } else {
                "Scan done — purged $purged Scribble Hub series"
            }
            DebugLog.log(
                "SYNC",
                "sh scan finished: purged $purged of ${shScan?.done ?: 0} visited (${targets.size} targets)"
            )
            shScan = shScan?.copy(running = false)
        }
    }

    /** One walk at a time: a second ask, while one runs, is left to the next sync. */
    private var walking = false

    /**
     * The same walk on its own, where no sync engine makes it for its own
     * reasons (the desktop): after a list sync, the list's rows that have no
     * series page here are walked, and a Scribble Hub series drops the moment
     * its verdict lands — so SH series are blocked there as completely as on
     * the phone, whose engine caches every series page. It starts only when
     * the last walk is three hours old ([walkIsStale], asked by the caller):
     * another device's reads reach here by sync, with their pages and their
     * time, so the site is not asked again needlessly — and a page that is
     * here is never re-read for its age (the engine's work, arriving by sync;
     * the rig's library is 16 lists and 1,380 rows, three hours and a half of
     * paced reads, so a walk that re-read old pages would never end).
     * A Cloudflare answer ends the walk (the site is asking, not answering); a
     * closed screen cancels it; the next sync takes up what is left. One walk
     * at a time: a list that synced meanwhile waits for its next sync. Quiet —
     * a line in the log, nothing on the screen.
     */
    private fun walkUnpagedRows(rows: List<Novel>) {
        if (walking) return
        walking = true
        scope.launch {
            try {
                val targets = unpagedRows(rows)
                if (targets.isEmpty()) {
                    // Nothing to ask the site: this device is as fresh as its data.
                    markWalked(prefs)
                    return@launch
                }
                DebugLog.log("SYNC", "sh walk start: ${targets.size} series without a page")
                val purged = walkForScribbleHub(
                    targets, stop = { false }, stopOnChallenge = true, onProgress = null
                )
                markWalked(prefs)
                persistLists()
                DebugLog.log("SYNC", "sh walk finished: purged $purged of ${targets.size} walked")
            } finally {
                walking = false
            }
        }
    }

    /**
     * The rows of [rows] whose series page this device does not have at all —
     * read from the index, no entry opened. A page that is here is left alone.
     */
    private suspend fun unpagedRows(rows: List<Novel>): List<Novel> =
        withContext(Dispatchers.IO) {
            rows.distinctBy { it.seriesUrl }
                .filter { it.seriesUrl.isNotBlank() }
                .filterNot { seriesIndexEntry(files, seriesCacheKey(it.seriesUrl)) != null }
        }

    /**
     * One paced series-page read per row through the SiteClient queue; each
     * page-1 is cached; a row whose releases link Scribble Hub is dropped from
     * every list as its verdict lands. [stop] is asked before each row; with
     * [stopOnChallenge], a Cloudflare answer ends the walk after that row (the
     * site is asking, not answering — the first answer raises no challenge
     * state; only a repeat does). The number dropped is returned.
     */
    private suspend fun walkForScribbleHub(
        targets: List<Novel>,
        stop: () -> Boolean,
        stopOnChallenge: Boolean,
        onProgress: ((Int, Int) -> Unit)?
    ): Int {
        var purged = 0
        var visited = 0
        for (novel in targets) {
            if (stop()) break
            var challenged = false
            try {
                val result = scrapeSeriesPage(novel.seriesUrl)
                challenged = result is SiteClient.ScrapeRequest.Result.Cloudflare
                val raw = (result as? SiteClient.ScrapeRequest.Result.Success)?.html
                    ?.let { unwrapJsResult(it).takeIf { text -> text.startsWith("{") } }
                if (raw != null) {
                    val page = parseSeriesPage(raw)
                    withContext(Dispatchers.IO) {
                        saveSeriesCache(files, novel.seriesUrl, page, 1)
                    }
                    if (page.releases.any { it.url.contains("scribblehub.com", ignoreCase = true) }) {
                        purged++
                        purgeShTitles(setOf(novel.title))
                        DebugLog.log("SYNC", "sh scan: ${novel.title.take(40)} is Scribble Hub — purged")
                    }
                }
            } catch (e: Exception) {
                DebugLog.log("SYNC", "sh scan skipped ${novel.title.take(30)}", e)
            }
            visited++
            onProgress?.invoke(visited, purged)
            if (challenged && stopOnChallenge) break
        }
        return purged
    }

    /** Remove rows by title from every list + the visible list + cover queue. */
    private fun purgeShTitles(titles: Set<String>) {
        novelsByList = novelsByList.mapValues { (_, rows) -> rows.filterNot { it.title in titles } }
        if (selectedListId.isNotBlank()) {
            listNovels = novelsByList[selectedListId].orEmpty()
        }
        coverQueue = coverQueue.filterNot { it.title in titles }
    }

    /** One paced series-page read through the SiteClient queue, answered as
     *  the queue answers it: success, Cloudflare or error. */
    private suspend fun scrapeSeriesPage(seriesUrl: String): SiteClient.ScrapeRequest.Result =
        kotlinx.coroutines.suspendCancellableCoroutine { cont ->
            SiteClient.enqueue(SiteClient.Site.NU, SiteClient.ScrapeRequest(
                url = seriesUrl.trimEnd('/') + "/",
                js = seriesPageJs(),
                timeoutMs = 45_000
            ) { result ->
                if (!cont.isActive) return@ScrapeRequest
                cont.resumeWith(Result.success(result))
            })
        }

    private fun persistLists() {
        val snapshot = ListSnapshot(
            lists = lists,
            selectedId = selectedListId,
            selectedName = selectedList,
            novelsByList = novelsByList,
            listSyncedAt = listSyncedAt
        )
        scope.launch(Dispatchers.IO) { saveListSnapshot(files, snapshot) }
    }

    override fun close() {
        session?.close()
        session = null
        scope.cancel()
    }
}
