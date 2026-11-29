package com.patchscratch.novelnotifier

import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Which series a hash-named file or folder belongs to.
 *
 * The stores name things by `key.hashCode()` — a stored book's files by its
 * series URL, a lock folder by its series key — and a hash does not read
 * back. So a store notes each key here the first time it resolves one: one
 * small file per series, named by the hash and holding the key. A walk that
 * has only the files (the sync bootstrap, Batch 4) can then still tell whose
 * they are.
 *
 * Never a source of truth: a missing entry costs a walk one series' name,
 * until the store resolves that key again.
 */
class SeriesNameIndex(private val dir: File) {

    private val known = ConcurrentHashMap.newKeySet<String>()
    private val loaded = ConcurrentHashMap.newKeySet<String>()

    /** True when [key] was not known here before. */
    fun remember(key: String): Boolean {
        ensureLoaded()
        if (!known.add(hashOf(key))) return false
        return try {
            TranslationEdits.writeTextAtomic(dir.resolve(hashOf(key)), key)
            true
        } catch (_: Exception) {
            // Noted in memory all the same; the next start tries the file again.
            false
        }
    }

    /** Every key known here, by its hash. An unreadable or foreign entry is left out. */
    fun all(): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        dir.listFiles()?.forEach { f ->
            if (!f.isFile) return@forEach
            val key = try { f.readText().trim() } catch (_: Exception) { "" }
            if (key.isNotEmpty() && hashOf(key) == f.name) out[f.name] = key
        }
        return out
    }

    /** What is on disk joins the known set once per process. */
    private fun ensureLoaded() {
        if (!loaded.add("loaded")) return
        dir.listFiles()?.forEach { if (it.isFile) known.add(it.name) }
    }

    companion object {
        /** The stores' own naming: `key.hashCode()` as an unsigned 32-bit number. */
        fun hashOf(key: String): String = key.hashCode().toUInt().toString()
    }
}
