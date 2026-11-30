package com.patchscratch.novelnotifier

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * The phone side of two-way sync (Batch 4), behind POST /api/v1/sync.
 *
 * A request carries what the caller changed and a cursor; the reply carries
 * what changed here since that cursor. Both directions go through the
 * stores' own locked paths, so a remote session can do nothing the reader's
 * own edit dialog cannot — and sync never deletes: a thing this device does
 * not have is reported as skipped, never created and never removed.
 *
 * Things travel under device-independent names:
 *   site     a chapter of a site series        {series: url, chapter: url}
 *   library  a chapter of a library book       {book: {title, volume, chapters, bytes}, chapter: n}
 *   lock     one prompt/glossary/voices file  {scope: global|site|library, series, name}
 *
 * Library book ids differ per device, so a book is matched by its title,
 * volume number, chapter count and file size (the size the library index
 * stamps). A library series' lock files are matched by the series' name.
 *
 * Runs under LanApiServer's writeGate, like every mutation.
 */
class TranslationSyncService(private val ctx: Context) {

    /**
         * One sync round. [caller] is the peer's client id — its own earlier
         * changes are not handed back to it — and [body] the request JSON:
         * {clientId, cursor, limit?, push:[change…]}. The reply is {cursor,
         * more, applied, conflicts, skipped, changes}. Each pushed change is
         * applied on its own: one that cannot be is reported under `skipped`
         * and the rest go on.
         */
    fun handle(caller: String, body: JSONObject): JSONObject {
        val cursor = body.optLong("cursor", 0L).coerceAtLeast(0L)
        val limit = body.optInt("limit", SyncJournal.PAGE).coerceIn(1, MAX_PAGE)

        val applied = JSONObject().put("site", 0).put("library", 0).put("lock", 0)
        val conflicts = JSONArray()
        val skipped = JSONArray()
        val push = body.optJSONArray("push") ?: JSONArray()
        for (i in 0 until push.length()) {
            val c = push.optJSONObject(i) ?: continue
            try {
                when (c.optString("kind")) {
                    "site" -> applySite(c, caller, applied, skipped)
                    "library" -> applyLibrary(c, caller, applied, skipped)
                    "lock" -> applyLock(c, caller, applied, conflicts, skipped)
                    else -> skipped.put(reason(c, "unknown kind"))
                }
            } catch (e: Exception) {
                skipped.put(reason(c, "invalid: ${e.message?.take(80)}"))
            }
        }

        val page = TranslationSyncLog.journalOf(ctx).since(cursor, limit, excludeOrigin = caller)
        val changes = JSONArray()
        page.entries.forEach { e -> describe(e)?.let { changes.put(it) } }

        return JSONObject()
            .put("ok", true)
            .put("cursor", page.cursor)
            .put("more", page.more)
            .put("applied", applied)
            .put("conflicts", conflicts)
            .put("skipped", skipped)
            .put("changes", changes)
    }

    // --- push -----------------------------------------------------------------

    private fun chapterOf(c: JSONObject): TranslationSync.Chapter? =
        c.optJSONObject("translation")?.let { runCatching { TranslationSync.chapterFromJson(it) }.getOrNull() }
            ?.takeIf { it.paragraphs.isNotEmpty() }

    private fun applySite(c: JSONObject, caller: String, applied: JSONObject, skipped: JSONArray) {
        val series = c.optString("series")
        val chapter = c.optString("chapter")
        val incoming = chapterOf(c)
        if (series.isBlank() || chapter.isBlank() || incoming == null) {
            skipped.put(reason(c, "invalid")); return
        }
        when (EpubStore.applySyncedTranslation(ctx, series, chapter, incoming, origin = caller)) {
            EpubStore.SyncApply.NOT_STORED -> skipped.put(reason(c, "chapter not stored here"))
            else -> applied.put("site", applied.getInt("site") + 1)
        }
    }

    private fun applyLibrary(c: JSONObject, caller: String, applied: JSONObject, skipped: JSONArray) {
        val fingerprint = c.optJSONObject("book")
        val chapter = c.optInt("chapter", -1)
        val incoming = chapterOf(c)
        if (fingerprint == null || chapter < 0 || incoming == null) {
            skipped.put(reason(c, "invalid")); return
        }
        val bookId = fingerprints.resolve(fingerprint)
        if (bookId == null) { skipped.put(reason(c, "no such book here")); return }
        LocalTranslationStore.applySynced(ctx, bookId, chapter, incoming, caller)
        applied.put("library", applied.getInt("library") + 1)
    }

    private fun applyLock(c: JSONObject, caller: String, applied: JSONObject, conflicts: JSONArray, skipped: JSONArray) {
        val name = c.optString("name")
        if (name !in LOCK_FILES) { skipped.put(reason(c, "invalid")); return }
        val seriesKey = when (c.optString("scope")) {
            "global" -> ""
            // A site series this device does not know is skipped like an
            // unknown book is: a lock file for a series it never had would
            // only be an orphan folder (Wayne, 2026-11-29).
            "site" -> c.optString("series").takeIf { it.isNotBlank() && TranslationSyncLog.knowsSite(ctx, it) }
            "library" -> c.optString("series").takeIf { it.isNotBlank() }?.let { name ->
                LocalLibraryStore.seriesList(ctx).firstOrNull { normalize(it.name) == normalize(name) }
                    ?.let { TranslationKeys.librarySeries(it.id) }
            }
            else -> null
        }
        if (seriesKey == null) { skipped.put(reason(c, "no such series here")); return }

        val f = XlateStack.file(ctx, seriesKey, name)
        val local = if (f.isFile) TranslationSync.LockFile(XlateStack.read(f), f.lastModified()) else null
        val incoming = TranslationSync.LockFile(c.optString("content"), c.optLong("at", System.currentTimeMillis()))
        // An empty file where this device has none is not a change to make.
        if (local == null && incoming.content.isBlank()) { skipped.put(reason(c, "empty")); return }
        // A line this device deleted is not handed back by the other side's copy of it.
        val (winner, loser) = TranslationSync.mergeLock(
            local, incoming, TranslationSync.lockRule(name), removed = RemovedLines.read(f)
        )
        // The older file is never dropped: it is kept beside the winner,
        // and written first — a death between the two loses nothing.
        loser?.let {
            val copy = XlateStack.conflictCopy(ctx, seriesKey, name, it.content, it.updatedAt)
            conflicts.put(
                JSONObject().put("scope", scopeOf(seriesKey)).put("series", publicSeries(seriesKey))
                    .put("name", name).put("kept", copy.name)
            )
        }
        var written = true
        if (winner !== local) {
            // A line of ours the merge kept is news to the sender: then the
            // entry is ours, and its next pull brings it there.
            written = XlateStack.write(ctx, seriesKey, name, winner.content,
                origin = caller.takeIf { TranslationSync.echoes(incoming, winner) })
        }
        if (written) applied.put("lock", applied.getInt("lock") + 1)
        else skipped.put(reason(c, "write failed"))
    }

    // --- pull -----------------------------------------------------------------

    /** The current state of one journaled thing; null when it no longer exists here. */
    private fun describe(e: SyncJournal.Entry): JSONObject? = when (e.kind) {
        "site" -> {
            val series = e.key.optString("series")
            val chapter = e.key.optString("chapter")
            val stored = EpubStore.readTranslation(ctx, series, chapter) ?: return null
            JSONObject().put("kind", "site").put("series", series).put("chapter", chapter).put("at", e.at)
                .put("translation", TranslationSync.chapterToJson(TranslationSync.Chapter(stored.paragraphs, stored.meta)))
        }
        "library" -> {
            val bookId = e.key.optString("book")
            val chapter = e.key.optInt("chapter", -1)
            val dir = LocalTranslationStore.dir(ctx)
            val paragraphs = TranslationSidecar.get(dir, bookId, chapter) ?: return null
            JSONObject().put("kind", "library").put("book", fingerprints.of(bookId) ?: return null)
                .put("chapter", chapter).put("at", e.at)
                .put("translation", TranslationSync.chapterToJson(
                    TranslationSync.Chapter(paragraphs, TranslationSidecar.meta(dir, bookId, chapter) ?: TranslationEdits.Meta(emptyList(), emptyList()))
                ))
        }
        "lock" -> {
            val seriesKey = e.key.optString("series")
            val name = e.key.optString("name")
            val f = XlateStack.file(ctx, seriesKey, name)
            // An empty file has nothing to carry to another device.
            val content = if (f.isFile) XlateStack.read(f) else return null
            if (content.isBlank()) return null
            val series = publicSeries(seriesKey)
            if (TranslationKeys.isLibrarySeries(seriesKey) && series.isBlank()) return null
            JSONObject().put("kind", "lock").put("scope", scopeOf(seriesKey)).put("series", series)
                .put("name", name).put("at", f.lastModified()).put("content", content)
        }
        else -> null
    }

    // --- naming ---------------------------------------------------------------

    /** The journal's local series key → the scope it travels under. */
    private fun scopeOf(seriesKey: String): String = when {
        seriesKey.isBlank() -> "global"
        TranslationKeys.isLibrarySeries(seriesKey) -> "library"
        else -> "site"
    }

    /** A site series keeps its URL; a library series travels under its name. */
    private fun publicSeries(seriesKey: String): String {
        if (!TranslationKeys.isLibrarySeries(seriesKey)) return seriesKey
        return LocalLibraryStore.seriesById(ctx, seriesKey.removePrefix("locallib://series/"))?.name ?: ""
    }

    private val fingerprints by lazy { LibraryFingerprints(LocalLibraryStore.indexRows(ctx)) }

    private fun reason(c: JSONObject, why: String): JSONObject = JSONObject()
        .put("kind", c.optString("kind"))
        .put("series", c.optString("series"))
        .put("chapter", c.optString("chapter"))
        .put("book", c.optJSONObject("book")?.optString("title").orEmpty())
        .put("name", c.optString("name"))
        .put("reason", why)

    companion object {
        const val MAX_PAGE = 500
        val LOCK_FILES = setOf(XlateStack.PROMPT, XlateStack.GLOSSARY, XlateStack.VOICES)

        /** How library series are told apart across devices: by name, trimmed and case-folded — their ids are this device's own. */
        fun normalize(name: String): String = name.trim().lowercase()
    }
}

/**
 * Device-independent names for library books, whose ids differ per device
 * (Wayne's default, 2026-11-28): title, volume number, chapter count and
 * file size. Built from the library index alone — no epub is ever opened.
 */
class LibraryFingerprints(
    rows: List<JSONObject>,
    /** The library's volume parser; injectable so this stays testable off-device. */
    private val volumeOf: (String) -> Int = { volume(it) }
) {

    private val exact = HashMap<String, String>()
    private val byTriple = HashMap<String, MutableList<String>>()
    private val sizes = HashMap<String, Long>()
    private val names = HashMap<String, JSONObject>()

    init {
        rows.forEach { r ->
            val id = r.optString("id")
            val title = r.optString("title")
            val chapters = r.optInt("chapters", 0)
            val bytes = r.optLong("bytes", -1L)
            if (id.isBlank()) return@forEach
            exact.putIfAbsent(key(title, volumeOf(title), chapters, bytes), id)
            byTriple.getOrPut(key(title, volumeOf(title), chapters, -1)) { mutableListOf() }.add(id)
            sizes[id] = bytes
            names[id] = fingerprint(title, chapters, bytes, volumeOf)
        }
    }

    /**
     * This device's book id for a name sent by another device, or null. The
     * full name decides; only when a size is missing on one side may title,
     * volume and chapter count decide instead, and they must name exactly
     * one book — another edition of a volume is never guessed at.
     */
    fun resolve(fp: JSONObject): String? {
        val title = fp.optString("title")
        val chapters = fp.optInt("chapters", -1)
        val bytes = fp.optLong("bytes", -1)
        val volume = if (fp.has("volume")) fp.optInt("volume") else volumeOf(title)
        if (title.isBlank()) return null
        exact[key(title, volume, chapters, bytes)]?.let { return it }
        val candidates = byTriple[key(title, volume, chapters, -1)].orEmpty()
        val unmeasuredHere = candidates.any { (sizes[it] ?: -1L) < 0 }
        if (bytes > 0 && !unmeasuredHere) return null
        return candidates.singleOrNull()
    }

    /** The device-independent name of a book here, or null when it is gone. */
    fun of(bookId: String): JSONObject? = names[bookId]

    private fun key(title: String, volume: Int, chapters: Int, bytes: Long) =
        "$title\u0000$volume\u0000$chapters\u0000$bytes"

    companion object {
        /** -1 when the title carries no volume number. */
        fun volume(title: String): Int = LocalLibraryStore.volumeNumber(title).let { if (it == Int.MAX_VALUE) -1 else it }

        /** The name a library book travels under between devices, as JSON: title, volume, chapter count and the stamped file size. */
        fun fingerprint(title: String, chapters: Int, bytes: Long, volumeOf: (String) -> Int = { volume(it) }): JSONObject =
            JSONObject().put("title", title).put("volume", volumeOf(title)).put("chapters", chapters).put("bytes", bytes)
    }
}
