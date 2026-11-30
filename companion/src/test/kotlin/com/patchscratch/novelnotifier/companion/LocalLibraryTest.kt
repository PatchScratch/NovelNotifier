package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.Categories
import com.patchscratch.novelnotifier.EpubServing
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The desktop's own library: a folder of epubs is indexed once, and read
 * through the shared serving against the ported Readium.
 */
class LocalLibraryTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val ch1 = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One &amp; Only</title></head>
<body>
<p>First paragraph.</p>
<img src="../images/01.jpg" alt="art one"/>
<p>Second paragraph.</p>
<img src="../images/02.png" alt="art two"/>
<img src="https://example.com/remote.jpg" alt="remote"/>
<img src="../images/missing.gif" alt="missing"/>
</body></html>"""

    private val ch2 = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>Two</title></head><body><p>Only one.</p></body></html>"""

    private val nav = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops" lang="en">
<head><title>Contents</title></head>
<body><nav epub:type="toc"><h1>Contents</h1><ol>
<li><span>Part One</span><ol>
<li><a href="text/ch1.xhtml">Chapter One</a></li>
</ol></li>
<li><a href="text/ch2.xhtml#second">Chapter Two</a></li>
</ol></nav></body></html>"""

    private fun opf(title: String, author: String) = """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="uid">urn:uuid:12345678-1234-1234-1234-567812345678</dc:identifier>
<dc:title>$title</dc:title><dc:creator>$author</dc:creator><dc:language>en</dc:language>
<meta property="dcterms:modified">2026-11-29T00:00:00Z</meta>
<meta name="cover" content="coverimg"/>
</metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
<item id="coverimg" href="images/cover.png" media-type="image/png"/>
<item id="i1" href="images/01.jpg" media-type="image/jpeg"/>
<item id="i2" href="images/02.png" media-type="image/png"/>
<item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
<item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
</manifest>
<spine><itemref idref="c1"/><itemref idref="c2"/></spine>
</package>"""

    private fun writeEpub(file: File, title: String, author: String) {
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = 20
                crc = CRC32().apply { update("application/epub+zip".toByteArray()) }.value
            })
            zip.write("application/epub+zip".toByteArray()); zip.closeEntry()
            fun put(path: String, text: String) { zip.putNextEntry(ZipEntry(path)); zip.write(text.toByteArray()); zip.closeEntry() }
            put("META-INF/container.xml", """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>""")
            put("OEBPS/package.opf", opf(title, author))
            put("OEBPS/nav.xhtml", nav)
            put("OEBPS/text/ch1.xhtml", ch1)
            put("OEBPS/text/ch2.xhtml", ch2)
            putBytes(zip, "OEBPS/images/cover.png", png(120, 180, 60, 120, 200))
            putBytes(zip, "OEBPS/images/01.jpg", png(64, 64, 200, 60, 60))
            putBytes(zip, "OEBPS/images/02.png", png(64, 64, 60, 170, 60))
        }
    }

    private fun putBytes(zip: ZipOutputStream, path: String, bytes: ByteArray) {
        zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry()
    }

    /** A plain RGB PNG of one colour — enough for a decoder, harmless to commit. */
    private fun png(w: Int, h: Int, r: Int, g: Int, b: Int): ByteArray {
        fun chunk(kind: String, data: ByteArray): ByteArray {
            val crc = CRC32().apply { update(kind.toByteArray()); update(data) }.value
            val out = java.io.ByteArrayOutputStream()
            java.io.DataOutputStream(out).use { it.writeInt(data.size); it.write(kind.toByteArray()); it.write(data); it.writeInt(crc.toInt()) }
            return out.toByteArray()
        }
        val raw = ByteArray((w * 3 + 1) * h)
        for (y in 0 until h) for (x in 0 until w) {
            raw[y * (w * 3 + 1) + 1 + x * 3] = r.toByte(); raw[y * (w * 3 + 1) + 2 + x * 3] = g.toByte(); raw[y * (w * 3 + 1) + 3 + x * 3] = b.toByte()
        }
        val header = java.io.ByteArrayOutputStream().apply {
            java.io.DataOutputStream(this).use { it.writeInt(w); it.writeInt(h); it.writeByte(8); it.writeByte(2); it.writeByte(0); it.writeByte(0); it.writeByte(0) }
        }.toByteArray()
        // The whole stream, flushed to its end: a single deflate() call can stop short,
        // which Skia forgives and ImageIO — the cover service's decoder — does not.
        val deflater = java.util.zip.Deflater().apply { setInput(raw); finish() }
        val packed = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(4096)
        while (!deflater.finished()) {
            val n = deflater.deflate(buffer)
            packed.write(buffer, 0, n)
        }
        deflater.end()
        val compressed = packed.toByteArray()
        return byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) +
            chunk("IHDR", header) + chunk("IDAT", compressed) + chunk("IEND", ByteArray(0))
    }

    @Test
    fun aFolderOfEpubsIsIndexedOnceAndReadThroughTheSharedServing() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "b-second-book.epub"), "Second Book", "Someone")
        writeEpub(File(folder, "a-first-book.epub"), "First Book", "Author One")
        File(folder, "notes.txt").writeText("not a book")
        File(folder, "broken.epub").writeText("not a zip either")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))

        val scan = library.scan(folder)
        assertEquals(listOf("broken.epub"), scan.failed)
        assertEquals(listOf("First Book", "Second Book"), scan.added.map { it.title })

        // the index lists them by title, with what the scan learned
        val first = library.books().first()
        assertEquals("Author One", first.author)
        assertEquals(2, first.chapters)   // "Part One" is a heading, not a chapter
        assertEquals("a-first-book.epub", first.file.name)

        // a second scan finds nothing new, and nothing is written again
        val index = File(temporaryFolder.root, "home/library.json")
        val stamp = index.lastModified()
        assertTrue(library.scan(folder).added.isEmpty())
        assertEquals(stamp, index.lastModified())

        // a new library over the same home reads the index back without the folder
        assertEquals(listOf("First Book", "Second Book"), LocalLibrary(temporaryFolder.root.resolve("home")).books().map { it.title })
    }

    @Test
    fun chaptersComeFromTheBooksOwnTocAndAreReadAsDocuments() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "book.epub"), "A Book", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        val book = library.scan(folder).added.single()

        val chapters = library.chapters(book)
        assertEquals(listOf("Chapter One" to "OEBPS/text/ch1.xhtml", "Chapter Two" to "OEBPS/text/ch2.xhtml#second"), chapters)

        val doc = library.chapter(book, 0) ?: error("chapter 0 missing")
        assertEquals("OEBPS/text/ch1.xhtml", doc.href)
        assertEquals("One & Only", EpubServing.titleOf(doc.text))
        assertEquals(listOf("First paragraph.", "Second paragraph."), doc.paragraphs)
        // the fragment href reads the spine resource it anchors in
        assertEquals("OEBPS/text/ch2.xhtml", library.chapter(book, 1)?.href)
        assertNull(library.chapter(book, 2))
    }

    @Test
    fun illustrationsAnchorWhereTheBookPutsThemAndTheCoverDecodes() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "book.epub"), "A Book", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        val book = library.scan(folder).added.single()

        // one picture after the first paragraph, one after the last: both before paragraph 1,
        // and the remote and the missing picture are left out
        val one = library.chapter(book, 0)!!
        assertEquals(listOf(1, 1), one.images.map { it.first })
        assertEquals(64, one.images[0].second.width)
        // the book's cover keeps its size under the list's bound, and is decoded once
        val cover = library.cover(book) ?: error("no cover")
        assertEquals(120, cover.width); assertEquals(180, cover.height)
        assertTrue(cover === library.cover(book))
    }

    @Test
    fun whereTheReaderLeftOffIsKeptInTheIndex() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "book.epub"), "A Book", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        val book = library.scan(folder).added.single()
        library.markRead(book, 1)
        // read back by the next session
        assertEquals(1, LocalLibrary(temporaryFolder.root.resolve("home")).books().single().lastChapter)
    }

    @Test
    fun volumesAreGroupedIntoSeriesByThePhoneSTitleRule() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "c.epub"), "Re:Zero −Starting Life− Vol. 2", "")
        writeEpub(File(folder, "a.epub"), "Re:Zero −Starting Life− Vol. 10", "")
        writeEpub(File(folder, "b.epub"), "Re:Zero −Starting Life− (LN) Vol. 3", "")
        writeEpub(File(folder, "d.epub"), "86", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        library.scan(folder)

        val series = library.series()
        assertEquals(listOf("86", "Re:Zero −Starting Life−"), series.map { it.name })
        val rezero = series.first { it.name.startsWith("Re:Zero") }
        // in volume order whatever the files were called; the qualifier after the volume does not split it
        assertEquals(listOf(2, 3, 10), rezero.volumes.map { com.patchscratch.novelnotifier.LibraryTitles.volumeNumber(it.title) })

        // a name and a description of the reader's own are kept: a new session over the same home sees them
        library.renameSeries(rezero.id, "Re:Zero")
        library.describeSeries(rezero.id, "Dying a lot.")
        val again = LocalLibrary(temporaryFolder.root.resolve("home")).series().first { it.id == rezero.id }
        assertEquals("Re:Zero", again.name)
        assertEquals("Dying a lot.", again.description)
        assertEquals(3, again.volumes.size)
        // and the title rule's name comes back with a blank one
        library.renameSeries(rezero.id, "")
        assertEquals("Re:Zero −Starting Life−", library.series().first { it.id == rezero.id }.name)
    }

    @Test
    fun aBookWhoseFileIsGoneIsNotListedUntilItIsBack() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        val gone = File(folder, "gone.epub")
        writeEpub(gone, "Gone Book", "")
        writeEpub(File(folder, "kept.epub"), "Kept Book", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        library.scan(folder)
        val book = library.book(gone.absolutePath)!!
        library.markRead(book, 2)

        gone.delete()
        assertEquals(listOf("Kept Book"), library.series().map { it.name })
        // the entry is only hidden: the file's return brings the book back, where the reader left it
        writeEpub(gone, "Gone Book", "")
        assertEquals(listOf("Gone Book", "Kept Book"), library.series().map { it.name })
        assertEquals(2, library.book(gone.absolutePath)!!.lastChapter)
    }

    @Test
    fun shelvesLiveInTheIndexAndFollowThePhoneSRules() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "a.epub"), "Slayers - Volume 1", "")
        writeEpub(File(folder, "b.epub"), "Slayers - Volume 2", "")
        writeEpub(File(folder, "c.epub"), "86", "")
        val library = LocalLibrary(temporaryFolder.newFolder("home"))
        library.scan(folder)
        val series = library.series()
        val slayers = series.first { it.name == "Slayers" }

        // nothing until the reader makes a shelf
        assertEquals(com.patchscratch.novelnotifier.CategoryState(), library.shelves())
        var shelves = Categories.add(library.shelves(), "Reading")
        shelves = Categories.add(shelves, "Done")
        shelves = Categories.move(shelves, slayers.id, shelves.cats[0].id)
        library.setShelves(shelves)

        // a new session over the same home reads them back, with what sits where
        val again = LocalLibrary(temporaryFolder.root.resolve("home"))
        assertEquals(listOf("Reading", "Done"), again.shelves().cats.map { it.name })
        assertEquals(shelves.cats[0].id, again.shelves().assign[slayers.id])
        assertTrue(File(temporaryFolder.root, "home/library.json").readText().contains("\"shelves\""))

        // what the rail counts, and what it lists under each filter
        val kept = again.shelves()
        assertEquals(1, seriesOn(shelves.cats[0].id, series, kept))
        assertEquals(0, seriesOn(shelves.cats[1].id, series, kept))
        assertEquals(1, unshelved(series, kept))
        assertEquals(listOf("86"), seriesUnder(Filter.Unshelved, series, kept).map { it.name })
        assertEquals("Slayers", seriesUnder(Filter.Shelf(shelves.cats[0].id), series, kept).single().name)
        assertEquals(2, seriesUnder(Filter.All, series, kept).size)

        // deleting a shelf puts its series back among the unshelved, and nothing else moves
        again.setShelves(Categories.delete(kept, shelves.cats[0].id))
        val after = again.shelves()
        assertEquals(listOf("Done"), after.cats.map { it.name })
        assertEquals(2, unshelved(series, after))
        assertEquals(setOf("86", "Slayers"), seriesUnder(Filter.Unshelved, series, after).map { it.name }.toSet())
    }

    @Test
    fun aTranslationShowsUnderItsParagraphsAndACorrectionStands() = runBlocking {
        val folder = temporaryFolder.newFolder("books")
        writeEpub(File(folder, "book.epub"), "A Book", "")
        val home = temporaryFolder.newFolder("home")
        val library = LocalLibrary(home)
        val book = library.scan(folder).added.single()

        // nothing translated: the chapter has no translation, and there is nothing to correct
        assertNull(library.chapter(book, 0)!!.translation)
        assertNull(library.correctTranslation(book, 0, 0, "edited"))
        assertTrue(library.translatedChapters(book).isEmpty())

        // a chapter's machine translation, as a translator or a sync stores it
        library.putTranslation(book, 0, listOf("First paragraph.", "Second one."))
        val chapter = library.chapter(book, 0)!!
        assertEquals(listOf("First paragraph.", "Second one."), chapter.translation)
        assertEquals(listOf(false, false), chapter.edited)
        assertEquals(listOf(0), library.translatedChapters(book))
        assertNull(library.chapter(book, 1)!!.translation)

        // a hand correction is marked, and the next translation keeps it
        library.correctTranslation(book, 0, 1, "Second paragraph, corrected.")
        library.putTranslation(book, 0, listOf("First paragraph, anew.", "Second one, anew."))
        val again = LocalLibrary(home).chapter(book, 0)!!
        assertEquals(listOf("First paragraph, anew.", "Second paragraph, corrected."), again.translation)
        assertEquals(listOf(false, true), again.edited)

        // given back to the machine: the text stays, the mark goes
        library.useMachineTranslationAgain(book, 0, 1)
        val lifted = library.chapter(book, 0)!!
        assertEquals(listOf(false, false), lifted.edited)
        assertEquals("Second paragraph, corrected.", lifted.translation!![1])
    }
}
