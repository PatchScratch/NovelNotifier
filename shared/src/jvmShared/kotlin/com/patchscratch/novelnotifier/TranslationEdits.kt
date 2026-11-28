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

    /** Which paragraphs of one chapter's translation were edited, and when. */
    data class Meta(val edited: List<Boolean>, val editedAt: List<Long>) {
        val anyEdited: Boolean get() = edited.any { it }
    }

    /** A chapter translation together with its edit markers. */
    data class Merged(val paragraphs: List<String>, val meta: Meta)

    /**
     * Fresh machine output for a chapter, with hand edits preserved.
     *
     * Translations are index-parallel to the source paragraphs (the
     * TranslationClient contract), so an edit is matched by index. Paragraphs
     * past the fresh length are gone from the source and take their marks
     * with them.
     */
    fun merge(previous: List<String>?, meta: Meta?, fresh: List<String>): Merged {
        val out = fresh.toMutableList()
        val edited = BooleanArray(fresh.size)
        val at = LongArray(fresh.size)
        if (previous != null && meta != null) {
            for (i in fresh.indices) {
                if (meta.edited.getOrNull(i) != true) continue
                val kept = previous.getOrNull(i) ?: continue
                out[i] = kept
                edited[i] = true
                at[i] = meta.editedAt.getOrNull(i) ?: 0L
            }
        }
        return Merged(out.toList(), Meta(edited.toList(), at.toList()))
    }

    /** Record a hand correction of one paragraph. */
    fun withEdit(paragraphs: List<String>, meta: Meta?, index: Int, text: String, now: Long): Merged {
        require(index in paragraphs.indices) { "paragraph $index outside 0..${paragraphs.lastIndex}" }
        val edited = flags(meta?.edited, paragraphs.size)
        val at = stamps(meta?.editedAt, paragraphs.size)
        edited[index] = true
        at[index] = now
        return Merged(paragraphs.toMutableList().also { it[index] = text }, Meta(edited.toList(), at.toList()))
    }

    /** Lift the mark on one paragraph: the next translate may replace it. */
    fun withoutEdit(paragraphs: List<String>, meta: Meta?, index: Int): Merged {
        val edited = flags(meta?.edited, paragraphs.size)
        val at = stamps(meta?.editedAt, paragraphs.size)
        if (index in edited.indices) {
            edited[index] = false
            at[index] = 0L
        }
        return Merged(paragraphs, Meta(edited.toList(), at.toList()))
    }

    fun metaToJson(meta: Meta): String = metaToJsonObject(meta).toString()

    fun metaFromJson(json: String?): Meta? = json?.let { j ->
        try {
            metaFromJsonObject(JSONObject(j))
        } catch (_: Exception) {
            null
        }
    }

    fun metaToJsonObject(meta: Meta): JSONObject = JSONObject()
        .put("e", JSONArray(meta.edited))
        .put("t", JSONArray(meta.editedAt))

    /** Null when the object carries no marks (the usual case for old files). */
    fun metaFromJsonObject(o: JSONObject): Meta? {
        val e = o.optJSONArray("e") ?: return null
        val t = o.optJSONArray("t")
        val edited = (0 until e.length()).map { e.optBoolean(it) }
        val at = (0 until e.length()).map { t?.optLong(it) ?: 0L }
        return Meta(edited, at)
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
}
