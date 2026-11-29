package com.patchscratch.novelnotifier.companion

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
<body><p>First paragraph.</p><p>Second paragraph.</p></body></html>"""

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
</metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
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
        }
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
        assertEquals(listOf("First paragraph.", "Second paragraph."), EpubServing.paragraphs(doc.text))
        // the fragment href reads the spine resource it anchors in
        assertEquals("OEBPS/text/ch2.xhtml", library.chapter(book, 1)?.href)
        assertNull(library.chapter(book, 2))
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
}
