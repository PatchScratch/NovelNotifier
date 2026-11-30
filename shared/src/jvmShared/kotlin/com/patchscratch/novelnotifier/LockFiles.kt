package com.patchscratch.novelnotifier

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The translation lock files at the file level: where a layer lives, how a
 * file is read, written and appended to, and how a conflict copy is named
 * and found — with nothing of a device or a sync journal in it. The phone's
 * XlateStack and the desktop's own editor (companion LocalLockFiles) both
 * stand on this (Batch 7c, 2026-11-30), so a lock file behaves the same on
 * both.
 *
 * The layout is novel-mill's (github.com/PatchScratch/novel-mill): under a
 * root, a global set of prompt.txt / glossary.txt / voices.txt and, in a
 * folder named by a series key's hash, a per-series set. The files are plain
 * UTF-8 text. A per-series prompt replaces the global one; glossaries and
 * voices stack, global first.
 *
 * Lock files sync by TranslationSync's rule — the prompt whole (newer wins,
 * the loser kept as a conflict copy), the glossary and list-style voices
 * line by line — so each write lands atomically, is skipped when it changes
 * nothing, and remembers what a line-merged file lost.
 */
object LockFiles {

    const val PROMPT = TranslationKeys.LOCK_PROMPT
    const val GLOSSARY = TranslationKeys.LOCK_GLOSSARY
    const val VOICES = TranslationKeys.LOCK_VOICES

    /**
     * The layer's folder under [root]: the global one when [seriesKey] is
     * blank, else the series' own, named by its key's hash (SeriesNameIndex).
     * A look: nothing is created.
     */
    fun layerDir(root: File, seriesKey: String): File =
        if (seriesKey.isBlank()) root else root.resolve(SeriesNameIndex.hashOf(seriesKey))

    /** A lock file's text, trimmed; blank when it is absent or unreadable — a missing file is not an error. */
    fun read(f: File): String = try {
        if (f.isFile) f.readText().trim() else ""
    } catch (e: Exception) {
        DebugLog.log("XLATE", "lock file read failed '${f.name}'", e); ""
    }

    /** Atomic; false when the file already holds exactly [text]. */
    fun write(f: File, text: String): Boolean {
        val before = read(f)
        if (before == text.trim()) return false
        f.parentFile?.mkdirs()
        TranslationEdits.writeTextAtomic(f, text)
        // What a line-merged file lost is remembered, so that sync does not
        // hand it back (the prompt is a whole file; nothing to remember).
        if (TranslationSync.lockRule(f.name) != TranslationSync.LockRule.WHOLE) RemovedLines.update(f, before, text)
        return true
    }

    /** Append [lines] to a lock file, skipping lines already present anywhere in it. Returns how many were new. */
    fun appendDeduped(f: File, lines: List<String>): Int {
        if (lines.isEmpty()) return 0
        val base = read(f)
        val existing = base.split('\n').map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val fresh = lines.map { it.trim() }.filter { it.isNotBlank() && it !in existing }
        if (fresh.isEmpty()) return 0
        write(f, if (base.isBlank()) fresh.joinToString("\n") else base + "\n" + fresh.joinToString("\n"))
        return fresh.size
    }

    /** Which of the three lock files the layer's folder [dir] holds. A look: nothing is created. */
    fun present(dir: File): List<String> {
        if (!dir.isDirectory) return emptyList()
        return listOf(PROMPT, GLOSSARY, VOICES).filter { dir.resolve(it).isFile }
    }

    private val CONFLICT_NAME = Regex("""^(.+)\.conflict-\d{8}-\d{6}(-\d+)?(\.txt)$""")

    /**
     * The name of a conflict copy — the loser of a lock-file conflict, which
     * sync keeps beside the winner (it never deletes): the file's own name,
     * the time, and a number when that second is taken. [free] says whether
     * a name is not in use yet, so an earlier loser of the same second is
     * never written over.
     */
    fun conflictName(name: String, at: Long, free: (String) -> Boolean): String {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "txt")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.ROOT).format(Date(at))
        var candidate = "$base.conflict-$stamp.$ext"
        var n = 2
        while (!free(candidate)) candidate = "$base.conflict-$stamp-${n++}.$ext"
        return candidate
    }

    /** Whether [name] is a conflict copy's. */
    fun isConflictCopy(name: String): Boolean = CONFLICT_NAME.matches(name)

    /** The conflict copies in a layer's folder, by name. */
    fun conflictCopies(dir: File): List<File> =
        dir.listFiles().orEmpty()
            .filter { it.isFile && isConflictCopy(it.name) }
            .sortedBy { it.name }
}
