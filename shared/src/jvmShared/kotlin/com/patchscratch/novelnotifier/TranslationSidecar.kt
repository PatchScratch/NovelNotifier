package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Chapter translations for LOCAL LIBRARY books: JSON sidecars beside the
 * epubs, which are never rewritten (linked originals stay untouched).
 *
 *   <dir>/<bookId>.json → { "<chapter>": [paragraphs],
 *                           "<chapter>:meta": { "e": [edited…], "t": [time…] } }
 *
 * The ":meta" key appears only once a paragraph has been edited by hand;
 * sidecars written before edits existed carry plain arrays and read as before.
 *
 * File-based so the Android app (filesDir) and the desktop share one
 * implementation. All read-modify-write cycles run under one lock and are
 * written whole-or-nothing.
 */
object TranslationSidecar {

    private val lock = Any()
    private const val META_SUFFIX = ":meta"

    /**
     * Told after every write that changed a chapter — putMerged, edit,
     * clearEdit, applySynced, a restore. The app feeds the sync journal
     * from it; null until one is installed. Runs under the store lock.
     */
    @Volatile var onChange: ((bookId: String, chapterIndex: Int, origin: String?) -> Unit)? = null

    /** A book's sidecar file: <dir>/<bookId>.json. */
    fun file(dir: File, bookId: String): File = File(dir, "$bookId.json")

    /** A chapter's stored paragraphs; null when it has none. */
    fun get(dir: File, bookId: String, chapterIndex: Int): List<String>? = synchronized(lock) {
        paragraphs(read(file(dir, bookId)), chapterIndex)
    }

    /** A chapter's record of corrections; null when none was ever kept. */
    fun meta(dir: File, bookId: String, chapterIndex: Int): TranslationEdits.Meta? = synchronized(lock) {
        metaOf(read(file(dir, bookId)), chapterIndex)
    }

    /** Whether the book's chapter carries a translation. */
    fun has(dir: File, bookId: String, chapterIndex: Int): Boolean =
        get(dir, bookId, chapterIndex) != null

    /** Store fresh machine output for a chapter, keeping hand-edited paragraphs. */
    fun putMerged(dir: File, bookId: String, chapterIndex: Int, fresh: List<String>): TranslationEdits.Merged =
        synchronized(lock) {
            val f = file(dir, bookId)
            val root = read(f) ?: JSONObject()
            val merged = TranslationEdits.merge(
                paragraphs(root, chapterIndex), metaOf(root, chapterIndex), fresh, System.currentTimeMillis()
            )
            write(f, bookId, root, chapterIndex, merged)
            merged
        }

    /**
     * Fold another device's translation of one chapter into this book's
     * sidecar (Batch 4; the rule is TranslationSync.mergeChapter). A chapter
     * this device never translated is taken as it comes. False when nothing
     * changed. [origin] — the peer whose change this is — is passed on,
     * unless the merge kept something of ours that the peer lacks: a
     * correction is news to it, so the change is then reported as ours.
     */
    fun applySynced(
        dir: File, bookId: String, chapterIndex: Int, incoming: TranslationSync.Chapter, origin: String? = null
    ): Boolean = synchronized(lock) {
        val f = file(dir, bookId)
        val root = read(f) ?: JSONObject()
        val local = paragraphs(root, chapterIndex)?.let {
            TranslationSync.Chapter(it, metaOf(root, chapterIndex) ?: TranslationEdits.Meta(emptyList(), emptyList()))
        }
        val merged = TranslationSync.mergeChapter(local, incoming)
        if (merged === local) return@synchronized false
        write(f, bookId, root, chapterIndex, TranslationEdits.Merged(merged.paragraphs, merged.meta),
            origin.takeIf { TranslationSync.echoes(incoming, merged) })
        true
    }

    /** Correct one paragraph by hand. Null when the chapter has no translation to edit. */
    fun edit(
        dir: File, bookId: String, chapterIndex: Int, index: Int, text: String,
        now: Long = System.currentTimeMillis()
    ): List<String>? = synchronized(lock) {
        update(dir, bookId, chapterIndex) { p, m -> TranslationEdits.withEdit(p, m, index, text, now) }
    }

    /** Lift the mark on one paragraph; the text stays until the next translate. */
    fun clearEdit(dir: File, bookId: String, chapterIndex: Int, index: Int): List<String>? = synchronized(lock) {
        update(dir, bookId, chapterIndex) { p, m -> TranslationEdits.withoutEdit(p, m, index) }
    }

    /** How many chapters of the book carry a translation (menu coverage). */
    fun translatedCount(dir: File, bookId: String, chapterCount: Int): Int = synchronized(lock) {
        val root = read(file(dir, bookId)) ?: return 0
        chapterKeys(root).count().coerceAtMost(chapterCount)
    }

    /** The chapters of this book that carry a translation, in index order. */
    fun chapters(dir: File, bookId: String): List<Int> = synchronized(lock) {
        read(file(dir, bookId))?.let { chapterKeys(it).mapNotNull { it.toIntOrNull() } }?.sorted() ?: emptyList()
    }

    /** Every sidecar in [dir], by book id. */
    fun books(dir: File): List<String> =
        dir.listFiles { f -> f.isFile && f.name.endsWith(".json") }
            ?.map { it.name.removeSuffix(".json") }?.sorted() ?: emptyList()

    /** Forget a book's sidecar — when the book leaves the library. */
    fun deleteBook(dir: File, bookId: String) {
        runCatching { file(dir, bookId).delete() }
    }

    /** True when any chapter of this sidecar carries a hand edit. */
    fun hasAnyEdits(file: File): Boolean {
        val root = read(file) ?: return false
        return chapterKeys(root).any { metaOf(root, it.toInt())?.anyEdited == true }
    }

    /**
     * Restore: fold a backup's sidecar into the device's own. Never deletes.
     * A chapter the device lacks is added; one it already holds wins, unless
     * it has no hand edits and the backup's copy does. Returns chapters written.
     */
    fun mergeInto(dir: File, bookId: String, incomingJson: String): Int = synchronized(lock) {
        val incoming = runCatching { JSONObject(incomingJson) }.getOrNull() ?: return 0
        val f = file(dir, bookId)
        val root = read(f) ?: JSONObject()
        var written = 0
        for (key in chapterKeys(incoming)) {
            val index = key.toInt()
            val incomingParagraphs = paragraphs(incoming, index) ?: continue
            val incomingMeta = metaOf(incoming, index)
            val mine = paragraphs(root, index)
            val take = mine == null ||
                (metaOf(root, index)?.anyEdited != true && incomingMeta?.anyEdited == true)
            if (!take) continue
            write(f, bookId, root, index, TranslationEdits.Merged(incomingParagraphs, incomingMeta ?: TranslationEdits.Meta(emptyList(), emptyList())))
            written++
        }
        return written
    }

    // --- internals -----------------------------------------------------------

    private fun update(
        dir: File, bookId: String, chapterIndex: Int,
        transform: (List<String>, TranslationEdits.Meta?) -> TranslationEdits.Merged
    ): List<String>? {
        val f = file(dir, bookId)
        val root = read(f) ?: return null
        val previous = paragraphs(root, chapterIndex) ?: return null
        val merged = transform(previous, metaOf(root, chapterIndex))
        write(f, bookId, root, chapterIndex, merged)
        return merged.paragraphs
    }

    private fun read(f: File): JSONObject? =
        if (!f.isFile) null else runCatching { JSONObject(f.readText()) }.getOrNull()

    /** Chapter keys only — never the ":meta" companions. */
    private fun chapterKeys(root: JSONObject): List<String> =
        root.keys().asSequence().filter { !it.endsWith(META_SUFFIX) && root.optJSONArray(it) != null }.toList()

    private fun paragraphs(root: JSONObject?, chapterIndex: Int): List<String>? =
        root?.optJSONArray(chapterIndex.toString())?.let { a -> (0 until a.length()).map { a.optString(it) } }

    private fun metaOf(root: JSONObject?, chapterIndex: Int): TranslationEdits.Meta? =
        root?.optJSONObject(chapterIndex.toString() + META_SUFFIX)?.let { TranslationEdits.metaFromJsonObject(it) }

    private fun write(f: File, bookId: String, root: JSONObject, chapterIndex: Int, merged: TranslationEdits.Merged, origin: String? = null) {
        root.put(chapterIndex.toString(), JSONArray(merged.paragraphs))
        // The ":meta" companion stays while anything is on record — a dated
        // lift must survive too, or another device's old edit comes back.
        if (merged.meta.recorded) {
            root.put(chapterIndex.toString() + META_SUFFIX, TranslationEdits.metaToJsonObject(merged.meta))
        } else {
            root.remove(chapterIndex.toString() + META_SUFFIX)
        }
        TranslationEdits.writeTextAtomic(f, root.toString())
        onChange?.invoke(bookId, chapterIndex, origin)
    }
}
