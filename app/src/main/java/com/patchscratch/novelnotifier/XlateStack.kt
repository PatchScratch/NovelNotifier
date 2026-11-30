package com.patchscratch.novelnotifier

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Novel-Mill-style translation lock files (github.com/PatchScratch/novel-mill):
 * prompt.txt / glossary.txt / voices.txt, concatenated into the system
 * message as "## <name>" sections. The mill keeps one folder per book on a
 * desktop; here the same files live under filesDir/xlate/ with TWO layers —
 * a global set and an optional per-series set:
 *
 *   xlate/prompt.txt, glossary.txt, voices.txt            (global)
 *   xlate/<seriesHash>/prompt.txt, glossary.txt, voices.txt (per series)
 *
 * Layering: a per-series prompt.txt REPLACES the global prompt (one persona
 * per series); glossary and voices CONCAT (global entries first, series
 * refinements after). All blank → the app's language-following default
 * prompt. Files are plain UTF-8 text, editable in-app per series.
 *
 * Auto-refinement (the piece the mill lacks): after each successfully
 * translated chapter, a small follow-up request shows the model the chapter
 * pairs plus the current per-series lock files and asks for NEW/CHANGED
 * glossary + voice lines as strict JSON; parsed lines append (deduped) to
 * the series files. Controlled by the xlate_auto_refine pref.
 */
object XlateStack {

    const val PROMPT = TranslationKeys.LOCK_PROMPT
    const val GLOSSARY = TranslationKeys.LOCK_GLOSSARY
    const val VOICES = TranslationKeys.LOCK_VOICES

    /** The lock files' root: filesDir/xlate, made on first use. */
    fun dir(context: Context): File = context.filesDir.resolve("xlate").apply { mkdirs() }

    /** A series' layer under it, named by its key's hash: xlate/<hash>. Made on call. */
    fun seriesDir(context: Context, seriesUrl: String): File =
        dir(context).resolve(seriesUrl.hashCode().toUInt().toString()).apply { mkdirs() }

    /** A layer's folder — the global one when [seriesKey] is blank. A look: nothing is created. */
    private fun folder(context: Context, seriesKey: String): File =
        if (seriesKey.isBlank()) dir(context) else dir(context).resolve(seriesKey.hashCode().toUInt().toString())

    /** The three lock files as one series sees them after layering. */
    data class LockFiles(val prompt: String, val glossary: String, val voices: String)

    /** Merged view of the lock files for a series (blank seriesUrl = global only). */
    fun load(context: Context, seriesUrl: String): LockFiles {
        val g = dir(context)
        val s = if (seriesUrl.isBlank()) null else seriesDir(context, seriesUrl)
        fun globalThenSeries(name: String): String {
            val gl = read(g.resolve(name))
            val sl = s?.let { read(it.resolve(name)) } ?: ""
            return listOf(gl, sl).filter { it.isNotBlank() }.joinToString("\n\n")
        }
        return LockFiles(
            // persona: series prompt wins outright when present
            prompt = (s?.let { read(it.resolve(PROMPT)) } ?: "").ifBlank { read(g.resolve(PROMPT)) },
            glossary = globalThenSeries(GLOSSARY),
            voices = globalThenSeries(VOICES)
        )
    }

    /** A lock file's text, trimmed; blank when it is absent or unreadable — a missing file is not an error. */
    fun read(f: File): String = try {
        if (f.isFile) f.readText().trim() else ""
    } catch (e: Exception) {
        DebugLog.log("XLATE", "lock file read failed '${f.name}'", e); ""
    }

    // --- the writes every caller goes through (Batch 4) ----------------------
    // Lock files sync by TranslationSync's rule — the prompt whole (newer
    // wins, the loser kept as a conflict copy), the glossary and list-style
    // voices line by line — so each write must land atomically, be skipped
    // when it changes nothing, and be noted in the sync journal only when it
    // did change something.

    /** Bumped by every write that changed a file — an open editor reloads on it. */
    var revision by mutableStateOf(0)
        private set

    /**
     * Where a lock file lives: the global layer when [seriesKey] is blank.
     * Resolving one notes the series (SeriesNames) — a lock folder is named
     * by a hash, and this is where its key is known.
     */
    fun file(context: Context, seriesKey: String, name: String): File {
        if (seriesKey.isNotBlank()) SeriesNames.resolve(context, seriesKey)
        return (if (seriesKey.isBlank()) dir(context) else seriesDir(context, seriesKey)).resolve(name)
    }

    /**
     * Which of the three lock files [seriesKey] has. A look: nothing is
     * created and the series is not noted — the sync bootstrap asks this of
     * thousands of series.
     */
    fun lockFilesPresent(context: Context, seriesKey: String): List<String> {
        val d = folder(context, seriesKey)
        if (!d.isDirectory) return emptyList()
        return listOf(PROMPT, GLOSSARY, VOICES).filter { d.resolve(it).isFile }
    }

    /**
     * Write one lock file whole. False when the text is what the file already
     * holds or the write failed. [origin] is the peer whose change this is,
     * for a sync — it goes to the journal so that peer skips its own work.
     */
    fun write(context: Context, seriesKey: String, name: String, text: String, origin: String? = null): Boolean {
        val changed = try {
            write(file(context, seriesKey, name), text)
        } catch (e: Exception) {
            DebugLog.log("XLATE", "lock file write failed '$name'", e)
            return false
        }
        if (changed) {
            revision++
            TranslationSyncLog.lock(context, seriesKey, name, origin)
        }
        return changed
    }

    /** Append [lines] to a lock file, skipping lines already present anywhere in it. */
    fun appendDeduped(context: Context, seriesKey: String, name: String, lines: List<String>) {
        val added = try {
            appendDeduped(file(context, seriesKey, name), lines)
        } catch (e: Exception) {
            DebugLog.log("XLATE", "lock file append failed '$name'", e)
            return
        }
        if (added > 0) {
            revision++
            TranslationSyncLog.lock(context, seriesKey, name)
            DebugLog.log("XLATE", "lock ${file(context, seriesKey, name).parentFile?.name}/$name +$added lines")
        }
    }

    // --- pure file level -------------------------------------------------------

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

    /** Returns how many lines were new. */
    fun appendDeduped(f: File, lines: List<String>): Int {
        if (lines.isEmpty()) return 0
        val base = read(f)
        val existing = base.split('\n').map { it.trim() }.filter { it.isNotBlank() }.toSet()
        val fresh = lines.map { it.trim() }.filter { it.isNotBlank() && it !in existing }
        if (fresh.isEmpty()) return 0
        write(f, if (base.isBlank()) fresh.joinToString("\n") else base + "\n" + fresh.joinToString("\n"))
        return fresh.size
    }

    /** The loser of a lock-file conflict, kept beside the winner (sync never deletes). */
    fun conflictCopy(context: Context, seriesKey: String, name: String, content: String, at: Long): File {
        val base = name.substringBeforeLast('.', name)
        val ext = name.substringAfterLast('.', "txt")
        val stamp = java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date(at))
        // Whole-or-nothing like every stored text, and never over an earlier
        // loser of the same second.
        var f = file(context, seriesKey, "$base.conflict-$stamp.$ext")
        var n = 2
        while (f.exists()) f = file(context, seriesKey, "$base.conflict-$stamp-${n++}.$ext")
        TranslationEdits.writeTextAtomic(f, content)
        // The editor lists the copies on this.
        revision++
        return f
    }

    private val CONFLICT_NAME = Regex("""^(.+)\.conflict-\d{8}-\d{6}(-\d+)?(\.txt)$""")

    /**
     * The conflict copies sync left in a layer's folder — the global layer
     * when [seriesKey] is blank — by name.
     */
    fun conflictCopies(context: Context, seriesKey: String): List<File> =
        folder(context, seriesKey).listFiles().orEmpty()
            .filter { it.isFile && CONFLICT_NAME.matches(it.name) }
            .sortedBy { it.name }

    /** Lock folders that none of [keys] names: what the sync bootstrap could not put a series to. */
    fun unattributedLockDirs(context: Context, keys: Collection<String>): Int {
        val hashes = keys.map { SeriesNameIndex.hashOf(it) }.toSet()
        return dir(context).listFiles().orEmpty()
            .count { it.isDirectory && it.name.isNotEmpty() && it.name.all { c -> c.isDigit() } && it.name !in hashes }
    }

    // --- refinement ----------------------------------------------------------------

    /** Refinement request's system message. */
    fun refineSystemPrompt(): String =
        "You maintain translation lock files for a Japanese-to-English light novel " +
            "translator. Given the current files and excerpts of a newly translated " +
            "chapter, reply with ONLY a JSON object: {\"glossary\": [\"…\"], " +
            "\"voices\": [\"…\"]} where each array holds NEW or CHANGED lines only — " +
            "glossary lines like \"アナベル = Anabel, baron's daughter\" (name or term = " +
            "exact English rendering, comma-separated notes) and voice lines like " +
            "\"ヨハン: gruff count's daughter, uses archaic 貴様\". Do not repeat lines " +
            "already in the files. Empty arrays when nothing new. No prose, no fences."

    /** Excerpts keep the request small: first/last pairs around a middle sample. */
    fun refineUserMessage(glossary: String, voices: String, jp: List<String>, en: List<String>, sample: Int = 30): String {
        val pairs = jp.indices.mapNotNull { i ->
            val j = jp.getOrNull(i)?.take(200)?.replace('\n', ' ') ?: return@mapNotNull null
            val e = en.getOrNull(i)?.take(200)?.replace('\n', ' ') ?: return@mapNotNull null
            if (j.isBlank() || e.isBlank()) null else "$j => $e"
        }
        val chosen = if (pairs.size <= sample) pairs else pairs.take(sample / 2) + listOf("…") + pairs.takeLast(sample / 2)
        return buildString {
            append("## glossary.txt\n").append(glossary.ifBlank { "(empty)" })
            append("\n\n## voices.txt\n").append(voices.ifBlank { "(empty)" })
            append("\n\n## chapter excerpts\n").append(chosen.joinToString("\n"))
        }
    }

    /** Strict-JSON reply → (glossaryLines, voiceLines); null = unusable. */
    fun parseRefineReply(content: String): Pair<List<String>, List<String>>? {
        val cleaned = content.trim()
            .replace("```json", "", ignoreCase = true)
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return try {
            val obj = JSONObject(cleaned.substring(start, end + 1))
            fun lines(key: String) = obj.optJSONArray(key)?.let { arr ->
                (0 until arr.length()).map { arr.optString(it) }
            } ?: emptyList()
            Pair(lines("glossary"), lines("voices"))
        } catch (e: Exception) {
            DebugLog.log("XLATE", "refine reply parse failed", e)
            null
        }
    }

    /**
     * Post-chapter refinement through the configured endpoint: ask for new
     * glossary/voice lines from the chapter's context, then autosave them to
     * the per-series lock files. Failures are logged and swallowed —
     * refinement must never break the reading flow.
     */
    suspend fun refineAfterChapter(
        context: Context,
        seriesUrl: String,
        jp: List<String>,
        en: List<String>,
        endpointBase: String,
        apiKey: String,
        model: String,
        temperature: Double
    ): Boolean = withContext(Dispatchers.IO) {
        if (seriesUrl.isBlank()) return@withContext false
        val s = seriesDir(context, seriesUrl)
        val glossary = read(s.resolve(GLOSSARY))
        val voices = read(s.resolve(VOICES))
        val content = try {
            TranslationClient.postChat(
                endpointBase, apiKey,
                org.json.JSONObject()
                    .put("model", model)
                    .put("temperature", temperature)
                    .put("messages", org.json.JSONArray()
                        .put(org.json.JSONObject().put("role", "system").put("content", refineSystemPrompt()))
                        .put(org.json.JSONObject().put("role", "user").put("content", refineUserMessage(glossary, voices, jp, en))))
            )
        } catch (e: Exception) {
            DebugLog.log("XLATE", "refine request failed", e); return@withContext false
        }
        val parsed = parseRefineReply(content) ?: return@withContext false
        appendDeduped(context, seriesUrl, GLOSSARY, parsed.first)
        appendDeduped(context, seriesUrl, VOICES, parsed.second)
        true
    }
}
