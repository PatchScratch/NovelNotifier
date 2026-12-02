package com.patchscratch.novelnotifier

import java.io.File
import java.util.concurrent.ConcurrentHashMap
import org.json.JSONArray
import org.json.JSONObject

/**
 * On-disk JSON so lists and series pages open without hitting Novel Updates.
 *
 * list_cache.json          — all reading lists + the novels in each list, and when each list was last read.
 * series_cache/<key>.json  — one series page (INFO + every release row we have loaded), and when it was read.
 * series_cache/_index.json — key → when read, pages loaded: the age of every entry without opening it.
 *
 * Rules:
 *   Incoming chapter number must be HIGHER than cache before we treat it as new.
 *   Never save an empty scrape over a cache that already has real c-numbers.
 *   Update-off lists are skipped by missingCoverQueue.
 *
 * Every write here is whole-or-nothing (a temp file, then a rename) under
 * the store's one lock, [nuStoreLock]: the sync between devices reads,
 * merges and writes under the same lock, so it can never overwrite a page
 * the engine is writing at that moment.
 *
 * Both apps: [files] is the files root — the phone's filesDir, the
 * companion's home directory — so the same names sit in both.
 */

/** Whole-library snapshot written after a successful list scrape. */
data class ListSnapshot(
    val lists: List<ReadingList> = emptyList(),
    val selectedId: String = "",
    val selectedName: String = "",
    val novelsByList: Map<String, List<Novel>> = emptyMap(),
    /** Per list id: when its rows were last replaced from a read of the site (or an edit). Absent = unknown. */
    val listSyncedAt: Map<String, Long> = emptyMap()
)

private fun listFile(files: File) = files.resolve("list_cache.json")
private fun seriesDir(files: File) = files.resolve("series_cache").apply { mkdirs() }
/** The series index, beside the entries it lists: each key with when it was read and how many pages it holds. */
private const val SERIES_INDEX_FILE = "_index.json"
// What a cache key looks like: the series URL's hash as an unsigned decimal,
// digits only — so a key is checked before it is ever made a file name.
private val SERIES_KEY = Regex("[0-9]{1,10}")

/** A series entry's name in the cache: the series URL's hash, the same in both apps. */
fun seriesCacheKey(seriesUrl: String): String = seriesUrl.hashCode().toUInt().toString()

private fun seriesFile(files: File, seriesUrl: String) =
    seriesDir(files).resolve(seriesCacheKey(seriesUrl) + ".json")

/** The file of the entry named [key]; null unless [key] could name nothing but a cache entry. */
fun seriesEntryFile(files: File, key: String): File? =
    if (isSeriesKey(key)) seriesDir(files).resolve("$key.json") else null

/** True of a name that could be nothing but a series entry's: digits only, ten at most. */
fun isSeriesKey(key: String): Boolean = SERIES_KEY.matches(key)

// One lock per files root: a phone has one, a test has several, and they never wait on each other.
private val storeLocks = ConcurrentHashMap<String, Any>()

/** The NU store's one lock for this files root: writers of series entries, the index and the snapshot take it. */
fun nuStoreLock(files: File): Any = storeLocks.getOrPut(files.absoluteFile.normalize().path) { Any() }

// The index as kept in memory, per files root: key → (when read, pages loaded).
private val seriesIndex = ConcurrentHashMap<String, ConcurrentHashMap<String, Pair<Long, Int>>>()

/** A files root's name in the in-memory maps: absolute and normalized, so two spellings of one root are one. */
private fun rootKey(files: File) = files.absoluteFile.normalize().path

/** The index for this files root, read from disk the first time it is asked for. */
private fun indexFor(files: File): ConcurrentHashMap<String, Pair<Long, Int>> =
    seriesIndex.getOrPut(rootKey(files)) {
        val map = ConcurrentHashMap<String, Pair<Long, Int>>()
        try {
            val raw = seriesDir(files).resolve(SERIES_INDEX_FILE).takeIf { it.exists() }?.readText().orEmpty()
            if (raw.isNotBlank()) {
                val json = JSONObject(raw)
                json.keys().forEach { key ->
                    val item = json.optJSONObject(key) ?: return@forEach
                    map[key] = item.optLong("at").coerceAtLeast(0L) to item.optInt("pages", 1).coerceAtLeast(1)
                }
            }
        } catch (_: Exception) {
        }
        map
    }

/** The caller holds [nuStoreLock]. */
private fun writeIndexLocked(files: File, index: Map<String, Pair<Long, Int>>) {
    try {
        val json = JSONObject()
        index.forEach { (key, stamp) -> json.put(key, JSONObject().put("at", stamp.first).put("pages", stamp.second)) }
        TranslationEdits.writeTextAtomic(seriesDir(files).resolve(SERIES_INDEX_FILE), json.toString())
    } catch (e: Exception) {
        DebugLog.log("CACHE", "could not write the series index", e)
    }
}

/** An entry file's own stamp — when read, pages loaded — from the file itself; null when there is none or it will not parse. */
private fun readEntryStamp(file: File): Pair<Long, Int>? = try {
    if (!file.exists()) null
    else JSONObject(file.readText()).let { json ->
        json.optLong("fetchedAt").coerceAtLeast(0L) to json.optInt("loadedPage", 1).coerceAtLeast(1)
    }
} catch (_: Exception) {
    null
}

/**
 * What the index knows of the entry [key]: (when read, pages loaded), or null
 * when there is no such entry. An entry the index does not list — written
 * before the index existed, or arrived in a restored backup — is read once
 * and remembered.
 */
fun seriesIndexEntry(files: File, key: String): Pair<Long, Int>? {
    val index = indexFor(files)
    index[key]?.let { return it }
    val stamp = seriesEntryFile(files, key)?.let { readEntryStamp(it) } ?: return null
    index[key] = stamp
    return stamp
}

/** When the series' page was last read here; 0 when it never was. */
fun seriesFetchedAt(files: File, seriesUrl: String): Long =
    seriesIndexEntry(files, seriesCacheKey(seriesUrl))?.first ?: 0L

/** The whole index, every entry file included: for a manifest of what this device holds. */
fun seriesIndexAll(files: File): Map<String, Pair<Long, Int>> {
    val index = indexFor(files)
    seriesDir(files).listFiles()?.forEach { file ->
        val key = file.name.removeSuffix(".json")
        if (SERIES_KEY.matches(key) && !index.containsKey(key)) seriesIndexEntry(files, key)
    }
    return index.toMap()
}

/** One series entry as stored, or null. */
fun readSeriesEntry(files: File, key: String): JSONObject? = try {
    seriesEntryFile(files, key)?.takeIf { it.exists() }?.let { JSONObject(it.readText()) }
} catch (_: Exception) {
    null
}

/**
 * Write one series entry whole and index it. [json] is the entry as stored
 * (page, loadedPage, fetchedAt...). False when it could not be written.
 */
fun writeSeriesEntry(files: File, key: String, json: JSONObject): Boolean {
    val file = seriesEntryFile(files, key) ?: return false
    return try {
        synchronized(nuStoreLock(files)) {
            TranslationEdits.writeTextAtomic(file, json.toString())
            val index = indexFor(files)
            index[key] = json.optLong("fetchedAt").coerceAtLeast(0L) to json.optInt("loadedPage", 1).coerceAtLeast(1)
            writeIndexLocked(files, index)
        }
        true
    } catch (e: Exception) {
        DebugLog.log("CACHE", "could not write series entry $key", e)
        false
    }
}

/**
 * NU allows a series on only one reading list. When we learn it is on [listId],
 * drop it from every other cached list so a CHANGE LIST does not leave a ghost row.
 */
fun putExclusiveList(
    novelsByList: Map<String, List<Novel>>,
    listId: String,
    rows: List<Novel>
): Map<String, List<Novel>> {
    // A blank title matches nothing: rows without one are told apart by URL alone.
    val titles = rows.map { it.title.lowercase() }.filter { it.isNotBlank() }.toSet()
    val urls = rows.map { it.seriesUrl }.filter { it.isNotBlank() }.toSet()
    val next = novelsByList.mapValues { (id, existing) ->
        if (id == listId) rows
        else existing.filterNot { row ->
            (row.title.isNotBlank() && row.title.lowercase() in titles) ||
                (row.seriesUrl.isNotBlank() && row.seriesUrl in urls)
        }
    }.toMutableMap()
    next[listId] = rows
    return next
}

/**
 * [putExclusiveList] on a snapshot, stamped: [listId]'s rows become [rows]
 * and the list's read time becomes [now]. The one place a list read from the
 * site, or edited by hand, enters the snapshot.
 */
fun withListReplaced(
    snapshot: ListSnapshot,
    listId: String,
    rows: List<Novel>,
    now: Long = System.currentTimeMillis()
): ListSnapshot = snapshot.copy(
    novelsByList = putExclusiveList(snapshot.novelsByList, listId, rows),
    listSyncedAt = snapshot.listSyncedAt + (listId to now)
)

fun moveTitleToList(
    files: File,
    title: String,
    seriesUrl: String,
    listId: String,
    listName: String
) {
    if (listId.isBlank() || title.isBlank()) return
    val snap = loadListSnapshot(files)
    val row = snap.novelsByList.values.flatten().firstOrNull { novel ->
        novel.title.equals(title, ignoreCase = true) ||
            (seriesUrl.isNotBlank() && novel.seriesUrl == seriesUrl)
    } ?: Novel(title = title, latestChapter = "", seriesUrl = seriesUrl)
    val rows = listOf(row) + snap.novelsByList[listId].orEmpty().filterNot {
        it.title.equals(title, ignoreCase = true) ||
            (seriesUrl.isNotBlank() && it.seriesUrl == seriesUrl)
    }
    val lists = if (snap.lists.any { it.id == listId }) snap.lists else snap.lists + ReadingList(listId, listName)
    saveListSnapshot(files, withListReplaced(snap.copy(lists = lists), listId, rows))
}

/** Which reading list contains this title. One list only on the site. */
fun listNameForTitle(snapshot: ListSnapshot, title: String, seriesUrl: String = ""): String {
    if (title.isBlank() && seriesUrl.isBlank()) return ""
    for (list in snapshot.lists) {
        val rows = snapshot.novelsByList[list.id].orEmpty()
        val hit = rows.any { row ->
            row.title.equals(title, ignoreCase = true) ||
                (seriesUrl.isNotBlank() && row.seriesUrl == seriesUrl)
        }
        if (hit && isRealListName(list.name)) return list.name
    }
    return ""
}

/** Read list_cache.json. Missing or corrupt file → empty snapshot, never a crash. */
fun loadListSnapshot(files: File): ListSnapshot {
    return try {
        val raw = listFile(files).takeIf { it.exists() }?.readText().orEmpty()
        if (raw.isBlank()) return ListSnapshot()
        parseListSnapshot(JSONObject(raw))
    } catch (_: Exception) {
        ListSnapshot()
    }
}

/** A snapshot as [listJson] wrote it. Anything missing or malformed reads as empty, never a crash. */
fun parseListSnapshot(json: JSONObject): ListSnapshot {
    val lists = mutableListOf<ReadingList>()
    json.optJSONArray("lists")?.let { listsJson ->
        for (i in 0 until listsJson.length()) {
            val item = listsJson.optJSONObject(i) ?: continue
            val name = item.optString("name")
            if (name.isNotBlank()) lists.add(ReadingList(item.optString("id"), name))
        }
    }
    val novelsByList = mutableMapOf<String, List<Novel>>()
    json.optJSONObject("novels")?.let { novelsJson ->
        novelsJson.keys().forEach { listId ->
            val arr = novelsJson.optJSONArray(listId) ?: return@forEach
            val rows = mutableListOf<Novel>()
            for (i in 0 until arr.length()) {
                val item = arr.optJSONObject(i) ?: continue
                rows.add(
                    Novel(
                        title = item.optString("title"),
                        latestChapter = item.optString("latestChapter"),
                        seriesUrl = item.optString("seriesUrl"),
                        coverUrl = item.optString("coverUrl"),
                        updatedAt = item.optLong("updatedAt")
                    )
                )
            }
            novelsByList[listId] = rows
        }
    }
    val listSyncedAt = mutableMapOf<String, Long>()
    json.optJSONObject("listSyncedAt")?.let { stamps ->
        stamps.keys().forEach { id -> listSyncedAt[id] = stamps.optLong(id).coerceAtLeast(0L) }
    }
    return ListSnapshot(
        lists = lists,
        selectedId = json.optString("selectedId"),
        selectedName = json.optString("selectedName"),
        novelsByList = novelsByList,
        listSyncedAt = listSyncedAt
    )
}

/** The snapshot as it is stored and as it travels between devices. */
fun listJson(snapshot: ListSnapshot): JSONObject {
    val listsJson = JSONArray()
    snapshot.lists.forEach { list ->
        listsJson.put(JSONObject().put("id", list.id).put("name", list.name))
    }
    val novelsJson = JSONObject()
    snapshot.novelsByList.forEach { (listId, novels) ->
        val arr = JSONArray()
        novels.forEach { novel ->
            arr.put(
                JSONObject()
                    .put("title", novel.title)
                    .put("latestChapter", novel.latestChapter)
                    .put("seriesUrl", novel.seriesUrl)
                    .put("coverUrl", novel.coverUrl)
                    .put("updatedAt", novel.updatedAt)
            )
        }
        novelsJson.put(listId, arr)
    }
    val stampsJson = JSONObject()
    snapshot.listSyncedAt.forEach { (id, at) -> stampsJson.put(id, at) }
    return JSONObject()
        .put("lists", listsJson)
        .put("selectedId", snapshot.selectedId)
        .put("selectedName", snapshot.selectedName)
        .put("novels", novelsJson)
        .put("listSyncedAt", stampsJson)
}

/** Overwrite list_cache.json with the current lists + every series row we know. Whole-or-nothing, under the store lock. */
fun saveListSnapshot(files: File, snapshot: ListSnapshot) {
    try {
        synchronized(nuStoreLock(files)) {
            // A writer that says nothing of a list's read time keeps the one on disk.
            val json = listJson(snapshot)
            val stamps = JSONObject()
            (loadListSnapshot(files).listSyncedAt + snapshot.listSyncedAt).forEach { (id, at) -> stamps.put(id, at) }
            json.put("listSyncedAt", stamps)
            TranslationEdits.writeTextAtomic(listFile(files), json.toString())
        }
    } catch (_: Exception) {
    }
}

/** Pair is (page, last table page we successfully loaded). Null = no file. */
fun loadSeriesCache(files: File, seriesUrl: String): Pair<SeriesPage, Int>? {
    if (seriesUrl.isBlank()) return null
    return try {
        val raw = seriesFile(files, seriesUrl).takeIf { it.exists() }?.readText().orEmpty()
        if (raw.isBlank()) return null
        val json = JSONObject(raw)
        val page = parseSeriesPage(json.optJSONObject("page")?.toString().orEmpty())
        if (page.title.isBlank() && page.releases.isEmpty()) return null
        page to json.optInt("loadedPage", 1).coerceAtLeast(1)
    } catch (_: Exception) {
        null
    }
}

/**
 * Wayne's NU-section rule (2026-10-14): ignore anything from the Scribble
 * Hub domain. The reading-list rows never link SH directly — the reliable
 * signal is the series' own cached releases page (SH-hosted series link
 * every chapter at scribblehub.com). No cache → unknown → keep (an
 * unvisited SH series drops after its first detail-screen visit).
 */
fun seriesIsScribbleHosted(files: File, seriesUrl: String): Boolean {
    val cached = loadSeriesCache(files, seriesUrl) ?: return false
    return cached.first.releases.any { it.url.contains("scribblehub.com", ignoreCase = true) }
}

/**
 * Write a series page whole and index it. [fetchedAt] is when the page was
 * read from the site (now, unless the caller is carrying a read of another
 * device): it is what tells every device how old this entry is.
 */
fun saveSeriesCache(
    files: File,
    seriesUrl: String,
    page: SeriesPage,
    loadedPage: Int,
    fetchedAt: Long = System.currentTimeMillis()
) {
    if (seriesUrl.isBlank()) return
    if (page.releases.isEmpty() && page.description.isBlank()) return
    try {
        writeSeriesEntry(files, seriesCacheKey(seriesUrl), seriesEntryJson(page, loadedPage, fetchedAt))
    } catch (_: Exception) {
    }
}

/** A series page as it is stored and as it travels between devices. */
fun seriesEntryJson(page: SeriesPage, loadedPage: Int, fetchedAt: Long): JSONObject {
    val pageJson = JSONObject()
        .put("title", page.title)
        .put("author", page.author)
        .put("rating", page.rating)
        .put("description", page.description)
        .put("genres", page.genres)
        .put("tags", page.tags)
        .put("type", page.type)
        .put("status", page.status)
        .put("cover", page.coverUrl)
        .put("maxPage", page.maxPage)
        .put("currentList", page.currentList)
        .put("sid", page.sid)
        .put("associatedNames", page.associatedNames)
        .put("artist", page.artist)
        .put("year", page.year)
        .put("originalPublisher", page.originalPublisher)
        .put("completelyTranslated", page.completelyTranslated)
    val releases = JSONArray()
    page.releases.forEach { release ->
        releases.put(
            JSONObject()
                .put("chapter", release.chapter)
                .put("group", release.group)
                .put("date", release.date)
                .put("url", release.url)
                .put("rid", release.rid)
                .put("read", release.read)
        )
    }
    pageJson.put("releases", releases)
    val lists = JSONArray()
    page.lists.forEach { list ->
        lists.put(JSONObject().put("id", list.id).put("name", list.name))
    }
    pageJson.put("lists", lists)
    return JSONObject()
        .put("page", pageJson)
        .put("loadedPage", loadedPage)
        .put("savedChapter", page.releases.firstOrNull()?.chapter.orEmpty())
        .put("fetchedAt", fetchedAt)
}

fun cachedChapter(files: File, seriesUrl: String): String {
    if (seriesUrl.isBlank()) return ""
    return try {
        val raw = seriesFile(files, seriesUrl).takeIf { it.exists() }?.readText().orEmpty()
        if (raw.isBlank()) "" else JSONObject(raw).optString("savedChapter")
    } catch (_: Exception) {
        ""
    }
}

/** True only when the list's latest c-number is higher than the cached series page. */
fun seriesNeedsRefresh(files: File, novel: Novel): Boolean {
    if (novel.seriesUrl.isBlank()) return true
    val cached = loadSeriesCache(files, novel.seriesUrl) ?: return true
    if (cached.first.releases.isEmpty()) return true
    val incoming = chapterNum(novel.latestChapter)
    val saved = chapterNum(cachedChapter(files, novel.seriesUrl))
    if (incoming < 0 || saved < 0) return false
    return incoming > saved
}

/** Comparable key from an NU release-table date cell ("5 Aug 26",
 *  "08/05/26", "2026-08-05" — tolerant). -1 when unparsable (sorts last,
 *  keeping batch order among ties). */
fun nuDateKey(date: String): Int {
    val name = Regex("""(\d{1,2})\s+([A-Za-z]{3,9})\.?,?\s+(\d{2,4})""").find(date)
    if (name != null) {
        val months = listOf("jan", "feb", "mar", "apr", "may", "jun",
            "jul", "aug", "sep", "oct", "nov", "dec")
        val mo = months.indexOf(name.groupValues[2].take(3).lowercase()) + 1
        if (mo > 0) {
            var y = name.groupValues[3].toInt(); if (y < 100) y += 2000
            return y * 10000 + mo * 100 + name.groupValues[1].toInt()
        }
    }
    val num = Regex("""(\d{1,2})[/.\-](\d{1,2})[/.\-](\d{2,4})""").find(date)
    if (num != null) {
        var y = num.groupValues[3].toInt(); if (y < 100) y += 2000
        return y * 10000 + num.groupValues[1].toInt() * 100 + num.groupValues[2].toInt()
    }
    return -1
}

/** Keep old rows, add new ones. Same chapter+url is not duplicated.
 *  Output is ordered by DATE POSTED TO NU, newest first (Wayne,
 *  2026-10-20) — the old incoming+old concatenation batch-ordered the
 *  list every time a page-2 load or re-scrape merged in. */
fun mergeReleases(old: List<Release>, incoming: List<Release>): List<Release> {
    val seen = mutableSetOf<String>()
    val merged = mutableListOf<Release>()
    (incoming + old).forEach { release ->
        val key = release.chapter + "|" + release.url
        val existing = merged.indexOfFirst { it.chapter + "|" + it.url == key }
        if (existing < 0) {
            if (seen.add(key)) merged.add(release)
        } else {
            val prev = merged[existing]
            merged[existing] = prev.copy(
                rid = release.rid.ifBlank { prev.rid },
                read = prev.read || release.read
            )
        }
    }
    return merged.sortedByDescending { nuDateKey(it.date) }
}

fun applyListChapter(files: File, title: String, chapter: String) {
    val snap = loadListSnapshot(files)
    if (snap.novelsByList.isEmpty()) return
    val next = snap.novelsByList.mapValues { (_, rows) ->
        rows.map { row ->
            if (row.title == title && chapter.isNotBlank()) row.copy(latestChapter = chapter) else row
        }
    }
    saveListSnapshot(files, snap.copy(novelsByList = next))
}

/**
 * RSS items whose c-number is higher than both the list row and the series cache.
 * Used to queue SeriesChapterFetcher — not for notifications (see ChapterAlerts).
 */
fun rssUpdatesToFetch(files: File, rssNovels: List<Novel>): List<Novel> {
    val known = loadListSnapshot(files).novelsByList.values.flatten()
        .distinctBy { it.title }
        .associateBy { it.title.lowercase() }
    return rssNovels.mapNotNull { rss ->
        val match = known[rss.title.lowercase()] ?: return@mapNotNull null
        if (match.seriesUrl.isBlank()) return@mapNotNull null
        val incoming = chapterNum(rss.latestChapter)
        if (incoming < 0) return@mapNotNull null
        val savedPage = chapterNum(cachedChapter(files, match.seriesUrl))
        val savedList = chapterNum(match.latestChapter)
        val saved = maxOf(savedPage, savedList)
        if (saved > 0 && incoming <= saved) return@mapNotNull null
        match.copy(latestChapter = rss.latestChapter)
    }.distinctBy { it.seriesUrl }
}

/**
 * Lists we have never scraped (no series URLs on disk).
 * Prefetch must load these before it can find covers outside the open list.
 */
fun listsToHydrate(files: File, updateOff: Set<String>): List<ReadingList> {
    val snap = loadListSnapshot(files)
    return snap.lists.filter { list ->
        list.id.isNotBlank() &&
            list.id !in updateOff &&
            snap.novelsByList[list.id].orEmpty().none { it.seriesUrl.isNotBlank() }
    }
}

/** Series that still need a cover and belong to lists that are allowed to update. */
fun missingCoverQueue(
    files: File,
    coverCache: Map<String, String>,
    updateOff: Set<String>
): List<Novel> {
    val snap = loadListSnapshot(files)
    return snap.novelsByList
        .filterKeys { id -> id.isBlank() || id !in updateOff }
        .values
        .flatten()
        .distinctBy { it.title }
        .filter { novel ->
            novel.seriesUrl.isNotBlank() &&
                usableCoverUrl(novel.coverUrl).isBlank() &&
                usableCoverUrl(coverCache[novel.title]).isBlank()
        }
}

/** Keep prior updatedAt when the chapter string did not change. */
fun stampChapterTimes(oldRows: List<Novel>, newRows: List<Novel>): List<Novel> {
    val old = oldRows.associateBy { it.title }
    val now = System.currentTimeMillis()
    return newRows.map { row ->
        val prev = old[row.title]
        val changed = prev == null || prev.latestChapter != row.latestChapter
        row.copy(updatedAt = if (changed) now else prev?.updatedAt ?: 0L)
    }
}

/** How many series changed their latest-chapter string. Used for the list status line. */
fun chapterChangeCount(oldRows: List<Novel>, newRows: List<Novel>): Int {
    val oldMap = oldRows.associateBy { it.seriesUrl.ifBlank { it.title } }
    return newRows.count { row ->
        val key = row.seriesUrl.ifBlank { row.title }
        val previous = oldMap[key] ?: return@count false
        previous.latestChapter != row.latestChapter
    }
}
