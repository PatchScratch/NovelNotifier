package com.patchscratch.novelnotifier

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser
import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * The epub serving the reader does, run against real books opened through the
 * ported parser — the desktop's path. Android runs the same functions against
 * the official artifacts.
 */
class EpubServingTest {

    // --- no book needed ------------------------------------------------------

    @Test
    fun anHrefResolvesAgainstItsChapterFolder() {
        // "../" and "./" must normalize to the book's real entry path, or illustrations vanish.
        assertEquals("OEBPS/images/01.jpg", EpubServing.zipPath("OEBPS/text", "../images/01.jpg"))
        assertEquals("OEBPS/images/01.jpg", EpubServing.zipPath("OEBPS", "./images/01.jpg"))
        assertEquals("OEBPS/text/illust01.png", EpubServing.zipPath("OEBPS/text", "illust01.png"))
        assertEquals("images/01.jpg", EpubServing.zipPath("", "images/01.jpg"))
        assertEquals("images/a.jpg", EpubServing.zipPath("OEBPS/text", "../../images/a.jpg"))
    }

    @Test
    fun paragraphsAreTheBodySonPElementsOrItsLines() {
        val doc = "<html><head><title>T &amp; U</title></head><body>" +
            "<p>First.</p><p>Second <b>bold</b> &lt;tick&gt;.</p><p></p><p>x</p></body></html>"
        // entities in the title are decoded, as the paragraphs' are
        assertEquals("T & U", EpubServing.titleOf(doc))
        assertEquals("", EpubServing.titleOf("<html><head></head><body></body></html>"))
        assertEquals(listOf("First.", "Second bold <tick>."), EpubServing.paragraphs(doc))
        // no <p> at all: the lines of the cleaned body
        val lines = "<html><body>Line one.<br/>Line two.\n\nLine three.</body></html>"
        assertEquals(listOf("Line one.", "Line two.", "Line three."), EpubServing.paragraphs(lines))
        // a document without a body is taken as it is
        assertEquals("Plain text.", EpubServing.bodyOf("Plain text."))
    }

    @Test
    fun illustrationsAnchorToTheParagraphTheySitBefore() {
        val body = "<p>One</p><img src=\"../images/01.jpg\"/><p>Two</p><p></p>" +
            "<svg><image xlink:href=\"../images/02.png?v=3\"/></svg>" +
            "<img src=\"https://example.com/remote.jpg\"/><img src=\"./pic.webp\"/>"
        val refs = EpubServing.illustrations(body, "OEBPS/text/ch1.xhtml", 2)
        // trailing art clamps onto the last paragraph; remote images are left out; a query string is dropped
        assertEquals(
            listOf(
                EpubServing.Illustration(1, "OEBPS/images/01.jpg", "jpg"),
                EpubServing.Illustration(1, "OEBPS/images/02.png", "png"),
                EpubServing.Illustration(1, "OEBPS/text/pic.webp", "webp")
            ), refs
        )
        // an illustration before any paragraph, in a chapter that has none yet
        val cover = EpubServing.illustrations("<img src=\"cover.jpg\"/>", "OEBPS/text/title.xhtml", 0)
        assertEquals(listOf(EpubServing.Illustration(0, "OEBPS/text/cover.jpg", "jpg")), cover)
        // an odd extension falls back to jpg
        assertEquals("jpg", EpubServing.illustrations("<img src=\"a.t0!\"/>", "", 1).single().extension)
    }

    // --- through the ported parser -------------------------------------------

    private val ch1 = """<?xml version="1.0" encoding="utf-8"?>
<html xmlns="http://www.w3.org/1999/xhtml"><head><title>One &amp; Only</title></head>
<body>
<p>First paragraph.</p>
<img src="../images/01.jpg"/>
<p>Second <b>bold</b> paragraph.</p>
<p></p>
<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink"><image xlink:href="../images/02.png"/></svg>
<img src="https://example.com/remote.jpg"/>
<img src="../images/missing.gif"/>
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

    private fun opf() = """<?xml version="1.0" encoding="utf-8"?>
<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="uid">
<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
<dc:identifier id="uid">urn:uuid:12345678-1234-1234-1234-567812345678</dc:identifier>
<dc:title>Test Book</dc:title><dc:language>en</dc:language>
<meta property="dcterms:modified">2026-11-29T00:00:00Z</meta>
</metadata>
<manifest>
<item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
<item id="c1" href="text/ch1.xhtml" media-type="application/xhtml+xml"/>
<item id="c2" href="text/ch2.xhtml" media-type="application/xhtml+xml"/>
<item id="i1" href="images/01.jpg" media-type="image/jpeg"/>
<item id="i2" href="images/02.png" media-type="image/png"/>
</manifest>
<spine><itemref idref="c1"/><itemref idref="c2"/></spine>
</package>"""

    private val jpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10, 0x4A, 0x46, 0x49, 0x46)
    private val png = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    private val container = """<?xml version="1.0"?>
<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
<rootfiles><rootfile full-path="OEBPS/package.opf" media-type="application/oebps-package+xml"/></rootfiles>
</container>"""

    private val emptyNav = nav.replace(Regex("<ol>[\\s\\S]*</ol>\\s*</nav>"), "<ol></ol></nav>")

    private fun writeEpub(name: String, emptyToc: Boolean): File {
        val file = File.createTempFile("nn-$name-", ".epub").apply { deleteOnExit() }
        ZipOutputStream(file.outputStream().buffered()).use { zip ->
            // The mimetype must be the first entry and stored — the one hard EPUB rule.
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED; size = 20
                crc = CRC32().apply { update("application/epub+zip".toByteArray()) }.value
            })
            zip.write("application/epub+zip".toByteArray()); zip.closeEntry()
            fun put(path: String, bytes: ByteArray) { zip.putNextEntry(ZipEntry(path)); zip.write(bytes); zip.closeEntry() }
            put("META-INF/container.xml", container.toByteArray())
            put("OEBPS/package.opf", opf().toByteArray())
            put("OEBPS/nav.xhtml", (if (emptyToc) emptyNav else nav).toByteArray())
            put("OEBPS/text/ch1.xhtml", ch1.toByteArray())
            put("OEBPS/text/ch2.xhtml", ch2.toByteArray())
            put("OEBPS/images/01.jpg", jpeg)
            put("OEBPS/images/02.png", png)
        }
        return file
    }

    private fun <T> withBook(emptyToc: Boolean = false, block: suspend (Publication) -> T): T = runBlocking {
        val httpClient = DefaultHttpClient()
        val retriever = AssetRetriever(httpClient)
        val opener = PublicationOpener(DefaultPublicationParser(httpClient, retriever, null, emptyList()))
        val asset = retriever.retrieve(writeEpub("book", emptyToc)).getOrNull() ?: error("book not retrieved")
        val pub = opener.open(asset, allowUserInteraction = false).getOrNull() ?: error("book not opened")
        try { block(pub) } finally { pub.close() }
    }

    @Test
    fun theBooksOwnTocIsTheChapterListFlattenedInBookOrder() = withBook { pub ->
        // Readium resolves hrefs from the container's root, which is what the zip entries are named by.
        // "Part One" is a heading with no document of its own (href "#"): not a chapter, its child still is.
        val expected = listOf(
            "Chapter One" to "OEBPS/text/ch1.xhtml",
            "Chapter Two" to "OEBPS/text/ch2.xhtml#second"
        )
        assertEquals(expected, EpubServing.chapterList(pub))
        assertEquals(expected, EpubServing.toc(pub))
    }

    @Test
    fun aBookWithoutATocListsItsReadingOrder() = withBook(emptyToc = true) { pub ->
        assertTrue(EpubServing.toc(pub).isEmpty())
        assertEquals(listOf("ch1.xhtml" to "OEBPS/text/ch1.xhtml", "ch2.xhtml" to "OEBPS/text/ch2.xhtml"), EpubServing.chapterList(pub))
    }

    @Test
    fun aChapterIsReadThroughItsSpineResourceEvenFromAFragmentHref() = withBook { pub ->
        val list = EpubServing.chapterList(pub)
        val doc = EpubServing.chapterDocument(pub, list, 1) ?: error("chapter 1 missing")
        // read from the spine resource the fragment anchors in
        assertEquals("OEBPS/text/ch2.xhtml", doc.href)
        assertTrue(doc.text.contains("Only one."))
        assertEquals("Two", EpubServing.titleOf(doc.text))
        assertEquals(listOf("Only one."), EpubServing.paragraphs(doc.text))
        assertNull(EpubServing.chapterDocument(pub, list, 2))
        assertNull(EpubServing.chapterDocument(pub, list, -1))
    }

    @Test
    fun bytesComeBySpineIndexAndByHref() = withBook { pub ->
        assertEquals(ch1, EpubServing.chapterBytes(pub, 0)?.toString(Charsets.UTF_8))
        assertNull(EpubServing.chapterBytes(pub, 5))
        assertArrayEquals(jpeg, EpubServing.bytesByHref(pub, "OEBPS/images/01.jpg"))
        assertArrayEquals(png, EpubServing.bytesByHref(pub, "OEBPS/images/02.png"))
        assertNull(EpubServing.bytesByHref(pub, "images/nothing.jpg"))
    }

    @Test
    fun aChaptersParagraphsAndIllustrationsComeOutOfTheOpenedBook() = withBook { pub ->
        val list = EpubServing.chapterList(pub)
        val doc = EpubServing.chapterDocument(pub, list, 0) ?: error("chapter 0 missing")
        assertEquals("One & Only", EpubServing.titleOf(doc.text))
        val paras = EpubServing.paragraphs(doc.text)
        assertEquals(listOf("First paragraph.", "Second bold paragraph."), paras)
        val refs = EpubServing.illustrations(EpubServing.bodyOf(doc.text), doc.href, paras.size)
        // The first image sits after one paragraph, the rest after the last one.
        assertEquals(listOf(1 to "OEBPS/images/01.jpg", 1 to "OEBPS/images/02.png", 1 to "OEBPS/images/missing.gif"),
            refs.map { it.paragraph to it.href })
        // the bytes behind a reference are the book's, when the book has them
        assertArrayEquals(png, EpubServing.bytesByHref(pub, refs[1].href))
        assertNull(EpubServing.bytesByHref(pub, refs[2].href))
    }
}
