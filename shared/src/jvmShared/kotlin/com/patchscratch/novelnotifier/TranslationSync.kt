package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.json.JSONObject

/**
 * Two-way sync of chapter translations (Wayne's rules, 2026-11-28): sync
 * never deletes, a conflict keeps the winner and preserves the loser, and a
 * correction typed by hand is never overwritten automatically.
 *
 * Pure logic, shared by the Android app and the desktop. [mergeChapter]
 * folds the same chapter's translation as another device holds it into the
 * local one, paragraph by paragraph:
 *
 *  - an edited paragraph beats machine output, whatever the time — unless
 *    the mark was lifted LATER on the other device (a deliberate revert);
 *  - two edits: the newer wins and the older is kept in the record;
 *  - machine against machine: the newer translation wins;
 *  - equal clocks resolve the same way on both devices (by text), so they
 *    converge instead of trading states forever.
 *
 * Lock files are whole files: the newer wins, and the loser is handed back
 * so the caller can keep it beside the winner.
 */
object TranslationSync {

    data class Chapter(val paragraphs: List<String>, val meta: TranslationEdits.Meta)

    /** Lock file content and when it was last written (file mtime). */
    data class LockFile(val content: String, val updatedAt: Long)

    /** Fold [incoming] into [local]. Returns [local] itself when nothing changes. */
    fun mergeChapter(local: Chapter?, incoming: Chapter): Chapter {
        if (local == null) return incoming
        val ls = local.paragraphs
        val rs = incoming.paragraphs
        val lm = local.meta
        val rm = incoming.meta
        if (ls == rs && lm.padded(ls.size) == rm.padded(rs.size)) return local

        val n = maxOf(ls.size, rs.size)
        val text = arrayOfNulls<String>(n)
        val edited = BooleanArray(n)
        val at = LongArray(n)
        val lifted = LongArray(n)
        val lost = arrayOfNulls<String>(n)
        var tookRemote = false

        // Take paragraph [i] from one side. Whatever either side kept as a
        // loser travels with it, and this conflict's loser joins them — an
        // earlier loser is never dropped.
        fun take(i: Int, right: Boolean, loser: String? = null) {
            val p = if (right) rs else ls
            val m = if (right) rm else lm
            val other = if (right) lm else rm
            text[i] = p.getOrNull(i)
            edited[i] = m.edited.getOrNull(i) == true
            at[i] = m.editTime(i)
            lifted[i] = m.liftTime(i)
            lost[i] = keepLoser(keepLoser(m.loser(i), other.loser(i)), loser)
            if (right) tookRemote = true
        }

        for (i in 0 until n) {
            val lt = ls.getOrNull(i)
            val rt = rs.getOrNull(i)
            when {
                // A paragraph only one side has (the source changed): keep it.
                lt == null -> take(i, right = true)
                rt == null -> take(i, right = false)
                else -> {
                    val le = lm.edited.getOrNull(i) == true
                    val re = rm.edited.getOrNull(i) == true
                    val la = lm.editTime(i)
                    val ra = rm.editTime(i)
                    when {
                        // The same state on both sides (one edit, already
                        // shared): keep what is on record here, plus
                        // anything the other copy kept.
                        lt == rt && le == re && la == ra -> take(i, right = false)
                        le && re ->
                            // Two edits: the newer wins. A clock tie is
                            // broken by text, the same way on both sides.
                            if (ra > la || (ra == la && rt > lt)) take(i, true, loser = lt.takeIf { it != rt })
                            else take(i, false, loser = rt.takeIf { it != lt })
                        le && !re ->
                            // An edit beats machine output — unless the
                            // mark was lifted later on the other side.
                            if (rm.liftTime(i) > la) take(i, true, loser = lt.takeIf { it != rt }) else take(i, false)
                        !le && re ->
                            if (lm.liftTime(i) > ra) take(i, false, loser = rt.takeIf { it != lt }) else take(i, true)
                        else ->
                            // Machine against machine: newer wins, a clock
                            // tie by text. The same text is no change, however
                            // recently the other side wrote it.
                            if (rt != lt && (rm.updatedAt > lm.updatedAt ||
                                (rm.updatedAt == lm.updatedAt && rt > lt))) take(i, true)
                            else take(i, false)
                    }
                    // Whichever way it went, a lift on record stays on
                    // record: a third device may still hold the old edit.
                    lifted[i] = maxOf(lm.liftTime(i), rm.liftTime(i))
                }
            }
        }
        val merged = Chapter(
            text.map { it.orEmpty() },
            TranslationEdits.Meta(
                edited.toList(), at.toList(), lifted.toList(), lost.map { it.orEmpty() },
                // Only the other side's content moves the chapter's time on;
                // a record that merely notes a loser is not a new version.
                if (tookRemote) maxOf(lm.updatedAt, rm.updatedAt) else lm.updatedAt
            )
        )
        return if (merged == local.copy(meta = local.meta.padded(n))) local else merged
    }

    /** Winner first; the loser when the two differ, for a conflict copy. An empty file is no loser. */
    fun mergeLock(local: LockFile?, incoming: LockFile): Pair<LockFile, LockFile?> {
        if (local == null) return incoming to null
        if (local.content == incoming.content) return local to null
        return if (incoming.updatedAt > local.updatedAt) {
            incoming to local.takeIf { it.content.isNotBlank() }
        } else {
            local to incoming.takeIf { it.content.isNotBlank() }
        }
    }

    /**
     * Losers are kept one per line. [kept] is what is already on record,
     * [lost] what joins it; nothing is dropped and nothing is written twice.
     */
    private fun keepLoser(kept: String, lost: String?): String {
        val lines = kept.split('\n').filter { it.isNotEmpty() }.toMutableList()
        lost?.split('\n')?.forEach { if (it.isNotEmpty() && it !in lines) lines.add(it) }
        return lines.joinToString("\n")
    }

    // --- wire format (the LAN API's JSON) -------------------------------------

    fun chapterToJson(c: Chapter): JSONObject = JSONObject()
        .put("p", JSONArray(c.paragraphs))
        .put("m", c.meta.takeIf { it.recorded }?.let { TranslationEdits.metaToJsonObject(it) } ?: JSONObject())

    fun chapterFromJson(o: JSONObject): Chapter {
        val arr = o.optJSONArray("p") ?: JSONArray()
        val meta = o.optJSONObject("m")?.let { TranslationEdits.metaFromJsonObject(it) }
        return Chapter(
            (0 until arr.length()).map { arr.optString(it) },
            meta ?: TranslationEdits.Meta(emptyList(), emptyList())
        )
    }
}
