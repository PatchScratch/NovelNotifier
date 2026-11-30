package com.patchscratch.novelnotifier.companion

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.patchscratch.novelnotifier.LockFiles
import com.patchscratch.novelnotifier.RemovedLines
import com.patchscratch.novelnotifier.TranslationKeys
import com.patchscratch.novelnotifier.TranslationSync
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * The translation lock files of this computer's library: the same files the
 * phone keeps under filesDir/xlate, in the same layout (LockFiles, shared) —
 * a global set of prompt.txt / glossary.txt / voices.txt, and one set per
 * series in a folder named by the series' key's hash.
 *
 * A desktop series has the phone's own key scheme (TranslationKeys:
 * `locallib://series/<id>`), so a lock layer reads the same on both. They are
 * kept under [home]/xlate. Every write goes through LockFiles: atomic,
 * skipped when it changes nothing, and remembering what a line-merged file
 * lost. The sync client (Batch 7d) journals them from here.
 */
class LocalLockFiles(home: File) {

    private val root = File(home, "xlate")

    /**
     * Told after every write that changed a file — the sync journals from it.
     * [origin] is the peer whose change a write is, for a sync; null for ours.
     */
    var onWrite: ((seriesKey: String, name: String, origin: String?) -> Unit)? = null

    /** Bumped by every write that changed a file — an open editor reloads on it. */
    var revision by mutableStateOf(0)
        private set

    /** Where a lock file lives: the global layer when [seriesKey] is blank, else the series' own. */
    fun file(seriesKey: String, name: String): File = LockFiles.layerDir(root, seriesKey).resolve(name)

    /** A lock file's text; blank when there is none yet. */
    fun read(seriesKey: String, name: String): String = LockFiles.read(file(seriesKey, name))

    /**
     * Write one lock file whole. False when the text is what the file already
     * holds or the write failed. Every change saves its own file and nothing
     * else — typing in the prompt never rewrites a glossary a sync has just
     * extended.
     */
    fun write(seriesKey: String, name: String, text: String, origin: String? = null): Boolean {
        val changed = try {
            LockFiles.write(file(seriesKey, name), text)
        } catch (_: Exception) {
            return false
        }
        if (changed) {
            revision++
            onWrite?.invoke(seriesKey, name, origin)
        }
        return changed
    }

    /** Which of the three lock files a layer holds. A look: nothing is created. */
    fun present(seriesKey: String): List<String> = LockFiles.present(LockFiles.layerDir(root, seriesKey))

    /**
     * The loser of a lock-file conflict, kept beside the winner — the sync
     * never deletes. Written whole, never over an earlier loser of the same
     * second.
     */
    fun keepConflict(seriesKey: String, name: String, content: String, at: Long): File {
        val f = file(seriesKey, LockFiles.conflictName(name, at) { candidate -> !file(seriesKey, candidate).exists() })
        com.patchscratch.novelnotifier.TranslationEdits.writeTextAtomic(f, content)
        revision++
        return f
    }

    /** The conflict copies a layer's folder holds — the older versions sync kept beside the winners. */
    fun conflictCopies(seriesKey: String): List<File> = LockFiles.conflictCopies(LockFiles.layerDir(root, seriesKey))

    // --- conflict copies: comparing and merging them is the desktop's (Wayne, 2026-11-29) ---
    // The phone keeps an older version beside the winner of two edited lock
    // files and says so in one line; this computer is where a person looks at
    // the two and decides.

    /**
     * What [copy]'s file could say instead: the current text with the copy's
     * lines that it lacks joined at its end — the sync's own line rule, so a
     * line this computer deleted stays out — for a file that merges by lines;
     * the current text itself for a prompt, which is a whole. What a person
     * starts from in the compare screen; nothing is written here.
     */
    fun mergedText(seriesKey: String, name: String, copy: File): String {
        val current = read(seriesKey, name)
        val older = LockFiles.read(copy)
        // Dated so that, where no line rule joins them, the current text is the one that stands.
        val (winner, _) = TranslationSync.mergeLock(
            TranslationSync.LockFile(current, 1), TranslationSync.LockFile(older, 0),
            TranslationSync.lockRule(name), removed = RemovedLines.read(file(seriesKey, name))
        )
        return winner.content
    }

    /**
     * Resolve a conflict copy: write [result] as the file's text — unless it
     * is null, when the current text stands — then the copy goes. A person
     * has looked, and that is what these copies were kept for; the write is
     * noted like any other, so the phone learns of it.
     */
    fun resolve(seriesKey: String, name: String, copy: File, result: String?) {
        if (result != null) write(seriesKey, name, result)
        copy.delete()
        revision++
    }

    companion object {
        /** The lock-file key of a series of this computer's library. */
        fun keyOf(series: LocalLibrary.Series): String = TranslationKeys.librarySeries(series.id)

    /** The file a conflict copy is an older version of: "prompt.conflict-20261130-120000-2.txt" → "prompt.txt". */
    fun fileOf(copyName: String): String =
        copyName.replace(Regex("""\.conflict-\d{8}-\d{6}(-\d+)?(?=\.[^.]+$)"""), "")

    /** When a conflict copy was kept, read off its name; null when it does not say. */
    fun keptAt(copyName: String): Long? = Regex("""\.conflict-(\d{8})-(\d{6})""").find(copyName)?.let { m ->
        runCatching { SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).parse(m.groupValues[1] + "-" + m.groupValues[2])?.time }.getOrNull()
    }
    }
}
