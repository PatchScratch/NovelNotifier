package com.patchscratch.novelnotifier.companion

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.patchscratch.novelnotifier.Categories
import com.patchscratch.novelnotifier.CategoryState
import com.patchscratch.novelnotifier.EpubServing
import com.patchscratch.novelnotifier.LibraryTitles
import com.patchscratch.novelnotifier.SeriesNameIndex
import com.patchscratch.novelnotifier.TranslationEdits
import com.patchscratch.novelnotifier.TranslationSidecar
import com.patchscratch.novelnotifier.TranslationSync
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import org.jetbrains.skia.Image
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.coverFitting
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.awt.Dimension
import java.io.File

/**
 * The desktop's own library (Batch 7): the epubs in a folder on this
 * machine, indexed so they can be listed without opening them, and read
 * through the same serving the phone uses — EpubServing, in the shared
 * module, against the ported Readium.
 *
 * [home] holds the index (`library.json`). The books stay where they are and
 * are never written to. An opened publication stays open for the session, so
 * a chapter turn is an in-memory read.
 *
 * The library's shelves live in the same index and follow the phone's shelf
 * rules ([Categories], in the shared module): a series sits on one shelf or
 * none, and deleting a shelf puts its series back among the unshelved.
 */
class LocalLibrary(private val home: File) {

    /** One epub as the index holds it. Its path IS its id: the same file is always the same book. */
    data class Book(
        val path: String, val title: String, val author: String, val chapters: Int,
        /** The chapter the reader last opened in this book; 0 until it opens one. */
        val lastChapter: Int = 0
    ) {
        val id: String get() = path
        val file: File get() = File(path)
    }

    /** What a [scan] found: the books it added, and the files it could not open. */
    data class Scan(val added: List<Book>, val failed: List<String>)

    /**
     * A chapter as the reader shows it: its document, its paragraphs, and its
     * illustrations where they anchor — each before the paragraph the book
     * places it before, as the phone's reader shows them — and, when the
     * book has a translation of it, that: paragraph for paragraph under the
     * original, and which of them were corrected by hand.
     */
    data class Chapter(
        val href: String,
        val text: String,
        val paragraphs: List<String>,
        val images: List<Pair<Int, ImageBitmap>>,
        /** The translation, index for index with [paragraphs]; null when the chapter has none. */
        val translation: List<String>? = null,
        /** Per translated paragraph: whether a hand correction stands on it. */
        val edited: List<Boolean> = emptyList()
    )

    /**
     * A series of the library: the volumes whose titles name it — by the
     * phone's own rule, LibraryTitles — in volume order, with whatever the
     * reader renamed or described it with.
     */
    data class Series(val id: String, val name: String, val volumes: List<Book>, val description: String)

    private val httpClient by lazy { DefaultHttpClient() }
    private val retriever by lazy { AssetRetriever(httpClient) }
    private val opener by lazy {
        PublicationOpener(DefaultPublicationParser(httpClient, retriever, null, emptyList()))
    }
    private val opened = HashMap<String, Publication>()
    private val covers = HashMap<String, ImageBitmap>()
    private val opening = Mutex()
    private val indexLock = Any()

    private val indexFile get() = File(home, "library.json")

    /** Every book in the index, by title. Empty before the first [scan]. */
    fun books(): List<Book> = synchronized(indexLock) { booksOf(index()) }.sortedBy { it.title.lowercase() }

    /** The indexed book at [path], if any. */
    fun book(path: String): Book? = books().firstOrNull { it.path == path }

    /** Every series the indexed books that are still there name, by name. */
    fun series(): List<Series> = synchronized(indexLock) { seriesOf(index()) }

    /** Give a series a name of the reader's own; a blank one gives the title rule's back. */
    fun renameSeries(id: String, name: String) = editSeries(id) { it.put("name", name.trim()) }

    /** Give a series a description of the reader's own; a blank one clears it. */
    fun describeSeries(id: String, description: String) = editSeries(id) { it.put("description", description.trim()) }

    /** The library's shelves, and which series sits on which. Empty until the reader makes one. */
    fun shelves(): CategoryState = synchronized(indexLock) { shelvesOf(index()) }

    /** Keep the shelves as [state] says — a whole state, as [Categories]' rules return one — and give it back. */
    fun setShelves(state: CategoryState): CategoryState = synchronized(indexLock) {
        index().put("shelves", JSONObject(Categories.toJson(state)))
        save()
        state
    }

    /**
     * Open every epub directly under [folder] that the index does not hold,
     * and add it. A file Readium cannot open is reported, never indexed.
     * Nothing is ever removed from the index here.
     */
    suspend fun scan(folder: File): Scan {
        val known = synchronized(indexLock) { booksOf(index()).map { it.path }.toSet() }
        val files = folder.listFiles { f -> f.isFile && f.name.endsWith(".epub", ignoreCase = true) }
            .orEmpty().filter { it.absolutePath !in known }.sortedBy { it.name }
        val added = mutableListOf<Book>()
        val failed = mutableListOf<String>()
        for (f in files) {
            val pub = open(f) ?: run { failed += f.name; continue }
            val list = EpubServing.chapterList(pub)
            added += Book(
                f.absolutePath,
                pub.metadata.title.orEmpty().ifBlank { f.nameWithoutExtension },
                pub.metadata.authors.mapNotNull { it.name }.joinToString(", "),
                list.size
            )
        }
        // (A file that would not open is looked at again next time; the index itself is only written when it grows.)
        if (added.isNotEmpty()) synchronized(indexLock) {
            val arr = index().optJSONArray("books") ?: JSONArray().also { index().put("books", it) }
            added.forEach { b ->
                arr.put(JSONObject().put("path", b.path).put("title", b.title).put("author", b.author)
                    .put("chapters", b.chapters).put("last", b.lastChapter))
            }
            save()
        }
        return Scan(added, failed)
    }

    /** Note where the reader is in a book, so the next session opens it there. */
    fun markRead(book: Book, chapter: Int) = synchronized(indexLock) { updateBook(book) { it.put("last", chapter) } }

    /** THE chapter list of a book: its own ToC, or its reading order. */
    suspend fun chapters(book: Book): List<Pair<String, String>> {
        val pub = open(book.file) ?: return emptyList()
        return EpubServing.chapterList(pub)
    }

    /** The chapter at [index]: its document, and the pictures in it, decoded. */
    suspend fun chapter(book: Book, index: Int): Chapter? = opening.withLock {
        val pub = openLocked(book.file) ?: return@withLock null
        val doc = EpubServing.chapterDocument(pub, EpubServing.chapterList(pub), index) ?: return@withLock null
        val paragraphs = EpubServing.paragraphs(doc.text)
        val images = EpubServing.illustrations(EpubServing.bodyOf(doc.text), doc.href, paragraphs.size).mapNotNull { ref ->
            val bytes = EpubServing.bytesByHref(pub, ref.href) ?: return@mapNotNull null
            runCatching { Image.makeFromEncoded(bytes).toComposeImageBitmap() }.getOrNull()?.let { ref.paragraph to it }
        }
        // Its translation, when the book has one for this chapter, and which paragraphs carry a correction.
        val id = sidecarId(book)
        val translation = TranslationSidecar.get(translations, id, index)
        val meta = translation?.let { TranslationSidecar.meta(translations, id, index) }
        Chapter(doc.href, doc.text, paragraphs, images, translation, meta?.padded(translation.size)?.edited ?: emptyList())
    }

    // --- the translation of a chapter ------------------------------------------
    // The phone's sidecar store (TranslationSidecar, shared): one JSON file per
    // book under home/translations, holding each translated chapter's
    // paragraphs and the record of hand corrections. Nothing translates on
    // the desktop yet — translations arrive with the sync (Batch 7d) — but a
    // correction made here is kept by the same rule as on the phone: it
    // stands until the paragraph is given back to the machine.

    /** A book's sidecar is named by its path's hash — a path cannot be a file name. */
    private fun sidecarId(book: Book): String = SeriesNameIndex.hashOf(book.path)

    private val translations get() = File(home, "translations")

    /**
     * Store a chapter's machine translation, keeping every paragraph a hand
     * corrected (TranslationEdits.merge) — the one way in, for a translator
     * or a sync alike.
     */
    fun putTranslation(book: Book, index: Int, paragraphs: List<String>): TranslationEdits.Merged =
        TranslationSidecar.putMerged(translations, sidecarId(book), index, paragraphs)

    /** Correct paragraph [paragraph] of a translated chapter by hand. Null when the chapter has no translation. */
    fun correctTranslation(book: Book, index: Int, paragraph: Int, text: String): List<String>? =
        TranslationSidecar.edit(translations, sidecarId(book), index, paragraph, text)

    /**
     * Lift the mark on a corrected paragraph — "Use machine translation
     * again". The text stays; only the next translation may replace it.
     */
    fun useMachineTranslationAgain(book: Book, index: Int, paragraph: Int): List<String>? =
        TranslationSidecar.clearEdit(translations, sidecarId(book), index, paragraph)

    /** The chapters of a book that carry a translation, in order. */
    fun translatedChapters(book: Book): List<Int> = TranslationSidecar.chapters(translations, sidecarId(book))

    // --- what the sync (LocalSync) needs of the store ---------------------------

    /** Every sidecar here, by the id its file is named by. */
    fun translatedBooks(): List<String> = TranslationSidecar.books(translations)

    /** The chapters of a sidecar that carry a translation, by the sidecar's id. */
    fun translatedChapters(bookId: String): List<Int> = TranslationSidecar.chapters(translations, bookId)

    /** A chapter's stored translation by the sidecar's id, with its record of corrections; null when it has none. */
    fun translationOf(bookId: String, chapter: Int): Pair<List<String>, TranslationEdits.Meta?>? =
        TranslationSidecar.get(translations, bookId, chapter)?.let { it to TranslationSidecar.meta(translations, bookId, chapter) }

    /**
     * Another device's translation of a chapter, folded into the book's
     * sidecar by the shared rule (TranslationSync.mergeChapter) — the sync's
     * way in. False when nothing changed.
     */
    fun applySyncedTranslation(bookId: String, chapter: Int, incoming: TranslationSync.Chapter, origin: String?): Boolean =
        TranslationSidecar.applySynced(translations, bookId, chapter, incoming, origin)

    /**
     * The rows LibraryFingerprints is built from: every indexed book under
     * its sidecar id, with the file's size — or -1 when the file is gone.
     * From the index alone; no epub is opened.
     */
    fun fingerprintRows(): List<JSONObject> = books().map {
        JSONObject().put("id", sidecarId(it)).put("title", it.title).put("chapters", it.chapters)
            .put("bytes", it.file.takeIf { f -> f.isFile }?.length() ?: -1L)
    }

    /**
     * The book's cover, scaled down once for a list; null when the book has
     * none or it will not decode. Kept for the session.
     */
    suspend fun cover(book: Book): ImageBitmap? = opening.withLock {
        covers[book.path]?.let { return it }
        val pub = openLocked(book.file) ?: return@withLock null
        runCatching { pub.coverFitting(Dimension(240, 360))?.toComposeImageBitmap() }.getOrNull()
            ?.also { covers[book.path] = it }
    }

    private suspend fun open(file: File): Publication? = opening.withLock { openLocked(file) }

    /** The caller holds [opening]: the mutex is not reentrant. */
    private suspend fun openLocked(file: File): Publication? {
        opened[file.absolutePath]?.let { return it }
        val asset = runCatching { retriever.retrieve(file).getOrNull() }.getOrNull() ?: return null
        return runCatching { opener.open(asset, allowUserInteraction = false).getOrNull() }.getOrNull()
            ?.also { opened[file.absolutePath] = it }
    }

    // --- the index ------------------------------------------------------------
    // One JSON document under [home], read once and written whole, atomically:
    //   { "version": 1,
    //     "books":  [ {path, title, author, chapters, last} ],
    //     "series": [ {id, name, description} ],
    //     "shelves": { "cats": [{id, name, hidden}], "assign": {seriesId: shelfId} } }
    // The series notes hold only what the reader set by hand; a series'
    // volumes come from its books' titles, so nothing is ever duplicated.
    // The shelves are the phone's shape (Categories.toJson), keyed by series id.

    private var index: JSONObject? = null

    private fun index(): JSONObject {
        index?.let { return it }
        val loaded = if (indexFile.isFile) runCatching { JSONObject(indexFile.readText()) }.getOrNull() else null
        return (loaded ?: JSONObject())
            .put("version", 1)
            .put("books", loaded?.optJSONArray("books") ?: JSONArray())
            .put("series", loaded?.optJSONArray("series") ?: JSONArray())
            .put("shelves", loaded?.optJSONObject("shelves") ?: JSONObject())
            .also { index = it }
    }

    private fun booksOf(o: JSONObject): List<Book> {
        val arr = o.optJSONArray("books") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            val b = arr.optJSONObject(i) ?: return@mapNotNull null
            Book(b.optString("path"), b.optString("title"), b.optString("author"), b.optInt("chapters", 0), b.optInt("last", 0))
        }
    }

    /** Merge all volumes of [sourceIds] into [targetId] by recording an explicit `seriesId` on each book. */
    fun mergeSeries(sourceIds: Set<String>, targetId: String): Int = synchronized(indexLock) {
        val sources = sourceIds - targetId
        if (sources.isEmpty()) return@synchronized 0
        val o = index()
        val arr = o.optJSONArray("books") ?: return@synchronized 0
        var moved = 0
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val currentId = b.optString("seriesId").ifBlank { LibraryTitles.seriesKey(b.optString("title")) }
            if (currentId in sources) {
                b.put("seriesId", targetId)
                moved++
            }
        }
        if (moved > 0) {
            val shelves = shelvesOf(o)
            val cleaned = shelves.copy(assign = shelves.assign.filterKeys { it !in sources })
            o.put("shelves", JSONObject(Categories.toJson(cleaned)))
            save()
        }
        moved
    }

    /**
     * Trash-first removal matching Android v3.3:
     * - `moveToTrash = false`: removes from the index only; files stay untouched.
     * - `moveToTrash = true`: moves each book into a sibling `.Trash/` folder; any
     *   file that cannot be moved stays on disk and stays in the index (fail-safe).
     * Returns `(removedBooks, failedFiles)`.
     */
    fun removeSeries(ids: Set<String>, moveToTrash: Boolean): Pair<Int, Int> = synchronized(indexLock) {
        if (ids.isEmpty()) return@synchronized 0 to 0
        val o = index()
        val arr = o.optJSONArray("books") ?: return@synchronized 0 to 0
        val kept = JSONArray()
        var removed = 0
        var failed = 0
        val stillPresentIds = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val b = arr.optJSONObject(i) ?: continue
            val sid = b.optString("seriesId").ifBlank { LibraryTitles.seriesKey(b.optString("title")) }
            if (sid !in ids) {
                kept.put(b)
                continue
            }
            if (moveToTrash) {
                val src = File(b.optString("path"))
                val ok = !src.exists() || runCatching {
                    val trashDir = File(src.parentFile, ".Trash").apply { mkdirs() }
                    var dst = File(trashDir, src.name)
                    if (dst.exists()) {
                        dst = File(trashDir, "${src.nameWithoutExtension}-${System.currentTimeMillis()}.${src.extension}")
                    }
                    java.nio.file.Files.move(src.toPath(), dst.toPath())
                    true
                }.getOrDefault(false)
                if (!ok) {
                    failed++
                    kept.put(b)
                    stillPresentIds.add(sid)
                    continue
                }
            }
            removed++
        }
        if (removed > 0) {
            o.put("books", kept)
            val dropped = ids - stillPresentIds
            val shelves = shelvesOf(o)
            val cleaned = shelves.copy(assign = shelves.assign.filterKeys { it !in dropped })
            o.put("shelves", JSONObject(Categories.toJson(cleaned)))
            save()
        }
        removed to failed
    }

    /** Returns `(fileCount, totalBytes)` currently sitting in `<folder>/.Trash`. */
    fun trashSummary(folder: File): Pair<Int, Long> {
        val trashDir = File(folder, ".Trash")
        if (!trashDir.isDirectory) return 0 to 0L
        val files = trashDir.listFiles()?.filter { it.isFile }.orEmpty()
        return files.size to files.sumOf { it.length() }
    }

    /** Permanently deletes all files inside `<folder>/.Trash`. Returns how many were deleted. */
    fun emptyTrash(folder: File): Int {
        val trashDir = File(folder, ".Trash")
        if (!trashDir.isDirectory) return 0
        var deleted = 0
        trashDir.listFiles()?.forEach { f -> if (f.isFile && f.delete()) deleted++ }
        return deleted
    }

    private fun seriesOf(o: JSONObject): List<Series> {
        val notes = HashMap<String, JSONObject>()
        o.optJSONArray("series")?.let { arr ->
            for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { notes[it.optString("id")] = it }
        }
        val explicitId = HashMap<String, String>()
        o.optJSONArray("books")?.let { arr ->
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                val sid = b.optString("seriesId")
                if (sid.isNotBlank()) explicitId[b.optString("path")] = sid
            }
        }
        // A book whose file is gone is not listed until it is back; its entry, and where
        // the reader left it, stay in the index.
        return booksOf(o).filter { File(it.path).isFile }
            .groupBy { explicitId[it.path] ?: LibraryTitles.seriesKey(it.title) }
            .map { (key, volumes) ->
                val ordered = volumes.sortedWith(compareBy({ LibraryTitles.volumeNumber(it.title) }, { it.title }))
                val note = notes[key]
                Series(
                    key,
                    note?.optString("name").orEmpty().ifBlank { LibraryTitles.strippedTitle(ordered.first().title) },
                    ordered,
                    note?.optString("description").orEmpty()
                )
            }.sortedBy { it.name.lowercase() }
    }

    private fun shelvesOf(o: JSONObject): CategoryState =
        Categories.parse(o.optJSONObject("shelves")?.toString().orEmpty())

    private fun save() {
        home.mkdirs()
        TranslationEdits.writeTextAtomic(indexFile, index().toString())
    }

    /** Change [book]'s entry and save. */
    private fun updateBook(book: Book, change: (JSONObject) -> Unit) {
        val arr = index().optJSONArray("books") ?: return
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            if (o.optString("path") == book.path) { change(o); break }
        }
        save()
    }

    /** Change a series' note, made if it has none, and save. */
    private fun editSeries(id: String, change: (JSONObject) -> Unit) {
        val arr = index().optJSONArray("series") ?: JSONArray().also { index().put("series", it) }
        val note = (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("id") == id }
            ?: JSONObject().put("id", id).also { arr.put(it) }
        change(note)
        save()
    }
}

// --- what the rail shows: the phone's drawer, with its counts and its filter -------------

/** Sort modes for This computer's library (matching the phone's four sort modes). */
enum class LocalSort(val label: String) {
    TITLE_ASC("A–Z"),
    TITLE_DESC("Z–A"),
    UNREAD_DESC("Unread"),
    VOLUMES_DESC("Volumes");

    /** Returns [series] sorted according to this mode. */
    fun apply(series: List<LocalLibrary.Series>): List<LocalLibrary.Series> = when (this) {
        TITLE_ASC -> series.sortedBy { it.name.lowercase() }
        TITLE_DESC -> series.sortedByDescending { it.name.lowercase() }
        UNREAD_DESC -> series.sortedWith(
            compareByDescending<LocalLibrary.Series> { s -> s.volumes.sumOf { maxOf(0, it.chapters - it.lastChapter) } }
                .thenBy { it.name.lowercase() }
        )
        VOLUMES_DESC -> series.sortedWith(
            compareByDescending<LocalLibrary.Series> { it.volumes.size }
                .thenBy { it.name.lowercase() }
        )
    }
}

/** How many of [series] sit on the shelf [shelfId]; a series sits on one shelf or none. */
fun seriesOn(shelfId: String, series: List<LocalLibrary.Series>, shelves: CategoryState): Int =
    series.count { shelves.assign[it.id] == shelfId }

/** How many of [series] sit on no shelf. */
fun unshelved(series: List<LocalLibrary.Series>, shelves: CategoryState): Int =
    series.count { shelves.assign[it.id] == null }

/** The series a filter shows: all of them, the unshelved, or one shelf's. */
fun seriesUnder(filter: Filter, series: List<LocalLibrary.Series>, shelves: CategoryState): List<LocalLibrary.Series> = when (filter) {
    Filter.All -> series
    Filter.Unshelved -> series.filter { shelves.assign[it.id] == null }
    is Filter.Shelf -> series.filter { shelves.assign[it.id] == filter.id }
}
