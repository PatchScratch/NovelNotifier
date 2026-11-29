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

    private fun note(context: Context, origin: String?, kind: String, key: JSONObject) {
        try {
            val app = context.applicationContext
            journal(app).append(origin ?: clientId(app), kind, key)
        } catch (e: Exception) {
            DebugLog.log("SYNC", "journal append failed: ${e.message}")
        }
    }
}
