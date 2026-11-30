package com.patchscratch.novelnotifier

import org.json.JSONObject

/**
 * Device-independent names for library books, whose ids differ per device
 * (Wayne's default, 2026-11-28): title, volume number, chapter count and
 * file size. Built from the library index alone — no epub is ever opened.
 *
 * Shared (Batch 7d, 2026-11-30) so the desktop's sync client names its books
 * the same way; each side builds it from its own index rows.
 */
class LibraryFingerprints(
    rows: List<JSONObject>,
    /** The library's volume parser; injectable so this stays testable off-device. */
    private val volumeOf: (String) -> Int = { volume(it) }
) {

    private val exact = HashMap<String, String>()
    private val byTriple = HashMap<String, MutableList<String>>()
    private val sizes = HashMap<String, Long>()
    private val names = HashMap<String, JSONObject>()

    init {
        rows.forEach { r ->
            val id = r.optString("id")
            val title = r.optString("title")
            val chapters = r.optInt("chapters", 0)
            val bytes = r.optLong("bytes", -1L)
            if (id.isBlank()) return@forEach
            exact.putIfAbsent(key(title, volumeOf(title), chapters, bytes), id)
            byTriple.getOrPut(key(title, volumeOf(title), chapters, -1)) { mutableListOf() }.add(id)
            sizes[id] = bytes
            names[id] = fingerprint(title, chapters, bytes, volumeOf)
        }
    }

    /**
     * This device's book id for a name sent by another device, or null. The
     * full name decides; only when a size is missing on one side may title,
     * volume and chapter count decide instead, and they must name exactly
     * one book — another edition of a volume is never guessed at.
     */
    fun resolve(fp: JSONObject): String? {
        val title = fp.optString("title")
        val chapters = fp.optInt("chapters", -1)
        val bytes = fp.optLong("bytes", -1)
        val volume = if (fp.has("volume")) fp.optInt("volume") else volumeOf(title)
        if (title.isBlank()) return null
        exact[key(title, volume, chapters, bytes)]?.let { return it }
        val candidates = byTriple[key(title, volume, chapters, -1)].orEmpty()
        val unmeasuredHere = candidates.any { (sizes[it] ?: -1L) < 0 }
        if (bytes > 0 && !unmeasuredHere) return null
        return candidates.singleOrNull()
    }

    /** The device-independent name of a book here, or null when it is gone. */
    fun of(bookId: String): JSONObject? = names[bookId]

    private fun key(title: String, volume: Int, chapters: Int, bytes: Long) =
        "$title\u0000$volume\u0000$chapters\u0000$bytes"

    companion object {
        /** -1 when the title carries no volume number. */
        fun volume(title: String): Int = LibraryTitles.volumeNumber(title).let { if (it == Int.MAX_VALUE) -1 else it }

        /** The name a library book travels under between devices, as JSON: title, volume, chapter count and the stamped file size. */
        fun fingerprint(title: String, chapters: Int, bytes: Long, volumeOf: (String) -> Int = { volume(it) }): JSONObject =
            JSONObject().put("title", title).put("volume", volumeOf(title)).put("chapters", chapters).put("bytes", bytes)
    }
}
