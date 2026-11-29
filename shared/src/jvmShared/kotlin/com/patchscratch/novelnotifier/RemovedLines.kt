package com.patchscratch.novelnotifier

import java.io.File

/**
 * The lines this device deleted from a line-merged lock file (the glossary,
 * a list-style voices), kept one per line in a file beside it — so that sync
 * does not hand them back. A line merge keeps every line the other side
 * holds, which brought a line deleted here back as soon as the other device
 * next wrote the file (Wayne, 2026-11-29).
 *
 * Nothing here leaves the device: a deletion never crosses, and the other
 * side keeps its line. A line written again here is forgotten at once.
 *
 * Deleting a line on a phone is a run of backspaces, and each keystroke
 * rewrites the file with one character less. A line that vanished while a
 * shorter prefix of it took its place is still being deleted: the line the
 * run started from is carried along, and remembered when the last remnant
 * goes.
 */
object RemovedLines {

    private const val SUFFIX = ".removed"

    /** A file remembers at most this many lines; the oldest go first. */
    const val CAP = 2_000

    /** The lines of a lock file as they are compared: trimmed, never blank. */
    fun lines(text: String): Set<String> = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.toSet()

    /** Where [lockFile]'s deleted lines are kept. */
    fun file(lockFile: File): File = File(lockFile.parentFile, lockFile.name + SUFFIX)

    // This process is the only writer, so each file is read once.
    private val remembered = HashMap<File, LinkedHashSet<String>>()

    /** Per lock file: a remnant of a line under deletion → the line the run started from. */
    private val underDeletion = HashMap<File, HashMap<String, String>>()

    /** What [lockFile] has had deleted, as far as this device knows. */
    @Synchronized
    fun read(lockFile: File): Set<String> = load(lockFile).toSet()

    /**
     * [lockFile] was just rewritten from [oldText] to [newText]. Remembers
     * the lines that deleted; forgets the lines it wrote back.
     */
    @Synchronized
    fun update(lockFile: File, oldText: String, newText: String) {
        val old = lines(oldText)
        val now = lines(newText)
        val kept = load(lockFile)
        val before = LinkedHashSet(kept)
        kept.removeAll(now)
        val chain = underDeletion.getOrPut(lockFile) { HashMap() }
        for (gone in old - now) {
            val origin = chain.remove(gone) ?: gone
            // One character less of the same line: still going.
            val remnant = (now - old).firstOrNull { it.length < gone.length && gone.startsWith(it) }
            if (remnant != null) chain[remnant] = origin else kept += origin
        }
        // Typed back in full: no longer under deletion either.
        chain.entries.removeAll { it.value in now }
        while (kept.size > CAP) kept.remove(kept.first())
        if (kept != before) {
            val f = file(lockFile)
            if (kept.isEmpty()) f.delete() else TranslationEdits.writeTextAtomic(f, kept.joinToString("\n", postfix = "\n"))
        }
    }

    private fun load(lockFile: File): LinkedHashSet<String> = remembered.getOrPut(lockFile) {
        val f = file(lockFile)
        LinkedHashSet(lines(if (f.isFile) f.readText() else ""))
    }
}
