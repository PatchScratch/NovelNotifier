package com.patchscratch.novelnotifier


/**
 * Tiny key/value store helpers over [KeyValueStore]: the phone's
 * "novel_prefs" SharedPreferences, the desktop's JSON file — the same keys.
 *
 * Keys you will see:
 *   cover_cache        — title|||https://…cover.jpg
 *   last_read          — title|||chapter|||url
 *   last_list_sync     — epoch millis of last successful list scrape
 *   last_walk          — epoch millis of the last walk of series pages
 *   list_notify_off    — list ids that must not alert
 *   list_update_off    — list ids that skip site hits (archives)
 *   series_notify_off  — series titles with the bell off
 *   rss_url, check_hours, nu_cookies, read_titles
 *
 * Larger data (full lists, series pages) lives in Cache.kt as JSON files.
 *
 * Keys are read and written exactly as SharedPreferences kept them.
 */

/** Load title → cover URL map. */
fun loadCoverCache(prefs: KeyValueStore): Map<String, String> {
    val stored = prefs.getStringSet("cover_cache", emptySet()) ?: emptySet()
    return stored.mapNotNull { row ->
        val parts = row.split("|||", limit = 2)
        if (parts.size == 2) parts[0] to parts[1] else null
    }.toMap()
}

/** Persist title → cover URL map as a StringSet of "title|||url" rows. */
fun saveCoverCache(prefs: KeyValueStore, cache: Map<String, String>) {
    prefs.edit {
        putStringSet("cover_cache", cache.map { "${it.key}|||${it.value}" }.toSet())
    }
}

/** SharedPreferences StringSet helper. Missing key → empty set, never null. */
fun loadIdSet(prefs: KeyValueStore, key: String): Set<String> {
    return prefs.getStringSet(key, emptySet()) ?: emptySet()
}

/** True if we have never synced, or the last list pull is older than [checkHours]. */
fun listSyncIsStale(prefs: KeyValueStore, checkHours: Int): Boolean {
    val last = prefs.getLong("last_list_sync", 0L)
    if (last == 0L) return true
    val maxAgeMs = checkHours.coerceAtLeast(1).toLong() * 60L * 60L * 1000L
    return System.currentTimeMillis() - last > maxAgeMs
}

fun markListSynced(prefs: KeyValueStore) {
    prefs.edit { putLong("last_list_sync", System.currentTimeMillis()) }
}

/**
 * How often a device may walk series pages: only when its last walk is
 * older than this (Wayne, 2026-12-01: one device's reads reach the others
 * by sync, so none reads the site again needlessly). It bounds how often,
 * not what: a page a device already has is never re-read for its age.
 */
const val WALK_MAX_AGE_MS: Long = 3L * 60L * 60L * 1000L

/** True if no series page was ever walked here, or the last walk is older than [WALK_MAX_AGE_MS]. */
fun walkIsStale(prefs: KeyValueStore, now: Long = System.currentTimeMillis()): Boolean {
    val last = prefs.getLong("last_walk", 0L)
    return last <= 0L || now - last >= WALK_MAX_AGE_MS
}

/** Note that series pages were walked here — a read, wherever it was made; the other devices learn of it by sync. */
fun markWalked(prefs: KeyValueStore, now: Long = System.currentTimeMillis()) {
    prefs.edit { putLong("last_walk", now) }
}

fun markSiteCheckNeeded(prefs: KeyValueStore) {
    prefs.edit { putBoolean("cf_needed", true) }
}

fun clearSiteCheckNeeded(prefs: KeyValueStore) {
    prefs.edit { putBoolean("cf_needed", false) }
}

fun siteCheckNeeded(prefs: KeyValueStore): Boolean {
    return prefs.getBoolean("cf_needed", false)
}

/** Human line for the list header, e.g. "synced 3m ago". */
fun lastListSyncLabel(prefs: KeyValueStore): String {
    val last = prefs.getLong("last_list_sync", 0L)
    if (last == 0L) return "never synced"
    val hours = (System.currentTimeMillis() - last) / (60L * 60L * 1000L)
    val minutes = ((System.currentTimeMillis() - last) / (60L * 1000L)) % 60L
    return if (hours >= 1) "synced ${hours}h ${minutes}m ago" else "synced ${minutes}m ago"
}

/** title → (chapter, chapterUrl). */
fun loadLastRead(prefs: KeyValueStore): Map<String, Pair<String, String>> =
    parseLastRead(loadIdSet(prefs, "last_read"))

/** The "title|||chapter|||url" rows as the map they stand for. */
fun parseLastRead(rows: Set<String>): Map<String, Pair<String, String>> =
    rows.mapNotNull { row ->
        val parts = row.split("|||", limit = 3)
        if (parts.size == 3) parts[0] to (parts[1] to parts[2]) else null
    }.toMap()

fun saveLastRead(prefs: KeyValueStore, lastRead: Map<String, Pair<String, String>>) {
    prefs.edit {
        putStringSet("last_read", lastReadRows(lastRead))
    }
}

/** The map as "title|||chapter|||url" rows, as the store and the wire both keep them. */
fun lastReadRows(lastRead: Map<String, Pair<String, String>>): Set<String> =
    lastRead.map { "${it.key}|||${it.value.first}|||${it.value.second}" }.toSet()

/** Keep the higher chapter when the site and the app both have a last-read. */
fun mergeLastReads(
    current: Map<String, Pair<String, String>>,
    incoming: Map<String, Pair<String, String>>
): Map<String, Pair<String, String>> {
    if (incoming.isEmpty()) return current
    val next = current.toMutableMap()
    incoming.forEach { (title, pair) ->
        val existing = next[title]
        val incomingNum = chapterNum(pair.first)
        val existingNum = chapterNum(existing?.first.orEmpty())
        if (existing == null || (incomingNum > 0 && incomingNum >= existingNum) || existingNum < 0) {
            next[title] = pair
        }
    }
    return next
}

/**
 * Merge the read-activity feed (rss_read_url, the type=read feed NU exposes)
 * into last_read — cross-device read sync: mark a chapter read on the phone,
 * the tablet picks it up on its next check. mergeLastReads keeps the higher
 * chapter, so this can never rewind progress. Items are skipped when they are
 * older than a deliberate back-track ([loadReadFloors] explains why).
 * Returns titles advanced.
 */
fun applyReadFeed(
    prefs: KeyValueStore,
    readItems: List<Pair<Novel, Long>>
): Int {
    if (readItems.isEmpty()) return 0
    val floors = loadReadFloors(prefs)
    val current = loadLastRead(prefs)
    val incoming = readItems.mapNotNull { (novel, date) ->
        if (novel.title.isBlank()) return@mapNotNull null
        val num = chapterNum(novel.latestChapter)
        if (num <= 0) return@mapNotNull null
        val floor = floors[novel.title]
        if (floor != null && !readFeedItemApplies(floor.first, floor.second, num, date)) {
            return@mapNotNull null // stale mark from before a deliberate back-track
        }
        novel.title to (novel.latestChapter to "")
    }.toMap()
    if (incoming.isEmpty()) return 0
    val merged = mergeLastReads(current, incoming)
    val advanced = incoming.count { (title, pair) ->
        val before = chapterNum(current[title]?.first.orEmpty())
        val after = chapterNum(pair.first)
        after > 0 && after > before
    }
    if (advanced > 0) saveLastRead(prefs, merged)
    return advanced
}

/**
 * May a read-feed item raise the position above a manual back-track floor?
 * Only if it was marked AFTER the correction — otherwise it is one of the
 * stale, higher marks the user deliberately moved away from. Pure for tests.
 */
fun readFeedItemApplies(floorNum: Int, floorTime: Long, itemNum: Int, itemTime: Long): Boolean {
    if (floorNum <= 0) return true
    if (itemNum <= floorNum) return true
    return itemTime > 0 && itemTime >= floorTime
}

/**
 * Manual read-position floors: title → (chapterNum, epochMillis). Written
 * whenever the user back-tracks or clears the tick in the RELEASES tab, so
 * the read-activity feed cannot silently undo the correction.
 */
fun recordReadFloor(prefs: KeyValueStore, title: String, chapterNum: Int) {
    val floors = loadReadFloors(prefs).toMutableMap()
    floors[title] = chapterNum to System.currentTimeMillis()
    prefs.edit {
        putStringSet("read_floor", floors.map { "${it.key}|||${it.value.first}|||${it.value.second}" }.toSet())
    }
}

fun loadReadFloors(prefs: KeyValueStore): Map<String, Pair<Int, Long>> {
    return loadIdSet(prefs, "read_floor").mapNotNull { row ->
        val parts = row.split("|||")
        val num = parts.getOrNull(1)?.toIntOrNull() ?: return@mapNotNull null
        val time = parts.getOrNull(2)?.toLongOrNull() ?: return@mapNotNull null
        parts[0] to (num to time)
    }.toMap()
}

const val LAYOUT_LIST = "list"
const val LAYOUT_GRID = "grid"
const val SORT_ALPHA = "alpha"
const val SORT_UNREAD_COUNT = "unread_count"
const val SORT_UNREAD_AGE = "unread_age"
const val SORT_UPDATE_TIME = "update_time"

fun loadLayoutMode(prefs: KeyValueStore): String {
    return prefs.getString("layout_mode", LAYOUT_GRID) ?: LAYOUT_GRID
}

fun saveLayoutMode(prefs: KeyValueStore, mode: String) {
    prefs.edit { putString("layout_mode", mode) }
}

/** Stack chapter alerts under one banner (default) or post them individually. */
fun loadStackAlerts(prefs: KeyValueStore): Boolean {
    return prefs.getBoolean("stack_notifications", true)
}

fun saveStackAlerts(prefs: KeyValueStore, stack: Boolean) {
    prefs.edit { putBoolean("stack_notifications", stack) }
}

// Theme modes (Settings → Display). "system" follows the OS light/dark switch
// with the green palette; "black" is the AMOLED variant of dark; "dynamic" is
// wallpaper colors on Android 12+; "custom" is the user's imported JSON theme.
const val THEME_SYSTEM = "system"
const val THEME_LIGHT = "light"
const val THEME_DARK = "dark"
const val THEME_BLACK = "black"
const val THEME_DYNAMIC = "dynamic"
const val THEME_CUSTOM = "custom"

fun loadThemeMode(prefs: KeyValueStore): String {
    return prefs.getString("theme_mode", THEME_SYSTEM) ?: THEME_SYSTEM
}

fun saveThemeMode(prefs: KeyValueStore, mode: String) {
    prefs.edit { putString("theme_mode", mode) }
}

// Reader-mode display prefs (Phase 3.2). view: "text", "web" or — local
// library ePubs only, v3.1 — "paged" (the Readium navigator).
const val READER_VIEW_TEXT = "text"
const val READER_VIEW_WEB = "web"
const val READER_VIEW_PAGED = "paged"

fun loadReaderView(prefs: KeyValueStore): String {
    return prefs.getString("reader_view", READER_VIEW_TEXT) ?: READER_VIEW_TEXT
}

fun saveReaderView(prefs: KeyValueStore, view: String) {
    prefs.edit { putString("reader_view", view) }
}

fun loadReaderTheme(prefs: KeyValueStore): String {
    return prefs.getString("reader_theme", "sepia") ?: "sepia"
}

fun saveReaderTheme(prefs: KeyValueStore, theme: String) {
    prefs.edit { putString("reader_theme", theme) }
}

fun loadReaderSerif(prefs: KeyValueStore): Boolean {
    return prefs.getBoolean("reader_serif", true)
}

fun saveReaderSerif(prefs: KeyValueStore, serif: Boolean) {
    prefs.edit { putBoolean("reader_serif", serif) }
}

/** Body font size in sp, clamped to a sane reading range. */
fun loadReaderFontSize(prefs: KeyValueStore): Int {
    return prefs.getInt("reader_font_size", 17).coerceIn(12, 28)
}

fun saveReaderFontSize(prefs: KeyValueStore, size: Int) {
    prefs.edit { putInt("reader_font_size", size.coerceIn(12, 28)) }
}

fun loadSortMode(prefs: KeyValueStore): String {
    return prefs.getString("sort_mode", SORT_UNREAD_AGE) ?: SORT_UNREAD_AGE
}

fun saveSortMode(prefs: KeyValueStore, mode: String) {
    prefs.edit { putString("sort_mode", mode) }
}

fun sortModeLabel(mode: String): String = when (mode) {
    SORT_ALPHA -> "Alphabetical"
    SORT_UNREAD_COUNT -> "Unread (Count)"
    SORT_UPDATE_TIME -> "Update Time"
    else -> "Unread (Update Age)"
}

// --- per-series translation-group filter (3.3, user request 2026-10-12) ---
// Excluded groups hide their rows in RELEASES and are skipped by bulk
// download / reading order. Keyed per series; blank-group rows never hide.

fun groupFilterKey(seriesUrl: String) = "group_off_" + seriesUrl.hashCode().toUInt().toString()

fun loadGroupOff(prefs: KeyValueStore, seriesUrl: String): Set<String> =
    prefs.getStringSet(groupFilterKey(seriesUrl), emptySet()) ?: emptySet()

fun saveGroupOff(prefs: KeyValueStore, seriesUrl: String, off: Set<String>) {
    prefs.edit { putStringSet(groupFilterKey(seriesUrl), off) }
}
