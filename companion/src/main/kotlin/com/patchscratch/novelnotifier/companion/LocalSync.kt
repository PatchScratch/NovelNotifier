package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.LibraryFingerprints
import com.patchscratch.novelnotifier.LockFiles
import com.patchscratch.novelnotifier.RemovedLines
import com.patchscratch.novelnotifier.SyncJournal
import com.patchscratch.novelnotifier.TranslationEdits
import com.patchscratch.novelnotifier.TranslationKeys
import com.patchscratch.novelnotifier.TranslationSidecar
import com.patchscratch.novelnotifier.TranslationSync
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * The desktop's end of two-way translation sync (Batch 7d) — the other end
 * of the phone's POST /api/v1/sync (TranslationSyncService there).
 *
 * The desktop is always the caller. One sync hands the phone what it has
 * not taken yet and takes what changed on the phone since the last time;
 * both go through the stores' own paths and the shared rules, so a sync can
 * do nothing the editors here cannot — and it never deletes: a thing this
 * computer does not have is reported as skipped, never created.
 *
 * Things travel under the phone's own names — a library book by its
 * fingerprint (LibraryFingerprints), a library series' lock files by the
 * series' name — because their ids differ per device.
 *
 * What is kept between syncs lives in `sync.json` under [home], per
 * install: who we are, how far the phone's log has been read, and the list
 * of what the phone has not taken yet. Every change here also goes into
 * the shared journal (`sync/journal.jsonl`), as it does on the phone —
 * under our name, or under [PEER] for a change of the phone's applied here,
 * so that it is never handed back. Once per install everything this
 * computer has is put on the list, so that another device can learn of it.
 */
class LocalSync(private val home: File, private val library: LocalLibrary, private val locks: LocalLockFiles) {

    /** What one sync came to — the status line's material. */
    data class Report(
        /** Changes of ours the phone took. */
        val handedOver: Int,
        /** Changes of the phone's applied here, by kind. */
        val applied: JSONObject,
        /** Lock files whose older version was kept beside the newer one. */
        val conflicts: Int,
        /** What one side could not take, each with its reason. */
        val skipped: List<String>
    ) {
        fun summary(): String {
            val taken = listOf("library" to "chapter", "lock" to "lock file", "site" to "site chapter")
                .filter { applied.optInt(it.first) > 0 }
                .joinToString(", ") { (kind, thing) -> "${applied.optInt(kind)} $thing${if (applied.optInt(kind) == 1) "" else "s"}" }
                .ifBlank { "nothing" }
            return buildString {
                append("$handedOver handed over, $taken taken")
                if (conflicts > 0) append(", $conflicts older ${if (conflicts == 1) "copy" else "copies"} kept beside the newer one")
                if (skipped.isNotEmpty()) {
                    val why = skipped.distinct()
                    append("; skipped ${skipped.size}: ${why.take(3).joinToString("; ")}")
                    if (why.size > 3) append("…")
                }
            }
        }
    }

    /** One thing the phone has not taken yet: what it is, and when it was last noted. */
    private data class Pending(val kind: String, val key: JSONObject, val at: Long) {
        fun toJson() = JSONObject().put("k", kind).put("key", key).put("at", at)
        companion object {
            fun fromJson(o: JSONObject) = Pending(o.optString("k"), o.optJSONObject("key") ?: JSONObject(), o.optLong("at", 0L))
        }
    }

    // What is kept for one phone lives in a file of its own: sync.json for
    // the phone paired before there were several, sync-<id>.json for the
    // rest (Batch 8). The hooks are installed once and note into whichever
    // phone is in use.
    private var peerId: String? = null
    /** The state file of the phone in use; [usePeer] moves it. */
    private var stateFile = File(home, "sync.json")
    /** Who the phone's changes are journaled under here: the phone in use. */
    private var peer: String = PEER
    private val journal = SyncJournal(File(home, "sync/journal.jsonl"))
    private val me: String

    // Written by a sync alone, read by whatever saves: one whole value each.
    @Volatile private var cursor: Long
    @Volatile private var bootstrapped: Boolean

    // By a thing's identity in the journal. Filled from the stores' hooks, which
    // run under the stores' own locks — so it must never wait on a sync.
    private val pending = ConcurrentHashMap<String, Pending>()

    // How many of our changes have been noted; a sync reads it to tell whether
    // taking the phone's changes produced one of ours (a merge that kept ours).
    @Volatile private var noted = 0L

    // One sync at a time. The hooks never take it (they hold a store lock here,
    // and a sync takes the store locks in turn: the two must not wait on each other).
    private val oneSyncAtATime = Any()

    init {
        val s = if (stateFile.isFile) runCatching { JSONObject(stateFile.readText()) }.getOrNull() else null
        me = s?.optString("clientId").orEmpty().ifBlank { newClientId() }
        cursor = s?.optLong("cursor", 0L) ?: 0L
        bootstrapped = s?.optBoolean("bootstrapped", false) ?: false
        s?.optJSONObject("pending")?.let { p -> p.keys().forEach { id -> p.optJSONObject(id)?.let { pending[id] = Pending.fromJson(it) } } }
        // Every write of a translation or a lock file is noted, as it is on the phone.
        TranslationSidecar.onChange = { bookId, chapter, origin ->
            note("library", SyncJournal.key("book" to bookId, "chapter" to chapter), origin)
        }
        locks.onWrite = { seriesKey, name, origin ->
            note("lock", SyncJournal.key("series" to seriesKey.ifBlank { null }, "name" to name), origin)
        }
    }

    /**
     * The phone in use from now on: its cursor and its list of what it has
     * not taken yet. [id] null is the phone paired before there were several.
     * The phone left is saved first; one sync at a time, this included.
     */
    fun usePeer(id: String?) = synchronized(oneSyncAtATime) {
        if (peerId == id) return@synchronized
        save()
        peerId = id
        peer = if (id == null) PEER else "$PEER:$id"
        stateFile = File(home, if (id == null) "sync.json" else "sync-$id.json")
        val s = if (stateFile.isFile) runCatching { JSONObject(stateFile.readText()) }.getOrNull() else null
        cursor = s?.optLong("cursor", 0L) ?: 0L
        bootstrapped = s?.optBoolean("bootstrapped", false) ?: false
        pending.clear()
        s?.optJSONObject("pending")?.let { p -> p.keys().forEach { key -> p.optJSONObject(key)?.let { pending[key] = Pending.fromJson(it) } } }
    }

    /**
     * One sync, with [send] carrying a request to the phone and its reply
     * back — CompanionApi's in the app, a fake in the tests. Rounds go on
     * while either side still has a page to give; a round that moves nothing
     * ends it. What the phone refuses stays on the list for the next sync.
     */
    fun sync(send: (JSONObject) -> JSONObject): Report = synchronized(oneSyncAtATime) {
        announce()
        val fingerprints = LibraryFingerprints(library.fingerprintRows())
        var handedOver = 0
        val applied = JSONObject().put("site", 0).put("library", 0).put("lock", 0)
        var conflicts = 0
        val skipped = mutableListOf<String>()
        var rounds = 0
        while (rounds++ < MAX_ROUNDS) {
            val before = pending.size
            val notedAtStart = noted
            // A page of what the phone has not taken, each with the id it is known by here.
            val outgoing = pending.entries.sortedBy { it.value.at }.take(PAGE)
                .mapNotNull { (id, p) -> describe(id, p, fingerprints)?.let { id to it } }
            val request = JSONObject().put("clientId", me).put("cursor", cursor).put("limit", PAGE)
                .put("push", JSONArray(outgoing.map { it.second }))
            val reply = send(request)
            val more = reply.optBoolean("more", false)
            cursor = maxOf(cursor, reply.optLong("cursor", cursor))

            // What the phone refused, by what names a change on the wire.
            val refused = HashMap<String, String>()
            reply.optJSONArray("skipped").objects().forEach { refused.putIfAbsent(wireKey(it), it.optString("reason").ifBlank { "not taken" }) }
            outgoing.forEach { (id, change) ->
                val why = refused[wireKey(change)]
                if (why == null) { pending.remove(id); handedOver++ }
                else skipped += "the phone did not take ${named(change)}: $why"
            }
            reply.optJSONArray("changes").objects().forEach { change ->
                take(change, fingerprints, applied)?.let { skipped += it }
                if (change.has(CONFLICT)) conflicts++
            }
            // A round that moved nothing ends it: what is left was refused, and waits for
            // the next sync. A round that took a change and, merging it, kept something of
            // ours goes on once more: what it kept is news to the phone, and is handed over now.
            if (!more && pending.size >= before && noted == notedAtStart) break
        }
        save()
        Report(handedOver, applied, conflicts, skipped)
    }

    // --- what goes: this computer's changes --------------------------------------

    /**
     * Once per install: everything this computer has goes on the list and
     * into the journal — every translated chapter of every book, and every
     * lock file of the global layer and of each series the library names. A
     * lock folder no series names is not announced: it cannot travel under a
     * name.
     */
    private fun announce() {
        if (bootstrapped) return
        library.translatedBooks().forEach { bookId ->
            library.translatedChapters(bookId).forEach { chapter ->
                note("library", SyncJournal.key("book" to bookId, "chapter" to chapter), origin = null)
            }
        }
        locks.present("").forEach { name -> note("lock", SyncJournal.key("name" to name), origin = null) }
        library.series().forEach { series ->
            val key = TranslationKeys.librarySeries(series.id)
            locks.present(key).forEach { name -> note("lock", SyncJournal.key("series" to key, "name" to name), origin = null) }
        }
        bootstrapped = true
    }

    /** Note a change: into the journal under whose it is, and — ours — on the list for the phone. */
    private fun note(kind: String, key: JSONObject, origin: String?) {
        val entry = journal.append(origin ?: me, kind, key)
        if (origin == null) { pending[entry.identity] = Pending(kind, key, entry.at); noted++ }
        save()
    }

    /**
     * One thing on the list as the wire carries it, read from the stores
     * now; null when it is gone here — and so can never go — which takes it
     * off the list.
     */
    private fun describe(id: String, p: Pending, fingerprints: LibraryFingerprints): JSONObject? {
        val key = p.key
        return when (p.kind) {
            "library" -> {
                val bookId = key.optString("book")
                val chapter = key.optInt("chapter", -1)
                val stored = library.translationOf(bookId, chapter) ?: run { pending.remove(id); return null }
                val name = fingerprints.of(bookId) ?: run { pending.remove(id); return null }
                JSONObject().put("kind", "library").put("book", name).put("chapter", chapter).put("at", p.at)
                    .put("translation", TranslationSync.chapterToJson(TranslationSync.Chapter(stored.first, stored.second ?: TranslationEdits.Meta(emptyList(), emptyList()))))
            }
            "lock" -> {
                val seriesKey = key.optString("series")
                val name = key.optString("name")
                val content = LockFiles.read(locks.file(seriesKey, name))
                val series = publicSeries(seriesKey)
                // An empty file has nothing to carry; a library series with no name cannot travel.
                if (content.isBlank() || (TranslationKeys.isLibrarySeries(seriesKey) && series.isBlank())) {
                    pending.remove(id); return null
                }
                JSONObject().put("kind", "lock").put("scope", scopeOf(seriesKey)).put("series", series)
                    .put("name", name).put("at", locks.file(seriesKey, name).lastModified()).put("content", content)
            }
            else -> run { pending.remove(id); null }
        }
    }

    // --- what comes: the phone's changes -----------------------------------------

    /**
     * Take one of the phone's changes, as the phone takes ours
     * (TranslationSyncService): a chapter by its fingerprint, a lock file by
     * the shared rule. Null when it was taken; else why it was not.
     */
    private fun take(c: JSONObject, fingerprints: LibraryFingerprints, applied: JSONObject): String? = when (c.optString("kind")) {
        "site" -> "a chapter of a site series — this computer has none"
        "library" -> {
            val fp = c.optJSONObject("book")
            val chapter = c.optInt("chapter", -1)
            val incoming = chapterOf(c)
            if (fp == null || chapter < 0 || incoming == null) "a chapter that did not read as one"
            else {
                val bookId = fingerprints.resolve(fp)
                    ?: return "no book here named ${fp.optString("title")}"
                library.applySyncedTranslation(bookId, chapter, incoming, peer)
                applied.put("library", applied.optInt("library") + 1)
                null
            }
        }
        "lock" -> {
            val name = c.optString("name")
            if (name !in LOCK_FILES) return "$name is not a lock file"
            val seriesKey = when (c.optString("scope")) {
                "global" -> ""
                // This computer has no site series: a lock file for one would only be an orphan folder.
                "site" -> null
                "library" -> c.optString("series").takeIf { it.isNotBlank() }?.let { series ->
                    library.series().firstOrNull { normalize(it.name) == normalize(series) }?.let { TranslationKeys.librarySeries(it.id) }
                }
                else -> null
            }
            seriesKey ?: return "no series here named ${c.optString("series")}"
            val f = locks.file(seriesKey, name)
            val local = if (f.isFile) TranslationSync.LockFile(LockFiles.read(f), f.lastModified()) else null
            val incoming = TranslationSync.LockFile(c.optString("content"), c.optLong("at", System.currentTimeMillis()))
            // An empty file where this computer has none is not a change to make.
            if (local == null && incoming.content.isBlank()) return "an empty $name"
            // A line this computer deleted is not handed back by the phone's copy of it.
            val (winner, loser) = TranslationSync.mergeLock(local, incoming, TranslationSync.lockRule(name), removed = RemovedLines.read(f))
            // The older file is never dropped: it is kept beside the winner, and written first —
            // a death between the two loses nothing.
            loser?.let { locks.keepConflict(seriesKey, name, it.content, it.updatedAt); c.put(CONFLICT, 1) }
            // A line of ours the merge kept is news to the phone: the entry is then ours,
            // and the next sync hands it back.
            if (winner !== local) locks.write(seriesKey, name, winner.content, origin = peer.takeIf { TranslationSync.echoes(incoming, winner) })
            applied.put("lock", applied.optInt("lock") + 1)
            null
        }
        else -> "something of a kind this computer does not know"
    }

    // --- naming -------------------------------------------------------------------

    /** A library series travels under its name; anything else under its key. */
    private fun publicSeries(seriesKey: String): String =
        if (!TranslationKeys.isLibrarySeries(seriesKey)) seriesKey
        else library.series().firstOrNull { TranslationKeys.librarySeries(it.id) == seriesKey }?.name ?: ""

    private fun scopeOf(seriesKey: String): String = when {
        seriesKey.isBlank() -> "global"
        TranslationKeys.isLibrarySeries(seriesKey) -> "library"
        else -> "site"
    }

    private fun chapterOf(c: JSONObject): TranslationSync.Chapter? =
        c.optJSONObject("translation")?.let { runCatching { TranslationSync.chapterFromJson(it) }.getOrNull() }
            ?.takeIf { it.paragraphs.isNotEmpty() }

    /** The objects of an array that may be absent. */
    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

    /** What names a change on the wire and in a refusal alike, whatever else it carries. */
    private fun wireKey(c: JSONObject): String = listOf(
        c.optString("kind"), c.optString("series"), c.optString("chapter"),
        c.optJSONObject("book")?.optString("title").orEmpty(), c.optString("name")
    ).joinToString("\u0000")

    /** A change in a sentence, for the status line. */
    private fun named(c: JSONObject): String = when (c.optString("kind")) {
        "library" -> "${c.optJSONObject("book")?.optString("title")} chapter ${c.optInt("chapter")}"
        "lock" -> "${c.optString("name")} of ${c.optString("series").ifBlank { "the global layer" }}"
        else -> c.optString("kind")
    }

    private fun save() {
        home.mkdirs()
        val p = JSONObject()
        pending.forEach { (id, it) -> p.put(id, it.toJson()) }
        TranslationEdits.writeTextAtomic(
            stateFile,
            JSONObject().put("v", 1).put("clientId", me).put("cursor", cursor).put("bootstrapped", bootstrapped).put("pending", p).toString()
        )
    }

    companion object {
        const val PAGE = SyncJournal.PAGE
        const val MAX_ROUNDS = 200
        val LOCK_FILES = setOf(LockFiles.PROMPT, LockFiles.GLOSSARY, LockFiles.VOICES)

        /** Who the phone's changes are journaled under here — never ours, so they are never handed back. */
        const val PEER = "phone"

        /** The mark a taken lock change carries when it kept an older copy. */
        private const val CONFLICT = "@conflict"

        /** How library series are told apart across devices: by name, trimmed and case-folded. */
        fun normalize(name: String): String = name.trim().lowercase()

        private fun newClientId(): String =
            "d" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(9).also { SecureRandom().nextBytes(it) })
    }
}
