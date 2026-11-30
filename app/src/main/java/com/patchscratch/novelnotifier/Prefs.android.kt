package com.patchscratch.novelnotifier

import android.content.SharedPreferences
import android.webkit.CookieManager

/** The phone's door into the shared Prefs.kt: the same names, a SharedPreferences
 *  where the shared functions take a KeyValueStore. One-line handovers, so no
 *  caller in the app changed when the helpers moved (Batch 7f). What is
 *  Android's own stays below. */

fun loadCoverCache(prefs: SharedPreferences): Map<String, String> =
    loadCoverCache(prefs.store)

fun saveCoverCache(prefs: SharedPreferences, cache: Map<String, String>) =
    saveCoverCache(prefs.store, cache)

fun loadIdSet(prefs: SharedPreferences, key: String): Set<String> =
    loadIdSet(prefs.store, key)

fun listSyncIsStale(prefs: SharedPreferences, checkHours: Int): Boolean =
    listSyncIsStale(prefs.store, checkHours)

fun markListSynced(prefs: SharedPreferences) =
    markListSynced(prefs.store)

fun markSiteCheckNeeded(prefs: SharedPreferences) =
    markSiteCheckNeeded(prefs.store)

fun clearSiteCheckNeeded(prefs: SharedPreferences) =
    clearSiteCheckNeeded(prefs.store)

fun siteCheckNeeded(prefs: SharedPreferences): Boolean =
    siteCheckNeeded(prefs.store)

fun lastListSyncLabel(prefs: SharedPreferences): String =
    lastListSyncLabel(prefs.store)

fun loadLastRead(prefs: SharedPreferences): Map<String, Pair<String, String>> =
    loadLastRead(prefs.store)

fun saveLastRead(prefs: SharedPreferences, lastRead: Map<String, Pair<String, String>>) =
    saveLastRead(prefs.store, lastRead)

fun applyReadFeed(prefs: SharedPreferences, readItems: List<Pair<Novel, Long>>): Int =
    applyReadFeed(prefs.store, readItems)

fun recordReadFloor(prefs: SharedPreferences, title: String, chapterNum: Int) =
    recordReadFloor(prefs.store, title, chapterNum)

fun loadReadFloors(prefs: SharedPreferences): Map<String, Pair<Int, Long>> =
    loadReadFloors(prefs.store)

fun loadLayoutMode(prefs: SharedPreferences): String =
    loadLayoutMode(prefs.store)

fun saveLayoutMode(prefs: SharedPreferences, mode: String) =
    saveLayoutMode(prefs.store, mode)

fun loadStackAlerts(prefs: SharedPreferences): Boolean =
    loadStackAlerts(prefs.store)

fun saveStackAlerts(prefs: SharedPreferences, stack: Boolean) =
    saveStackAlerts(prefs.store, stack)

fun loadThemeMode(prefs: SharedPreferences): String =
    loadThemeMode(prefs.store)

fun saveThemeMode(prefs: SharedPreferences, mode: String) =
    saveThemeMode(prefs.store, mode)

fun loadReaderView(prefs: SharedPreferences): String =
    loadReaderView(prefs.store)

fun saveReaderView(prefs: SharedPreferences, view: String) =
    saveReaderView(prefs.store, view)

fun loadReaderTheme(prefs: SharedPreferences): String =
    loadReaderTheme(prefs.store)

fun saveReaderTheme(prefs: SharedPreferences, theme: String) =
    saveReaderTheme(prefs.store, theme)

fun loadReaderSerif(prefs: SharedPreferences): Boolean =
    loadReaderSerif(prefs.store)

fun saveReaderSerif(prefs: SharedPreferences, serif: Boolean) =
    saveReaderSerif(prefs.store, serif)

fun loadReaderFontSize(prefs: SharedPreferences): Int =
    loadReaderFontSize(prefs.store)

fun saveReaderFontSize(prefs: SharedPreferences, size: Int) =
    saveReaderFontSize(prefs.store, size)

fun loadSortMode(prefs: SharedPreferences): String =
    loadSortMode(prefs.store)

fun saveSortMode(prefs: SharedPreferences, mode: String) =
    saveSortMode(prefs.store, mode)

fun loadGroupOff(prefs: SharedPreferences, seriesUrl: String): Set<String> =
    loadGroupOff(prefs.store, seriesUrl)

fun saveGroupOff(prefs: SharedPreferences, seriesUrl: String, off: Set<String>) =
    saveGroupOff(prefs.store, seriesUrl, off)

/**
 * Push the saved NU cookie header back into CookieManager.
 * Hidden WebViews read CookieManager, not SharedPreferences. After a process
 * kill or "clear cookies", login would look saved in Settings but scrapes
 * would run logged-out. Call once on app start.
 */
fun applySavedCookies(prefs: SharedPreferences) {
    val header = prefs.getString("nu_cookies", "").orEmpty()
    if (header.isBlank()) return
    val manager = CookieManager.getInstance()
    manager.setAcceptCookie(true)
    header.split(";").map { it.trim() }.filter { it.contains("=") }.forEach { cookie ->
        manager.setCookie("https://www.novelupdates.com", cookie)
    }
    manager.flush()
}
