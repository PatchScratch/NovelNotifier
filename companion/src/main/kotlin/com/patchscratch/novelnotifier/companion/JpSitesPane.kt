package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.patchscratch.novelnotifier.CoverFiles
import com.patchscratch.novelnotifier.CoverImage
import com.patchscratch.novelnotifier.AlpEpisode
import com.patchscratch.novelnotifier.AlpShelf
import com.patchscratch.novelnotifier.AlpTocStore
import com.patchscratch.novelnotifier.AlpWork
import com.patchscratch.novelnotifier.AlpWorkDetail
import com.patchscratch.novelnotifier.AppBackHandler
import com.patchscratch.novelnotifier.ChapterExtract
import com.patchscratch.novelnotifier.KakuyomuEpisode
import com.patchscratch.novelnotifier.KakuyomuWork
import com.patchscratch.novelnotifier.KakuyomuWorkDetail
import com.patchscratch.novelnotifier.KeyValueStore
import com.patchscratch.novelnotifier.LocalFiles
import com.patchscratch.novelnotifier.LocalPrefs
import com.patchscratch.novelnotifier.Release
import com.patchscratch.novelnotifier.SYOSETU_BOOKMARK_LIST_URL
import com.patchscratch.novelnotifier.SeriesDetailScreen
import com.patchscratch.novelnotifier.SeriesDetailState
import com.patchscratch.novelnotifier.SeriesEpisodeRow
import com.patchscratch.novelnotifier.SiteCookies
import com.patchscratch.novelnotifier.SiteReaderTarget
import com.patchscratch.novelnotifier.SiteSwitcherChips
import com.patchscratch.novelnotifier.SyosetuBookmark
import com.patchscratch.novelnotifier.SyosetuCategory
import com.patchscratch.novelnotifier.SyosetuEpisode
import com.patchscratch.novelnotifier.SyosetuLoginPage
import com.patchscratch.novelnotifier.SyosetuNovel
import com.patchscratch.novelnotifier.SyosetuToc
import com.patchscratch.novelnotifier.WebPane
import com.patchscratch.novelnotifier.WebSession
import com.patchscratch.novelnotifier.alpEpisodeLabel
import com.patchscratch.novelnotifier.alpFetch
import com.patchscratch.novelnotifier.alpRowLabel
import com.patchscratch.novelnotifier.alpRowSubtitle
import com.patchscratch.novelnotifier.applyAlpDispOrder
import com.patchscratch.novelnotifier.fetchAlpChapterHeadless
import com.patchscratch.novelnotifier.fetchAlpRanking
import com.patchscratch.novelnotifier.fetchAlpSearch
import com.patchscratch.novelnotifier.fetchAlpShelf
import com.patchscratch.novelnotifier.fetchKakuyomuFollows
import com.patchscratch.novelnotifier.fetchKakuyomuRankings
import com.patchscratch.novelnotifier.fetchKakuyomuSearch
import com.patchscratch.novelnotifier.fetchKakuyomuVisitor
import com.patchscratch.novelnotifier.fetchKakuyomuWork
import com.patchscratch.novelnotifier.fetchSyosetuHtml
import com.patchscratch.novelnotifier.fetchSyosetuSessionPage
import com.patchscratch.novelnotifier.kakuyomuFollow
import com.patchscratch.novelnotifier.kakuyomuRecordReadingHistory
import com.patchscratch.novelnotifier.kakuyomuUnfollow
import com.patchscratch.novelnotifier.loadKakuyomuBookmarks
import com.patchscratch.novelnotifier.loadKakuyomuDetail
import com.patchscratch.novelnotifier.loadSyosetuBookmarks
import com.patchscratch.novelnotifier.loadSyosetuCategories
import com.patchscratch.novelnotifier.loadSyosetuSeries
import com.patchscratch.novelnotifier.mergeKakuyomuBookmarks
import com.patchscratch.novelnotifier.parseAlpWorkPage
import com.patchscratch.novelnotifier.parseSyosetuBookmarks
import com.patchscratch.novelnotifier.parseSyosetuCategories
import com.patchscratch.novelnotifier.parseSyosetuToc
import com.patchscratch.novelnotifier.rememberVisiblePage
import com.patchscratch.novelnotifier.saveKakuyomuBookmarks
import com.patchscratch.novelnotifier.saveKakuyomuDetail
import com.patchscratch.novelnotifier.saveSyosetuBookmarks
import com.patchscratch.novelnotifier.saveSyosetuCategories
import com.patchscratch.novelnotifier.saveSyosetuSeries
import com.patchscratch.novelnotifier.syosetuApiQuery
import com.patchscratch.novelnotifier.syosetuLoginPage
import com.patchscratch.novelnotifier.syosetuUpdateShiori
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

private const val LOCAL_THIS_COMPUTER_ID = "this-computer"
private const val ALP_SITE_BASE = "https://www.alphapolis.co.jp"
private const val ALP_SITE_LOGIN = "https://www.alphapolis.co.jp/login"
private const val PREF_JP_VIEW_MODE = "jp_view_mode"

/** Display mode for JP site series lists on Desktop (matches Android's Grid / Detailed / List). */
private enum class JpViewMode(val key: String, val label: String) {
    GRID("grid", "Grid"),
    DETAILED("detailed", "Detailed"),
    LIST("list", "List");

    companion object {
        fun fromKey(key: String?): JpViewMode = entries.firstOrNull { it.key == key } ?: GRID
    }
}

/** One row/tile in a JP site Library or Discover view. */
private data class JpSeriesCard(
    val id: String,
    val title: String,
    val subtitle: String,
    val seriesUrl: String,
    val coverUrl: String = ""
)

/** Renders JP site series in [mode]: Grid (with covers), Detailed (row with cover), or List (compact). */
@Composable
private fun JpSeriesCollection(
    items: List<JpSeriesCard>,
    mode: JpViewMode,
    onClick: (JpSeriesCard) -> Unit
) {
    val files = LocalFiles.current
    when (mode) {
        JpViewMode.GRID -> LazyVerticalGrid(
            columns = GridCells.Adaptive(minSize = 156.dp),
            contentPadding = PaddingValues(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.fillMaxSize()
        ) {
            items(items, key = { it.id }) { item ->
                val coverModel: Any? = CoverFiles.localFile(files, item.seriesUrl)?.takeIf { it.isFile }
                    ?: item.coverUrl.ifBlank { null }
                Card(
                    modifier = Modifier.fillMaxWidth().clickable { onClick(item) }
                ) {
                    Column {
                        CoverImage(
                            model = coverModel,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxWidth().aspectRatio(0.7f)
                        )
                        Column(Modifier.padding(8.dp)) {
                            Text(
                                item.title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (item.subtitle.isNotBlank()) {
                                Spacer(Modifier.height(2.dp))
                                Text(
                                    item.subtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }
        }

        JpViewMode.DETAILED -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp)
        ) {
            items(items, key = { it.id }) { item ->
                val coverModel: Any? = CoverFiles.localFile(files, item.seriesUrl)?.takeIf { it.isFile }
                    ?: item.coverUrl.ifBlank { null }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth()
                        .clickable { onClick(item) }
                        .padding(vertical = 8.dp, horizontal = 8.dp)
                ) {
                    CoverImage(
                        model = coverModel,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(width = 56.dp, height = 80.dp).clip(RoundedCornerShape(6.dp))
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (item.subtitle.isNotBlank()) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                item.subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                HorizontalDivider()
            }
        }

        JpViewMode.LIST -> LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(12.dp)
        ) {
            items(items, key = { it.id }) { item ->
                Column(
                    Modifier.fillMaxWidth()
                        .clickable { onClick(item) }
                        .padding(vertical = 10.dp, horizontal = 8.dp)
                ) {
                    Text(item.title, style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (item.subtitle.isNotBlank()) {
                        Text(
                            item.subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                HorizontalDivider()
            }
        }
    }
}

/**
 * Shared scaffold for the three Japanese site workspaces on Desktop, matching
 * Novel Updates and This computer's library: a `☰` hamburger navigation drawer
 * containing [SiteSwitcherChips], Library/Discover navigation, and phone cover
 * sync, paired with a clean top bar (hamburger, title, Grid/Detailed/List view
 * buttons, and Sync).
 */
@Composable
private fun JpSiteScaffold(
    state: AppState,
    activeSite: String,
    siteTitle: String,
    tab: Int,
    onTab: (Int) -> Unit,
    viewMode: JpViewMode,
    onViewMode: (JpViewMode) -> Unit,
    loggedIn: Boolean,
    syncing: Boolean,
    onSync: () -> Unit,
    onLogin: () -> Unit,
    onLogout: () -> Unit,
    onSwitchSite: (String) -> Unit,
    content: @Composable () -> Unit
) {
    val drawerState = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }

    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            androidx.compose.material3.ModalDrawerSheet {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("NovelNotifier", style = MaterialTheme.typography.titleMedium)
                    SiteSwitcherChips(
                        activeSite = activeSite,
                        onSwitchSite = { id ->
                            drawerScope.launch { drawerState.close() }
                            onSwitchSite(id)
                        },
                        localLibraries = listOf(LOCAL_THIS_COMPUTER_ID to "This computer"),
                        onNewLibrary = null
                    )
                    HorizontalDivider()
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            onTab(0)
                        },
                        enabled = tab != 0,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Library") }
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            onTab(1)
                        },
                        enabled = tab != 1,
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Discover") }
                    if (state.api != null) {
                        HorizontalDivider()
                        OutlinedButton(
                            onClick = {
                                drawerScope.launch { drawerState.close() }
                                syncNuNow(state, onConnect = false)
                            },
                            enabled = state.nuSyncState !is NuSyncUi.Running,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(if (state.nuSyncState is NuSyncUi.Running) "Syncing covers…" else "Sync covers from phone")
                        }
                    }
                    HorizontalDivider()
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            showSettings = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Settings") }
                    if (loggedIn) {
                        OutlinedButton(
                            onClick = {
                                drawerScope.launch { drawerState.close() }
                                onLogout()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Sign out") }
                    } else {
                        OutlinedButton(
                            onClick = {
                                drawerScope.launch { drawerState.close() }
                                onLogin()
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text("Sign in") }
                    }
                }
            }
        }
    ) {
        Column(Modifier.fillMaxSize()) {
            Surface(tonalElevation = 3.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                ) {
                    androidx.compose.material3.IconButton(
                        onClick = { drawerScope.launch { drawerState.open() } }
                    ) {
                        Text("☰", style = MaterialTheme.typography.titleLarge)
                    }
                    Text(siteTitle, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                    Spacer(Modifier.width(4.dp))
                    OutlinedButton(onClick = { onTab(0) }, enabled = tab != 0) { Text("Library") }
                    OutlinedButton(onClick = { onTab(1) }, enabled = tab != 1) { Text("Discover") }
                    Spacer(Modifier.width(4.dp))
                    JpViewMode.entries.forEach { m ->
                        OutlinedButton(onClick = { onViewMode(m) }, enabled = viewMode != m) { Text(m.label) }
                    }
                    Spacer(Modifier.weight(1f))
                    if (state.api != null) {
                        OutlinedButton(
                            onClick = { syncNuNow(state, onConnect = false) },
                            enabled = state.nuSyncState !is NuSyncUi.Running
                        ) {
                            Text(if (state.nuSyncState is NuSyncUi.Running) "Syncing covers…" else "Sync covers")
                        }
                    }
                    if (loggedIn) {
                        OutlinedButton(onClick = onSync, enabled = !syncing) {
                            Text(if (syncing) "Syncing…" else "Sync")
                        }
                    } else {
                        OutlinedButton(onClick = onLogin) { Text("Sign in") }
                    }
                }
            }
            content()
        }
    }
    if (showSettings) DesktopSettingsDialog(state) { showSettings = false }
}

/**
 * Visible [WebPane] login screen for a Japanese site. Leaves the browser open
 * while the user completes login (and any 2FA step), then invokes [verify]
 * when the page settles or the user clicks "I've signed in".
 */
@Composable
private fun JpLoginPane(
    title: String,
    loginUrl: String,
    shouldAutoCheck: (String) -> Boolean,
    verify: suspend () -> Boolean,
    onLoggedIn: () -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val page = rememberVisiblePage("jp-login:$loginUrl")
    var checking by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("Sign in below; the app detects your session automatically.") }

    fun checkNow() {
        if (checking) return
        checking = true
        status = "Checking session…"
        scope.launch {
            val ok = runCatching { withContext(Dispatchers.IO) { verify() } }.getOrDefault(false)
            checking = false
            if (ok) {
                onLoggedIn()
            } else {
                status = "Not signed in yet — finish signing in below, then click \"I've signed in\"."
            }
        }
    }

    DisposableEffect(page) {
        page.listener = object : WebSession.Listener {
            override fun onPageFinished(url: String) {
                if (url.isNotBlank() && shouldAutoCheck(url)) checkNow()
            }
        }
        page.load(loginUrl)
        onDispose { page.listener = null }
    }

    AppBackHandler { onBack() }

    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                OutlinedButton(onClick = onBack) { Text("← Back") }
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                OutlinedButton(onClick = { checkNow() }, enabled = !checking) {
                    Text(if (checking) "Checking…" else "I've signed in")
                }
            }
        }
        Text(
            status,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
        )
        Box(Modifier.weight(1f).fillMaxWidth()) {
            WebPane(page, Modifier.fillMaxSize())
        }
    }
}

// ---------------------------------------------------------------------------
// 1. Syosetu (小説家になろう)
// ---------------------------------------------------------------------------

/** Desktop workspace for Syosetu (bookmarks, discover, series detail, reader, login). */
@Composable
fun SyosetuDesktopPane(state: AppState, onSwitchSite: (String) -> Unit) {
    val files = LocalFiles.current
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }

    var tab by remember { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(JpViewMode.fromKey(prefs.getString(PREF_JP_VIEW_MODE, null))) }
    var loggedIn by remember { mutableStateOf(prefs.getBoolean("syosetu_logged_in", false)) }
    var syncing by remember { mutableStateOf(false) }
    var bookmarks by remember { mutableStateOf(loadSyosetuBookmarks(files)) }
    var categories by remember { mutableStateOf(loadSyosetuCategories(files)) }
    var selectedCat by remember { mutableStateOf<String?>(null) }
    var filterQuery by remember { mutableStateOf("") }

    var discoverQuery by remember { mutableStateOf("") }
    var discoverResults by remember { mutableStateOf<List<SyosetuNovel>>(emptyList()) }
    var discoverBusy by remember { mutableStateOf(false) }

    var showLogin by remember { mutableStateOf(false) }
    var detailNcode by remember { mutableStateOf<String?>(null) }
    var detailTitle by remember { mutableStateOf("") }
    var readerTarget by remember { mutableStateOf<SiteReaderTarget?>(null) }

    fun notice(msg: String) {
        notices.currentSnackbarData?.dismiss()
        scope.launch { notices.showSnackbar(msg) }
    }

    fun syncBookmarks() {
        if (syncing) return
        syncing = true
        scope.launch {
            try {
                val landing = fetchSyosetuSessionPage(SYOSETU_BOOKMARK_LIST_URL)
                if (landing.loginRequired || landing.html.isBlank()) {
                    loggedIn = false
                    prefs.edit { putBoolean("syosetu_logged_in", false) }
                    notice("Syosetu session expired — please sign in again.")
                } else {
                    val cats = parseSyosetuCategories(landing.html)
                    val all = mutableListOf<SyosetuBookmark>()
                    val activeCats = cats.filter { it.count > 0 }
                    if (activeCats.isEmpty()) {
                        all.addAll(parseSyosetuBookmarks(landing.html))
                    } else {
                        for (c in activeCats) {
                            val page = fetchSyosetuSessionPage("$SYOSETU_BOOKMARK_LIST_URL?nowcategory=${c.id}&order=updated_at")
                            if (!page.loginRequired && page.html.isNotBlank()) {
                                all.addAll(parseSyosetuBookmarks(page.html, categoryOverride = c.name))
                            }
                        }
                    }
                    val oldByNcode = bookmarks.associateBy { it.ncode.uppercase() }
                    val merged = all.distinctBy { it.ncode.uppercase() }.map { b ->
                        val prev = oldByNcode[b.ncode.uppercase()]
                        if (prev != null && b.shioriPos == 0) b.copy(
                            shioriPos = prev.shioriPos,
                            episodeCount = maxOf(b.episodeCount, prev.episodeCount)
                        ) else b
                    }
                    categories = cats
                    bookmarks = merged
                    withContext(Dispatchers.IO) {
                        saveSyosetuCategories(files, cats)
                        saveSyosetuBookmarks(files, merged)
                    }
                    if (state.api != null) syncNuNow(state, onConnect = false)
                    notice("Synced ${merged.size} Syosetu bookmarks.")
                }
            } catch (e: Exception) {
                notice("Syosetu sync failed: ${e.message}")
            } finally {
                syncing = false
            }
        }
    }

    fun runDiscover(term: String) {
        discoverBusy = true
        scope.launch {
            val params = buildMap {
                put("lim", "40")
                put("order", "dailypoint")
                if (term.isNotBlank()) put("word", term.trim())
            }
            discoverResults = runCatching { syosetuApiQuery(params) }.getOrDefault(emptyList())
            discoverBusy = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && discoverResults.isEmpty() && !discoverBusy) runDiscover("")
    }

    Box(Modifier.fillMaxSize()) {
        when {
            readerTarget != null -> {
                val target = readerTarget!!
                val bm = bookmarks.firstOrNull { it.ncode.equals(detailNcode, ignoreCase = true) }
                SiteReaderPane(
                    target = target,
                    onMarkRead = { rel ->
                        val epNo = Regex("""/(\d+)/?$""").find(rel.url)?.groupValues?.get(1)?.toIntOrNull()
                        if (bm != null && bm.userfavId.isNotBlank() && epNo != null) {
                            scope.launch {
                                val ok = syosetuUpdateShiori(bm.userfavId, epNo)
                                if (ok) {
                                    bookmarks = bookmarks.map { if (it.ncode == bm.ncode) it.copy(shioriPos = epNo) else it }
                                    withContext(Dispatchers.IO) { saveSyosetuBookmarks(files, bookmarks) }
                                    notice("Updated しおり to ep $epNo")
                                } else {
                                    notice("Could not update しおり on Syosetu.")
                                }
                            }
                        } else {
                            notice("Bookmark this series to save しおり on Syosetu.")
                        }
                    },
                    onBack = { readerTarget = null },
                    enableTranslation = true
                )
            }

            showLogin -> JpLoginPane(
                title = "Sign in to Syosetu (小説家になろう)",
                loginUrl = "https://syosetu.com/login/input/",
                shouldAutoCheck = { url -> syosetuLoginPage(url) == SyosetuLoginPage.OTHER && url.contains("syosetu.com") },
                verify = {
                    val p = fetchSyosetuSessionPage(SYOSETU_BOOKMARK_LIST_URL)
                    !p.loginRequired && p.html.isNotBlank()
                },
                onLoggedIn = {
                    loggedIn = true
                    prefs.edit { putBoolean("syosetu_logged_in", true) }
                    showLogin = false
                    syncBookmarks()
                },
                onBack = { showLogin = false }
            )

            detailNcode != null -> SyosetuDesktopDetail(
                state = state,
                ncode = detailNcode!!,
                fallbackTitle = detailTitle,
                bookmark = bookmarks.firstOrNull { it.ncode.equals(detailNcode, ignoreCase = true) },
                onShioriUpdated = { epNo ->
                    bookmarks = bookmarks.map {
                        if (it.ncode.equals(detailNcode, ignoreCase = true)) it.copy(shioriPos = epNo) else it
                    }
                    scope.launch(Dispatchers.IO) { saveSyosetuBookmarks(files, bookmarks) }
                },
                onOpenReader = { readerTarget = it },
                onBack = { detailNcode = null }
            )

            else -> JpSiteScaffold(
                state = state,
                activeSite = "syosetu",
                siteTitle = "Syosetu",
                tab = tab,
                onTab = { tab = it },
                viewMode = viewMode,
                onViewMode = { m -> viewMode = m; prefs.edit { putString(PREF_JP_VIEW_MODE, m.key) } },
                loggedIn = loggedIn,
                syncing = syncing,
                onSync = { syncBookmarks() },
                onLogin = { showLogin = true },
                onLogout = {
                    SiteCookies.clear("https://syosetu.com/")
                    loggedIn = false
                    prefs.edit { putBoolean("syosetu_logged_in", false) }
                    notice("Signed out of Syosetu.")
                },
                onSwitchSite = onSwitchSite
            ) {
                if (tab == 0) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        OutlinedTextField(
                            value = filterQuery,
                            onValueChange = { filterQuery = it },
                            placeholder = { Text("Filter Syosetu bookmarks…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    if (categories.isNotEmpty()) {
                        LazyRow(
                            contentPadding = PaddingValues(horizontal = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            item {
                                FilterChip(
                                    selected = selectedCat == null,
                                    onClick = { selectedCat = null },
                                    label = { Text("All (${bookmarks.size})") }
                                )
                            }
                            items(categories.filter { it.count > 0 }) { cat ->
                                FilterChip(
                                    selected = selectedCat == cat.name,
                                    onClick = { selectedCat = if (selectedCat == cat.name) null else cat.name },
                                    label = { Text("${cat.name} (${cat.count})") }
                                )
                            }
                        }
                    }
                    val shown = remember(bookmarks, selectedCat, filterQuery) {
                        val q = filterQuery.trim().lowercase()
                        bookmarks.filter { b ->
                            (selectedCat == null || b.category == selectedCat) &&
                                (q.isBlank() || b.title.lowercase().contains(q) || b.ncode.lowercase().contains(q))
                        }
                    }
                    if (shown.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (loggedIn) "No bookmarks yet. Click Sync to fetch your Syosetu list."
                                else "Sign in to sync your Syosetu bookmarks, or switch to Discover.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val cards = remember(shown) {
                            shown.map { b ->
                                val meta = buildList {
                                    if (b.category.isNotBlank()) add(b.category)
                                    if (b.shioriPos > 0) add("しおり ep ${b.shioriPos}")
                                    if (b.updated.isNotBlank()) add(b.updated)
                                }.joinToString(" · ")
                                JpSeriesCard(
                                    id = b.ncode,
                                    title = b.title,
                                    subtitle = meta,
                                    seriesUrl = "https://ncode.syosetu.com/${b.ncode.lowercase()}/"
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card ->
                            detailTitle = card.title
                            detailNcode = card.id
                        }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    ) {
                        OutlinedTextField(
                            value = discoverQuery,
                            onValueChange = { discoverQuery = it },
                            placeholder = { Text("Search Syosetu (leave blank for top rankings)…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { runDiscover(discoverQuery) }, enabled = !discoverBusy) {
                            Text(if (discoverBusy) "Searching…" else "Search")
                        }
                    }
                    if (discoverBusy) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        val cards = remember(discoverResults) {
                            discoverResults.map { n ->
                                JpSeriesCard(
                                    id = n.ncode,
                                    title = n.title,
                                    subtitle = "${n.writer} · ${n.episodeCount} eps · ${n.points} pt",
                                    seriesUrl = n.url
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card ->
                            detailTitle = card.title
                            detailNcode = card.id
                        }
                    }
                }
            }
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}

/** Syosetu series detail hosted through the shared [SeriesDetailScreen]. */
@Composable
private fun SyosetuDesktopDetail(
    state: AppState,
    ncode: String,
    fallbackTitle: String,
    bookmark: SyosetuBookmark?,
    onShioriUpdated: (Int) -> Unit,
    onOpenReader: (SiteReaderTarget) -> Unit,
    onBack: () -> Unit
) {
    val files = LocalFiles.current
    val scope = rememberCoroutineScope()
    var novel by remember(ncode) { mutableStateOf<SyosetuNovel?>(null) }
    var toc by remember(ncode) { mutableStateOf<SyosetuToc?>(null) }
    var loading by remember(ncode) { mutableStateOf(true) }
    var status by remember(ncode) { mutableStateOf("") }
    var translateMeta by remember(ncode) { mutableStateOf(true) }
    var coverRev by remember(ncode) { mutableIntStateOf(0) }
    var showLocks by remember(ncode) { mutableStateOf(false) }

    fun load(force: Boolean) {
        loading = true
        scope.launch {
            val cached = if (!force) withContext(Dispatchers.IO) { loadSyosetuSeries(files, ncode, bookmark?.updated.orEmpty()) } else null
            if (cached != null) {
                novel = cached.novel
                toc = cached.toc
                loading = false
                return@launch
            }
            val apiNovel = runCatching { syosetuApiQuery(mapOf("ncode" to ncode, "lim" to "1")).firstOrNull() }.getOrNull()
            val baseUrl = "https://ncode.syosetu.com/${ncode.lowercase()}/"
            val eps = mutableListOf<SyosetuEpisode>()
            var page = 1
            var lastToc: SyosetuToc? = null
            while (page <= 15) {
                val html = runCatching { fetchSyosetuHtml(if (page == 1) baseUrl else "${baseUrl}?p=$page") }.getOrDefault("")
                if (html.isBlank()) break
                val parsed = parseSyosetuToc(html)
                lastToc = parsed
                eps.addAll(parsed.episodes)
                if (!parsed.hasMorePages) break
                page++
            }
            val resolvedNovel = apiNovel ?: SyosetuNovel(
                ncode = ncode.uppercase(),
                title = lastToc?.title?.ifBlank { fallbackTitle } ?: fallbackTitle,
                writer = lastToc?.author.orEmpty(),
                story = "",
                genreCode = 0,
                keywords = "",
                isCompleted = false,
                isShortStory = eps.isEmpty(),
                episodeCount = eps.size,
                lastUpdate = bookmark?.updated.orEmpty(),
                points = 0
            )
            val resolvedToc = SyosetuToc(resolvedNovel.title, resolvedNovel.writer, eps.distinctBy { it.number }, false)
            novel = resolvedNovel
            toc = resolvedToc
            withContext(Dispatchers.IO) { saveSyosetuSeries(files, resolvedNovel, resolvedToc) }
            loading = false
        }
    }

    LaunchedEffect(ncode) { load(force = false) }
    AppBackHandler { onBack() }

    val seriesUrl = "https://ncode.syosetu.com/${ncode.lowercase()}/"
    val episodes = toc?.episodes.orEmpty()
    val readPos = bookmark?.shioriPos ?: 0
    val releases = remember(episodes, seriesUrl) {
        episodes.map { ep -> Release(chapter = "Ep ${ep.number} ${ep.title}".trim(), date = "", group = "", url = "${seriesUrl}${ep.number}/") }
    }
    val nextIdx = episodes.indexOfFirst { it.number > readPos }.takeIf { it >= 0 } ?: 0

    androidx.compose.runtime.key(coverRev) {
    SeriesDetailScreen(
        SeriesDetailState(
            seriesUrl = seriesUrl,
            onBack = onBack,
            crumbLabel = "Syosetu",
            coverUrl = "",
            title = novel?.title?.ifBlank { fallbackTitle } ?: fallbackTitle,
            author = novel?.writer.orEmpty(),
            groupBadge = bookmark?.category.orEmpty(),
            changeGroupLabel = "BOOKMARK",
            onChangeGroup = { status = "Manage Syosetu bookmarks in the mobile app or on syosetu.com." },
            statusLine = status,
            nextChapterLabel = episodes.getOrNull(nextIdx)?.let { "Ep ${it.number} ${it.title}".trim() }.orEmpty(),
            nextChapterEnabled = episodes.isNotEmpty(),
            onReadNext = {
                if (episodes.isNotEmpty()) {
                    onOpenReader(SiteReaderTarget(novel?.title ?: fallbackTitle, seriesUrl, releases, nextIdx))
                }
            },
            synopsis = novel?.story.orEmpty(),
            typeLine = if (novel?.isCompleted == true) "Status: Completed" else "Status: Ongoing",
            tags = novel?.keywords.orEmpty(),
            episodes = episodes.mapIndexed { idx, ep ->
                SeriesEpisodeRow(
                    ordinal = ep.number,
                    label = "第${ep.number}話",
                    title = ep.title,
                    date = "",
                    isRead = readPos > 0 && ep.number <= readPos,
                    onOpen = {
                        onOpenReader(SiteReaderTarget(novel?.title ?: fallbackTitle, seriesUrl, releases, idx))
                    },
                    onCheck = if (bookmark != null && bookmark.userfavId.isNotBlank()) {
                        { _ ->
                            scope.launch {
                                if (syosetuUpdateShiori(bookmark.userfavId, ep.number)) {
                                    onShioriUpdated(ep.number)
                                    status = "Updated しおり to ep ${ep.number}"
                                }
                            }
                        }
                    } else null
                )
            },
            readOrdinal = readPos,
            translateMeta = translateMeta,
            onToggleTranslateMeta = { translateMeta = !translateMeta },
            openOnSiteLabel = "Open on Syosetu",
            onRefresh = { load(force = true) },
            loading = loading,
            infoExtra = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopGenerateCoverButton(
                        seriesUrl = seriesUrl,
                        title = novel?.title?.ifBlank { fallbackTitle } ?: fallbackTitle,
                        author = novel?.writer.orEmpty(),
                        genre = "",
                        synopsis = novel?.story.orEmpty(),
                        onGenerated = { coverRev++ }
                    )
                    OutlinedButton(onClick = { showLocks = true }) { Text("Translation files…") }
                }
            }
        )
    )
    }
    if (showLocks) {
        JpLockFilesDialog(state, seriesUrl, novel?.title?.ifBlank { fallbackTitle } ?: fallbackTitle) { showLocks = false }
    }
}

// ---------------------------------------------------------------------------
// 2. Kakuyomu (カクヨム)
// ---------------------------------------------------------------------------

/** Desktop workspace for Kakuyomu (follows, discover, series detail, reader, login). */
@Composable
fun KakuyomuDesktopPane(state: AppState, onSwitchSite: (String) -> Unit) {
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }

    var tab by remember { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(JpViewMode.fromKey(prefs.getString(PREF_JP_VIEW_MODE, null))) }
    var loggedIn by remember { mutableStateOf(prefs.getBoolean("kakuyomu_logged_in", false)) }
    var syncing by remember { mutableStateOf(false) }
    var bookmarks by remember { mutableStateOf(loadKakuyomuBookmarks(prefs)) }
    var filterQuery by remember { mutableStateOf("") }

    var discoverQuery by remember { mutableStateOf("") }
    var discoverResults by remember { mutableStateOf<List<KakuyomuWork>>(emptyList()) }
    var discoverBusy by remember { mutableStateOf(false) }

    var showLogin by remember { mutableStateOf(false) }
    var detailWork by remember { mutableStateOf<KakuyomuWork?>(null) }
    var readerTarget by remember { mutableStateOf<SiteReaderTarget?>(null) }

    fun notice(msg: String) {
        notices.currentSnackbarData?.dismiss()
        scope.launch { notices.showSnackbar(msg) }
    }

    fun syncFollows() {
        if (syncing) return
        syncing = true
        scope.launch {
            try {
                val visitor = fetchKakuyomuVisitor()
                if (visitor == null) {
                    loggedIn = false
                    prefs.edit { putBoolean("kakuyomu_logged_in", false) }
                    notice("Kakuyomu session expired — please sign in again.")
                } else {
                    val siteFollows = fetchKakuyomuFollows(visitor.screenName)
                    val merged = mergeKakuyomuBookmarks(bookmarks, siteFollows)
                    bookmarks = merged
                    saveKakuyomuBookmarks(prefs, merged)
                    if (state.api != null) syncNuNow(state, onConnect = false)
                    notice("Synced ${merged.size} Kakuyomu follows (${visitor.name}).")
                }
            } catch (e: Exception) {
                notice("Kakuyomu sync failed: ${e.message}")
            } finally {
                syncing = false
            }
        }
    }

    fun runDiscover(term: String) {
        discoverBusy = true
        scope.launch {
            discoverResults = runCatching {
                if (term.isBlank()) fetchKakuyomuRankings()
                else fetchKakuyomuSearch(term.trim()).works
            }.getOrDefault(emptyList())
            discoverBusy = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && discoverResults.isEmpty() && !discoverBusy) runDiscover("")
    }

    Box(Modifier.fillMaxSize()) {
        when {
            readerTarget != null -> {
                val target = readerTarget!!
                val work = detailWork
                SiteReaderPane(
                    target = target,
                    onMarkRead = { rel ->
                        val epId = Regex("""/episodes/(\d+)""").find(rel.url)?.groupValues?.get(1)
                        val ordinal = target.chapters.indexOfFirst { it.url == rel.url }.takeIf { it >= 0 }?.plus(1) ?: 1
                        if (epId != null && work != null) {
                            scope.launch {
                                if (loggedIn) kakuyomuRecordReadingHistory(epId, "p$ordinal")
                                bookmarks = bookmarks.map { if (it.id == work.id) it.copy(readPos = ordinal) else it }
                                saveKakuyomuBookmarks(prefs, bookmarks)
                                notice("Marked episode $ordinal read.")
                            }
                        }
                    },
                    onBack = { readerTarget = null },
                    enableTranslation = true
                )
            }

            showLogin -> JpLoginPane(
                title = "Sign in to Kakuyomu (カクヨム)",
                loginUrl = "https://kakuyomu.jp/login",
                shouldAutoCheck = { url ->
                    url.contains("kakuyomu.jp") && !url.contains("/login") && !url.contains("/oidc/") && !url.contains("accounts.")
                },
                verify = { fetchKakuyomuVisitor() != null },
                onLoggedIn = {
                    loggedIn = true
                    prefs.edit { putBoolean("kakuyomu_logged_in", true) }
                    showLogin = false
                    syncFollows()
                },
                onBack = { showLogin = false }
            )

            detailWork != null -> KakuyomuDesktopDetail(
                state = state,
                work = bookmarks.firstOrNull { it.id == detailWork!!.id } ?: detailWork!!,
                isFollowed = bookmarks.any { it.id == detailWork!!.id },
                onToggleFollow = { w, follow ->
                    bookmarks = if (follow) (listOf(w) + bookmarks.filterNot { it.id == w.id }) else bookmarks.filterNot { it.id == w.id }
                    saveKakuyomuBookmarks(prefs, bookmarks)
                    if (loggedIn) {
                        scope.launch {
                            if (follow) kakuyomuFollow(w.id) else kakuyomuUnfollow(w.id)
                        }
                    }
                },
                onReadPos = { workId, epId, ordinal ->
                    bookmarks = bookmarks.map { if (it.id == workId) it.copy(readPos = ordinal) else it }
                    saveKakuyomuBookmarks(prefs, bookmarks)
                    if (loggedIn) scope.launch { kakuyomuRecordReadingHistory(epId, "p$ordinal") }
                },
                onOpenReader = { readerTarget = it },
                onBack = { detailWork = null }
            )

            else -> JpSiteScaffold(
                state = state,
                activeSite = "kakuyomu",
                siteTitle = "Kakuyomu",
                tab = tab,
                onTab = { tab = it },
                viewMode = viewMode,
                onViewMode = { m -> viewMode = m; prefs.edit { putString(PREF_JP_VIEW_MODE, m.key) } },
                loggedIn = loggedIn,
                syncing = syncing,
                onSync = { syncFollows() },
                onLogin = { showLogin = true },
                onLogout = {
                    SiteCookies.clear("https://kakuyomu.jp/")
                    loggedIn = false
                    prefs.edit { putBoolean("kakuyomu_logged_in", false) }
                    notice("Signed out of Kakuyomu.")
                },
                onSwitchSite = onSwitchSite
            ) {
                if (tab == 0) {
                    OutlinedTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        placeholder = { Text("Filter Kakuyomu follows…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    )
                    val shown = remember(bookmarks, filterQuery) {
                        val q = filterQuery.trim().lowercase()
                        if (q.isBlank()) bookmarks else bookmarks.filter {
                            it.title.lowercase().contains(q) || it.author.lowercase().contains(q)
                        }
                    }
                    if (shown.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (loggedIn) "No follows yet. Click Sync to fetch your Kakuyomu follows."
                                else "Sign in to sync your Kakuyomu follows, or switch to Discover.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val byId = remember(shown) { shown.associateBy { it.id } }
                        val cards = remember(shown) {
                            shown.map { w ->
                                val meta = buildList {
                                    if (w.author.isNotBlank()) add(w.author)
                                    if (w.episodeCount > 0) add("${w.episodeCount} eps")
                                    if (w.readPos > 0) add("read ep ${w.readPos}")
                                }.joinToString(" · ")
                                JpSeriesCard(
                                    id = w.id,
                                    title = w.title,
                                    subtitle = meta,
                                    seriesUrl = "https://kakuyomu.jp/works/${w.id}",
                                    coverUrl = w.coverUrl
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card -> byId[card.id]?.let { detailWork = it } }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    ) {
                        OutlinedTextField(
                            value = discoverQuery,
                            onValueChange = { discoverQuery = it },
                            placeholder = { Text("Search Kakuyomu (leave blank for rankings)…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { runDiscover(discoverQuery) }, enabled = !discoverBusy) {
                            Text(if (discoverBusy) "Searching…" else "Search")
                        }
                    }
                    if (discoverBusy) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        val byId = remember(discoverResults) { discoverResults.associateBy { it.id } }
                        val cards = remember(discoverResults) {
                            discoverResults.map { w ->
                                JpSeriesCard(
                                    id = w.id,
                                    title = w.title,
                                    subtitle = "${w.author} · ${w.episodeCount} eps · ${w.points} ★",
                                    seriesUrl = "https://kakuyomu.jp/works/${w.id}",
                                    coverUrl = w.coverUrl
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card -> byId[card.id]?.let { detailWork = it } }
                    }
                }
            }
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}

/** Kakuyomu series detail hosted through the shared [SeriesDetailScreen]. */
@Composable
private fun KakuyomuDesktopDetail(
    state: AppState,
    work: KakuyomuWork,
    isFollowed: Boolean,
    onToggleFollow: (KakuyomuWork, Boolean) -> Unit,
    onReadPos: (String, String, Int) -> Unit,
    onOpenReader: (SiteReaderTarget) -> Unit,
    onBack: () -> Unit
) {
    val files = LocalFiles.current
    val scope = rememberCoroutineScope()
    var detail by remember(work.id) { mutableStateOf<KakuyomuWorkDetail?>(null) }
    var loading by remember(work.id) { mutableStateOf(true) }
    var translateMeta by remember(work.id) { mutableStateOf(true) }
    var coverRev by remember(work.id) { mutableIntStateOf(0) }
    var showLocks by remember(work.id) { mutableStateOf(false) }

    fun load(force: Boolean) {
        loading = true
        scope.launch {
            if (!force) {
                val cached = withContext(Dispatchers.IO) { loadKakuyomuDetail(files, work.id) }
                if (cached != null) {
                    detail = cached
                    loading = false
                    return@launch
                }
            }
            val fresh = runCatching { fetchKakuyomuWork(work.id) }.getOrNull()
            if (fresh != null) {
                detail = fresh
                withContext(Dispatchers.IO) { saveKakuyomuDetail(files, fresh) }
            }
            loading = false
        }
    }

    LaunchedEffect(work.id) { load(force = false) }
    AppBackHandler { onBack() }

    val w = detail?.work ?: work
    val seriesUrl = "https://kakuyomu.jp/works/${w.id}"
    val episodes: List<KakuyomuEpisode> = detail?.episodes.orEmpty()
    val releases = remember(episodes, seriesUrl) {
        episodes.mapIndexed { i, ep ->
            Release(chapter = "${i + 1}. ${ep.title}", date = ep.publishedAt, group = ep.chapterTitle, url = "$seriesUrl/episodes/${ep.id}")
        }
    }
    val nextIdx = (work.readPos).coerceIn(0, maxOf(0, episodes.lastIndex))

    androidx.compose.runtime.key(coverRev) {
    SeriesDetailScreen(
        SeriesDetailState(
            seriesUrl = seriesUrl,
            onBack = onBack,
            crumbLabel = "Kakuyomu",
            coverUrl = w.coverUrl,
            title = w.title,
            author = w.author,
            groupBadge = if (isFollowed) "Following" else "Not following",
            changeGroupLabel = if (isFollowed) "UNFOLLOW" else "FOLLOW",
            onChangeGroup = { onToggleFollow(w, !isFollowed) },
            nextChapterLabel = episodes.getOrNull(nextIdx)?.let { "${nextIdx + 1}. ${it.title}" }.orEmpty(),
            nextChapterEnabled = episodes.isNotEmpty(),
            onReadNext = {
                if (episodes.isNotEmpty()) {
                    onOpenReader(SiteReaderTarget(w.title, seriesUrl, releases, nextIdx))
                }
            },
            synopsis = w.introduction.ifBlank { w.catchphrase },
            typeLine = if (w.isCompleted) "Status: Completed" else "Status: Ongoing",
            tags = w.tags,
            episodes = episodes.mapIndexed { idx, ep ->
                val ord = idx + 1
                SeriesEpisodeRow(
                    ordinal = ord,
                    label = "第${ord}話",
                    title = ep.title,
                    date = ep.publishedAt,
                    isRead = work.readPos > 0 && ord <= work.readPos,
                    onOpen = {
                        onOpenReader(SiteReaderTarget(w.title, seriesUrl, releases, idx))
                    },
                    onCheck = { _ -> onReadPos(w.id, ep.id, ord) }
                )
            },
            readOrdinal = work.readPos,
            translateMeta = translateMeta,
            onToggleTranslateMeta = { translateMeta = !translateMeta },
            openOnSiteLabel = "Open on Kakuyomu",
            onRefresh = { load(force = true) },
            loading = loading,
            infoExtra = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopGenerateCoverButton(
                        seriesUrl = seriesUrl,
                        title = w.title,
                        author = w.author,
                        genre = w.genre,
                        synopsis = w.introduction.ifBlank { w.catchphrase },
                        onGenerated = { coverRev++ }
                    )
                    OutlinedButton(onClick = { showLocks = true }) { Text("Translation files…") }
                }
            }
        )
    )
    }
    if (showLocks) {
        JpLockFilesDialog(state, seriesUrl, w.title) { showLocks = false }
    }
}

// ---------------------------------------------------------------------------
// 3. AlphaPolis (アルファポリス)
// ---------------------------------------------------------------------------

/** Persists desktop AlphaPolis favorites + local read positions in [KeyValueStore]. */
private fun loadDesktopAlpBookmarks(prefs: KeyValueStore): List<Pair<AlpWork, Int>> {
    val raw = prefs.getString("alphapolis_bookmarks", null) ?: return emptyList()
    return runCatching {
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            if (id.isBlank()) return@mapNotNull null
            AlpWork(
                id = id,
                title = o.optString("t"),
                author = o.optString("a"),
                genre = o.optString("g"),
                coverUrl = o.optString("c"),
                episodeCount = o.optInt("e"),
                lastUpdate = o.optString("u"),
                isCompleted = o.optBoolean("d")
            ) to o.optInt("rp", 0)
        }
    }.getOrDefault(emptyList())
}

private fun saveDesktopAlpBookmarks(prefs: KeyValueStore, items: List<Pair<AlpWork, Int>>) {
    val arr = JSONArray()
    items.forEach { (w, rp) ->
        arr.put(
            JSONObject()
                .put("id", w.id).put("t", w.title).put("a", w.author)
                .put("g", w.genre).put("c", w.coverUrl).put("e", w.episodeCount)
                .put("u", w.lastUpdate).put("d", w.isCompleted)
                .put("rp", rp)
        )
    }
    prefs.edit { putString("alphapolis_bookmarks", arr.toString()) }
}

/** Desktop workspace for AlphaPolis (favorites, discover, series detail, headless-first reader, login). */
@Composable
fun AlphaPolisDesktopPane(state: AppState, onSwitchSite: (String) -> Unit) {
    val files = LocalFiles.current
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()
    val notices = remember { SnackbarHostState() }

    LaunchedEffect(files) {
        val tocFile = File(files, "alp_viewer_toc.json")
        AlpTocStore.install(
            readAll = {
                if (!tocFile.isFile) emptyMap()
                else runCatching {
                    val o = JSONObject(tocFile.readText())
                    o.keys().asSequence().associateWith { k -> o.optString(k) }
                }.getOrDefault(emptyMap())
            },
            writeOne = { k, v ->
                runCatching {
                    val o = if (tocFile.isFile) runCatching { JSONObject(tocFile.readText()) }.getOrDefault(JSONObject()) else JSONObject()
                    o.put(k, v)
                    tocFile.parentFile?.mkdirs()
                    tocFile.writeText(o.toString())
                }
            }
        )
    }

    var tab by remember { mutableIntStateOf(0) }
    var viewMode by remember { mutableStateOf(JpViewMode.fromKey(prefs.getString(PREF_JP_VIEW_MODE, null))) }
    var loggedIn by remember { mutableStateOf(prefs.getBoolean("alphapolis_logged_in", false)) }
    var syncing by remember { mutableStateOf(false) }
    var bookmarks by remember { mutableStateOf(loadDesktopAlpBookmarks(prefs)) }
    var filterQuery by remember { mutableStateOf("") }

    var discoverQuery by remember { mutableStateOf("") }
    var discoverResults by remember { mutableStateOf<List<AlpWork>>(emptyList()) }
    var discoverBusy by remember { mutableStateOf(false) }

    var showLogin by remember { mutableStateOf(false) }
    var detailWork by remember { mutableStateOf<AlpWork?>(null) }
    var readerTarget by remember { mutableStateOf<SiteReaderTarget?>(null) }

    fun notice(msg: String) {
        notices.currentSnackbarData?.dismiss()
        scope.launch { notices.showSnackbar(msg) }
    }

    fun syncShelf() {
        if (syncing) return
        syncing = true
        scope.launch {
            when (val res = runCatching { fetchAlpShelf() }.getOrNull()) {
                is AlpShelf.Works -> {
                    val oldRp = bookmarks.associate { it.first.id to it.second }
                    val merged = res.works.map { w -> w to (oldRp[w.id] ?: 0) }
                    bookmarks = merged
                    saveDesktopAlpBookmarks(prefs, merged)
                    if (state.api != null) syncNuNow(state, onConnect = false)
                    notice("Synced ${merged.size} AlphaPolis favorites.")
                }
                is AlpShelf.LoginRequired -> {
                    loggedIn = false
                    prefs.edit { putBoolean("alphapolis_logged_in", false) }
                    notice("AlphaPolis session expired — please sign in again.")
                }
                else -> notice("AlphaPolis sync failed.")
            }
            syncing = false
        }
    }

    fun runDiscover(term: String) {
        discoverBusy = true
        scope.launch {
            discoverResults = runCatching {
                if (term.isBlank()) fetchAlpRanking("hot") else fetchAlpSearch(term.trim())
            }.getOrDefault(emptyList())
            discoverBusy = false
        }
    }

    LaunchedEffect(tab) {
        if (tab == 1 && discoverResults.isEmpty() && !discoverBusy) runDiscover("")
    }

    Box(Modifier.fillMaxSize()) {
        when {
            readerTarget != null -> {
                val target = readerTarget!!
                val work = detailWork
                SiteReaderPane(
                    target = target,
                    onMarkRead = { rel ->
                        val ord = target.chapters.indexOfFirst { it.url == rel.url }.takeIf { it >= 0 }?.plus(1) ?: 1
                        if (work != null) {
                            bookmarks = bookmarks.map { (w, rp) -> if (w.id == work.id) w to ord else w to rp }
                            saveDesktopAlpBookmarks(prefs, bookmarks)
                            notice("Saved local read position: ep $ord.")
                        }
                    },
                    onBack = { readerTarget = null },
                    enableTranslation = true,
                    headlessLoader = { rel ->
                        val res = fetchAlpChapterHeadless(rel.url)
                        if (res != null && res.paragraphs.isNotEmpty()) {
                            ChapterExtract(
                                title = res.title.ifBlank { rel.chapter },
                                paragraphs = res.paragraphs,
                                images = res.images
                            )
                        } else null
                    }
                )
            }

            showLogin -> JpLoginPane(
                title = "Sign in to AlphaPolis (アルファポリス)",
                loginUrl = ALP_SITE_LOGIN,
                shouldAutoCheck = { url -> url.contains("alphapolis.co.jp") && !url.contains("/login") },
                verify = { fetchAlpShelf() is AlpShelf.Works },
                onLoggedIn = {
                    loggedIn = true
                    prefs.edit { putBoolean("alphapolis_logged_in", true) }
                    showLogin = false
                    syncShelf()
                },
                onBack = { showLogin = false }
            )

            detailWork != null -> AlphaPolisDesktopDetail(
                state = state,
                work = bookmarks.firstOrNull { it.first.id == detailWork!!.id }?.first ?: detailWork!!,
                readPos = bookmarks.firstOrNull { it.first.id == detailWork!!.id }?.second ?: 0,
                isFavorite = bookmarks.any { it.first.id == detailWork!!.id },
                onToggleFavorite = { w, adding ->
                    bookmarks = if (adding) (listOf(w to 0) + bookmarks.filterNot { it.first.id == w.id })
                    else bookmarks.filterNot { it.first.id == w.id }
                    saveDesktopAlpBookmarks(prefs, bookmarks)
                },
                onSetReadPos = { workId, ord ->
                    bookmarks = bookmarks.map { (w, rp) -> if (w.id == workId) w to ord else w to rp }
                    saveDesktopAlpBookmarks(prefs, bookmarks)
                },
                onOpenReader = { readerTarget = it },
                onBack = { detailWork = null }
            )

            else -> JpSiteScaffold(
                state = state,
                activeSite = "alphapolis",
                siteTitle = "AlphaPolis",
                tab = tab,
                onTab = { tab = it },
                viewMode = viewMode,
                onViewMode = { m -> viewMode = m; prefs.edit { putString(PREF_JP_VIEW_MODE, m.key) } },
                loggedIn = loggedIn,
                syncing = syncing,
                onSync = { syncShelf() },
                onLogin = { showLogin = true },
                onLogout = {
                    SiteCookies.clear("$ALP_SITE_BASE/")
                    loggedIn = false
                    prefs.edit { putBoolean("alphapolis_logged_in", false) }
                    notice("Signed out of AlphaPolis.")
                },
                onSwitchSite = onSwitchSite
            ) {
                if (tab == 0) {
                    OutlinedTextField(
                        value = filterQuery,
                        onValueChange = { filterQuery = it },
                        placeholder = { Text("Filter AlphaPolis favorites…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    )
                    val shown = remember(bookmarks, filterQuery) {
                        val q = filterQuery.trim().lowercase()
                        if (q.isBlank()) bookmarks else bookmarks.filter { (w, _) ->
                            w.title.lowercase().contains(q) || w.author.lowercase().contains(q)
                        }
                    }
                    if (shown.isEmpty()) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                            Text(
                                if (loggedIn) "No favorites yet. Click Sync to fetch your AlphaPolis bookshelf."
                                else "Sign in to sync your AlphaPolis favorites, or switch to Discover.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        val byId = remember(shown) { shown.associate { it.first.id to it.first } }
                        val cards = remember(shown) {
                            shown.map { (w, rp) ->
                                val meta = buildList {
                                    if (w.author.isNotBlank()) add(w.author)
                                    if (w.episodeCount > 0) add("${w.episodeCount} eps")
                                    if (rp > 0) add("read ep $rp")
                                }.joinToString(" · ")
                                JpSeriesCard(
                                    id = w.id,
                                    title = w.title,
                                    subtitle = meta,
                                    seriesUrl = w.url,
                                    coverUrl = w.coverUrl
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card -> byId[card.id]?.let { detailWork = it } }
                    }
                } else {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier.fillMaxWidth().padding(12.dp)
                    ) {
                        OutlinedTextField(
                            value = discoverQuery,
                            onValueChange = { discoverQuery = it },
                            placeholder = { Text("Search AlphaPolis (leave blank for rankings)…") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(onClick = { runDiscover(discoverQuery) }, enabled = !discoverBusy) {
                            Text(if (discoverBusy) "Searching…" else "Search")
                        }
                    }
                    if (discoverBusy) {
                        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
                    } else {
                        val byId = remember(discoverResults) { discoverResults.associateBy { it.id } }
                        val cards = remember(discoverResults) {
                            discoverResults.map { w ->
                                JpSeriesCard(
                                    id = w.id,
                                    title = w.title,
                                    subtitle = "${w.author}${if (w.genre.isNotBlank()) " · ${w.genre}" else ""}",
                                    seriesUrl = w.url,
                                    coverUrl = w.coverUrl
                                )
                            }
                        }
                        JpSeriesCollection(cards, viewMode) { card -> byId[card.id]?.let { detailWork = it } }
                    }
                }
            }
        }
        SnackbarHost(notices, Modifier.align(Alignment.BottomCenter))
    }
}

/** AlphaPolis series detail hosted through the shared [SeriesDetailScreen]. */
@Composable
private fun AlphaPolisDesktopDetail(
    state: AppState,
    work: AlpWork,
    readPos: Int,
    isFavorite: Boolean,
    onToggleFavorite: (AlpWork, Boolean) -> Unit,
    onSetReadPos: (String, Int) -> Unit,
    onOpenReader: (SiteReaderTarget) -> Unit,
    onBack: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var detail by remember(work.id) { mutableStateOf<AlpWorkDetail?>(null) }
    var loading by remember(work.id) { mutableStateOf(true) }
    var translateMeta by remember(work.id) { mutableStateOf(true) }
    var coverRev by remember(work.id) { mutableIntStateOf(0) }
    var showLocks by remember(work.id) { mutableStateOf(false) }

    fun load() {
        loading = true
        scope.launch {
            val html = runCatching { alpFetch(work.url) }.getOrDefault("")
            if (html.isNotBlank()) {
                detail = runCatching { parseAlpWorkPage(html) }.getOrNull()
            }
            loading = false
        }
    }

    LaunchedEffect(work.id) { load() }
    AppBackHandler { onBack() }

    val w = detail?.work ?: work
    val viewerToc = AlpTocStore.forSeries(w.url)
    val ordered: List<AlpEpisode> = remember(detail, viewerToc) {
        applyAlpDispOrder(detail?.episodes.orEmpty(), viewerToc)
    }
    val releases = remember(ordered) {
        ordered.mapIndexed { idx, ep ->
            Release(chapter = alpEpisodeLabel(ep.title, idx + 1), date = "", group = ep.chapterTitle, url = ep.url)
        }
    }
    val nextIdx = readPos.coerceIn(0, maxOf(0, ordered.lastIndex))

    androidx.compose.runtime.key(coverRev) {
    SeriesDetailScreen(
        SeriesDetailState(
            seriesUrl = w.url,
            onBack = onBack,
            crumbLabel = "AlphaPolis",
            coverUrl = w.coverUrl,
            title = w.title,
            author = w.author,
            groupBadge = if (isFavorite) "Favorite" else "Not favorited",
            changeGroupLabel = if (isFavorite) "REMOVE" else "FAVORITE",
            onChangeGroup = { onToggleFavorite(w, !isFavorite) },
            nextChapterLabel = ordered.getOrNull(nextIdx)?.let { alpRowLabel(it.title, nextIdx + 1) }.orEmpty(),
            nextChapterEnabled = ordered.isNotEmpty(),
            onReadNext = {
                if (ordered.isNotEmpty()) {
                    onOpenReader(SiteReaderTarget(w.title, w.url, releases, nextIdx))
                }
            },
            synopsis = w.introduction,
            typeLine = if (w.isCompleted) "Status: Completed" else "Status: Ongoing",
            genres = w.genre,
            tags = w.tags,
            episodes = ordered.mapIndexed { idx, ep ->
                val ord = idx + 1
                val epId = Regex("""/episode/(\d+)""").find(ep.url)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
                val isPublic = viewerToc[epId]?.second ?: ep.isPublic
                SeriesEpisodeRow(
                    ordinal = ord,
                    label = alpRowLabel(ep.title, ord),
                    title = alpRowSubtitle(ep.title),
                    date = ep.chapterTitle,
                    isRead = readPos > 0 && ord <= readPos,
                    premium = !isPublic,
                    onOpen = {
                        onOpenReader(SiteReaderTarget(w.title, w.url, releases, idx))
                    },
                    onCheck = { _ -> onSetReadPos(w.id, ord) }
                )
            },
            readOrdinal = readPos,
            translateMeta = translateMeta,
            onToggleTranslateMeta = { translateMeta = !translateMeta },
            openOnSiteLabel = "Open on AlphaPolis",
            onRefresh = { load() },
            loading = loading,
            infoExtra = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    DesktopGenerateCoverButton(
                        seriesUrl = w.url,
                        title = w.title,
                        author = w.author,
                        genre = w.genre,
                        synopsis = w.introduction,
                        onGenerated = { coverRev++ }
                    )
                    OutlinedButton(onClick = { showLocks = true }) { Text("Translation files…") }
                }
            }
        )
    )
    }
    if (showLocks) {
        JpLockFilesDialog(state, w.url, w.title) { showLocks = false }
    }
}
