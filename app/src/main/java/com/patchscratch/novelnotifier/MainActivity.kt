package com.patchscratch.novelnotifier

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.patchscratch.novelnotifier.ui.theme.NovelNotifierTheme

/**
 * App entry + navigation shell (Phase 4b: state lives in ViewModels).
 *
 * MainActivity — Android launcher. Calls NovelApp().
 * NovelApp     — collects ViewModel state and picks one screen from the
 *                Router's stack: Login, Settings, Edit Lists, reading
 *                list, series detail, or reader.
 *
 * Data flow:
 *   AppViewModel (router, site workspace, sync-status poll)
 *   NuViewModel / SyosetuViewModel / KakuyomuViewModel (per-site stores,
 *   persisted via SharedPreferences in Prefs.kt + JSON files in Cache.kt)
 *   → screens below → SyncEngineService / UpdateCheckWorker for background
 *
 * getValue is used by `by` delegates across this file and the ViewModels.
 * Android Studio may grey it out — it is not unused. Do not delete it.
 */

// FragmentActivity (a ComponentActivity subclass): everything Compose needs
// keeps working, and it is what androidx.biometric's BiometricPrompt requires
// to host the system fingerprint / lockscreen-PIN dialog for NSFW mode.
class MainActivity : FragmentActivity() {

    /** A notification tap asking for a series detail page. */
    data class SeriesDeepLink(val url: String, val title: String, val chapter: String)

    companion object {
        /** Set when a notification asks us to open the login screen (session expired). */
        @Volatile var openLoginRequested = false

        /**
         * Chapter-alert deep links. Notifications carry open_series_* extras.
         * Cold start: onCreate runs long before NovelApp composes, and a
         * no-replay SharedFlow drops a value emitted with no subscribers — so
         * the request parks in a volatile that NovelApp consumes on first
         * composition. Warm taps (onNewIntent) go through the flow, which the
         * running collector receives instantly. No replay: a recreated process
         * must not reopen a stale series.
         */
        @Volatile var openSeriesRequested: SeriesDeepLink? = null

        private val seriesRequests =
            kotlinx.coroutines.flow.MutableSharedFlow<SeriesDeepLink>(extraBufferCapacity = 4)
        val openSeriesRequests = seriesRequests
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        SiteCookies.reader = { url -> runCatching { android.webkit.CookieManager.getInstance().getCookie(url) }.getOrNull() }
        SiteCookies.clearer = { _ ->
            runCatching {
                android.webkit.CookieManager.getInstance().removeAllCookies(null)
                android.webkit.CookieManager.getInstance().flush()
            }
        }
        enableEdgeToEdge()
        if (intent?.getBooleanExtra("open_login", false) == true) openLoginRequested = true
        handleSeriesDeepLink(intent)
        setContent {
            // UI language (Settings → Display); chrome recomposes on change.
            UiLang.current = getSharedPreferences("novel_prefs", MODE_PRIVATE)
                .getString("ui_lang", UiLang.EN) ?: UiLang.EN
            // Hoisted so Settings can re-theme the whole app without a restart.
            // customTheme is the imported JSON theme; reloaded on every import.
            var themeMode by androidx.compose.runtime.remember {
                androidx.compose.runtime.mutableStateOf(loadThemeMode(getSharedPreferences("novel_prefs", MODE_PRIVATE)))
            }
            var customTheme by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<CustomTheme?>(loadCustomTheme(this)) }
            NovelNotifierTheme(mode = themeMode, custom = customTheme) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    // What the shared screens read (Batch 7f): the files root,
                    // the app's key/value store and the site-info translator —
                    // the same files, store and engine they reached themselves
                    // before they moved into the shared module.
                    val prefs = getSharedPreferences("novel_prefs", MODE_PRIVATE)
                    // … and the NU screens' state: each app provides its holders
                    // once, at its root (the phone's are ViewModels, in the
                    // activity's store as before).
                    CompositionLocalProvider(
                        LocalFiles provides filesDir,
                        LocalPrefs provides prefs.store,
                        LocalInfoTranslation provides AndroidInfoTranslation(this),
                        LocalListState provides viewModel<ListViewModel>(),
                        LocalNovelDetailState provides viewModel<NovelDetailViewModel>(),
                        LocalSearchState provides viewModel<SearchViewModel>(),
                        LocalSeriesHost provides AndroidSeriesHost(this),
                        LocalSiteDiagnostics provides AndroidSiteDiagnostics(this)
                    ) {
                        NovelApp(
                            onThemeChange = { themeMode = it },
                            onCustomThemeReady = { customTheme = it }
                        )
                    }
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Bring the LAN server back up if Android stopped it while the app was in the background.
        LanApi.startIfEnabled(this)
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        if (intent.getBooleanExtra("open_login", false)) openLoginRequested = true
        handleSeriesDeepLink(intent)
    }

    private fun handleSeriesDeepLink(intent: android.content.Intent?) {
        val url = intent?.getStringExtra(EXTRA_OPEN_SERIES_URL) ?: return
        val link = SeriesDeepLink(
            url = url,
            title = intent.getStringExtra(EXTRA_OPEN_SERIES_TITLE).orEmpty(),
            chapter = intent.getStringExtra(EXTRA_OPEN_SERIES_CHAPTER).orEmpty()
        )
        // Park for the cold-start consumer; the flow covers the running app.
        openSeriesRequested = link
        seriesRequests.tryEmit(link)
    }
}

@Composable
fun NovelApp(
    onThemeChange: (String) -> Unit = {},
    onCustomThemeReady: (CustomTheme?) -> Unit = {}
) {
    val context = LocalContext.current
    val app = viewModel<AppViewModel>()
    val nu = viewModel<NuViewModel>()
    val syosetu = viewModel<SyosetuViewModel>()
    val kakuyomu = viewModel<KakuyomuViewModel>()
    val alp = viewModel<AlphaPolisViewModel>()
    val readerVm = viewModel<ReaderViewModel>()
    val router = app.router

    // Foreground tracking gates AppViewModel's queue auto-resume (Android
    // 12+ forbids background foreground-service starts). ON_STOP also
    // re-locks NSFW mode: the app must never come back from the background
    // still unlocked.
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            app.setForeground(event != Lifecycle.Event.ON_STOP)
            if (event == Lifecycle.Event.ON_STOP) app.lockNsfw()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    // First-run guide (fresh login + empty library + onboarding not done).
    LaunchedEffect(Unit) {
        if (nu.needsOnboarding()) router.push(Route.Onboarding)
    }

    // In-app self-update (2026-10-16): silent GitHub check once a day. The
    // prompt/changelog dialogs are composed at the root below.
    LaunchedEffect(Unit) {
        app.checkForAppUpdate(context, manual = false)
    }

    // Post-update changelog popup: first start after an in-place update
    // (stored last-run version differs). Fresh installs record silently.
    val prefs = remember { context.getSharedPreferences("novel_prefs", android.content.Context.MODE_PRIVATE) }
    var showChangelog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val current = installedVersion(context)
        val last = prefs.getString("last_run_version", "").orEmpty()
        if (last.isNotBlank() && last != current) showChangelog = true
        prefs.edit().putString("last_run_version", current).apply()
    }

    // Install-permission gate state (download pressed but Android hasn't
    // been given "install unknown apps" for us yet).
    var installPermGate by remember { mutableStateOf(false) }
    val installPermReturn = rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()
    ) {
        // Re-check: if granted now, the download proceeds; otherwise the
        // gate dialog re-appears on the next attempt.
        if (canRequestInstalls(context)) app.startUpdate(context)
        else installPermGate = false
    }

    // A notification tap lands on the NU series detail page. Login is left
    // alone — never yank the user out of an auth flow. The reader, if open,
    // stays on top (Router.resetTo keeps it).
    fun openDeepLink(link: MainActivity.SeriesDeepLink) {
        // SFW deep-link guard: a notification (or stale intent) must not be
        // able to walk around the hide filter into a hidden series' detail.
        if (!app.nsfwUnlocked &&
            link.title in NsfwFilter.hiddenNuTitles(
                loadListSnapshot(context).novelsByList, app.hiddenLists
            )
        ) {
            nu.statusMessage = t(
                "That series is in a hidden list — unlock to open it.",
                "その作品は非表示リストにあります — ロック解除して開いてください。"
            )
            return
        }
        nu.openFromNotification(link)
        router.resetTo(Route.NuDetail(link.url))
    }

    // SFW/NSFW mode: unlocking needs the hosting activity for the system
    // biometric dialog; hiding again is always free.
    val nsfwActivity = context as? androidx.fragment.app.FragmentActivity
    fun toggleNsfw() {
        if (app.nsfwUnlocked) app.lockNsfw()
        else nsfwActivity?.let { app.unlockNsfw(it) }
    }

    // Cold start first (volatile parked by onCreate), then live taps while running.
    LaunchedEffect(Unit) {
        MainActivity.openSeriesRequested?.let { openDeepLink(it) }
        MainActivity.openSeriesRequests.collect { openDeepLink(it) }
    }

    // Android 13+ must grant POST_NOTIFICATIONS before the sync engine can show its counter.
    val notifyPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted || Build.VERSION.SDK_INT < 33) {
            app.startCoverSync(nu)
        } else {
            app.onNotifyPermissionDenied()
        }
    }

    // System back fallback. Screens with their own BackHandler (reader,
    // login screens, the list-options dialog) intercept first and route
    // through the same pop callbacks.
    BackHandler(enabled = router.canGoBack) { router.pop() }

    // Cover-enriched detail payload (never let a blank site cover win over
    // one we already have cached).
    val selectedWithCover = nu.selected?.let { novel ->
        val cached = usableCoverUrl(nu.coverCache[novel.title])
        if (cached.isNotBlank() && usableCoverUrl(novel.coverUrl).isBlank()) novel.copy(coverUrl = cached) else novel
    }

    // Persistent Cloudflare → one root-level challenge pane over every
    // screen (single CF hits are handled by SiteClient's pacing; a repeat
    // within the cooldown window needs a human).
    val cfChallenge by SiteClient.cfNeeded.collectAsState()

    androidx.compose.foundation.layout.Box(modifier = Modifier.fillMaxSize()) {
    // Only one screen is composed at a time: the top of the router stack.
    when (val route = router.top) {
        // Pairing a desktop by code: the phone's camera reads what the companion shows.
        Route.PairDesktop -> PairScannerScreen(onBack = { router.pop() })

        is Route.XlateFiles -> XlateFilesScreen(
            context = context,
            seriesKey = route.seriesKey,
            seriesTitle = route.seriesTitle,
            onBack = { router.pop() }
        )

        Route.Reader -> {
            val target = readerVm.target
            if (target != null) {
                val shioriBm = syosetu.bookmarks.firstOrNull { it.url == target.seriesUrl }
                val shioriPos = shioriBm?.let { maxOf(it.shioriPos, 0) } ?: -1
                ReaderScreen(
                    target = target,
                    onBack = {
                        readerVm.close()
                        router.pop()
                    },
                    onOpenXlateFiles = {
                        router.push(Route.XlateFiles(target.lockKey, target.seriesTitle))
                    },
                    shioriPos = shioriPos,
                    onShioriAuto = { ep ->
                        shioriBm?.let { syosetu.updateShioriAuto(it, ep) }
                    },
                    onShioriManual = { ep ->
                        shioriBm?.let { syosetu.updateShioriManual(it, ep) }
                    },
                    kakuyomuHistory = kakuyomu.loggedIn && target.seriesUrl.contains("kakuyomu.jp"),
                    onKakuyomuHistory = { episodeId, ordinal, manual ->
                        kakuyomu.recordReadingHistory(episodeId, ordinal, manual)
                    }
                )
            }
        }

        Route.NuLogin -> LoginWebScreen(
            onLoggedIn = { cookies ->
                nu.onLoggedIn(cookies)
                router.replace(
                    if (!nu.isOnboardingDone()) Route.Onboarding else Route.Settings
                )
            },
            onCancel = { router.replace(Route.Settings) }
        )

        Route.Settings -> {
        val libScope = androidx.compose.runtime.rememberCoroutineScope()
        SettingsScreen(
            app = app,
            nu = nu,
            syosetu = syosetu,
            kakuyomu = kakuyomu,
            alp = alp,
            router = router,
            onThemeChange = onThemeChange,
            onCustomThemeReady = onCustomThemeReady,
            onRequestNsfwUnlock = { toggleNsfw() },
            onStartCoverSync = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    notifyPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else {
                    app.startCoverSync(nu)
                }
            },
            onRescrapeLibrary = {
                libScope.launch {
                    val jobs = withContext(Dispatchers.IO) {
                        // Every bookmarked series that has stored chapters,
                        // across all four sites — a refresh job per series,
                        // chained by the bulk service.
                        val series: List<Pair<String, String>> = buildList {
                            alp.bookmarks.forEach { add(it.title to it.url) }
                            syosetu.bookmarks.forEach { add(it.title to it.url) }
                            kakuyomu.bookmarks.forEach { add(it.title to it.url) }
                            nu.novels.forEach { add(it.title to it.seriesUrl) }
                        }.distinctBy { it.second }
                        series.mapNotNull { (title, url) ->
                            val stored = EpubStore.storedChapters(context, url)
                            if (stored.isEmpty()) return@mapNotNull null
                            BulkJob(
                                seriesTitle = title,
                                seriesUrl = url,
                                chapters = stored.map {
                                    BulkChapter(it.url, it.label)
                                },
                                meta = null,
                                refresh = true
                            )
                        }
                    }
                    if (jobs.isEmpty()) {
                        android.widget.Toast.makeText(
                            context, "No stored chapters to refresh", android.widget.Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        android.widget.Toast.makeText(
                            context,
                            "Re-scraping ${jobs.size} series — progress in the notification",
                            android.widget.Toast.LENGTH_SHORT
                        ).show()
                        EpubBulkService.startMany(context, jobs)
                    }
                }
            }
        )
        }

        is Route.EditLists -> EditListsScreen(
            url = route.url,
            title = route.title,
            onBack = { router.pop() }
        )

        Route.Onboarding -> OnboardingScreen(
            onFinished = { router.pop() },
            onOpenSettings = { router.replace(Route.Settings) }
        )

        Route.Search -> SiteSearchScreen(
            onOpenSeries = { found ->
                nu.openDetail(found)
                router.replace(Route.NuDetail(found.seriesUrl))
            },
            onBack = { router.pop() }
        )

        Route.Discover -> when (app.activeSite) {
            "alphapolis" -> AlphaPolisDiscoverBody(
                onOpenWork = { w ->
                    alp.openDetail(w)
                    router.push(Route.AlpDetail(w.id))
                },
                onBack = { router.pop() }
            )

            "syosetu" -> SyosetuDiscoverBody(
                onOpenNovel = { novel ->
                    syosetu.openDetail(novel)
                    router.push(Route.SyosetuDetail(novel.url))
                },
                r18Enabled = syosetu.r18 && app.nsfwUnlocked,
                enabledSubsites = syosetu.subsites,
                onBack = { router.pop() }
            )
            "kakuyomu" -> KakuyomuDiscoverBody(
                onOpenWork = { work ->
                    kakuyomu.openDetail(work)
                    router.push(Route.KakuyomuDetail(work.id))
                },
                r18Enabled = kakuyomu.r18 && app.nsfwUnlocked,
                onBack = { router.pop() }
            )
            else -> DiscoverScreen(
                onOpenSeries = { found ->
                    nu.openDetail(found)
                    router.replace(Route.NuDetail(found.seriesUrl))
                },
                onBack = { router.pop() }
            )
        }

        is Route.KakuyomuDetail -> {
            val work = kakuyomu.selectedWork
            if (work != null) KakuyomuDetailScreen(
                work = work,
                bookmarked = kakuyomu.bookmarks.any { it.id == work.id },
                onToggleBookmark = { kakuyomu.toggleBookmark(work) },
                categories = kakuyomu.categories,
                onMove = { workId, catId -> kakuyomu.moveToCategory(workId, catId) },
                onCreateAndMove = { workId, name ->
                    kakuyomu.addCategory(name)
                    // addCategory generated the id; move needs it after.
                    val created = kakuyomu.categories.cats.lastOrNull()
                    if (created != null) kakuyomu.moveToCategory(workId, created.id)
                },
                onSetHistory = { episodeId, ordinal ->
                    kakuyomu.recordReadingHistory(episodeId, ordinal, manual = true)
                },
                onPositionMirrored = { readPos -> kakuyomu.mirrorPosition(readPos) },
                onBack = {
                    kakuyomu.closeDetail()
                    router.pop()
                },
                // Same key the reader gets for this work — one set of files.
                onOpenXlateFiles = { router.push(Route.XlateFiles(work.url, work.title)) },
                onOpenReader = { chapters, startAt ->
                    readerVm.open(
                        ReaderTarget(
                            seriesTitle = work.title,
                            seriesUrl = work.url,
                            chapters = chapters,
                            startIndex = startAt.coerceAtLeast(0),
                            meta = work.toBookMeta()
                        )
                    )
                    router.push(Route.Reader)
                }
            )
        }

        is Route.SyosetuDetail -> {
            val novel = syosetu.selected
            if (novel != null) SyosetuDetailScreen(
                novel = novel,
                bookmark = syosetu.bookmarks.firstOrNull { it.url == novel.url },
                categories = syosetu.categories,
                onChangeCategory = { catId ->
                    syosetu.bookmarks.firstOrNull { it.url == novel.url }
                        ?.let { bm -> syosetu.moveBookmark(bm.userfavId, catId) }
                },
                onRemoveBookmark = {
                    // By ncode: works even before the add has synced a
                    // userfavId (it syncs, then removes).
                    syosetu.removeBookmarkByNcode(novel.ncode)
                },
                addForm = syosetu.addForm,
                addFormLoading = syosetu.addFormLoading,
                onLoadAddForm = { syosetu.loadAddBookmarkForm(novel.ncode) },
                onAddBookmark = { form, catId -> syosetu.addBookmarkWithCategory(form, catId) },
                onSetShiori = { ep ->
                    syosetu.bookmarks.firstOrNull { it.url == novel.url }
                        ?.let { bm -> syosetu.updateShioriManual(bm, ep) }
                },
                onEpisodeCountKnown = { count -> syosetu.setEpisodeCount(novel.ncode, count) },
                onBack = {
                    syosetu.closeDetail()
                    router.pop()
                },
                // Same key the reader gets for this novel — one set of files.
                onOpenXlateFiles = { router.push(Route.XlateFiles(novel.url, novel.title)) },
                onOpenReader = { chapters, startAt ->
                    readerVm.open(
                        ReaderTarget(
                            seriesTitle = novel.title,
                            seriesUrl = novel.url,
                            chapters = chapters,
                            startIndex = startAt.coerceAtLeast(0),
                            meta = novel.toBookMeta()
                        )
                    )
                    router.push(Route.Reader)
                }
            )
        }

        is Route.SyosetuLibrary -> SyosetuBookmarksScreen(
            bookmarks = syosetu.bookmarks,
            category = route.category,
            onOpenNovel = { novel ->
                syosetu.openDetail(novel)
                router.push(Route.SyosetuDetail(novel.url))
            },
            categories = syosetu.categories,
            onChangeCategory = { bm, catId ->
                if (bm.userfavId.isNotBlank()) syosetu.moveBookmark(bm.userfavId, catId)
            },
            onRemove = { bm ->
                if (bm.userfavId.isNotBlank()) syosetu.removeBookmark(bm.userfavId)
            },
            onBack = { router.pop() },
            nsfwUnlocked = app.nsfwUnlocked,
            hiddenCategories = app.hiddenSyosetuCats
        )

        is Route.KakuyomuLibrary -> KakuyomuBookmarksScreen(
            bookmarks = kakuyomu.bookmarks,
            onOpenWork = { work ->
                kakuyomu.openDetail(work)
                router.push(Route.KakuyomuDetail(work.id))
            },
            onBack = { router.pop() },
            categories = kakuyomu.categories,
            categoryId = route.categoryId,
            onMove = { workId, catId -> kakuyomu.moveToCategory(workId, catId) },
            onCreateAndMove = { workId, name ->
                kakuyomu.addCategory(name)
                val created = kakuyomu.categories.cats.lastOrNull()
                if (created != null) kakuyomu.moveToCategory(workId, created.id)
            },
            nsfwUnlocked = app.nsfwUnlocked
        )

        is Route.Categories -> CategoriesScreen(
            site = route.site,
            syosetuCategories = syosetu.categories,
            onBack = { router.pop() },
            onEditCategories = {
                // No standalone editor URL exists (verified the hard way:
                // /favnovelmain/editcategory/ 404s with a live session).
                // Per Syosetu's help, category names are edited from the
                // 「カテゴリ名編集」 control at the top of the bookmark list.
                router.push(
                    Route.EditLists(
                        url = "https://syosetu.com/favnovelmain/list/",
                        title = t("Edit 分類", "分類編集")
                    )
                )
            }
        )

        Route.SyosetuLogin -> SyosetuLoginScreen(
            onLoggedIn = {
                syosetu.onLoggedIn()
                router.pop()
            },
            onCancel = { router.pop() }
        )

        Route.KakuyomuLogin -> KakuyomuLoginScreen(
            onLoggedIn = {
                kakuyomu.onLoggedIn()
                router.pop()
            },
            onCancel = { router.pop() }
        )

        Route.AlpLogin -> AlphaPolisLoginScreen(
            onLoggedIn = {
                alp.onLoggedIn()
                router.replace(Route.Settings)
            },
            onCancel = { router.pop() }
        )

        is Route.LocalSeries -> LocalSeriesScreen(
            libraryId = route.libraryId,
            seriesId = route.seriesId,
            onBack = { router.pop() },
            onOpenBook = { router.push(Route.LocalDetail(it.id)) },
            onOpenReader = { target ->
                readerVm.open(target)
                router.push(Route.Reader)
            },
            onOpenXlateFiles = { key, title -> router.push(Route.XlateFiles(key, title)) }
        )

        is Route.LocalDetail -> LocalBookDetail(
            bookId = route.bookId,
            onBack = { router.pop() },
            onOpenReader = { target ->
                readerVm.open(target)
                router.push(Route.Reader)
            },
            onOpenSeries = { sid ->
                val libId = app.activeSite.removePrefix("local:")
                router.push(Route.LocalSeries(libraryId = libId, seriesId = sid))
            }
        )

        is Route.AlpDetail -> {
            val w = alp.selected
            if (w != null) AlphaPolisDetailScreen(
                work = w,
                bookmarked = alp.bookmarks.any { it.id == w.id },
                onToggleBookmark = { alp.toggleBookmark(it) },
                readPos = alp.readPosOf(w.id),
                onSetReadPos = { n -> alp.setReadPos(w.id, n) },
                categories = alp.categories,
                viewerToc = alp.viewerTocOf(w.url),
                onMove = { workId, catId -> alp.moveToCategory(workId, catId) },
                onCreateAndMove = { workId, name ->
                    alp.addCategory(name)
                    val created = alp.categories.cats.lastOrNull()
                    if (created != null) alp.moveToCategory(workId, created.id)
                },
                // Same key the reader gets for this work — one set of files.
                onOpenXlateFiles = { router.push(Route.XlateFiles(w.url, w.title)) },
                onOpenReader = { chapters, startAt ->
                    readerVm.open(
                        ReaderTarget(
                            seriesTitle = w.title,
                            seriesUrl = w.url,
                            chapters = chapters,
                            startIndex = startAt.coerceAtLeast(0),
                            meta = null
                        )
                    )
                    router.push(Route.Reader)
                },
                onBack = {
                    alp.closeDetail()
                    router.pop()
                }
            )
        }

        Route.Home -> when {
            // Local Library (v3.0): libraries appear as "local:<libId>" sites.
            app.activeSite.startsWith("local:") -> LocalLibraryHome(
                libraryId = app.activeSite.removePrefix("local:"),
                activeSite = app.activeSite,
                onSwitchSite = { app.switchSite(it) },
                onOpenSettings = { app.openSettings("local") },
                onCheckUpdate = { app.checkForAppUpdate(context, manual = true) },
                onOpenBook = { book ->
                    router.push(Route.LocalDetail(book.id))
                },
                onOpenSeries = { sid ->
                    router.push(
                        Route.LocalSeries(
                            libraryId = app.activeSite.removePrefix("local:"), seriesId = sid
                        )
                    )
                },
                onOpenCategories = {
                    router.push(Route.Categories(app.activeSite))
                }
            )
            app.activeSite == "syosetu" -> SyosetuHome(
                activeSite = app.activeSite,
                onSwitchSite = { app.switchSite(it) },
                onOpenSettings = { app.openSettings("syosetu") },
                onCheckUpdate = { app.checkForAppUpdate(context, manual = true) },
                onOpenNovel = { novel ->
                    syosetu.openDetail(novel)
                    router.push(Route.SyosetuDetail(novel.url))
                },
                onOpenDiscover = { router.push(Route.Discover) },
                loggedIn = syosetu.loggedIn,
                bookmarks = syosetu.bookmarks,
                // R18 remembered prefs only take effect while unlocked.
                r18Enabled = syosetu.r18 && app.nsfwUnlocked,
                enabledSubsites = syosetu.subsites,
                onOpenBookmarks = { cat -> router.push(Route.SyosetuLibrary(cat)) },
                onOpenCategories = { router.push(Route.Categories("syosetu")) },
                nsfwUnlocked = app.nsfwUnlocked,
                onToggleNsfw = { toggleNsfw() },
                hiddenCategories = app.hiddenSyosetuCats,
                categories = syosetu.categories,
                onChangeCategory = { bm, catId ->
                    if (bm.userfavId.isNotBlank()) syosetu.moveBookmark(bm.userfavId, catId)
                },
                onRemoveBookmark = { bm ->
                    if (bm.userfavId.isNotBlank()) syosetu.removeBookmark(bm.userfavId)
                },
                isRefreshing = syosetu.syncing,
                onRefresh = { syosetu.syncNow() }
            )

            app.activeSite == "kakuyomu" -> KakuyomuHome(
                activeSite = app.activeSite,
                onSwitchSite = { app.switchSite(it) },
                onOpenSettings = { app.openSettings("kakuyomu") },
                onCheckUpdate = { app.checkForAppUpdate(context, manual = true) },
                onOpenWork = { work ->
                    kakuyomu.openDetail(work)
                    router.push(Route.KakuyomuDetail(work.id))
                },
                onOpenDiscover = { router.push(Route.Discover) },
                // R18 remembered prefs only take effect while unlocked
                // (isSexual rows default-hide otherwise).
                r18Enabled = kakuyomu.r18 && app.nsfwUnlocked,
                bookmarks = kakuyomu.bookmarks,
                categories = kakuyomu.categories,
                onOpenBookmarks = { catId -> router.push(Route.KakuyomuLibrary(catId)) },
                onOpenCategories = { router.push(Route.Categories("kakuyomu")) },
                loggedIn = kakuyomu.loggedIn,
                nsfwUnlocked = app.nsfwUnlocked,
                onToggleNsfw = { toggleNsfw() },
                onMove = { workId, catId -> kakuyomu.moveToCategory(workId, catId) },
                onCreateAndMove = { workId, name ->
                    kakuyomu.addCategory(name)
                    val created = kakuyomu.categories.cats.lastOrNull()
                    if (created != null) kakuyomu.moveToCategory(workId, created.id)
                },
                isRefreshing = kakuyomu.syncing,
                onRefresh = { kakuyomu.syncBookmarks() }
            )

            app.activeSite == "alphapolis" -> AlphaPolisHome(
                activeSite = app.activeSite,
                onSwitchSite = { app.switchSite(it) },
                onOpenSettings = { app.openSettings("alphapolis") },
                onCheckUpdate = { app.checkForAppUpdate(context, manual = true) },
                onOpenWork = { w ->
                    alp.openDetail(w)
                    router.push(Route.AlpDetail(w.id))
                },
                onOpenDiscover = { router.push(Route.Discover) },
                nsfwUnlocked = app.nsfwUnlocked,
                onToggleNsfw = { toggleNsfw() },
                bookmarks = alp.bookmarks,
                onToggleBookmark = { w -> alp.toggleBookmark(w) },
                readPosById = { id -> alp.readPosOf(id) },
                categories = alp.categories,
                onOpenCategories = { router.push(Route.Categories("alphapolis")) },
                isRefreshing = alp.syncing,
                onRefresh = { alp.syncBookmarks() },
                loggedIn = alp.loggedIn,
                syncStatus = alp.status
            )

            else -> {
                if (nu.chapterFetchQueue.isNotEmpty()) {
                    SeriesChapterFetcher(
                        queue = nu.chapterFetchQueue,
                        onFinished = { title, ok -> nu.onChapterFetchFinished(title, ok) }
                    )
                }
                // Site switcher libraries (Wayne, 2026-10-21): each library is
                // a site in the dropdown. Read at composition.
                val switcherLibraries = remember(app.activeSite) {
                    runCatching { LocalLibraryStore.libraries(context).map { it.id to it.name } }
                        .getOrDefault(emptyList())
                }
                NovelListScreen(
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
                    onListsLoaded = { parsed -> nu.onListsLoaded(parsed) },
                    onRssUrlFound = { url -> nu.onRssUrlFound(url) },
                    onReadFeedFound = { url -> nu.onReadFeedFound(url) },
                    onOpenSearch = { router.push(Route.Search) },
                    onOpenDiscover = { router.push(Route.Discover) },
                    activeSite = app.activeSite,
                    onSwitchSite = { app.switchSite(it) },
                    // The switcher's libraries, read at composition as the
                    // menu always did, and its "New library…" action.
                    localLibraries = switcherLibraries,
                    onNewLibrary = {
                        val lib = LocalLibraryStore.addLibrary(context, t("New Library", "新しいライブラリ"))
                        app.switchSite("local:${lib.id}")
                    },
                    onOpenSettings = { app.openSettings("nu") },
                    onCheckUpdate = { app.checkForAppUpdate(context, manual = true) },
                    onEditLists = { router.push(Route.EditLists()) },
                    onSaveListOptions = { newNotifyOff, newUpdateOff ->
                        nu.saveListOptions(newNotifyOff, newUpdateOff)
                    },
                    onLastReads = { incoming -> nu.mergeIncomingLastReads(incoming) },
                    nsfwUnlocked = app.nsfwUnlocked,
                    onToggleNsfw = { toggleNsfw() },
                    hiddenLists = app.hiddenLists,
                    onHiddenLists = { app.updateHiddenLists(it) },
                    pauseLocalCovers = app.syncStatus.startsWith("Running") ||
                        app.syncStatus.startsWith("Lists") ||
                        app.syncStatus.startsWith("Covers") ||
                        app.syncStatus.startsWith("Chapters") ||
                        app.syncStatus.contains("waiting") ||
                        app.syncStatus.contains("resuming")
                )
            }
        }

        is Route.NuDetail -> {
            val novel = selectedWithCover
            if (novel != null) NovelDetailScreen(
                novel = novel,
                lastRead = nu.lastRead[novel.title],
                notifyOn = novel.title !in nu.seriesNotifyOff,
                availableLists = nu.readingLists,
                onMarkRead = { nu.markAsRead(novel.title) },
                onSetLastRead = { chapter, url, read ->
                    nu.setLastRead(novel.title, chapter, url, read)
                },
                onToggleNotify = { nu.toggleSeriesNotify(novel.title) },
                onCoverFound = { url -> nu.rememberCover(novel.title, url) },
                onOpenReader = { chapters, startAt, meta ->
                    readerVm.open(
                        ReaderTarget(
                            seriesTitle = novel.title,
                            seriesUrl = novel.seriesUrl,
                            chapters = chapters,
                            startIndex = if (startAt >= 0) startAt else 0,
                            meta = meta
                        )
                    )
                    router.push(Route.Reader)
                },
                onBackClick = {
                    nu.closeDetail()
                    router.pop()
                }
            )
        }
    }

    // The challenge pane rides above whatever screen is showing.
    cfChallenge?.let { challenge ->
        ChallengeOverlay(
            challenge = challenge,
            onSolved = { SiteClient.clearCloudflare(challenge.site) }
        )
    }

    // Unlock attempted with no lockscreen credential at all.
    if (app.needsDeviceLock) {
        NeedsDeviceLockDialog(onDismiss = { app.dismissNeedsDeviceLock() })
    }

    // In-app update prompt (and its download-progress state). Ignore stays
    // quiet for this release; Download gates on the install permission,
    // then hands to the foreground service + system install sheet.
    if (UpdateState.info != null || UpdateState.phase.isNotBlank()) {
        UpdateDialog(
            currentVersion = installedVersion(context),
            onIgnore = { app.ignoreUpdate() },
            onDownload = { ctx ->
                if (canRequestInstalls(ctx)) app.startUpdate(ctx)
                else installPermGate = true
            }
        )
    }
    if (installPermGate) {
        InstallPermissionDialog(
            onOpenSettings = {
                installPermGate = false
                installPermReturn.launch(unknownSourcesIntent(context))
            },
            onCancel = { installPermGate = false }
        )
    }

    // First start after an in-place update: what changed, with OK.
    if (showChangelog) {
        ChangelogDialog(
            currentVersion = installedVersion(context),
            onSawIt = { showChangelog = false }
        )
    }
    }
}

@Preview(showBackground = true)
@Composable
fun NovelAppPreview() {
    NovelNotifierTheme(mode = THEME_SYSTEM) {
        NovelApp()
    }
}
