package com.patchscratch.novelnotifier

import android.annotation.SuppressLint
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Notifications
import androidx.compose.material.icons.rounded.NotificationsOff
import kotlinx.coroutines.delay

/**
 * One series: INFO + RELEASES, CHANGE LIST, mark as read, ⋮ Refresh.
 *
 * The scrape lives in [NovelDetailViewModel] on a SiteClient Session; this
 * screen is pure UI over VM state (Phase 4b). `by` delegates need the
 * getValue/setValue imports even though they never appear as calls.
 *
 * Paint order:
 *   1. Load series_cache/<hash>.json if present so INFO/RELEASES appear
 *      immediately — a complete fresh cache opens NO session at all.
 *   2. Missing pages fill via scroll-to-load; ⋮ Refresh re-fetches from
 *      page 1. Cloudflare escalates to the root ChallengeOverlay.
 *
 * CHANGE LIST: JS finds select#taskOption and fires a jQuery change event
 * so the site actually saves the move (a plain selectedIndex change is not enough).
 *
 * MARK AS READ: JS hits /readinglist_update.php?rid=&sid=&checked=yes
 *   rid = checkbox id without the "chklist" prefix
 *   sid = #mypostid on the series page (cached on SeriesPage.sid)
 *
 * READ CHAPTER (and chapter rows in RELEASES) open the in-app reader
 * (browser mode, Phase 3.1); ⋮ still offers Open on Novel Updates externally.
 */
@OptIn(ExperimentalMaterial3Api::class)
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun NovelDetailScreen(
    novel: Novel,
    lastRead: Pair<String, String>?,
    notifyOn: Boolean,
    availableLists: List<ReadingList>,
    onMarkRead: () -> Unit,
    onSetLastRead: (String, String, Boolean) -> Unit,
    onToggleNotify: () -> Unit,
    onCoverFound: (String) -> Unit,
    onOpenReader: (chapters: List<Release>, startIndex: Int, meta: EpubStore.BookMeta?) -> Unit = { _, _, _ -> },
    onBackClick: () -> Unit
) {
    val context = LocalContext.current
    val vm = viewModel<NovelDetailViewModel>()
    // page = INFO + RELEASES we currently show. Starts empty, then cache, then scrape.
    val page = vm.page
    val listStatus = vm.listStatus
    val loadedPage = vm.loadedPage
    val wantPage = vm.wantPage
    val maxPage = vm.maxPage
    val loadingMore = vm.loadingMore
    val pageLoadFailed = vm.pageLoadFailed
    var tab by remember { mutableIntStateOf(0) } // 0 = INFO, 1 = RELEASES
    var newestFirst by remember { mutableStateOf(true) }
    var hideRead by remember { mutableStateOf(false) }
    var descExpanded by remember { mutableStateOf(false) }
    var showOrder by remember { mutableStateOf(false) }
    // Per-series translation-group filter: excluded groups hide from RELEASES
    // and are skipped by the reader/bulk (reading order is filtered too, so
    // ‹ Prev / Next › and "Download all" only cover the chosen groups).
    var groupOff by remember(novel.seriesUrl) {
        mutableStateOf(loadGroupOff(context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE), novel.seriesUrl))
    }
    var showGroups by remember { mutableStateOf(false) }
    fun toggleGroup(name: String) {
        val next = if (name in groupOff) groupOff - name else groupOff + name
        groupOff = next
        saveGroupOff(context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE), novel.seriesUrl, next)
    }
    var showChangeList by remember { mutableStateOf(false) }
    var showPageMenu by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val changeLists = availableLists.ifEmpty { page.lists }

    // Cache-first policy lives in the VM; cross-VM effects (cover capture,
    // read-marker sync) ride the drain-once event list.
    LaunchedEffect(novel.seriesUrl, novel.latestChapter) { vm.open(novel, lastRead) }
    LaunchedEffect(vm.pendingEvents) {
        if (vm.pendingEvents.isEmpty()) return@LaunchedEffect
        vm.pendingEvents.forEach { ev ->
            when (ev) {
                is NovelDetailViewModel.Event.CoverFound -> onCoverFound(ev.url)
                is NovelDetailViewModel.Event.SetLastRead -> onSetLastRead(ev.chapter, ev.url, true)
            }
        }
        vm.pendingEvents = emptyList()
    }
    // Release the exclusive session when this screen leaves composition.
    DisposableEffect(Unit) {
        onDispose { vm.leave() }
    }

    val cover = usableCoverUrl(page.coverUrl).ifBlank { usableCoverUrl(novel.coverUrl) }
    // Bumped after AI cover generation so CoverThumb re-reads the store.
    var coverState by remember { mutableStateOf(0) }
    val lastReadNum = lastRead?.first?.let(::chapterNum) ?: -1
    val expectedNextNum = if (lastReadNum > 0) lastReadNum + 1 else -1
    val shownReleases = sortedReleases(page.releases, newestFirst).filter { release ->
        !hideRead || lastRead == null || chapterNum(release.chapter) >= lastReadNum
    }

    // The reader walks the book oldest → newest; hand it the full list in
    // reading order plus the tapped row's index. Groups the user filtered
    // out are excluded — reading order, the reader, and bulk download all
    // cover only the chosen groups.
    // NU metadata translation (Wayne, 2026-10-21): default OFF — English in,
    // English out; ML Kit round-trips were pure overhead ("9 queued" lag).
    var nuMetaXlate by remember {
        mutableStateOf(
            context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE)
                .getBoolean("nu_meta_xlate", false)
        )
    }
    // Site-ToC override state (Wayne, 2026-10-20): mirrors the reader's
    // Chapter-list submenu choice; RELEASES and reader open from it.
    var tocActive by remember(novel.seriesUrl) {
        mutableStateOf(ReaderTocStore.sourceOf(novel.seriesUrl, context) == "toc")
    }
    var tocList by remember(novel.seriesUrl) {
        mutableStateOf(ReaderTocStore.chaptersOf(novel.seriesUrl, context))
    }
    // Offline state per row (Wayne, 2026-10-20): RELEASES shows what is
    // stored; refreshed as the list size or store changes.
    var storedUrls by remember(novel.seriesUrl) { mutableStateOf<Set<String>>(emptySet()) }
    var translatedUrls by remember(novel.seriesUrl) { mutableStateOf<Set<String>>(emptySet()) }
    var storedLabels by remember(novel.seriesUrl) { mutableStateOf<List<String>>(emptyList()) }
    LaunchedEffect(novel.seriesUrl, page.releases.size, tocList?.size) {
        val docs = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            EpubStore.readAllStoredDocs(context, novel.seriesUrl)
        }
        storedUrls = docs.map { it.url }.toSet()
        translatedUrls = docs.filter { !it.translation.isNullOrEmpty() }.map { it.url }.toSet()
        storedLabels = docs.map { it.label }
        DebugLog.log("EPUB", "stored-state ${novel.seriesUrl}: ${docs.size} docs")
    }
    // Permalink-vs-extnu (Wayne, 2026-10-20: "NU does not detect
    // downloaded"): chapters saved through a site ToC store the site's
    // permalink while NU rows carry the /extnu/ link — a row also matches
    // by label key (c29 ≡ v2c29) or containment, the same matching the
    // volume router uses.
    fun storedHit(url: String, label: String): Boolean {
        if (url in storedUrls) return true
        // extnu→permalink bridge: the reader's cover hop learns the pair.
        ReaderTocStore.mappedUrl(novel.seriesUrl, url, context)?.let {
            if (it in storedUrls) return true
        }
        val norm = label.trim().lowercase()
        if (norm.length > 2 && storedLabels.any { it.lowercase().contains(norm) }) return true
        val k = chapterKey(label) ?: return false
        return storedLabels.any { sl ->
            chapterKey(sl)?.let { (wv, wc) -> (k.first == 0 || k.first == wv) && k.second == wc } == true
        }
    }
    val readingOrder = remember(page.releases, groupOff, tocActive, tocList) {
        if (tocActive && tocList != null) tocList!!
        else sortedReleases(page.releases, newestFirst = false).filter { it.group.isBlank() || it.group !in groupOff }
    }
    // Next unread = last-read c-number + 1 when that row is loaded; else the
    // row AFTER the ticked one in reading order. The number-only lookup stayed
    // permanently stuck on volume-restart numbering (v3c1 follows v2c20, so
    // the expected c21 never exists), on unnumbered gaps, and on series whose
    // active reading order is a word-titled site ToC ("Chapter 2 – …") while
    // the tick is an NU vNcM label — refreshing could never fix it (Wayne,
    // 2026-10-21: "Info tab won't refresh" on a 135-chapter cache).
    var caughtUpAfterMarker = false
    val nextUnread = if (expectedNextNum > 0) {
        page.releases.firstOrNull { chapterNum(it.chapter) == expectedNextNum }
            ?: run {
                val url = lastRead?.second.orEmpty()
                val label = lastRead?.first.orEmpty()
                // The tick's extnu link → the site permalink the reader's
                // cover hop learned (one file read, not one per row).
                val bridged = url.takeIf { it.isNotBlank() }
                    ?.let { ReaderTocStore.mappedUrl(novel.seriesUrl, it, context) }
                val key = label.takeIf { it.isNotBlank() }?.let(::chapterKey)
                fun matchesTick(r: Release): Boolean {
                    if (url.isNotBlank() && r.url == url) return true
                    if (label.isNotBlank() && r.chapter == label) return true
                    if (bridged != null && r.url == bridged) return true
                    if (key != null) {
                        chapterKey(r.chapter)?.let { (wv, wc) ->
                            if ((key.first == 0 || key.first == wv) && key.second == wc) return true
                        }
                    }
                    return false
                }
                // Search the ACTIVE reading order first (what READ CHAPTER
                // opens), then the NU cache order (the tick's native list).
                val nuOrder = sortedReleases(page.releases, newestFirst = false)
                    .filter { it.group.isBlank() || it.group !in groupOff }
                var found: Release? = null
                var atEnd = false
                listOf(readingOrder, nuOrder).forEach { order ->
                    if (found != null) return@forEach
                    val at = order.indexOfFirst(::matchesTick)
                    when {
                        at in 0 until order.lastIndex -> found = order[at + 1]
                        at == order.lastIndex -> atEnd = true
                    }
                }
                if (found == null && atEnd) caughtUpAfterMarker = true
                found
            }
    } else {
        page.releases.minByOrNull { num ->
            val n = chapterNum(num.chapter)
            if (n < 0) Int.MAX_VALUE else n
        }
    }
    // Title-page metadata rides along once the series page has been scraped
    // (blank fields simply drop rows); until then the reader keeps book meta.
    val bookMeta = remember(page.title, page.author, page.genres, page.tags, page.associatedNames) {
        EpubStore.BookMeta.from(page, novel.title)
    }
    fun openInReader(release: Release) {
        if (release.url.isBlank()) return
        val at = readingOrder.indexOfFirst { it.url == release.url && it.chapter == release.chapter }
        onOpenReader(readingOrder, at, bookMeta)
    }

    fun openUrl(url: String) {
        if (url.isBlank()) return
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    /** Turn on the session and ask it for [pageNumber] of the RELEASES table. */
    fun requestPage(pageNumber: Int) {
        vm.requestPage(pageNumber)
    }

    fun retryPage() {
        vm.retryPage()
    }

    fun applyOrder(newest: Boolean) {
        newestFirst = newest
        showOrder = false
    }

    val nearEnd by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
            val total = info.totalItemsCount
            total > 2 && last >= total - 3
        }
    }
    LaunchedEffect(nearEnd, loadingMore, pageLoadFailed, loadedPage, maxPage, tab) {
        if (tab != 1 || !nearEnd || loadingMore || pageLoadFailed) return@LaunchedEffect
        vm.requestNextPage()
    }

    // Hard-timeout safety net for hung loads (a slow page is NOT proof of a CF check).
    LaunchedEffect(loadingMore) {
        if (!loadingMore) return@LaunchedEffect
        delay(8.seconds)
        vm.noteLoadTimedOut()
    }

    // Extra pages: prefetch 1..max with a 2s gap, or scroll near the end.

    // ---- Shared NU-model template (framework B1 part 2): this screen now
    // renders through the SAME SeriesDetailScreen the JP sites use —
    // identity by construction. Everything above (VM scrape/pagination,
    // group filter state, reading-order computation) is unchanged; the
    // body below only assembles SeriesDetailState.
    val rows = remember(page.releases, groupOff, tocActive, tocList) {
        // Site-ToC override (Wayne, 2026-10-20): when the reader's Chapter
        // list submenu pinned a harvested site ToC, RELEASES repopulates
        // from it — the corresponding site pages, not NU's rows.
        if (tocActive && tocList != null) {
            tocList!!.mapIndexed { i, rel ->
                SeriesEpisodeRow(
                    ordinal = i + 1,
                    label = rel.chapter,
                    title = "",
                    date = "",
                    isRead = false,
                    downloaded = rel.url in storedUrls,
                    translated = rel.url in translatedUrls,
                    onDownload = { openInReader(rel) },
                    onOpen = { openInReader(rel) },
                    onCheck = { } // NU's tick stays NU-list driven; ToC rows read locally
                )
            }
        } else {
        // Date-sort at display time too (Wayne 2026-10-20): caches merged
        // before the mergeReleases fix sit in scrape-batch order until their
        // next refresh — this restores date order for them immediately.
        val filtered = page.releases
            .filter { it.group.isBlank() || it.group !in groupOff }
            .sortedByDescending { nuDateKey(it.date) }
        // Template contract (2026-10-20): supply rows OLDEST-FIRST — the
        // cache is date-descending (mergeReleases sorts by date posted to
        // NU) and the order card's Newest First flips it back. The old code
        // left it newest-first while the template numbered-sorted, which
        // scrambled rows and broke the arrange toggles.
        filtered.asReversed().map { release ->
            val thisNum = chapterNum(release.chapter)
            SeriesEpisodeRow(
                ordinal = if (thisNum > 0) thisNum else 0,
                label = release.chapter,
                title = release.group,
                date = release.date,
                isRead = lastReadNum > 0 && thisNum > 0 && thisNum == lastReadNum,
                downloaded = storedHit(release.url, release.chapter),
                translated = release.url in translatedUrls,
                // reading IS the download for NU chapters (opening saves)
                onDownload = { openInReader(release) },
                onOpen = { openInReader(release) },
                onCheck = { checked ->
                    if (checked) {
                        onSetLastRead(release.chapter, release.url, true)
                        // NU keeps ONE tick per series — the read position —
                        // and checking any row MOVES the marker there; the
                        // site clears the old one itself. A back-track also
                        // records a floor so the read feed's stale, higher
                        // marks cannot undo it.
                        if (thisNum > 0 && lastReadNum > 0 && thisNum < lastReadNum) {
                            recordReadFloor(
                                context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE),
                                novel.title, thisNum
                            )
                            vm.listStatus = "Moving read position back to ${release.chapter}…"
                        }
                        vm.queueReadMarker(rid = release.rid.ifBlank { null }, chapter = release.chapter)
                        onMarkRead()
                    } else {
                        // Un-checked the marker: move it down to the highest
                        // read chapter below — or clear it entirely (rid=0).
                        val below = page.releases
                            .filter {
                                it.read && chapterNum(it.chapter) in 1 until lastReadNum &&
                                    it.rid.isNotBlank()
                            }
                            .maxByOrNull { chapterNum(it.chapter) }
                        if (below != null) {
                            onSetLastRead(below.chapter, below.url, true)
                            recordReadFloor(
                                context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE),
                                novel.title, chapterNum(below.chapter)
                            )
                            vm.queueReadMarker(rid = below.rid, chapter = null)
                            vm.listStatus = "Read position moved to ${below.chapter}"
                        } else {
                            onSetLastRead(release.chapter, release.url, false)
                            recordReadFloor(
                                context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE),
                                novel.title, 0
                            )
                            vm.queueReadMarker(rid = "0", chapter = null)
                            vm.listStatus = "Read position cleared"
                        }
                    }
                }
            )
        }
        }
    }
    val allGroups = remember(page.releases) {
        page.releases.map { it.group.trim() }.filter { it.isNotEmpty() }.distinct().sorted()
    }

    SeriesDetailScreen(
        state = SeriesDetailState(
            // NU is English-native — metadata translation defaults OFF
            // (Wayne 2026-10-21: "redundant"); the ⋮ toggle overrides.
            translateMeta = nuMetaXlate,
            onToggleTranslateMeta = {
                nuMetaXlate = !nuMetaXlate
                context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE)
                    .edit().putBoolean("nu_meta_xlate", nuMetaXlate).apply()
            },
            seriesUrl = novel.seriesUrl,
            onBack = onBackClick,
            coverUrl = cover,
            coverSeriesUrl = novel.seriesUrl,
            title = page.title.ifBlank { novel.title },
            author = page.author,
            rating = page.rating,
            groupBadge = if (isRealListName(page.currentList)) page.currentList else "",
            changeGroupLabel = t("CHANGE LIST", "リスト変更"),
            onChangeGroup = { showChangeList = true },
            notifyOn = notifyOn,
            onToggleNotify = onToggleNotify,
            statusLine = listStatus,
            nextChapterLabel = when {
                nextUnread != null -> "${nextUnread.chapter}  by ${nextUnread.group}"
                caughtUpAfterMarker ->
                    // The ticked row is the last in reading order — the
                    // number gap above it is just label shape, not a
                    // missing page.
                    t("Caught up — nothing after your read position", "最新まで読了 — 続きはまだ")
                expectedNextNum > 0 ->
                    "c$expectedNextNum is not in the loaded pages yet. Wait for cache or scroll RELEASES."
                else -> "No chapter link found"
            },
            nextChapterEnabled = nextUnread?.url?.isNotBlank() == true,
            onReadNext = { nextUnread?.let(::openInReader) },
            onMarkRead = {
                nextUnread?.let {
                    onSetLastRead(it.chapter, it.url, true)
                    vm.queueReadMarker(rid = it.rid.ifBlank { null }, chapter = it.chapter)
                }
                onMarkRead()
            },
            synopsis = page.description,
            typeLine = listOfNotNull(
                page.type.takeIf { it.isNotBlank() }?.let { "Type: $it" },
                page.status.takeIf { it.isNotBlank() }?.let { "Status: $it" }
            ).joinToString(" ・ "),
            genres = page.genres,
            tags = page.tags,
            episodes = rows,
            readOrdinal = if (lastReadNum > 0) lastReadNum else 0,
            openOnSiteLabel = t("Open on Novel Updates", "ノベルアップデーツで開く"),
            onRefresh = {
                vm.listStatus = "Refreshing..."
                requestPage(1)
            },
            headerExtra = {
                // AI cover art for NU — ungated like the JP sites (Wayne,
                // 2026-11-27: the cover-less-only gate hid Regenerate and
                // any custom-art replacement once a series had ANY cover,
                // including our own earlier generations). The button's own
                // label tracks state: Generate → Regenerate for ours.
                GenerateCoverButton(
                    context = context,
                    seriesUrl = novel.seriesUrl,
                    title = page.title.ifBlank { novel.title },
                    author = page.author,
                    genre = page.genres,
                    synopsis = page.description,
                    onGenerated = { coverState += 1 }
                )
            },
            belowHeader = {
                if (showChangeList) {
                    Card(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(t("Change list", "リスト変更"), style = MaterialTheme.typography.titleMedium)
                            if (changeLists.isEmpty()) {
                                Text(
                                    "Open the hamburger menu once so lists can load, then try again.",
                                    modifier = Modifier.padding(top = 8.dp)
                                )
                            } else {
                                changeLists.forEach { list ->
                                    TextButton(
                                        onClick = {
                                            vm.queueMoveList(list.id, list.name)
                                            showChangeList = false
                                        },
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(if (list.name == page.currentList) "✓  ${list.name}" else list.name)
                                    }
                                }
                            }
                            TextButton(
                                onClick = { showChangeList = false },
                                modifier = Modifier.align(Alignment.End)
                            ) { Text("Cancel") }
                        }
                    }
                }
            },
            releasesControls = {
                if (groupOff.isNotEmpty()) {
                    TextButton(onClick = { showGroups = true }) {
                        Text("Groups: ${allGroups.size - allGroups.count { it in groupOff }}/${allGroups.size} ⛭")
                    }
                }
                TextButton(
                    onClick = { showGroups = true },
                    enabled = allGroups.isNotEmpty()
                ) {
                    if (groupOff.isEmpty()) Text("All groups ⛭") else Text("Filter ⛭")
                }
            },
            releasesFooter = {
                Column(modifier = Modifier.padding(16.dp)) {
                    // Site-ToC banner (Wayne, 2026-10-20): shows which list
                    // drives RELEASES and switches it — same store the
                    // reader's Chapter list submenu writes.
                    if (tocList != null) {
                        Text(
                            if (tocActive) "Site ToC active (${tocList!!.size}) — reader ⋮ Chapter list to re-harvest"
                            else "Stored site ToC available (${tocList!!.size}) — NU list active",
                            style = MaterialTheme.typography.bodySmall
                        )
                        TextButton(onClick = {
                            val next = !tocActive
                            ReaderTocStore.setSource(context, novel.seriesUrl, if (next) "toc" else "nu")
                            tocActive = next
                        }) {
                            Text(
                                if (tocActive) "Switch to NU list" else "Switch to site ToC"
                            )
                        }
                    }
                    // Downloads (Wayne, 2026-10-20): missing-only bulk + force
                    // re-download behind one section; rows above show stored
                    // state per chapter.
                    var showDownloads by remember(novel.seriesUrl) { mutableStateOf(false) }
                    TextButton(onClick = { showDownloads = true }) {
                        Text(t("Downloads ▸", "ダウンロード ▸"))
                    }
                    if (showDownloads) {
                        val active = readingOrder
                        val missing = active.count { it.url !in storedUrls }
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { showDownloads = false },
                            title = { Text(t("Downloads", "ダウンロード")) },
                            text = {
                                Column {
                                    Text(
                                        t("Stored: ", "保存済み：") + "${active.size - missing} / ${active.size}",
                                        style = MaterialTheme.typography.bodySmall,
                                        modifier = Modifier.padding(bottom = 8.dp)
                                    )
                                    androidx.compose.material3.TextButton(
                                        onClick = {
                                            showDownloads = false
                                            if (missing == 0) {
                                                vm.listStatus = "Nothing missing — all stored"
                                            } else {
                                                EpubBulkService.start(
                                                    context,
                                                    EpubBulkService.BulkJob(
                                                        seriesTitle = novel.title,
                                                        seriesUrl = novel.seriesUrl,
                                                        chapters = active.filter { it.url !in storedUrls }
                                                            .map { EpubBulkService.BulkChapter(it.url, it.chapter) },
                                                        meta = bookMeta
                                                    )
                                                )
                                                vm.listStatus = "Downloading $missing missing chapters"
                                            }
                                        },
                                        enabled = missing > 0
                                    ) { Text(t("Download missing only", "不足分のみ取得") + " ($missing)") }
                                    androidx.compose.material3.TextButton(onClick = {
                                        showDownloads = false
                                        EpubBulkService.start(
                                            context,
                                            EpubBulkService.BulkJob(
                                                seriesTitle = novel.title,
                                                seriesUrl = novel.seriesUrl,
                                                chapters = active.map { EpubBulkService.BulkChapter(it.url, it.chapter) },
                                                meta = bookMeta,
                                                refresh = true
                                            )
                                        )
                                        vm.listStatus = "Force re-downloading ${active.size} chapters"
                                    }) { Text(t("Force re-download all (update)", "全話強制再取得（更新）") + " (${active.size})") }
                                }
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(onClick = { showDownloads = false }) {
                                    Text(t("Close", "閉じる"))
                                }
                            }
                        )
                    }
                    // Cleanup control: a bad harvest can store wrong-series
                    // chapters under this series — wipe and re-download.
                    val storedN = EpubStore.storedCount(context, novel.seriesUrl)
                    if (storedN > 0) {
                        var confirmWipe by remember(novel.seriesUrl) { mutableStateOf(false) }
                        TextButton(onClick = { confirmWipe = true }) {
                            Text("Delete stored ($storedN)")
                        }
                        if (confirmWipe) {
                            androidx.compose.material3.AlertDialog(
                                onDismissRequest = { confirmWipe = false },
                                title = { Text("Delete stored chapters?") },
                                text = { Text("Removes all $storedN stored chapters and their translations for this series. Bookmarks stay.") },
                                confirmButton = {
                                    androidx.compose.material3.TextButton(onClick = {
                                        confirmWipe = false
                                        scope.launch {
                                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                                                EpubStore.deleteSeries(context, novel.seriesUrl)
                                            }
                                        }
                                        vm.listStatus = "Stored chapters deleted"
                                    }) { Text("Delete") }
                                },
                                dismissButton = {
                                    androidx.compose.material3.TextButton(onClick = { confirmWipe = false }) { Text("Cancel") }
                                }
                            )
                        }
                    }
                    val moreLeft = loadedPage < maxPage
                    when {
                        pageLoadFailed -> {
                            Text(
                                text = "Could not load page $wantPage. The site may be rate-limiting.",
                                style = MaterialTheme.typography.bodySmall
                            )
                            TextButton(onClick = { retryPage() }) { Text("RETRY") }
                        }
                        loadingMore -> {
                            Text(
                                text = "Caching page ${wantPage.coerceAtLeast(1)} of ${maxPage.coerceAtLeast(wantPage)}…",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        moreLeft -> {
                            Text(
                                text = "Scroll for older chapters",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                        page.releases.isNotEmpty() -> {
                            Text(
                                text = "${page.releases.size} chapters cached",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            },
            releasesOnNearEnd = {
                if (!loadingMore && !pageLoadFailed) vm.requestNextPage()
            }
        )
    )

    // Group filter dialog (NU-only capability; opens from releasesControls).
    if (showGroups) {
        AlertDialog(
            onDismissRequest = { showGroups = false },
            title = { Text("Translation groups") },
            text = {
                Column {
                    Text(
                        "Hidden groups disappear from RELEASES and are skipped by the reader and bulk download.",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    val grouped = page.releases.map { it.group.trim() }
                        .filter { it.isNotEmpty() }
                        .groupBy { it }
                        .entries
                        .sortedBy { it.key.lowercase() }
                    grouped.forEach { (name, chapters) ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().clickable { toggleGroup(name) }
                        ) {
                            Switch(checked = name !in groupOff, onCheckedChange = { toggleGroup(name) })
                            Text("$name (${chapters.size})", modifier = Modifier.padding(start = 8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    groupOff = emptySet()
                    saveGroupOff(
                        context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE),
                        novel.seriesUrl, emptySet()
                    )
                    showGroups = false
                }) { Text("Show all") }
            },
            dismissButton = {
                TextButton(onClick = { showGroups = false }) { Text("Done") }
            }
        )
    }
}
