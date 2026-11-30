package com.patchscratch.novelnotifier.companion

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import com.patchscratch.novelnotifier.EpubServing
import com.patchscratch.novelnotifier.TranslationEdits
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
 */
class LocalLibrary(private val home: File) {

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
     * places it before, as the phone's reader shows them.
     */
    data class Chapter(
        val href: String,
        val text: String,
        val paragraphs: List<String>,
        val images: List<Pair<Int, ImageBitmap>>
    )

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
    fun books(): List<Book> = synchronized(indexLock) { readIndex() }.sortedBy { it.title.lowercase() }

    fun book(path: String): Book? = books().firstOrNull { it.path == path }

    /**
     * Open every epub directly under [folder] that the index does not hold,
     * and add it. A file Readium cannot open is reported, never indexed.
     * Nothing is ever removed from the index here.
     */
    suspend fun scan(folder: File): Scan {
        val known = synchronized(indexLock) { readIndex().map { it.path }.toSet() }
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
        if (added.isNotEmpty()) synchronized(indexLock) { writeIndex(readIndex() + added) }
        return Scan(added, failed)
    }

    /** Note where the reader is in a book, so the next session opens it there. */
    fun markRead(book: Book, chapter: Int) {
        synchronized(indexLock) {
            val all = readIndex()
            writeIndex(all.map { if (it.path == book.path) it.copy(lastChapter = chapter) else it })
        }
    }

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
        Chapter(doc.href, doc.text, paragraphs, images)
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

    private fun readIndex(): List<Book> {
        if (!indexFile.isFile) return emptyList()
        return runCatching {
            val arr = JSONObject(indexFile.readText()).optJSONArray("books") ?: return emptyList()
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Book(o.optString("path"), o.optString("title"), o.optString("author"), o.optInt("chapters", 0), o.optInt("last", 0))
            }
        }.getOrDefault(emptyList())
    }

    private fun writeIndex(books: List<Book>) {
        home.mkdirs()
        val arr = JSONArray()
        books.forEach {
            arr.put(JSONObject().put("path", it.path).put("title", it.title).put("author", it.author)
                .put("chapters", it.chapters).put("last", it.lastChapter))
        }
        TranslationEdits.writeTextAtomic(indexFile, JSONObject().put("version", 1).put("books", arr).toString())
    }
}
