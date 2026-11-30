package com.patchscratch.novelnotifier

import android.content.Context
import java.io.File

/**
 * Where the phone keeps its shelves — the local library's and the Kakuyomu
 * / AlphaPolis categories: filesDir/categories.json, one document for every
 * site and library ("local:<libraryId>", "kakuyomu", "alphapolis"), carried
 * in backups.
 *
 * The shelves themselves ([CategoryState], [LocalCategory]) and every rule
 * for changing them live in the shared module ([Categories]), so the desktop's
 * own library shelves by the same rules. The names below stay for the app's
 * callers and do nothing but hand over.
 */
object CategoryStore {

    private const val FILE = "categories.json"

    // --- the rules, handed to the shared module ------------------------------

    fun parse(raw: String): CategoryState = Categories.parse(raw)

    fun toJson(state: CategoryState): String = Categories.toJson(state)

    fun add(state: CategoryState, name: String): CategoryState = Categories.add(state, name)

    fun rename(state: CategoryState, id: String, name: String): CategoryState = Categories.rename(state, id, name)

    /** Deleting a category clears its assignments (works fall to "All"). */
    fun delete(state: CategoryState, id: String): CategoryState = Categories.delete(state, id)

    fun setHidden(state: CategoryState, id: String, hidden: Boolean): CategoryState =
        Categories.setHidden(state, id, hidden)

    /** Move a work; null clears the assignment. Unknown ids are ignored. */
    fun move(state: CategoryState, workId: String, catId: String?): CategoryState =
        Categories.move(state, workId, catId)

    fun parseSites(raw: String): Map<String, CategoryState> = Categories.parseSites(raw)

    fun sitesToJson(sites: Map<String, CategoryState>): String = Categories.sitesToJson(sites)

    // --- device I/O ---------------------------------------------------------
    // File shape v2 (site-namespaced; AlphaPolis joined 2026-10-18):
    //   {"v":2,"sites":{"kakuyomu":{cats,assign},"alphapolis":{…}}}
    // v1 (flat {cats,assign}, Kakuyomu-only) migrates to the "kakuyomu"
    // entry on first read — parse/toJson keep the per-site shape.

    private fun readSites(context: Context): MutableMap<String, CategoryState> =
        parseSites(
            runCatching { File(context.filesDir, FILE).readText() }.getOrDefault("")
        ).toMutableMap()

    /** The site's category state (empty when the site has none yet). */
    fun load(context: Context, site: String): CategoryState =
        readSites(context)[site] ?: CategoryState()

    fun save(context: Context, site: String, state: CategoryState) {
        val sites = readSites(context)
        sites[site] = state
        File(context.filesDir, FILE).writeText(sitesToJson(sites))
    }
}
