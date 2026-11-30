package com.patchscratch.novelnotifier

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.io.File
import java.util.UUID

/**
 * The one door every translation write uses to tell the sync journal what
 * changed (Batch 4). The journal names things by their LOCAL key — a site
 * series URL, a library book id, a lock file's series key — and the LAN API
 * turns those into device-independent ones when it answers a pull.
 *
 * [origin] is the client that made the change: this device by default, or
 * the peer whose change was just applied here, so that its own pull skips
 * it. A journal that fails is logged and forgotten: it must never take a
 * translation write down with it.
 */
object TranslationSyncLog {
    private const val PREFS = "novel_prefs"
    private const val CLIENT = "sync_client_id"

    @Volatile private var cached: SyncJournal? = null

    private fun journal(context: Context): SyncJournal = cached ?: synchronized(this) {
        cached ?: SyncJournal(File(context.filesDir, "sync/journal.jsonl")).also { cached = it }
    }

    /** The journal itself, for the LAN API's pull (TranslationSyncService pages it). */
    fun journalOf(context: Context): SyncJournal = journal(context.applicationContext)

    /** This device's sync identity: random, stable, and never restored from a backup. */
    fun clientId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(CLIENT, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(CLIENT, id).apply()
        return id
    }

    /** A site book's chapter changed; the series URL and chapter URL are its key. */
    fun site(context: Context, seriesUrl: String, chapterUrl: String, origin: String? = null) =
        note(context, origin, "site", SyncJournal.key("series" to seriesUrl, "chapter" to chapterUrl))

    /** A library book's chapter changed, by the book's id on this device. */
    fun library(context: Context, bookId: String, chapterIndex: Int, origin: String? = null) =
        note(context, origin, "library", SyncJournal.key("book" to bookId, "chapter" to chapterIndex))

    /** [seriesKey] blank = the global layer. */
    fun lock(context: Context, seriesKey: String, name: String, origin: String? = null) =
        note(context, origin, "lock", SyncJournal.key("series" to seriesKey.ifBlank { null }, "name" to name))

    // --- the one-time bootstrap ---------------------------------------------

    /** Int: which bootstrap rule has run here. */
    private const val BOOTSTRAP = "sync_bootstrap"
    /** The first rule's flag, which named tracked series only; retired by version 2. */
    private const val BOOTSTRAP_V1 = "sync_bootstrapped"
    private const val BOOTSTRAP_VERSION = 3

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * A device that translated before sync existed holds changes no journal
     * ever saw. Name them once, so that another device can learn of them:
     * every library sidecar, every lock file, and every stored chapter that
     * carries a translation (Wayne, 2026-11-29: everything the phone has).
     *
     * A stored book and a lock folder are named by a hash, so the walk needs
     * each series' key from somewhere: the series the app tracks (its NU
     * lists and the three JP sites' bookmarks), a stored ToC, a library
     * series or volume, or a store's own note (SeriesNames). Books and
     * folders none of those put a name to are counted in the log, each book
     * by the first chapter it holds, not guessed at: a store resolves their
     * series again, and they are named then ([attributed]). A series the
     * walk did name is noted, so that the first screen to resolve it does
     * not name it all again.
     *
     * Runs once per install for each rule; a run that fails is simply tried
     * again at the next start. Version 1 named tracked series only; 2 named
     * everything, but named a series again when a screen first resolved it,
     * and could only count the books it could not put a name to; 3 does
     * neither.
     */
    fun bootstrap(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getInt(BOOTSTRAP, 0) >= BOOTSTRAP_VERSION) return
        val started = android.os.SystemClock.elapsedRealtime()
        var named = 0
        try {
            val dir = LocalTranslationStore.dir(app)
            TranslationSidecar.books(dir).forEach { bookId ->
                TranslationSidecar.chapters(dir, bookId).forEach { chapter ->
                    library(app, bookId, chapter); named++
                }
            }
            // The global lock files belong to no series.
            val walk = EpubStore.StoredWalk(app)
            named += nameSeries(app, walk, "")
            // A series noted while the walk runs (the user is reading) is
            // picked up by the next look.
            val tracked = seriesKeys(app)
            val done = mutableSetOf<String>()
            val withSomething = mutableSetOf<String>()
            while (true) {
                val fresh = (tracked + SeriesNames.known(app).values).filter { it.isNotBlank() && it !in done }
                if (fresh.isEmpty()) break
                done += fresh
                fresh.forEach { key ->
                    // What this series holds is named here and now: note it,
                    // so that the first screen to resolve it does not name
                    // it all again.
                    if (nameSeries(app, walk, key) > 0) { withSomething += key; SeriesNames.note(app, key) }
                }
            }
            prefs.edit().putInt(BOOTSTRAP, BOOTSTRAP_VERSION).remove(BOOTSTRAP_V1).apply()
            // Library series and volumes count as known here too: reading a
            // library volume saves its chapter into the site store under
            // the series' key. Those copies carry no translation — library
            // translations live in the sidecars — so they are not opened.
            val stray = walk.unattributed(done)
            DebugLog.log(
                "SYNC", "bootstrap v$BOOTSTRAP_VERSION: named $named translations and lock files " +
                    "(${withSomething.size} series hold them, of ${done.size} known) — not named: " +
                    "${stray.size} stored books and ${XlateStack.unattributedLockDirs(app, done)} lock folders " +
                    "of no known series" +
                    (if (stray.isEmpty()) "" else " — " + stray.take(6).joinToString("; ")) +
                    " — in ${android.os.SystemClock.elapsedRealtime() - started} ms"
            )
        } catch (e: Exception) {
            // The version stays behind: the next start tries again.
            DebugLog.log("SYNC", "bootstrap failed after $named: ${e.message}", e)
        }
    }

    /**
     * A store just resolved [key] for the first time on this install. Once
     * the bootstrap has run, what that series holds would wait for a next
     * bootstrap that never comes: name it now. Before it has run there is
     * nothing to do — its last look at the noted names picks the series up.
     */
    fun attributed(context: Context, key: String) {
        val app = context.applicationContext
        if (app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(BOOTSTRAP, 0) < BOOTSTRAP_VERSION) return
        scope.launch { runCatching { nameSeries(app, EpubStore.StoredWalk(app), key) } }
    }

    /** What one series holds that sync should know of: stored chapters with a translation, and its lock files. */
    private fun nameSeries(context: Context, walk: EpubStore.StoredWalk, key: String): Int {
        var named = 0
        if (!TranslationKeys.isLibrary(key)) {
            for (book in walk.booksOf(key)) {
                for (doc in EpubStore.readAllChapterDocs(book)) {
                    if (doc.translation != null) { site(context, key, doc.url); named++ }
                }
            }
        }
        XlateStack.lockFilesPresent(context, key).forEach { lock(context, key, it); named++ }
        return named
    }

    /**
     * Whether this device knows a site series: it tracks it, has stored a
     * chapter of it, noted its key, or holds a lock folder for it. Sync
     * creates nothing for a series the device does not have.
     */
    fun knowsSite(context: Context, url: String): Boolean {
        if (url.isBlank()) return false
        val hash = SeriesNameIndex.hashOf(url)
        if (File(XlateStack.dir(context), hash).isDirectory) return true
        if (hash in SeriesNames.known(context)) return true
        if (EpubStore.StoredWalk(context).booksOf(url).isNotEmpty()) return true
        return url in seriesKeys(context)
    }

    /**
     * Every series key the app can name without a note: the site series it
     * tracks (under the URL the reader opens them by), those with a stored
     * ToC, and every library series and volume.
     */
    private fun seriesKeys(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nu = runCatching { loadListSnapshot(context).novelsByList.values.flatten().map { it.seriesUrl } }
        val syosetu = runCatching { loadSyosetuBookmarks(context).map { it.url } }
        val kakuyomu = runCatching { loadKakuyomuBookmarks(prefs).map { it.url } }
        val alp = runCatching { loadAlpBookmarks(prefs).map { it.url } }
        val tocs = runCatching { ReaderTocStore.seriesKeys(context.filesDir) }.getOrDefault(emptyList())
        val site = listOf(nu, syosetu, kakuyomu, alp).flatMap { it.getOrDefault(emptyList()) } + tocs
        val library = LocalLibraryStore.seriesList(context).map { TranslationKeys.librarySeries(it.id) } +
            LocalLibraryStore.indexRows(context).map { TranslationKeys.libraryVolume(it.optString("id")) }
        return (site + library).filter { it.isNotBlank() }.toSet()
    }

    private fun note(context: Context, origin: String?, kind: String, key: JSONObject) {
        try {
            val app = context.applicationContext
            journal(app).append(origin ?: clientId(app), kind, key)
        } catch (e: Exception) {
            DebugLog.log("SYNC", "journal append failed: ${e.message}")
        }
    }
}
