package com.patchscratch.novelnotifier

import android.content.Context
import java.io.File

/**
 * The one place the stores note which series a hash-named file or folder
 * belongs to (the notes are [SeriesNameIndex]'s).
 *
 * Stored books and lock folders are named by a hash of the series' key, and
 * a hash does not read back. A store resolves its series through here, and
 * a series noted for the first time on this install has what it holds named
 * in the sync journal at once: a book or folder that predates the note would
 * otherwise be nameless to the one-time bootstrap.
 */
object SeriesNames {
    @Volatile private var cached: SeriesNameIndex? = null

    private fun index(context: Context): SeriesNameIndex = cached ?: synchronized(this) {
        cached ?: SeriesNameIndex(File(context.filesDir, "series_names")).also { cached = it }
    }

    /** A store is about to resolve [key]: note it, and tell sync when it is new here. */
    fun resolve(context: Context, key: String) {
        if (key.isBlank()) return
        try {
            if (index(context.applicationContext).remember(key)) TranslationSyncLog.attributed(context, key)
        } catch (e: Exception) {
            DebugLog.log("SYNC", "series note failed for '${key.take(80)}': ${e.message}")
        }
    }

    /**
     * Note [key] and say nothing: the sync bootstrap does this for a series
     * whose contents it has just named, so a later first resolution does
     * not name them again.
     */
    fun note(context: Context, key: String) {
        if (key.isBlank()) return
        try { index(context.applicationContext).remember(key) } catch (_: Exception) { }
    }

    /** Every series noted here, by hash. */
    fun known(context: Context): Map<String, String> = index(context.applicationContext).all()
}
