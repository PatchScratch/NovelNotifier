package com.patchscratch.novelnotifier

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Novel Updates data two devices share (Wayne, 2026-12-01): the list
 * snapshot, the series pages, the cover files and the NU prefs, merged by
 * the same rules on both sides — so whichever device read a page last, the
 * other takes it, and neither asks the site again needlessly. A new install
 * takes the other device's data first, then walks only for what is still
 * missing — at most once every [WALK_MAX_AGE_MS].
 *
 * Nothing is ever deleted here. A thing one side lacks is made from the
 * other. What is fresher wins; what is equally fresh is unioned.
 *
 * The wire shape is one bundle everywhere:
 *
 *     { now, stamps: { lastWalk, lastListSync }, list?, prefs?,
 *       entries: [ { key, at, json } ] }
 *
 * and every part is optional: a pull reply carries entries, a snapshot
 * carries the list and the prefs, a push carries whatever the sender holds
 * fresher. [now] is the sender's clock; the receiver shifts every remote
 * time by the difference, so two devices with different clocks still agree
 * on what is fresher.
 *
 * Never carried: the login (nu_cookies) and the feeds (rss_url,
 * rss_read_url) — each device signs in itself, as with a backup — nor the
 * check interval, the challenge flag or the onboarding flag.
 */
object NuCacheSync {

    /** A page of series entries: dozens at a time, small enough to hold whole — the phone answers in memory. */
    const val PAGE_BYTES = 2 * 1024 * 1024

    /** The most any request or reply may carry. */
    const val MAX_BYTES = 4 * 1024 * 1024

    /** The most keys one pull may ask for. */
    const val MAX_KEYS = 5_000

    /**
     * Two reads this close in time are the same read. The clocks are compared
     * once per sync, so the same entry lands a few milliseconds apart on
     * either side each time; without this every sync would take and give the
     * whole library back and forth.
     */
    const val SAME_TIME_MS = 2_000L

    /** The prefs that travel. Everything else stays on its device. */
    val PREF_KEYS = listOf(
        "cover_cache", "last_read", "read_titles", "read_floor",
        "series_notify_off", "list_notify_off", "list_update_off", "hidden_lists"
    )

    // --- what this device holds -------------------------------------------------

    /** The manifest: every series entry with its read time and size, every cover key, the stamps. */
    fun manifest(files: File, prefs: KeyValueStore, now: Long = System.currentTimeMillis()): JSONObject {
        val series = JSONArray()
        seriesIndexAll(files).forEach { (key, stamp) ->
            series.put(
                JSONObject()
                    .put("key", key)
                    .put("at", stamp.first)
                    .put("pages", stamp.second)
                    .put("bytes", seriesEntryFile(files, key)?.length() ?: 0L)
            )
        }
        val covers = JSONArray()
        coverKeys(files).forEach { covers.put(it) }
        return JSONObject()
            .put("now", now)
            .put("stamps", stampsJson(prefs))
            .put("series", series)
            .put("covers", covers)
    }

    /**
     * The covers directory, listed once and remembered for a moment (the
     * cover store's own habit): a request for one cover must not list the
     * twenty-odd thousand files a long-lived device gathers.
     */
    private val coverIndexes = ConcurrentHashMap<String, Pair<Long, ConcurrentHashMap<String, File>>>()
    /** How long a listing of the covers directory is trusted before it is taken again. */
    private const val COVER_INDEX_MS = 10_000L

    /**
     * The covers directory's listing for this files root, taken again when
     * the one held is older than [COVER_INDEX_MS]. Keyed by series key;
     * where two files share a key, the first listed stays.
     */
    private fun coverIndex(files: File): ConcurrentHashMap<String, File> {
        val root = files.absoluteFile.normalize().path
        val now = System.currentTimeMillis()
        coverIndexes[root]?.let { (at, index) -> if (now - at < COVER_INDEX_MS) return index }
        val index = ConcurrentHashMap<String, File>()
        CoverFiles.dir(files).listFiles()?.forEach { file ->
            if (!file.isFile) return@forEach
            val ext = file.extension.lowercase()
            if (ext !in setOf("jpg", "jpeg", "png", "webp", "gif")) return@forEach
            val key = file.name.substringBeforeLast('.')
            if (isSeriesKey(key)) index.putIfAbsent(key, file)
        }
        coverIndexes[root] = now to index
        return index
    }

    /** The keys of the cover files here, by the series they belong to. */
    fun coverKeys(files: File): List<String> = coverIndex(files).keys.toList()

    /** The list snapshot, the whitelisted prefs and the stamps: a bundle with no entries. */
    fun snapshot(files: File, prefs: KeyValueStore, now: Long = System.currentTimeMillis()): JSONObject =
        JSONObject()
            .put("now", now)
            .put("stamps", stampsJson(prefs))
            .put("list", listJson(loadListSnapshot(files)))
            .put("prefs", prefsJson(prefs))

    /** The stamps as they travel: when this device last walked, and last replaced a list from the site. */
    private fun stampsJson(prefs: KeyValueStore) = JSONObject()
        .put("lastWalk", prefs.getLong("last_walk", 0L))
        .put("lastListSync", prefs.getLong("last_list_sync", 0L))

    /** The whitelisted prefs as they travel: each key with the rows this device holds. */
    fun prefsJson(prefs: KeyValueStore): JSONObject {
        val json = JSONObject()
        PREF_KEYS.forEach { key ->
            json.put(key, JSONArray(prefs.getStringSet(key, emptySet()).orEmpty().toList()))
        }
        return json
    }

    /**
     * The asked entries, as many as fit in [maxBytes] (never more than
     * [MAX_BYTES]): a bundle of entries. A key this device does not hold is
     * left out; one that did not fit is named under "more", to be asked again.
     */
    fun entries(
        files: File,
        keys: Collection<String>,
        maxBytes: Int = PAGE_BYTES,
        now: Long = System.currentTimeMillis()
    ): JSONObject {
        val budget = budget(maxBytes)
        var used = 0L
        val entries = JSONArray()
        val more = JSONArray()
        for (raw in keys) {
            val key = raw.trim()
            if (!isSeriesKey(key)) continue
            val json = readSeriesEntry(files, key) ?: continue
            val text = json.toString()
            if (used + text.length > budget && entries.length() > 0) {
                more.put(key)
                continue
            }
            used += text.length
            entries.put(JSONObject().put("key", key).put("at", json.optLong("fetchedAt")).put("json", json))
        }
        return JSONObject().put("now", now).put("entries", entries).put("more", more)
    }

    /**
     * What a caller's byte budget really is: never under 64 KiB, never past
     * [MAX_BYTES]. The first entry of a page goes in whatever it is, so a
     * page always makes progress.
     */
    private fun budget(maxBytes: Int): Long = maxBytes.toLong().coerceIn(64L * 1024L, MAX_BYTES.toLong())

    // --- choosing what to send ---------------------------------------------------

    /**
     * The other device's entries fresher than this device's, or missing here
     * altogether — read from its [remoteManifest]. A page this device lacks
     * is wanted whatever its read time.
     */
    fun wantedFrom(files: File, remoteManifest: JSONObject, offset: Long): List<String> {
        val out = mutableListOf<String>()
        remoteManifest.optJSONArray("series")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = item.optString("key")
                if (!isSeriesKey(key)) continue
                val local = seriesIndexEntry(files, key)
                if (local == null || item.optLong("at") + offset > local.first + SAME_TIME_MS) out.add(key)
            }
        }
        return out
    }

    /**
     * A bundle of this device's entries the other device lacks or holds
     * older, as its [remoteManifest] says — as many as fit in [maxBytes];
     * the rest are named under "more", to be sent again. A page the other
     * device lacks goes whatever its read time. [offset] turns the other
     * device's clock into this one's.
     */
    fun fresherBundle(
        files: File,
        remoteManifest: JSONObject,
        offset: Long,
        maxBytes: Int = PAGE_BYTES,
        now: Long = System.currentTimeMillis()
    ): JSONObject {
        val theirs = mutableMapOf<String, Long>()
        remoteManifest.optJSONArray("series")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                theirs[item.optString("key")] = item.optLong("at") + offset
            }
        }
        val budget = budget(maxBytes)
        var used = 0L
        val entries = JSONArray()
        val more = JSONArray()
        seriesIndexAll(files).forEach { (key, stamp) ->
            val theirTime = theirs[key]
            if (theirTime != null && theirTime + SAME_TIME_MS >= stamp.first) return@forEach
            val json = readSeriesEntry(files, key) ?: return@forEach
            val text = json.toString()
            if (used + text.length > budget && entries.length() > 0) {
                more.put(key)
                return@forEach
            }
            used += text.length
            entries.put(JSONObject().put("key", key).put("at", stamp.first).put("json", json))
        }
        return JSONObject().put("now", now).put("entries", entries).put("more", more)
    }

    // --- merging the other device's bundle into this device ---------------------

    /**
     * Merge [bundle] — the other device's entries, list, prefs and stamps —
     * into this device's stores, under the store lock, each write
     * whole-or-nothing. Answers what happened: the counts, and the keys for
     * which this device's entry was the fresher.
     */
    fun apply(
        files: File,
        prefs: KeyValueStore,
        bundle: JSONObject,
        now: Long = System.currentTimeMillis()
    ): JSONObject {
        // The other device's clock against ours: every remote time is read shifted.
        val offset = now - bundle.optLong("now", now)
        var appliedSeries = 0
        val fresher = JSONArray()
        bundle.optJSONArray("entries")?.let { arr ->
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                val key = item.optString("key")
                val json = item.optJSONObject("json") ?: continue
                val at = item.optLong("at", json.optLong("fetchedAt")) + offset
                if (applySeries(files, key, json, at)) appliedSeries++ else fresher.put(key)
            }
        }
        val lists = bundle.optJSONObject("list")?.let { applyLists(files, it, offset) } ?: false
        val mergedPrefs = bundle.optJSONObject("prefs")?.let { applyPrefs(prefs, it) } ?: false
        val stamps = bundle.optJSONObject("stamps")?.let { applyStamps(prefs, it, offset) } ?: false
        return JSONObject()
            .put("now", now)
            .put(
                "applied",
                JSONObject()
                    .put("series", appliedSeries)
                    .put("lists", if (lists) 1 else 0)
                    .put("prefs", if (mergedPrefs) 1 else 0)
                    .put("stamps", if (stamps) 1 else 0)
            )
            .put("fresher", fresher)
    }

    /**
     * One entry. True when the other device's read was written here; false
     * when this device's was the fresher (the union of both is still written
     * when it holds a row this device lacked).
     */
    private fun applySeries(files: File, key: String, remote: JSONObject, remoteAt: Long): Boolean {
        if (!isSeriesKey(key) || !remote.has("page")) return false
        return synchronized(nuStoreLock(files)) {
            val local = readSeriesEntry(files, key)
            if (local == null) {
                writeSeriesEntry(files, key, JSONObject(remote.toString()).put("fetchedAt", remoteAt.coerceAtLeast(0L)))
                return true
            }
            val localAt = local.optLong("fetchedAt").coerceAtLeast(0L)
            val fresher = remoteAt > localAt + SAME_TIME_MS
            val merged = if (fresher) mergeSeries(remote, local) else mergeSeries(local, remote)
            if (merged.toString() == local.toString()) return false
            writeSeriesEntry(files, key, merged)
            fresher
        }
    }

    /**
     * Two reads of one series: the fresher's fields win where it has them,
     * the older fills the blanks, the releases are unioned (newest first, as
     * [mergeReleases] orders), the pages loaded and the read time are the max.
     */
    private fun mergeSeries(fresher: JSONObject, older: JSONObject): JSONObject {
        val a = parseSeriesPage(fresher.optJSONObject("page")?.toString().orEmpty())
        val b = parseSeriesPage(older.optJSONObject("page")?.toString().orEmpty())
        val page = a.copy(
            title = a.title.ifBlank { b.title },
            author = a.author.ifBlank { b.author },
            rating = a.rating.ifBlank { b.rating },
            description = a.description.ifBlank { b.description },
            genres = a.genres.ifBlank { b.genres },
            tags = a.tags.ifBlank { b.tags },
            type = a.type.ifBlank { b.type },
            status = a.status.ifBlank { b.status },
            coverUrl = a.coverUrl.ifBlank { b.coverUrl },
            releases = mergeReleases(b.releases, a.releases),
            maxPage = maxOf(a.maxPage, b.maxPage),
            currentList = a.currentList.ifBlank { b.currentList },
            lists = a.lists + b.lists.filter { list -> a.lists.none { it.id == list.id } },
            sid = a.sid.ifBlank { b.sid },
            associatedNames = a.associatedNames.ifBlank { b.associatedNames },
            artist = a.artist.ifBlank { b.artist },
            year = a.year.ifBlank { b.year },
            originalPublisher = a.originalPublisher.ifBlank { b.originalPublisher },
            completelyTranslated = a.completelyTranslated.ifBlank { b.completelyTranslated }
        )
        return seriesEntryJson(
            page,
            maxOf(fresher.optInt("loadedPage", 1), older.optInt("loadedPage", 1)),
            maxOf(fresher.optLong("fetchedAt"), older.optLong("fetchedAt"))
        )
    }

    /**
     * The other device's list snapshot. A list it read more recently than
     * this device is taken whole — a row removed on the site stays removed —
     * and so is a list this device lacks; one read earlier is kept as is;
     * one read at the same time, or with no time known, is unioned. The
     * selected list stays this device's. True when anything here changed.
     */
    private fun applyLists(files: File, remoteJson: JSONObject, offset: Long): Boolean {
        val remote = parseListSnapshot(remoteJson)
        return synchronized(nuStoreLock(files)) {
            val local = loadListSnapshot(files)
            var rows = local.novelsByList
            val stamps = local.listSyncedAt.toMutableMap()
            var lists = local.lists
            var changed = false
            // Lists in a fixed order: two of them naming one series must land the
            // same way on every sync, whatever order the maps iterate in.
            remote.novelsByList.entries.sortedBy { it.key }.forEach { (id, remoteRows) ->
                if (id.isBlank()) return@forEach
                val remoteAt = (remote.listSyncedAt[id] ?: 0L) + offset
                val localAt = local.listSyncedAt[id] ?: 0L
                val takenWhole = remoteAt > localAt + SAME_TIME_MS
                if (takenWhole) {
                    // A read of the site more recent than ours: it says where the
                    // series is, as the phone's own scrape would.
                    rows = putExclusiveList(rows, id, remoteRows)
                    changed = true
                } else if (localAt <= remoteAt + SAME_TIME_MS) {
                    // Equally fresh, or no time known: only this list is unioned.
                    val union = unionRows(local.novelsByList[id].orEmpty(), remoteRows)
                    if (union != local.novelsByList[id]) {
                        rows = rows + (id to union)
                        changed = true
                    }
                }
                if (remoteAt > localAt + SAME_TIME_MS) {
                    stamps[id] = remoteAt
                    changed = true
                }
            }
            remote.lists.forEach { list ->
                if (lists.none { it.id == list.id }) {
                    lists = lists + list
                    changed = true
                }
            }
            if (!changed) return@synchronized false
            saveListSnapshot(files, local.copy(lists = lists, novelsByList = rows, listSyncedAt = stamps))
            true
        }
    }

    /** What makes a row a row: its series page, or its title where it has none. */
    private fun rowKey(row: Novel) = row.seriesUrl.ifBlank { row.title.lowercase() }

    /** This device's rows in their order, then the other device's that this device lacks. */
    private fun unionRows(local: List<Novel>, remote: List<Novel>): List<Novel> {
        val known = local.map { rowKey(it) }.toSet()
        return local + remote.filter { rowKey(it) !in known }
    }

    /**
     * The other device's whitelisted prefs, unioned into this device's: read
     * marks keep the higher chapter, the cover map keeps this device's URL
     * for a title it knows, every other set is the union. True when anything
     * changed.
     */
    private fun applyPrefs(prefs: KeyValueStore, remote: JSONObject): Boolean {
        var changed = false
        PREF_KEYS.forEach { key ->
            val incoming = remote.optJSONArray(key)?.let { arr ->
                (0 until arr.length()).mapNotNull { arr.optString(it).takeIf { it.isNotBlank() } }.toSet()
            } ?: return@forEach
            if (incoming.isEmpty()) return@forEach
            val local = prefs.getStringSet(key, emptySet()).orEmpty()
            val merged = when (key) {
                "cover_cache" -> unionByKey(local, incoming)
                "last_read" -> lastReadRows(mergeLastReads(loadLastRead(prefs), parseLastRead(incoming)))
                else -> local + incoming
            }
            if (merged != local) {
                prefs.edit { putStringSet(key, merged) }
                changed = true
            }
        }
        return changed
    }

    /** Cover rows ("title|||url"): this device's kept, the other's added for a title this device lacks. */
    private fun unionByKey(local: Set<String>, incoming: Set<String>): Set<String> {
        val known = local.map { it.substringBefore("|||") }.toSet()
        return local + incoming.filter { it.substringBefore("|||") !in known }
    }

    /** The other device's stamps: the later of the two is kept, so a device does not walk or scrape again after taking the other's work. */
    private fun applyStamps(prefs: KeyValueStore, remote: JSONObject, offset: Long): Boolean {
        var changed = false
        listOf("last_walk" to "lastWalk", "last_list_sync" to "lastListSync").forEach { (key, wire) ->
            val there = remote.optLong(wire)
            if (there <= 0L) return@forEach
            val remoteAt = there + offset
            if (remoteAt > prefs.getLong(key, 0L) + SAME_TIME_MS) {
                prefs.edit { putLong(key, remoteAt) }
                changed = true
            }
        }
        return changed
    }

    // --- covers ------------------------------------------------------------------

    /** An extension as a cover file keeps it: two to four letters or digits, nothing that could be a path. */
    private val COVER_EXT = Regex("[a-z0-9]{2,4}")

    /**
     * Store a cover file that came from the other device, whole-or-nothing
     * and never over one already here. [key] names the series; [ext] is the
     * file's extension as the other device kept it.
     */
    fun saveCover(files: File, key: String, bytes: ByteArray, ext: String): Boolean {
        val e = ext.lowercase()
        if (!isSeriesKey(key) || !COVER_EXT.matches(e) || bytes.isEmpty()) return false
        return try {
            val dir = CoverFiles.dir(files)
            if (coverIndex(files).containsKey(key)) return false
            val file = File(dir, "$key.$e")
            val tmp = File(dir, ".$key.$e.tmp")
            tmp.writeBytes(bytes)
            TranslationEdits.moveReplacing(tmp, file)
            coverIndex(files)[key] = file
            CoverFiles.invalidate()
            true
        } catch (err: Exception) {
            DebugLog.log("NU-SYNC", "could not store cover $key", err)
            false
        }
    }

    /** The cover file for [key], if this device holds one. */
    fun coverFile(files: File, key: String): File? {
        if (!isSeriesKey(key)) return null
        val index = coverIndex(files)
        index[key]?.let { return it.takeIf { file -> file.exists() } }
        // Not in an index built a moment ago: list once more, in case it landed since.
        coverIndexes.remove(files.absoluteFile.normalize().path)
        return coverIndex(files)[key]?.takeIf { it.exists() }
    }

    /** A MIME type for a cover file, from its extension. */
    fun coverMime(file: File): String = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        else -> "image/jpeg"
    }
}
