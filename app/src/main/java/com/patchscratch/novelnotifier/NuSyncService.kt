package com.patchscratch.novelnotifier

import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone's end of the Novel Updates data sync (Wayne, 2026-12-01): what
 * this device holds for a desktop to compare against, the entries it asks
 * for, the covers it lacks, and the bundle it pushes back — all through
 * [NuCacheSync], the rules both sides run. Takes the files root and the
 * prefs store, no Context, so it is tested on plain JSON.
 */
class NuSyncService(private val files: File, private val prefs: KeyValueStore) {

    /** Every series entry with its read time and size, every cover key, the stamps. */
    fun manifest(): JSONObject = NuCacheSync.manifest(files, prefs)

    /** The list snapshot, the whitelisted prefs and the stamps. */
    fun snapshot(): JSONObject = NuCacheSync.snapshot(files, prefs)

    /** The asked entries, as many as fit in maxBytes — never more than [NuCacheSync.MAX_BYTES]. */
    fun pull(body: JSONObject): JSONObject {
        val keys = strings(body.optJSONArray("keys"))
        require(keys.size <= NuCacheSync.MAX_KEYS) { "too many keys" }
        return NuCacheSync.entries(files, keys, body.optInt("maxBytes", NuCacheSync.PAGE_BYTES))
    }

    /** The other device's bundle, merged into this device's stores. */
    fun push(body: JSONObject): JSONObject = NuCacheSync.apply(files, prefs, body)

    /** GET nu/cover/{key}: the cover file, if this device holds one. */
    fun cover(key: String): File? = NuCacheSync.coverFile(files, key)

    /** A JSON array of texts as a list, blank entries left out. */
    private fun strings(arr: JSONArray?): List<String> =
        arr?.let { a -> (0 until a.length()).mapNotNull { i -> a.optString(i).takeIf { it.isNotBlank() } } }.orEmpty()
}
