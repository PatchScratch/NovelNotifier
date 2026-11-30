package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Hand edits to machine translations.
 *
 * Wayne's rule (2026-11-28): a paragraph the user corrected is marked and
 * NEVER overwritten automatically — re-translating or re-downloading a chapter
 * replaces only the paragraphs that are still pure machine output. A user can
 * lift the mark deliberately ("Use machine translation again").
 *
 * Pure logic, shared by the Android app and the desktop. Two stores carry the
 * markers: site books embed them in the chapter XHTML (EpubStore) and
 * library books keep them in a JSON sidecar (TranslationSidecar).
 */
object TranslationEdits {

    /**
     * Which paragraphs of one chapter's translation were edited, and when.
     *
     * [liftedAt] records when the mark on a paragraph was lifted on purpose.
     * It has to outlive a re-translate: a device that still holds the old
     * edit must not send it back (TranslationSync).
     *
     * [superseded] keeps the edits a newer one replaced when devices
     * corrected the same paragraph — a loser is never simply dropped, and
     * several are kept one per line.
     *
     * [updatedAt] is when this translation was last written by anyone
     * (translate, edit, lift, sync); 0 = unknown. The lists may be shorter
     * than the chapter — read them through the accessors.
     */
    data class Meta(
        val edited: List<Boolean>,
        val editedAt: List<Long>,
        val liftedAt: List<Long> = emptyList(),
        val superseded: List<String> = emptyList(),
        val updatedAt: Long = 0L
    ) {
        val anyEdited: Boolean get() = edited.any { it }

        /** When the paragraph was last corrected by hand; 0 if never. */
        fun editTime(index: Int): Long = editedAt.getOrElse(index) { 0L }

        /** When "use machine translation again" lifted the paragraph's mark; 0 if never. */
        fun liftTime(index: Int): Long = liftedAt.getOrElse(index) { 0L }

        /** The text a losing correction had, one per line when several were kept; blank if none. */
        fun loser(index: Int): String = superseded.getOrElse(index) { "" }

        /** True when anything beyond the paragraph list is on record. */
        val recorded: Boolean
            get() = anyEdited || liftedAt.any { it != 0L } ||
                superseded.any { it.isNotEmpty() } || updatedAt != 0L

        /** Every list stretched to [size], so two records of one chapter compare equal. */
        fun padded(size: Int): Meta = copy(
            edited = edited.pad(size, false),
            editedAt = editedAt.pad(size, 0L),
            liftedAt = liftedAt.pad(size, 0L),
            superseded = superseded.pad(size, "")
        )

        private fun <T> List<T>.pad(size: Int, fill: T): List<T> =
            if (this.size >= size) this else this + List(size - this.size) { fill }
    }

    /** A chapter translation together with its edit markers. */
    data class Merged(val paragraphs: List<String>, val meta: Meta)

    /**
     * Fresh machine output for a chapter, with hand edits preserved.
     *
     * Translations are index-parallel to the source paragraphs (the
     * TranslationClient contract), so an edit is matched by index. Paragraphs
     * past the fresh length are gone from the source and take their marks
     * with them. A lifted paragraph stays lifted.
     */
    fun merge(previous: List<String>?, meta: Meta?, fresh: List<String>, now: Long = 0L): Merged {
        val out = fresh.toMutableList()
        val edited = BooleanArray(fresh.size)
        val at = LongArray(fresh.size)
        val lifted = LongArray(fresh.size)
        val lost = arrayOfNulls<String>(fresh.size)
        if (previous != null && meta != null) {
            for (i in fresh.indices) {
                lifted[i] = meta.liftTime(i)
                if (meta.edited.getOrNull(i) != true) continue
                val kept = previous.getOrNull(i) ?: continue
                out[i] = kept
                edited[i] = true
                at[i] = meta.editTime(i)
                lost[i] = meta.loser(i)
            }
        }
        return Merged(
            out.toList(),
            Meta(edited.toList(), at.toList(), lifted.toList(), lost.map { it ?: "" }, now)
        )
    }

    /** Record a hand correction of one paragraph. It outranks any earlier lift. */
    fun withEdit(paragraphs: List<String>, meta: Meta?, index: Int, text: String, now: Long): Merged {
        require(index in paragraphs.indices) { "paragraph $index outside 0..${paragraphs.lastIndex}" }
        val edited = flags(meta?.edited, paragraphs.size)
        val at = stamps(meta?.editedAt, paragraphs.size)
        val lifted = stamps(meta?.liftedAt, paragraphs.size)
        edited[index] = true
        at[index] = now
        lifted[index] = 0L
        return Merged(
            paragraphs.toMutableList().also { it[index] = text },
            Meta(edited.toList(), at.toList(), lifted.toList(), paddedLosers(meta, paragraphs.size), now)
        )
    }

    /**
     * Lift the mark on one paragraph: the next translate may replace it.
     * The lift itself is dated, so it holds against an older edit elsewhere.
     */
    fun withoutEdit(paragraphs: List<String>, meta: Meta?, index: Int, now: Long = System.currentTimeMillis()): Merged {
        val edited = flags(meta?.edited, paragraphs.size)
        val at = stamps(meta?.editedAt, paragraphs.size)
        val lifted = stamps(meta?.liftedAt, paragraphs.size)
        if (index in edited.indices) {
            edited[index] = false
            at[index] = 0L
            lifted[index] = now
        }
        return Merged(
            paragraphs,
            Meta(edited.toList(), at.toList(), lifted.toList(), paddedLosers(meta, paragraphs.size), now)
        )
    }

    /** A record as the sidecar stores it; what is not on record is left out. */
    fun metaToJson(meta: Meta): String = metaToJsonObject(meta).toString()

    /** Back again; null for a missing or unreadable record. */
    fun metaFromJson(json: String?): Meta? = json?.let { j ->
        try {
            metaFromJsonObject(JSONObject(j))
        } catch (_: Exception) {
            null
        }
    }

    /** Only what is on record is written; a plain translation adds "u" alone. */
    fun metaToJsonObject(meta: Meta): JSONObject {
        val o = JSONObject()
        if (meta.updatedAt != 0L) o.put("u", meta.updatedAt)
        if (meta.anyEdited) {
            o.put("e", JSONArray(meta.edited))
            o.put("t", JSONArray(meta.editedAt))
        }
        if (meta.liftedAt.any { it != 0L }) o.put("l", JSONArray(meta.liftedAt))
        if (meta.superseded.any { it.isNotEmpty() }) o.put("s", JSONArray(meta.superseded))
        return o
    }

    /**
     * Null when the object carries no record — the usual case for files
     * written before any of this existed. Older objects hold "e"/"t" only.
     */
    fun metaFromJsonObject(o: JSONObject): Meta? {
        val e = o.optJSONArray("e")
        if (e == null && !o.has("u")) return null
        fun <T> list(a: JSONArray?, get: (Int) -> T): List<T> =
            a?.let { (0 until it.length()).map(get) } ?: emptyList()
        return Meta(
            edited = list(e) { e!!.optBoolean(it) },
            editedAt = list(o.optJSONArray("t")) { o.optJSONArray("t")!!.optLong(it) },
            liftedAt = list(o.optJSONArray("l")) { o.optJSONArray("l")!!.optLong(it) },
            superseded = list(o.optJSONArray("s")) { o.optJSONArray("s")!!.optString(it) },
            updatedAt = o.optLong("u", 0L)
        )
    }

    /**
     * Make serialized JSON safe inside a `<script>` element of our chapter
     * XHTML. A typed `</script>` would end the block early and corrupt every
     * later re-parse; a bare `&` or `<` breaks strict XML readers. JSON
     * decoders turn the escapes back into the original characters.
     */
    fun embedSafe(json: String): String =
        json.replace("<", "\\u003c").replace(">", "\\u003e").replace("&", "\\u0026")

    /**
     * Write a text file whole-or-nothing: into a sibling temp file first, then
     * an atomic rename over the target. A crash mid-write leaves the previous
     * file intact instead of a torn one (the lesson of the 2026-10-23 index
     * loss).
     */
    fun writeTextAtomic(file: File, text: String) {
        file.parentFile?.mkdirs()
        val tmp = File(file.parentFile, file.name + ".tmp")
        try {
            tmp.writeText(text)
            moveReplacing(tmp, file)
        } catch (e: Exception) {
            tmp.delete()
            throw e
        }
    }

    /** Replace [target] with [from]; same directory, so the rename is atomic. */
    fun moveReplacing(from: File, target: File) {
        try {
            Files.move(from.toPath(), target.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(from.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    private fun flags(existing: List<Boolean>?, size: Int): BooleanArray {
        val out = BooleanArray(size)
        existing?.forEachIndexed { i, v -> if (i < size && v) out[i] = true }
        return out
    }

    private fun stamps(existing: List<Long>?, size: Int): LongArray {
        val out = LongArray(size)
        existing?.forEachIndexed { i, v -> if (i < size) out[i] = v }
        return out
    }

    private fun paddedLosers(meta: Meta?, size: Int): List<String> =
        List(size) { meta?.loser(it) ?: "" }
}
