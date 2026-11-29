package com.patchscratch.novelnotifier

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.edit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Syosetu workspace state (Phase 4b): bookmark store, renamed 分類
 * categories, sync status, login/R18 toggles — plus the bookmark-page sync
 * and しおり helpers, moved verbatim from NovelApp's local functions.
 */
class SyosetuViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)

    var loggedIn by mutableStateOf(prefs.getBoolean("syosetu_logged_in", false))
        private set
    var r18 by mutableStateOf(prefs.getBoolean("syosetu_r18", false))
        private set

    /** Which R18 sisters are visible (nocgenre 1/2/3); all on by default. */
    var subsites by mutableStateOf(
        prefs.getStringSet("syosetu_subsites", setOf("1", "2", "3"))
            ?.mapNotNull { it.toIntOrNull() }?.toSet() ?: setOf(1, 2, 3)
    )
        private set

    var bookmarks by mutableStateOf<List<SyosetuBookmark>>(emptyList())
        private set
    var categories by mutableStateOf<List<SyosetuCategory>>(emptyList())
        private set
    var status by mutableStateOf("")
    /** Pull-to-refresh spinner state (home panel sync). */
    var syncing by mutableStateOf(false)
        private set

    /** Payload for the open detail screen (Route.SyosetuDetail). */
    var selected by mutableStateOf<SyosetuNovel?>(null)
        private set

    init {
        // Same trigger as the old LaunchedEffect(syosetuLoggedIn), which
        // fired on first composition too: refresh + feed poll when logged in.
        if (loggedIn) viewModelScope.launch { resyncAndPollFeeds() }
    }

    /**
     * Shared bookmark-page sync: reads the (possibly renamed) category
     * selector, then fetches each category with bookmarks so rows carry the
     * user's real category names — the drawer lists them like NU lists.
     * Falls back to plain single-page parsing when no selector is found.
     */
    private suspend fun syncBookmarkPage(html: String): List<SyosetuBookmark> {
        if (html.isBlank()) return emptyList()
        val cats = parseSyosetuCategories(html)
        if (cats.isEmpty()) return parseSyosetuBookmarks(html)
        withContext(Dispatchers.IO) { saveSyosetuCategories(getApplication(), cats) }
        DebugLog.log("SYOSETU", "categories: " + cats.joinToString { c -> c.name + "(" + c.count + ")" })
        val rows = mutableListOf<SyosetuBookmark>()
        cats.filter { it.count > 0 }.forEach { c ->
            val page = fetchSyosetuWithSession(
                "https://syosetu.com/favnovelmain/list/?nowcategory=" + c.id + "&order=updated_at"
            )
            if (page.isNotBlank()) rows += parseSyosetuBookmarks(page, c.name)
        }
        // Nothing per-category (selector with all-zero counts / a redesign)
        // → keep the plain page's rows.
        val final = rows.ifEmpty { parseSyosetuBookmarks(html) }
        // Enrich the category list with every renamed name from ONE
        // settings page (its select lists all 分類; the list page's
        // selector only shows categories that hold bookmarks).
        final.firstOrNull { it.userfavId.isNotBlank() }?.let { first ->
            try {
                val page = fetchSyosetuWithSession(
                    "https://syosetu.com/favnovelmain/updateinput/useridfavncode/" + first.userfavId + "/"
                )
                parseSyosetuBookmarkSettings(page)?.categoryNames?.takeIf { it.isNotEmpty() }?.let { names ->
                    val merged = names.map { (id, name) ->
                        val known = cats.firstOrNull { it.id == id }
                        SyosetuCategory(id, name, known?.count ?: 0)
                    }
                    withContext(Dispatchers.IO) { saveSyosetuCategories(getApplication(), merged) }
                }
            } catch (e: Exception) {
                DebugLog.log("SYOSETU", "category name enrichment skipped", e)
            }
        }
        return final
    }

    private companion object {
        const val LIST_URL = "https://syosetu.com/favnovelmain/list/"
    }

    /**
     * The site bounced a logged-in request to its login page: the saved
     * session is dead (Kakuyomu's rule — the site decides, never the saved
     * flag). The cached bookmarks stay readable; nothing syncs again until
     * the user signs in, and every surface that keys off [loggedIn] now
     * offers the login instead of a "Log out" button.
     */
    private fun onSessionExpired() {
        DebugLog.log("SYOSETU", "session expired — marked logged out; ${bookmarks.size} cached bookmarks kept")
        loggedIn = false
        prefs.edit { putBoolean("syosetu_logged_in", false) }
        status = t(
            "Session expired — log in again to sync your bookmarks.",
            "セッションの有効期限が切れました — 再ログインするとブックマークを同期します。"
        )
    }

    /**
     * A page that answered but yielded no rows: log enough structure to
     * repair the parser without a second trip to the device. Japanese text
     * folds to '~' (bookmark titles stay out of the log); markup is ASCII
     * and survives intact.
     */
    private fun logEmptyBookmarkPage(html: String) {
        val anchors = Regex("""<a [^>]*href="[^"]*ncode\.syosetu\.com/n[0-9a-z]+/?"[^>]*>""")
            .findAll(html).toList()
        val classes = Regex("""class="([^"]+)"""").findAll(html)
            .flatMap { it.groupValues[1].split(Regex("\\s+")).asSequence() }
            .filter {
                it.startsWith("c-up-") || it.startsWith("p-up-") ||
                    it.contains("bookmark") || it.contains("favnovel")
            }
            .distinct().take(60).joinToString(" ")
        DebugLog.log(
            "SYOSETU",
            "0 rows from a ${html.length}-char page: ncode anchors=${anchors.size}; classes: $classes"
        )
        anchors.take(3).forEachIndexed { i, m ->
            val ctx = html.substring(
                maxOf(0, m.range.first - 220),
                minOf(m.range.last + 1 + 260, html.length)
            )
            DebugLog.log("SYOSETU", "anchor#$i: " + ctx.replace(Regex("[^\\x20-\\x7E]+"), "~"))
        }
    }

    suspend fun resyncBookmarks() {
        bookmarks = withContext(Dispatchers.IO) { loadSyosetuBookmarks(getApplication()) }
        categories = withContext(Dispatchers.IO) { loadSyosetuCategories(getApplication()) }
        try {
            val page = fetchSyosetuSessionPage(LIST_URL)
            if (page.loginRequired) {
                onSessionExpired()
                return
            }
            val html = page.html
            // Offline / an HTTP error: nothing was read — the cache stands.
            if (html.isBlank()) return
            var fresh = syncBookmarkPage(html)
            if (fresh.isEmpty()) logEmptyBookmarkPage(html)
            // B2 unread parity: fill episode counts from the series caches
            // (the bookmark page carries none) so home badges have a total.
            fresh = withContext(Dispatchers.IO) {
                fresh.map { bm ->
                    if (bm.episodeCount == 0) {
                        val cached = loadSyosetuSeries(getApplication(), bm.ncode, "", allowStale = true)
                        val n = cached?.novel?.episodeCount ?: 0
                        if (n > 0) bm.copy(episodeCount = n) else bm
                    } else bm
                }
            }
            if (fresh.isNotEmpty()) {
                withContext(Dispatchers.IO) { saveSyosetuBookmarks(getApplication(), fresh) }
                bookmarks = fresh
            }
            // reload AFTER the sync — it enriches categories.json with every
            // renamed 分類 from the settings page
            categories = withContext(Dispatchers.IO) { loadSyosetuCategories(getApplication()) }
        } catch (e: Exception) {
            DebugLog.log("SYOSETU", "bookmark refresh skipped", e)
        }
    }

    /** The old LaunchedEffect(syosetuLoggedIn) body: refresh, then poll
     *  author-Atom feeds (NU parity) so baselines see fresh rows. */
    suspend fun resyncAndPollFeeds() {
        resyncBookmarks()
        try {
            ensureChapterChannel(getApplication())
            val updates = SyosetuFeeds.pollBookmarks(getApplication(), bookmarks)
            // SFW: hidden 分類 never notify. Unlock state is in-memory and
            // polls run in the background (locked), so hidden = never.
            val hiddenCats = loadIdSet(prefs, "syosetu_hidden_cats")
            val visible = if (hiddenCats.isEmpty()) updates
            else updates.filter { u ->
                bookmarks.none { bm -> bm.title == u.novel.title && bm.category in hiddenCats }
            }
            if (visible.isNotEmpty()) {
                postChapterNotifications(getApplication(), visible)
                DebugLog.log("SYOSETU", "posted ${visible.size} update notifications (${updates.size - visible.size} hidden)")
            }
        } catch (e: Exception) {
            DebugLog.log("SYOSETU", "feed poll skipped", e)
        }
    }

    /** Settings ⋮ Sync now + home pull-to-refresh (verbose diagnostics). */
    fun syncNow() {
        viewModelScope.launch {
            status = "Syncing bookmarks…"
            syncing = true
            try {
                val page = fetchSyosetuSessionPage(LIST_URL)
                if (page.loginRequired) {
                    onSessionExpired()
                    return@launch
                }
                val html = page.html
                if (html.isBlank()) {
                    // Offline / an HTTP error — not a statement about the
                    // account, so say what actually happened.
                    status = t(
                        "Couldn't reach syosetu.com — try again.",
                        "syosetu.comに接続できませんでした — 再試行してください。"
                    )
                    return@launch
                }
                val found = syncBookmarkPage(html)
                if (found.isNotEmpty()) {
                    withContext(Dispatchers.IO) { saveSyosetuBookmarks(getApplication(), found) }
                    bookmarks = found
                    status = "Synced ${found.size} bookmarked novels"
                    DebugLog.log("SYOSETU", "bookmark sync: ${found.size} rows")
                } else {
                    // The page answered without a login bounce, so this IS
                    // the account's list (it used to be reported as "check
                    // you are logged in" — a guess that hid expired sessions).
                    status = t(
                        "No bookmarks found on this account.",
                        "このアカウントにブックマークはありません。"
                    )
                    logEmptyBookmarkPage(html)
                }
            } catch (e: Exception) {
                status = "Sync failed: ${e.message}"
                DebugLog.log("SYOSETU", "bookmark sync failed", e)
            } finally {
                syncing = false
            }
        }
    }

    fun onLoggedIn() {
        loggedIn = true
        prefs.edit { putBoolean("syosetu_logged_in", true) }
        status = "Logged in to Syosetu"
        // The old LaunchedEffect(syosetuLoggedIn) re-fired on this change.
        viewModelScope.launch { resyncAndPollFeeds() }
    }

    fun openDetail(novel: SyosetuNovel) {
        selected = novel
    }

    fun closeDetail() {
        selected = null
    }

    fun onLoggedOut() {
        loggedIn = false
        bookmarks = emptyList()
        prefs.edit { putBoolean("syosetu_logged_in", false) }
    }

    fun updateR18(on: Boolean) {
        r18 = on
        prefs.edit { putBoolean("syosetu_r18", on) }
    }

    fun updateSubsites(set: Set<Int>) {
        subsites = set
        prefs.edit { putStringSet("syosetu_subsites", set.map { it.toString() }.toSet()) }
    }

    // --- detail / grid write-backs -------------------------------------------

    fun moveBookmark(userfavId: String, catId: Int) {
        viewModelScope.launch {
            status = "Moving bookmark…"
            val ok = syosetuMoveBookmarkCategory(userfavId, catId)
            status = if (ok) "Bookmark moved" else "Move failed — try again"
            if (ok) resyncBookmarks()
        }
    }

    fun removeBookmark(userfavId: String) {
        viewModelScope.launch {
            status = "Removing bookmark…"
            val ok = syosetuDeleteBookmark(userfavId)
            status = if (ok) "Bookmark removed" else "Remove failed — try again"
            if (ok) resyncBookmarks()
        }
    }

    // --- detail-screen bookmarking (★ button, NU CHANGE-LIST parity) --------

    /** The open detail's ★-modal payload (分類 ids+names, token, defaults). */
    var addForm by mutableStateOf<SyosetuAddBookmarkForm?>(null)
        private set
    var addFormLoading by mutableStateOf(false)
        private set

    /** Fetch the novel page once so the picker can offer the site's 分類 ids. */
    fun loadAddBookmarkForm(ncode: String) {
        if (addFormLoading) return
        viewModelScope.launch {
            addFormLoading = true
            addForm = null
            try {
                val html = fetchSyosetuWithSession("https://ncode.syosetu.com/${ncode.lowercase()}/")
                val parsed = parseSyosetuAddBookmarkForm(html)
                // Step 2 of the site's own flow: the addajax payload carries
                // the 分類 list, a FRESH token, and the novel's ids — the
                // page's select is JS-filled and always empty in raw HTML.
                addForm = parsed?.let { fetchSyosetuBookmarkPayload(it) }?.takeIf {
                    it.freshToken.isNotBlank()
                }
                if (addForm == null) {
                    status = t("Could not read the bookmark form — try again", "ブックマークフォームを読めませんでした — 再試行してください")
                } else if (addForm!!.categories.isEmpty()) {
                    status = t("Log in from Settings to bookmark on Syosetu.", "設定からログインするとSyosetuでブックマークできます。")
                }
            } catch (e: Exception) {
                DebugLog.log("SYOSETU", "add-form fetch failed", e)
                status = t("Could not read the bookmark form — try again", "ブックマークフォームを読めませんでした — 再試行してください")
            } finally {
                addFormLoading = false
            }
        }
    }

    /** ★ with a 分類 choice: add on the site, then pull the master list. */
    fun addBookmarkWithCategory(form: SyosetuAddBookmarkForm, categoryId: Int) {
        viewModelScope.launch {
            status = t("Adding bookmark…", "ブックマークを追加中…")
            val ok = syosetuAddBookmark(form, categoryId)
            status = if (ok) t("Bookmarked", "ブックマーク済み") else t("Add failed — try again", "追加に失敗しました — 再試行")
            if (ok) resyncBookmarks()
        }
    }

    /**
     * ★ tap on an already-bookmarked novel. The remove form needs the
     * userfavId; if the bookmark isn't synced yet (just added), sync first.
     */
    fun removeBookmarkByNcode(ncode: String) {
        viewModelScope.launch {
            var bm = bookmarks.firstOrNull { it.ncode.equals(ncode, ignoreCase = true) }
            if (bm == null || bm.userfavId.isBlank()) {
                resyncBookmarks()
                bm = bookmarks.firstOrNull { it.ncode.equals(ncode, ignoreCase = true) }
            }
            if (bm == null || bm.userfavId.isBlank()) {
                status = t("Not in your bookmarks", "ブックマークにありません")
                return@launch
            }
            removeBookmark(bm.userfavId)
        }
    }

    // --- しおり (read position), from the reader callbacks ---------------------

    /** Auto-advance on episode open: no status chatter, silent mirror update. */
    /** B2: home-badge total learned from the detail/API — persist it. */
    fun setEpisodeCount(ncode: String, count: Int) {
        if (count <= 0) return
        // Persist only when a row actually changed. Saving unconditionally
        // wrote whatever the in-memory list held — and after a logout that
        // list is empty, so opening any novel's detail page overwrote the
        // bookmark cache with "[]". A book that isn't bookmarked has
        // nothing to update.
        if (bookmarks.none { it.ncode == ncode }) return
        bookmarks = bookmarks.map { if (it.ncode == ncode) it.copy(episodeCount = count) else it }
        viewModelScope.launch(Dispatchers.IO) { saveSyosetuBookmarks(getApplication(), bookmarks) }
    }

    fun updateShioriAuto(bm: SyosetuBookmark, ep: Int) {
        if (bm.userfavId.isBlank()) return
        viewModelScope.launch {
            // Crash fix (2026-10-16): the auto-しおり fires on every chapter
            // display; offline it threw UnknownHostException out of this
            // un-caught launch and killed the app. Skip silently — the local
            // mirror stays behind, so the next ONLINE display of a later
            // chapter re-fires the advance to the site.
            try {
                val ok = syosetuUpdateShiori(bm.userfavId, ep)
                if (ok) {
                    // keep the local mirror in step so re-composition
                    // doesn't re-fire the same advance
                    mirrorShiori(bm.ncode, ep)
                }
            } catch (e: Exception) {
                DebugLog.log("SYOSETU", "shiori auto skipped (offline?)", e)
            }
        }
    }

    fun updateShioriManual(bm: SyosetuBookmark, ep: Int) {
        if (bm.userfavId.isBlank()) return
        viewModelScope.launch {
            status = "Setting しおり…"
            try {
                val ok = syosetuUpdateShiori(bm.userfavId, ep)
                status = if (ok) "しおり set to episode " + ep else "Set failed — try again"
                if (ok) mirrorShiori(bm.ncode, ep)
            } catch (e: Exception) {
                DebugLog.log("SYOSETU", "shiori manual failed", e)
                status = t("Offline — しおり sets when back online", "オフライン — しおりはオンライン復帰時に設定されます")
            }
        }
    }

    private suspend fun mirrorShiori(ncode: String, ep: Int) {
        bookmarks = bookmarks.map { if (it.ncode == ncode) it.copy(shioriPos = ep) else it }
        withContext(Dispatchers.IO) { saveSyosetuBookmarks(getApplication(), bookmarks) }
    }
}
