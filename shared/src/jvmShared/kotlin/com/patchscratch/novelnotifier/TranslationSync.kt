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
 * Lock files: the prompt is a whole file — the newer wins, and the loser is
 * handed back so the caller can keep it beside the winner. The glossary, and
 * the voices when both are lists, merge line by line instead (Wayne,
 * 2026-11-29): they are append-style files, so each side's lines are all
 * kept and nothing is a loser. A deletion never crosses — and a line this
 * device deleted is not handed back by the other side's copy of it
 * (RemovedLines).
 */
object TranslationSync {

    /** A chapter's translation as it travels: its paragraphs and their record. */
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

    /** How two versions of one lock file are reconciled. */
    enum class LockRule {
        /** A prose file: the newer version wins whole, the older is the loser. */
        WHOLE,
        /** A list of lines: every line of both files is kept. */
        LINES,
        /** Lines when both files are lists, otherwise whole. */
        LINES_IF_LIST
    }

    /** The rule for a lock file, by the name it is stored and synced under. */
    fun lockRule(name: String): LockRule = when (name) {
        TranslationKeys.LOCK_GLOSSARY -> LockRule.LINES
        TranslationKeys.LOCK_VOICES -> LockRule.LINES_IF_LIST
        else -> LockRule.WHOLE
    }

    /**
     * Winner first; the loser when the two differ, for a conflict copy. An
     * empty file is no loser.
     *
     * Under a line rule there is never a loser: ours stay as they stand and
     * the other side's that we lack join them at the end. [local] itself
     * comes back when the other side brought nothing new. [removed] is what
     * this device deleted from the file (RemovedLines): a copy of it on the
     * other side is not handed back.
     */
    fun mergeLock(
        local: LockFile?, incoming: LockFile, rule: LockRule = LockRule.WHOLE, removed: Set<String> = emptySet()
    ): Pair<LockFile, LockFile?> {
        if (local == null) return incoming to null
        if (local.content == incoming.content) return local to null
        if (rule.joinsLines(local.content, incoming.content)) {
            return (joinLines(local, incoming, removed) ?: local) to null
        }
        return if (incoming.updatedAt > local.updatedAt) {
            incoming to local.takeIf { it.content.isNotBlank() }
        } else {
            local to incoming.takeIf { it.content.isNotBlank() }
        }
    }

    /**
     * Whether a merge result may go to the journal under the SENDER's name.
     * Only when the result is exactly what was sent: when our side kept
     * something the sender lacks — a correction, a line of its own — the
     * sender has to learn of it, so the entry is ours and its next pull
     * carries it back. Without this a line merge would be one-way, and a
     * correction kept here would stay here.
     *
     * A chapter is "as sent" when its paragraphs are: what the merge kept
     * of our record beneath them (a dated lift, a loser) rides along
     * unremarked, as it did before.
     */
    fun echoes(incoming: Chapter, merged: Chapter): Boolean = incoming.paragraphs == merged.paragraphs

    /** The same for a lock file: as sent when the text is. */
    fun echoes(incoming: LockFile, merged: LockFile): Boolean = incoming.content == merged.content

    private fun LockRule.joinsLines(local: String, incoming: String): Boolean = when (this) {
        LockRule.WHOLE -> false
        LockRule.LINES -> true
        LockRule.LINES_IF_LIST -> isList(local) && isList(incoming)
    }

    /** No blank line inside: one entry per line. Blank is a list of nothing. */
    private fun isList(text: String): Boolean = text.isBlank() || text.lines().none { it.isBlank() }

    /**
     * Both files' lines — ours in their order, then the other side's that we
     * lack — or null when it brought nothing new. The other side's copy of a
     * line deleted here stays out: it would otherwise come back every time
     * the other device wrote the file.
     */
    private fun joinLines(local: LockFile, incoming: LockFile, removed: Set<String>): LockFile? {
        val have = local.content.lines().map { it.trim() }.filter { it.isNotEmpty() }.toHashSet()
        val fresh = incoming.content.lines().map { it.trim() }
            .filter { it.isNotEmpty() && it !in removed && have.add(it) }
        if (fresh.isEmpty()) return null
        val text = if (local.content.isBlank()) fresh.joinToString("\n")
        else local.content + "\n" + fresh.joinToString("\n")
        return LockFile(text, maxOf(local.updatedAt, incoming.updatedAt))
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

    /** Back again; an old payload without a record is plain machine output. */
    fun chapterFromJson(o: JSONObject): Chapter {
        val arr = o.optJSONArray("p") ?: JSONArray()
        val meta = o.optJSONObject("m")?.let { TranslationEdits.metaFromJsonObject(it) }
        return Chapter(
            (0 until arr.length()).map { arr.optString(it) },
            meta ?: TranslationEdits.Meta(emptyList(), emptyList())
        )
    }
}
