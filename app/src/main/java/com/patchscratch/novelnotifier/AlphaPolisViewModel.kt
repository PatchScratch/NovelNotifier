package com.patchscratch.novelnotifier

import android.app.Application
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.core.content.edit
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * AlphaPolis workspace state (B4): local bookmarks + reading positions,
 * both in one JSON pref (`alphapolis_bookmarks`) so they ride device
 * backups. Login/bookshelf sync is the last B4 piece — until then the
 * position is LOCAL_ONLY (the SharedDetail contract's fallback case).
 *
 * Bookmark row shape: {id, title, author, cover, eps, pub, up, genre,
 * intro, tags, rp} — mirrors Kakuyomu's for symmetry.
 */
class AlphaPolisViewModel(app: Application) : AndroidViewModel(app) {

    private val prefs = app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)

    init {
        AlpTocStore.install(app)
    }

    /** Viewer-ToC data for a series (dispOrder + availability per episode). */
    fun viewerTocOf(seriesUrl: String): Map<Long, Pair<Int, Boolean>> =
        AlpTocStore.forSeries(seriesUrl)

    var bookmarks by mutableStateOf(loadAlpBookmarks(prefs))
        private set

    /** Payload for the open detail screen. */
    var selected by mutableStateOf<AlpWork?>(null)
        private set

    // --- login (B4): the cookie jar is the session; this flag only gates UI ---

    var loggedIn by mutableStateOf(
        app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
            .getBoolean("alphapolis_logged_in", false)
    )
        private set

    fun onLoggedIn() {
        loggedIn = true
        prefs.edit { putBoolean("alphapolis_logged_in", true) }
        status = ""
        // A fresh session is the one moment the shelf can be read for sure.
        syncBookmarks()
    }

    fun onLoggedOut() {
        loggedIn = false
        prefs.edit { putBoolean("alphapolis_logged_in", false) }
        status = ""
    }

    fun openDetail(work: AlpWork) { selected = work }
    fun closeDetail() { selected = null }

    fun toggleBookmark(work: AlpWork) {
        val adding = bookmarks.none { it.id == work.id }
        bookmarks = if (adding) listOf(work) + bookmarks else bookmarks.filterNot { it.id == work.id }
        save()
        // Site write-back (the sync doctrine): the site's own add/delete
        // endpoints with the content id — the second id of the URL pair.
        if (loggedIn) {
            viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
                try {
                    val contentId = work.id.substringAfter('/')
                    val ok = alpSetFavorite(contentId, adding, workId = work.id)
                    DebugLog.log("ALP", "site favorite " + (if (adding) "add" else "delete") + " → " + ok)
                } catch (e: Exception) {
                    DebugLog.log("ALP", "site favorite skipped (offline?)", e)
                }
            }
        }
    }

    /**
     * Bookshelf sync (site-native follows): the site's list is master when
     * logged in — local-only rows survive only if just pushed (the Kakuyomu
     * merge rule). Runs once per open when logged in, right after a login,
     * on pull-to-refresh and from Settings → Sync favorites. [quiet] is an
     * automatic run: no status line unless something is wrong.
     *
     * It used to have exactly one caller — pull-to-refresh — and an EMPTY
     * list cannot be pulled, so a device whose cache was empty could never
     * load its bookshelf (tablet, 2026-11-29: 3 favorites on the site, 0 in
     * the app, session alive).
     */
    var syncing by androidx.compose.runtime.mutableStateOf(false)
        private set

    /** The last sync's outcome — shown in Settings and the drawer hint. */
    var status by androidx.compose.runtime.mutableStateOf("")
        private set

    fun syncBookmarks(quiet: Boolean = false) {
        DebugLog.log("ALP", "syncBookmarks() called; quiet=$quiet; loggedIn=$loggedIn")
        viewModelScope.launch(kotlinx.coroutines.Dispatchers.Main) {
            if (!loggedIn) {
                // No session to sync with — say so instead of fetching the
                // login page and reading it as an empty shelf.
                status = t(
                    "Log in from Settings to sync your AlphaPolis favorites.",
                    "設定からログインするとAlphaPolisのお気に入りを同期します。"
                )
                return@launch
            }
            syncing = true
            if (!quiet) status = t("Syncing favorites…", "お気に入りを同期中…")
            try {
                val before = bookmarks
                val shelf = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    fetchAlpShelf()
                }
                when (shelf) {
                    AlpShelf.LoginRequired -> onSessionExpired()
                    is AlpShelf.Unreadable -> status = t(
                        "Couldn't read your AlphaPolis favorites — try again.",
                        "AlphaPolisのお気に入りを読み取れませんでした — 再試行してください。"
                    )
                    is AlpShelf.Works -> if (shelf.works.isEmpty()) {
                        // An empty shelf removes nothing: local rows stay
                        // (they may be favorites pushed from here offline).
                        if (!quiet) status = t(
                            "No favorites on AlphaPolis yet.",
                            "AlphaPolisのお気に入りはまだありません。"
                        )
                    } else {
                        val site = shelf.works
                        // Enrich rows with cached detail where we have it (title-only
                        // rows from the shelf get episode counts for badges).
                        val enriched = site.map { fresh ->
                            bookmarks.firstOrNull { it.id == fresh.id }?.let { local ->
                                if (local.episodeCount > fresh.episodeCount) fresh.copy(
                                    episodeCount = local.episodeCount, lastUpdate = local.lastUpdate
                                ) else fresh
                            } ?: fresh
                        }
                        bookmarks = enriched
                        save()
                        status = t("Synced ${enriched.size} favorites", "${enriched.size}件のお気に入りを同期")
                        DebugLog.log("ALP", "bookshelf sync: ${enriched.size} works")
                        // On-check offline catch-up: series with new episodes that
                        // we already keep offline get a bulk job enqueued (stored
                        // chapters skip instantly; only the new ones fetch).
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { alpOfflineCatchUp(getApplication(), before, enriched) }
                                .onFailure { DebugLog.log("ALP", "offline catch-up skipped", it) }
                        }
                    }
                }
            } catch (e: Exception) {
                DebugLog.log("ALP", "bookshelf sync failed", e)
                status = t("Sync failed — try again.", "同期に失敗しました — 再試行してください。")
            } finally {
                syncing = false
            }
        }
    }

    init {
        // AFTER the `loggedIn` and `syncing` initializers above (init blocks
        // and properties run in order): one quiet sync per open when
        // logged in — the Kakuyomu/Syosetu trigger.
        if (loggedIn) syncBookmarks(quiet = true)
    }

    /**
     * The site bounced the bookshelf to /login: the saved session is dead
     * (Kakuyomu's rule — the site decides, never the saved flag). Cached
     * rows stay readable; nothing syncs until the user signs in again.
     */
    private fun onSessionExpired() {
        DebugLog.log("ALP", "session expired — marked logged out; ${bookmarks.size} cached rows kept")
        loggedIn = false
        prefs.edit { putBoolean("alphapolis_logged_in", false) }
        status = t(
            "Session expired — log in again to sync your favorites.",
            "セッションの有効期限が切れました — 再ログインしてお気に入りを同期してください。"
        )
    }

    fun readPosOf(id: String): Int =
        bookmarks.firstOrNull { it.id == id }?.let { alpRowReadPos(it) } ?: 0

    fun setReadPos(id: String, pos: Int) {
        if (pos <= 0) return
        bookmarks = bookmarks.map {
            if (it.id == id) alpRowWithReadPos(it, pos) else it
        }
        save()
    }

    // --- client-side categories (flat-follow site; Kakuyomu pattern) ------
    // AlphaPolis has no native folders — the app owns the grouping layer,
    // namespaced to this site inside categories.json (see CategoryStore).

    /** Live mirror of the site's category state; mutators persist at once. */
    var categories by mutableStateOf(CategoryStore.load(app, "alphapolis"))
        private set

    private fun saveCats(next: CategoryState) {
        categories = next
        CategoryStore.save(getApplication(), "alphapolis", next)
    }

    fun addCategory(name: String) = saveCats(CategoryStore.add(categories, name))
    fun renameCategory(id: String, name: String) = saveCats(CategoryStore.rename(categories, id, name))
    fun deleteCategory(id: String) = saveCats(CategoryStore.delete(categories, id))
    fun setCategoryHidden(id: String, hidden: Boolean) =
        saveCats(CategoryStore.setHidden(categories, id, hidden))

    fun moveToCategory(workId: String, catId: String?) =
        saveCats(CategoryStore.move(categories, workId, catId))

    fun categoryOf(workId: String): LocalCategory? =
        categories.assign[workId]?.let { id -> categories.cats.firstOrNull { it.id == id } }

    private fun save() {
        prefs.edit { putString("alphapolis_bookmarks", alpBookmarksJson(bookmarks)) }
    }
}

// --- row codec (kept simple: two small helpers, no full data-class field map) --

private const val ALP_RP = "rp"

private fun alpRowReadPos(w: AlpWork): Int = alpExtras[w.id] ?: w.let { 0 }

// In-memory position overlay — the JSON pref is the durable store; this
// map exists only inside the codec below.
private val alpExtras = mutableMapOf<String, Int>()

private fun alpRowWithReadPos(w: AlpWork, pos: Int): AlpWork {
    alpExtras[w.id] = pos
    return w
}

private fun alpBookmarksJson(works: List<AlpWork>): String {
    val arr = JSONArray()
    works.forEach { w ->
        arr.put(JSONObject().apply {
            put("id", w.id); put("title", w.title); put("author", w.author)
            put("cover", w.coverUrl); put("eps", w.episodeCount)
            put("pub", w.publishedAt); put("up", w.lastUpdate)
            put("genre", w.genre); put("intro", w.introduction); put("tags", w.tags)
            put(ALP_RP, alpExtras[w.id] ?: 0)
        })
    }
    return arr.toString()
}

/** Also read by the sync bootstrap (TranslationSyncLog), which must not touch the ViewModel. */
internal fun loadAlpBookmarks(prefs: android.content.SharedPreferences): List<AlpWork> = try {
    val arr = JSONArray(prefs.getString("alphapolis_bookmarks", "[]"))
    (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        val id = o.optString("id")
        if (id.isBlank()) return@mapNotNull null
        alpExtras[id] = o.optInt(ALP_RP)
        AlpWork(
            id = id, title = o.optString("title"), author = o.optString("author"),
            coverUrl = o.optString("cover"), episodeCount = o.optInt("eps"),
            publishedAt = o.optString("pub"), lastUpdate = o.optString("up"),
            genre = o.optString("genre"), introduction = o.optString("intro"),
            tags = o.optString("tags")
        )
    }
} catch (e: Exception) {
    DebugLog.log("ALP", "bookmarks parse failed", e)
    emptyList()
}
