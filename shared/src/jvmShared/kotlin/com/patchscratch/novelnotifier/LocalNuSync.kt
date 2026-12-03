package com.patchscratch.novelnotifier

import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.KeyValueStore
import com.patchscratch.novelnotifier.NuCacheSync
import com.patchscratch.novelnotifier.TranslationEdits
import com.patchscratch.novelnotifier.loadListSnapshot
import com.patchscratch.novelnotifier.seriesCacheKey
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone as the NU data sync needs it: the LAN API's five `nu` routes,
 * as [CompanionApi] calls them — or a fake over files, in a test.
 */
interface NuPhone {
    fun nuManifest(): JSONObject
    fun nuSnapshot(): JSONObject
    fun nuPull(keys: List<String>, maxBytes: Int): JSONObject
    fun nuPush(bundle: JSONObject): JSONObject
    fun nuCover(key: String): ByteArray?
}

/**
 * The desktop's end of the Novel Updates data sync (Wayne, 2026-12-01): on
 * connect the phone's lists, series pages and covers are taken first, so
 * this computer asks the site for nothing it can get from the phone; then
 * what this computer read fresher is given back. The rules are the shared
 * [NuCacheSync]'s — the phone runs the same in its own service.
 *
 * Order matters: the snapshot first (one small request, so the NU pane can
 * paint at once), then the series pages in pages of NuCacheSync.PAGE_BYTES,
 * then the covers, two at a time. Nothing is deleted on either side. A sync
 * cut half way simply continues next time: every write is whole, and what to
 * ask for is judged by each entry's read time.
 */
class LocalNuSync(private val home: File, private val prefs: KeyValueStore) {

    /** What one sync did — for the NU pane's line, and kept for the next start. */
    data class Report(
        val seriesTaken: Int = 0,
        val seriesGiven: Int = 0,
        val coversTaken: Int = 0,
        val listsTaken: Boolean = false,
        val prefsTaken: Boolean = false,
        val stopped: Boolean = false,
        val failed: String? = null,
        val seconds: Long = 0
    ) {
        /** The report as one line, as the NU pane shows it. */
        fun summary(): String = buildString {
            when {
                failed != null -> append("NU sync stopped: ").append(failed)
                stopped -> append("NU sync stopped halfway — the next one continues")
                else -> append("Phone's NU data taken")
            }
            append(" · $seriesTaken series pages taken, $seriesGiven given, $coversTaken covers")
            if (listsTaken) append(" · lists")
        }
    }

    /** What the last sync did, kept on this computer: shown in the NU pane, read back at the next start. */
    data class Last(val at: Long, val report: Report)

    /** A sync ended by a cancel or a stall — reported as stopped, not as failed. */
    private class Stopped : Exception()

    /** Where the last sync's report is kept. */
    private fun stateFile() = File(home, "nu-sync.json")

    /** The last sync's report, when one was kept and reads back. */
    fun last(): Last? = try {
        val f = stateFile()
        if (!f.exists()) return null
        val o = JSONObject(f.readText())
        val r = o.optJSONObject("report") ?: return null
        Last(o.optLong("at"), Report(
            seriesTaken = r.optInt("seriesTaken"),
            seriesGiven = r.optInt("seriesGiven"),
            coversTaken = r.optInt("coversTaken"),
            listsTaken = r.optBoolean("listsTaken"),
            prefsTaken = r.optBoolean("prefsTaken"),
            stopped = r.optBoolean("stopped"),
            failed = r.optString("failed").takeIf { !it.isNullOrBlank() && it != "null" },
            seconds = r.optLong("seconds")
        ))
    } catch (_: Exception) {
        null
    }

    /** Keep [report] for the next start; losing it costs a convenience, never work. */
    private fun save(report: Report) {
        try {
            val r = JSONObject()
                .put("seriesTaken", report.seriesTaken).put("seriesGiven", report.seriesGiven)
                .put("coversTaken", report.coversTaken).put("listsTaken", report.listsTaken)
                .put("prefsTaken", report.prefsTaken).put("stopped", report.stopped)
                .put("failed", report.failed ?: JSONObject.NULL).put("seconds", report.seconds)
            TranslationEdits.writeTextAtomic(stateFile(), JSONObject().put("at", System.currentTimeMillis()).put("report", r).toString())
        } catch (e: Exception) {
            DebugLog.log("NU-SYNC", "could not keep the last report", e)
        }
    }

    /**
     * One sync. [progress] hears a line per phase, [cancelled] is asked
     * between steps. Blocking: call from IO.
     */
    fun sync(phone: NuPhone, progress: (String) -> Unit = {}, cancelled: () -> Boolean = { false }): Report {
        val started = System.currentTimeMillis()
        var taken = 0
        var given = 0
        var covers = 0
        var lists = false
        var prefsTaken = false
        // Asked between steps: a cancel — the stall watchdog, or "use this
        // computer's data instead" — ends the sync as stopped, never as failed.
        fun check() {
            if (cancelled()) throw Stopped()
        }
        // This sync's report, however it ended.
        fun done(stopped: Boolean = false, failed: String? = null) = Report(
            seriesTaken = taken, seriesGiven = given, coversTaken = covers,
            listsTaken = lists, prefsTaken = prefsTaken, stopped = stopped, failed = failed,
            seconds = (System.currentTimeMillis() - started) / 1000
        )
        return try {
            progress("Taking the phone's Novel Updates data…")
            val manifest = phone.nuManifest()
            // The phone's clock against ours: every time of its manifest is read shifted.
            val offset = System.currentTimeMillis() - manifest.optLong("now", System.currentTimeMillis())

            // 1. The lists, the prefs and the stamps: one small request, so the pane can paint at once.
            phone.nuSnapshot().let { snapshot ->
                val applied = NuCacheSync.apply(home, prefs, snapshot, System.currentTimeMillis()).getJSONObject("applied")
                lists = applied.optInt("lists") > 0
                prefsTaken = applied.optInt("prefs") > 0
            }

            // 2. The series pages this computer lacks or holds older, in pages.
            var wanted = NuCacheSync.wantedFrom(home, manifest, offset)
            val total = wanted.size
            var answered = 0
            while (wanted.isNotEmpty()) {
                check()
                val ask = wanted.take(KEYS_PER_PULL)
                val rest = wanted.drop(KEYS_PER_PULL)
                val bundle = phone.nuPull(ask, NuCacheSync.PAGE_BYTES)
                taken += NuCacheSync.apply(home, prefs, bundle, System.currentTimeMillis()).getJSONObject("applied").optInt("series")
                val more = strings(bundle.optJSONArray("more"))
                answered += ask.size - more.size
                wanted = more + rest
                progress("Taking the phone's series pages… $answered of $total")
            }

            // 3. The covers of the series this computer's lists name (NU + JP sites),
            //    where the phone has one and this computer lacks it, two at a time. A
            //    long-lived phone gathers covers for series no list names any more (the
            //    rig: 23,772 files for 154 series pages); those are not taken.
            val listed = buildSet {
                loadListSnapshot(home).novelsByList.values.flatten()
                    .map { it.seriesUrl }.filter { it.isNotBlank() }.forEach { add(seriesCacheKey(it)) }
                loadSyosetuBookmarks(home).forEach {
                    add(seriesCacheKey("https://ncode.syosetu.com/${it.ncode.lowercase()}/"))
                    add(seriesCacheKey("https://novel18.syosetu.com/${it.ncode.lowercase()}/"))
                }
                loadKakuyomuBookmarks(prefs).forEach {
                    add(seriesCacheKey("https://kakuyomu.jp/works/${it.id}"))
                }
                prefs.getString("alphapolis_bookmarks", null)?.let { raw ->
                    runCatching {
                        val arr = JSONArray(raw)
                        for (idx in 0 until arr.length()) {
                            val id = arr.optJSONObject(idx)?.optString("id").orEmpty()
                            if (id.isNotBlank()) add(seriesCacheKey("https://www.alphapolis.co.jp/novel/$id"))
                        }
                    }
                }
            }
            val have = NuCacheSync.coverKeys(home).toSet()
            val coverKeys = strings(manifest.optJSONArray("covers")).filter { it in listed && it !in have }
            if (coverKeys.isNotEmpty()) {
                val pool = Executors.newFixedThreadPool(2)
                try {
                    var i = 0
                    while (i < coverKeys.size) {
                        check()
                        // Small batches, so a cancel is heard between them.
                        val batch = coverKeys.subList(i, minOf(i + 8, coverKeys.size))
                        covers += batch.map { key -> pool.submit<Pair<String, Boolean>> { key to fetchCover(phone, key) } }
                            .map { it.get().second }.count { it }
                        i += batch.size
                        progress("Taking the phone's covers… $i of ${coverKeys.size}")
                    }
                } finally {
                    pool.shutdownNow()
                }
            }

            // 4. What this computer read fresher goes back, with its lists and prefs.
            val mine = NuCacheSync.snapshot(home, prefs)
            var push = NuCacheSync.fresherBundle(home, manifest, offset, NuCacheSync.PAGE_BYTES)
                .put("list", mine.getJSONObject("list"))
                .put("prefs", mine.getJSONObject("prefs"))
                .put("stamps", mine.getJSONObject("stamps"))
            while (true) {
                check()
                val result = phone.nuPush(push)
                given += result.optJSONObject("applied")?.optInt("series") ?: 0
                progress("Giving the phone this computer's fresher pages… $given")
                val more = strings(push.optJSONArray("more"))
                if (more.isEmpty()) break
                push = NuCacheSync.entries(home, more, NuCacheSync.PAGE_BYTES)
            }

            done().also { save(it) }
        } catch (e: Stopped) {
            done(stopped = true).also { save(it) }
        } catch (e: Exception) {
            DebugLog.log("NU-SYNC", "sync failed", e)
            done(failed = e.message ?: e.javaClass.simpleName).also { save(it) }
        }
    }

    /** One cover from the phone, stored whole-or-nothing; false when the phone has none or it would not store. */
    private fun fetchCover(phone: NuPhone, key: String): Boolean {
        val bytes = phone.nuCover(key) ?: return false
        return NuCacheSync.saveCover(home, key, bytes, imageExt(bytes))
    }

    /** The file extension a cover's first bytes name. */
    private fun imageExt(bytes: ByteArray): String = when {
        bytes.size >= 3 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() -> "jpg"
        bytes.size >= 4 && bytes[0] == 0x89.toByte() && bytes[1] == 'P'.code.toByte() -> "png"
        bytes.size >= 4 && bytes[0] == 'G'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "gif"
        bytes.size >= 4 && bytes[0] == 'R'.code.toByte() && bytes[1] == 'I'.code.toByte() -> "webp"
        else -> "jpg"
    }

    /** A JSON array of texts as a list, blank entries left out. */
    private fun strings(arr: JSONArray?): List<String> =
        arr?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } } }.orEmpty()

    private companion object {
        /** Keys asked for per pull: each answer is cut by bytes, this only bounds the request. */
        const val KEYS_PER_PULL = 200
    }
}
