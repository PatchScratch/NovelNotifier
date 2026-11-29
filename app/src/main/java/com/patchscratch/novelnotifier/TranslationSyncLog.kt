package com.patchscratch.novelnotifier

import android.content.Context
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

    fun journalOf(context: Context): SyncJournal = journal(context.applicationContext)

    /** This device's sync identity: random, stable, and never restored from a backup. */
    fun clientId(context: Context): String {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(CLIENT, null)?.let { return it }
        val id = UUID.randomUUID().toString()
        prefs.edit().putString(CLIENT, id).apply()
        return id
    }

    fun site(context: Context, seriesUrl: String, chapterUrl: String, origin: String? = null) =
        note(context, origin, "site", SyncJournal.key("series" to seriesUrl, "chapter" to chapterUrl))

    fun library(context: Context, bookId: String, chapterIndex: Int, origin: String? = null) =
        note(context, origin, "library", SyncJournal.key("book" to bookId, "chapter" to chapterIndex))

    /** [seriesKey] blank = the global layer. */
    fun lock(context: Context, seriesKey: String, name: String, origin: String? = null) =
        note(context, origin, "lock", SyncJournal.key("series" to seriesKey.ifBlank { null }, "name" to name))

    private const val BOOTSTRAPPED = "sync_bootstrapped"
    private val LOCK_NAMES = listOf(XlateStack.PROMPT, XlateStack.GLOSSARY, XlateStack.VOICES)

    /**
     * A device that translated before sync existed holds changes no journal
     * ever saw. Name them once, so that another device can learn of them:
     * every library sidecar, and the site books and lock files of every
     * series the app still tracks — its NU lists and the three JP sites'
     * bookmarks. A stored book of a series that is no longer tracked
     * anywhere waits until it is next opened. Runs once per install; a run
     * that fails is simply tried again at the next start.
     */
    fun bootstrap(context: Context) {
        val app = context.applicationContext
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(BOOTSTRAPPED, false)) return
        var named = 0
        try {
            val dir = LocalTranslationStore.dir(app)
            TranslationSidecar.books(dir).forEach { bookId ->
                TranslationSidecar.chapters(dir, bookId).forEach { chapter ->
                    library(app, bookId, chapter); named++
                }
            }
            val series = trackedSeriesUrls(app)
            for (url in series) {
                for (book in EpubStore.bookFiles(app, url) + EpubStore.legacyBookFiles(app, url)) {
                    for (doc in EpubStore.readAllChapterDocs(book)) {
                        if (doc.translation != null) { site(app, url, doc.url); named++ }
                    }
                }
                named += nameLockFiles(app, url)
            }
            named += nameLockFiles(app, "")
            for (s in LocalLibraryStore.seriesList(app)) {
                named += nameLockFiles(app, TranslationKeys.librarySeries(s.id))
            }
            prefs.edit().putBoolean(BOOTSTRAPPED, true).apply()
            DebugLog.log("SYNC", "bootstrap: named $named existing translations and lock files (${series.size} tracked series)")
        } catch (e: Exception) {
            // The flag stays false: the next start tries again.
            DebugLog.log("SYNC", "bootstrap failed after $named: ${e.message}", e)
        }
    }

    private fun nameLockFiles(context: Context, seriesKey: String): Int =
        LOCK_NAMES.count { name ->
            XlateStack.file(context, seriesKey, name).isFile && run { lock(context, seriesKey, name); true }
        }

    /** Every series the app still tracks, under the URL the reader opens it by. */
    private fun trackedSeriesUrls(context: Context): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val nu = runCatching { loadListSnapshot(context).novelsByList.values.flatten().map { it.seriesUrl } }
        val syosetu = runCatching { loadSyosetuBookmarks(context).map { it.url } }
        val kakuyomu = runCatching { loadKakuyomuBookmarks(prefs).map { it.url } }
        val alp = runCatching { loadAlpBookmarks(prefs).map { it.url } }
        return listOf(nu, syosetu, kakuyomu, alp).flatMap { it.getOrDefault(emptyList()) }
            .filter { it.isNotBlank() }.toSet()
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
