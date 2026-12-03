package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.patchscratch.novelnotifier.AppBackHandler
import com.patchscratch.novelnotifier.ChallengeOverlay
import com.patchscratch.novelnotifier.DiscoverScreen
import com.patchscratch.novelnotifier.EditListsScreen
import com.patchscratch.novelnotifier.LocalNuSync
import com.patchscratch.novelnotifier.LocalPrefs
import com.patchscratch.novelnotifier.LoginWebScreen
import com.patchscratch.novelnotifier.NuHost
import com.patchscratch.novelnotifier.NovelDetailScreen
import com.patchscratch.novelnotifier.NovelListScreen
import com.patchscratch.novelnotifier.Route
import com.patchscratch.novelnotifier.Router
import com.patchscratch.novelnotifier.SiteClient
import com.patchscratch.novelnotifier.SiteReaderTarget
import com.patchscratch.novelnotifier.SiteSearchScreen
import com.patchscratch.novelnotifier.loadIdSet
import com.patchscratch.novelnotifier.usableCoverUrl
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.launch
import org.cef.network.CefCookieManager

/**
 * What the NU state needs from the desktop: nothing but the sign-out, which
 * forgets the site's cookies in the engine's jar. The parked sync queue and
 * the scheduled checks are the phone's.
 */
class DesktopNuHost : NuHost {
    override fun onSignedOut() {
        runCatching { CefCookieManager.getGlobalManager()?.deleteCookies("https://www.novelupdates.com", "") }
    }
}

/** The one "library" the desktop's site switcher offers: this computer's own. */
private const val THIS_COMPUTER = "local:this-computer"

/**
 * Novel Updates on this computer (Batch 7f): the phone's own NU screens —
 * home list, series page, search, discover, the Lists window, the login and
 * list-editor pages — composed here over the desktop's store, files and
 * holders, on the shared router. The screens are the shared module's; this
 * is only the shell the phone's MainActivity is on Android.
 *
 * Where the desktop is thinner it says so: a chapter tap answers that
 * reading is on the phone; the drawer's Settings is a small sheet with the
 * login and logout only; the SFW/NSFW unlock row is not shown (the gate is
 * not on the desktop yet), though lists already flagged hidden stay hidden;
 * and the Scribble Hub scan is not offered — after a list sync the list's
 * uncached series are walked on their own here, so Scribble Hub rows drop
 * exactly as they do on the phone, whose sync engine walks them.
 */
@Composable
fun NuPane(state: AppState) {
    val holders = state.nuHolders()
    val nu = holders.nu
    val prefs = LocalPrefs.current
    val switchSite: (String) -> Unit = { id ->
        if (id == THIS_COMPUTER) {
            state.nuView = false
            state.localView = true
        } else {
            state.activeSite = id
            state.nuView = true
        }
    }
    if (state.activeSite == "syosetu") {
        SyosetuDesktopPane(state = state, onSwitchSite = switchSite)
        return
    }
    if (state.activeSite == "kakuyomu") {
        KakuyomuDesktopPane(state = state, onSwitchSite = switchSite)
        return
    }
    if (state.activeSite == "alphapolis") {
        AlphaPolisDesktopPane(state = state, onSwitchSite = switchSite)
        return
    }
    val router = remember { Router() }
    var readerTarget by remember { mutableStateOf<SiteReaderTarget?>(null) }
    val notices = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var hiddenLists by remember { mutableStateOf(loadIdSet(prefs, "hidden_lists")) }
    /** A line over the screen for a moment, as the companion shows its own messages. */
    fun notice(text: String) {
        notices.currentSnackbarData?.dismiss()
        scope.launch { notices.showSnackbar(text) }
    }
    AppBackHandler(enabled = router.canGoBack) { router.pop() }

    val challenge by SiteClient.cfNeeded.collectAsState()
    val selectedWithCover = nu.selected?.let { novel ->
        val cached = usableCoverUrl(nu.coverCache[novel.title])
        if (cached.isNotBlank() && usableCoverUrl(novel.coverUrl).isBlank()) novel.copy(coverUrl = cached) else novel
    }

    Column(Modifier.fillMaxSize()) {
        // The phone's data: a line on what the last sync took, and Sync now.
        NuSyncRow(state)
        Box(Modifier.fillMaxSize()) {
        when (val route = router.top) {
            is Route.Home -> NovelListScreen(
                rssNovels = nu.novels,
                rssStatus = nu.statusMessage,
                checkHours = nu.checkHours,
                loginState = nu.loginState,
                readTitles = nu.readTitles,
                lastRead = nu.lastRead,
                coverCache = nu.coverCache,
                notifyOff = nu.notifyOff,
                updateOff = nu.updateOff,
                isRefreshing = nu.isRefreshing,
                onRefresh = { nu.refresh() },
                onNovelClick = { novel ->
                    nu.openDetail(novel)
                    router.push(Route.NuDetail(novel.seriesUrl))
                },
                onCoverFound = { title, url -> nu.rememberCover(title, url) },
                onListsLoaded = { nu.onListsLoaded(it) },
                onRssUrlFound = { nu.onRssUrlFound(it) },
                onReadFeedFound = { nu.onReadFeedFound(it) },
                onOpenSearch = { router.push(Route.Search) },
                onOpenDiscover = { router.push(Route.Discover) },
                activeSite = "nu",
                onSwitchSite = switchSite,
                onOpenSettings = { showSettings = true },
                onEditLists = { router.push(Route.EditLists()) },
                onSaveListOptions = { notifyOff, updateOff -> nu.saveListOptions(notifyOff, updateOff) },
                onLastReads = { nu.mergeIncomingLastReads(it) },
                nsfwUnlocked = false,
                showNsfwRow = false,
                showShScan = false,
                hiddenLists = hiddenLists,
                onHiddenLists = { next ->
                    hiddenLists = next
                    prefs.edit { putStringSet("hidden_lists", next) }
                },
                localLibraries = listOf(THIS_COMPUTER.removePrefix("local:") to "This computer"),
                onNewLibrary = null
            )

            is Route.NuDetail -> {
                val novel = selectedWithCover
                if (novel != null) NovelDetailScreen(
                    novel = novel,
                    lastRead = nu.lastRead[novel.title],
                    notifyOn = novel.title !in nu.seriesNotifyOff,
                    availableLists = nu.readingLists,
                    onMarkRead = { nu.markAsRead(novel.title) },
                    onSetLastRead = { chapter, url, read -> nu.setLastRead(novel.title, chapter, url, read) },
                    onToggleNotify = { nu.toggleSeriesNotify(novel.title) },
                    onCoverFound = { url -> nu.rememberCover(novel.title, url) },
                    onOpenReader = { chapters, startIndex, meta ->
                        readerTarget = SiteReaderTarget(
                            seriesTitle = novel.title,
                            seriesUrl = novel.seriesUrl,
                            chapters = chapters,
                            startIndex = startIndex,
                            meta = meta
                        )
                        router.push(Route.Reader)
                    },
                    onBackClick = {
                        nu.closeDetail()
                        router.pop()
                    }
                )
            }

            is Route.Search -> SiteSearchScreen(
                onOpenSeries = { found ->
                    nu.openDetail(found)
                    router.replace(Route.NuDetail(found.seriesUrl))
                },
                onBack = { router.pop() }
            )

            is Route.Discover -> DiscoverScreen(
                onOpenSeries = { found ->
                    nu.openDetail(found)
                    router.replace(Route.NuDetail(found.seriesUrl))
                },
                onBack = { router.pop() }
            )

            is Route.EditLists -> EditListsScreen(
                url = route.url,
                title = route.title,
                onBack = { router.pop() }
            )

            is Route.NuLogin -> LoginWebScreen(
                onLoggedIn = { cookies ->
                    nu.onLoggedIn(cookies)
                    router.replace(Route.Home)
                },
                onCancel = { router.pop() }
            )

            is Route.Reader -> {
                val target = readerTarget
                if (target != null) {
                    SiteReaderPane(
                        target = target,
                        onMarkRead = { rel ->
                            nu.setLastRead(target.seriesTitle, rel.chapter, rel.url, true)
                            holders.detail.queueReadMarker(rel.rid.ifBlank { null }, rel.chapter)
                            notice("Marked ${rel.chapter} as read")
                        },
                        onBack = { router.pop() }
                    )
                } else {
                    LaunchedEffect(route) { router.pop() }
                }
            }

            // A route of the phone's this shell has no screen for (a JP site…): home.
            else -> LaunchedEffect(route) { router.resetTo(Route.Home) }
        }

        // A persistent Cloudflare block: the pane over everything, as on the phone; the tick is the user's.
        challenge?.let { ChallengeOverlay(challenge = it, onSolved = { SiteClient.clearCloudflare(it.site) }) }

        SnackbarHost(hostState = notices, modifier = Modifier.align(Alignment.BottomCenter))
        }
    }

    if (showSettings) {
        NuSettingsSheet(
            loginState = nu.loginState,
            rssConnected = nu.rssUrl.isNotBlank(),
            onLogIn = {
                showSettings = false
                router.push(Route.NuLogin)
            },
            onLogOut = {
                nu.onLoggedOut()
                notice("Logged out of Novel Updates on this computer.")
            },
            onDismiss = { showSettings = false }
        )
    }
}

/** The drawer's Settings on the desktop: the login and nothing more, for now. */
@Composable
private fun NuSettingsSheet(
    loginState: String,
    rssConnected: Boolean,
    onLogIn: () -> Unit,
    onLogOut: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Novel Updates on this computer") },
        text = {
            Column {
                Text(loginState, style = MaterialTheme.typography.bodyMedium)
                HorizontalDivider(Modifier.padding(vertical = 8.dp))
                Text(
                    if (rssConnected) "The chapter feed is connected; the checks themselves are the phone's for now."
                    else "Open the reading list once so the chapter feed's address can be found.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Everything else here is the phone's own screen: lists, series pages, search and discover " +
                        "read and write the same account.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        },
        confirmButton = {
            if (loginState.startsWith("Not")) TextButton(onClick = onLogIn) { Text("Log in") }
            else TextButton(onClick = onLogOut) { Text("Log out") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

/** One line over the NU screens: what the last sync with the phone took, and Sync now. */
@Composable
private fun NuSyncRow(state: AppState) {
    val api = state.api
    val last = remember { state.nuSync.last() }
    val line = when (val s = state.nuSyncState) {
        is NuSyncUi.Running -> s.line
        is NuSyncUi.Done -> "${clock(s.at)} · ${s.report.summary()}"
        is NuSyncUi.Failed -> "${clock(s.at)} · ${s.message}"
        NuSyncUi.Idle -> last?.let { "${clock(it.at)} · ${it.report.summary()}" }.orEmpty()
    }
    if (api == null && line.isEmpty()) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            line.ifEmpty { "No phone paired: this computer asks the site itself." },
            style = MaterialTheme.typography.bodySmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        if (api != null) {
            OutlinedButton(
                onClick = { syncNuNow(state, onConnect = false) },
                enabled = state.nuSyncState !is NuSyncUi.Running
            ) { Text("Sync now") }
        }
    }
}

/** A time of day, for the stamp on a sync's report. */
private fun clock(at: Long): String = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(at))
