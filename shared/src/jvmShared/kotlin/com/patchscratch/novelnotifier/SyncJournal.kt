package com.patchscratch.novelnotifier

import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile

/**
 * Append-only log of what changed in the translation stores — the cursor
 * behind two-way sync (Batch 4).
 *
 * An entry NAMES a thing, it does not copy it: a pull reads the current
 * content from the store, so the journal never duplicates a translation and
 * always hands out the latest state of an item. One JSON object per line:
 *
 *   {"seq": 12, "at": 1730000000000, "origin": "client-id", "kind": "site", "key": {…}}
 *
 * [seq] grows with every append and is the cursor. [origin] is the client
 * that made the change — this device, or a peer whose change was applied
 * here — so a pull can leave a caller's own work out and nothing echoes
 * back. Past [COMPACT_ABOVE_LINES] the file is rewritten with only the
 * latest entry of each thing, whole-or-nothing — and, when that leaves it
 * just as long, not again until it has grown by a quarter.
 *
 * File-based so the Android app and the desktop share one implementation.
 * Every method is synchronized.
 */
class SyncJournal(
    private val file: File,
    private val clock: () -> Long = { System.currentTimeMillis() }
) {
    /** One line of the log: which thing ([kind] and [key]), when, and whose change it was. */
    data class Entry(val seq: Long, val at: Long, val origin: String?, val kind: String, val key: JSONObject) {
        /** The thing this entry names, whatever the order of [key]'s fields. */
        val identity: String get() = kind + "\u0000" + canonical(key)
        fun toJson(): JSONObject = JSONObject()
            .put("seq", seq).put("at", at)
            .put("origin", origin ?: JSONObject.NULL)
            .put("kind", kind).put("key", key)
    }

    /** [entries] oldest first; the [cursor] to ask from next; [more] when another page waits. */
    data class Page(val entries: List<Entry>, val cursor: Long, val more: Boolean)

    /** Add one entry and return it. Safe from any thread. */
    @Synchronized
    fun append(origin: String?, kind: String, key: JSONObject): Entry {
        val entry = Entry(lastSeq() + 1, clock(), origin, kind, key)
        file.parentFile?.mkdirs()
        // A crash can leave a half-written last line. End it, or the new
        // entry fuses onto it and both become unreadable.
        if (file.isFile && file.length() > 0) {
            RandomAccessFile(file, "rw").use { raf ->
                raf.seek(raf.length() - 1)
                if (raf.read() != '\n'.code) raf.write('\n'.code)
            }
        }
        file.appendText(entry.toJson().toString() + "\n")
        lastSeqCached = entry.seq
        if (lineCount() > compactAbove()) compact() else lineCountCached++
        return entry
    }

    /** The latest entry of each thing changed after [cursor]; at most [limit] of them. */
    @Synchronized
    fun since(cursor: Long, limit: Int = PAGE, excludeOrigin: String? = null): Page {
        val all = readAll()
        val latest = LinkedHashMap<String, Entry>()
        for (e in all) {
            if (e.seq <= cursor || e.origin == excludeOrigin) continue
            latest[e.identity] = e
        }
        val waiting = latest.values.sortedBy { it.seq }
        val page = waiting.take(limit.coerceAtLeast(1))
        val more = waiting.size > page.size
        // Nothing left for this caller: jump to the end, so entries it
        // authored itself are never walked again.
        val end = all.lastOrNull()?.seq ?: cursor
        return Page(page, if (more) page.last().seq else maxOf(cursor, end), more)
    }

    /** Keep only the latest entry of each thing. Returns how many lines went. */
    @Synchronized
    fun compact(): Int {
        val all = readAll()
        val latest = LinkedHashMap<String, Entry>()
        all.forEach { latest[it.identity] = it }
        val kept = latest.values.sortedBy { it.seq }
        TranslationEdits.writeTextAtomic(file, kept.joinToString("") { it.toJson().toString() + "\n" })
        lineCountCached = kept.size
        compactedTo = kept.size
        compactions++
        return all.size - kept.size
    }

    /**
     * When a compaction is worth a rewrite. Past [COMPACT_ABOVE_LINES] lines
     * the file is compacted — but a log of that many DIFFERENT things cannot
     * shrink, so it is then left alone until it has grown by a quarter
     * again. Otherwise every append past that size would rewrite the whole
     * file: a large install's bootstrap names thousands of things at once.
     */
    private fun compactAbove(): Int = maxOf(COMPACT_ABOVE_LINES, compactedTo + COMPACT_ABOVE_LINES / 4)

    /** How many times the log has been rewritten. */
    @get:Synchronized var compactions = 0
        private set

    // --- internals -----------------------------------------------------------

    private var lastSeqCached = -1L
    private var lineCountCached = -1
    private var compactedTo = 0

    private fun lastSeq(): Long {
        if (lastSeqCached < 0) lastSeqCached = readAll().lastOrNull()?.seq ?: 0L
        return lastSeqCached
    }

    private fun lineCount(): Int {
        if (lineCountCached < 0) lineCountCached = readAll().size
        return lineCountCached
    }

    /** Parsed lines in file order; a torn last line (a crash mid-append) is skipped. */
    private fun readAll(): List<Entry> {
        if (!file.isFile) return emptyList()
        return file.readLines().mapNotNull { raw ->
            val line = raw.trim()
            if (line.isEmpty()) return@mapNotNull null
            try {
                val o = JSONObject(line)
                Entry(o.getLong("seq"), o.optLong("at", 0L),
                    o.optString("origin").takeIf { it.isNotEmpty() },
                    o.getString("kind"), o.getJSONObject("key"))
            } catch (_: Exception) {
                null
            }
        }
    }

    /** Field order never matters, at any depth. */
    companion object {
        const val PAGE = 100
        const val COMPACT_ABOVE_LINES = 5000

        private fun canonical(v: Any?): String = when (v) {
            is JSONObject -> v.keys().asSequence().toList().sorted()
                .joinToString("\u0001") { it + "=" + canonical(v.opt(it)) }
            is org.json.JSONArray -> (0 until v.length()).joinToString("\u0002") { canonical(v.opt(it)) }
            else -> v.toString()
        }

        /**
         * A key object. A null value leaves its field out — never
         * JSONObject.NULL, which Android's org.json reads back as "null".
         */
        fun key(vararg pairs: Pair<String, Any?>): JSONObject = JSONObject().apply {
            pairs.forEach { (k, v) -> if (v != null) put(k, v) }
        }
    }
}
