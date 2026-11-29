package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * Tests for the offline-ePub writer/reader (Phase 3.3). Rules under test:
 * EPUB structure rules (mimetype first + stored), round-trip fidelity
 * including XML-special characters, merge-by-URL, reading order, and
 * tolerance for corrupt/absent books.
 */
class EpubStoreTest {

    private fun tempBook(name: String): File =
        File.createTempFile("book", ".epub").apply { deleteOnExit() }

    private fun doc(url: String, label: String, title: String = "", vararg paragraphs: String) =
        EpubStore.ChapterDoc(url, label, title, paragraphs.toList())

    @Test
    fun storedBooksOfNoKnownSeriesAreReportedByTheirFirstChapter() {
        val dir = File.createTempFile("nn-epubs", "").apply { delete(); mkdirs(); deleteOnExit() }
        val known = File(dir, "12-v1.epub")
        val stray = File(dir, "77-p1.epub")
        val twin = File(dir, "77-p1-jp.epub")
        val unreadable = File(dir, "99-v2.epub").apply { writeText("not a zip") }
        EpubStore.writeBook(known, "T", null, "image/jpeg", listOf(doc("https://h/known/1", "c1", "One", "p")))
        EpubStore.writeBook(stray, "T", null, "image/jpeg", listOf(
            doc("https://h/stray/3", "c3", "Three", "p"), doc("https://h/stray/4", "c4", "Four", "p")))
        EpubStore.writeBook(twin, "T (JP)", null, "image/jpeg", listOf(doc("https://h/stray/3", "c3", "Three", "p")))

        val report = EpubStore.unattributedReport(listOf(known, stray, twin, unreadable), setOf("12-"))

        // Each file on its own — twins too — and the series it belongs to in its first chapter.
        assertEquals(listOf(
            "https://h/stray/3 (77-p1.epub)", "https://h/stray/3 (77-p1-jp.epub)", "99-v2.epub"), report)
        assertTrue(EpubStore.unattributedReport(listOf(known, stray, twin), setOf("12-", "77-")).isEmpty())
        dir.deleteRecursively()
    }

    @Test
    fun writesValidEpubStructure() {
        val book = tempBook("struct")
        val n = EpubStore.writeBook(book, "Test Series", null, "image/jpeg", listOf(
            doc("https://h/1", "c1", "One", "a", "b", "c")
        ))
        assertEquals(1, n)
        ZipFile(book).use { zip ->
            val names = zip.entries().toList().map { it.name }
            // mimetype FIRST and STORED — the one hard EPUB rule
            assertEquals("mimetype first entry", "mimetype", names.first())
            assertEquals("application/epub+zip",
                zip.getInputStream(zip.getEntry("mimetype")).readBytes().decodeToString())
            assertEquals("mimetype stored", ZipEntry_METHOD_STORED, zip.getEntry("mimetype").method)
            assertTrue("META-INF/container.xml" in names)
            assertTrue("OEBPS/content.opf" in names)
            assertTrue("OEBPS/nav.xhtml" in names)
            assertTrue("OEBPS/toc.ncx" in names)
            assertTrue("OEBPS/chapters/c0001.xhtml" in names)
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            assertTrue("dc:title" in opf && "Test Series" in opf)
            assertTrue("properties=\"nav\"" in opf)
        }
    }

    @Test
    fun roundTrip_preservesTextAndXmlCharacters() {
        val book = tempBook("roundtrip")
        val tricky = "Quotes \" apostrophe ' ampersand & angle <brackets> — em—dash"
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(
            doc("https://h/1", "c1", "Chapter & One", tricky, "plain paragraph")
        ))
        val back = EpubStore.readChapterDoc(book, "https://h/1")
        assertNotNull(back)
        assertEquals(listOf(tricky, "plain paragraph"), back!!.paragraphs)
        assertEquals("Chapter & One", back.title)
    }

    @Test
    fun orderDocs_sortsByChapterNumber() {
        val ordered = EpubStore.orderDocs(listOf(
            doc("https://h/2", "c2", "Two", "p2"),
            doc("https://h/1", "c1", "One", "p1"),
            doc("https://h/3", "c3", "Three", "p3")
        ))
        assertEquals(listOf("c1", "c2", "c3"), ordered.map { it.label })
    }

    @Test
    fun orderDocs_volumeKeyBeatsBareChapterNumber() {
        // v2c1 reads AFTER v1c100 — chapter-number-only sorting put v2c1
        // first (the "chapters download out of order" report)
        val ordered = EpubStore.orderDocs(listOf(
            doc("https://h/a", "v2c1", "V2C1", "p"),
            doc("https://h/b", "v1c100", "V1C100", "p"),
            doc("https://h/c", "v1c2", "V1C2", "p"),
            doc("https://h/d", "v3c10", "V3C10", "p")
        ))
        assertEquals(listOf("v1c2", "v1c100", "v2c1", "v3c10"), ordered.map { it.label })
    }

    @Test
    fun merge_replacesSameUrlKeepsOrder() {
        val book = tempBook("merge")
        EpubStore.writeBook(book, "T", null, "image/jpeg", EpubStore.orderDocs(listOf(
            doc("https://h/2", "c2", "Two", "p2"),
            doc("https://h/1", "c1", "One", "p1"),
            doc("https://h/3", "c3", "Three", "p3")
        )))
        val index = EpubStore.readBookIndex(book)
        assertEquals(listOf("c1", "c2", "c3"), index.map { it.label })
        // replace c2's content by re-adding its URL
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(
            doc("https://h/1", "c1", "One", "p1"),
            doc("https://h/2", "c2", "Two REVISED", "p2-new"),
            doc("https://h/3", "c3", "Three", "p3")
        ))
        val updated = EpubStore.readChapterDoc(book, "https://h/2")!!
        assertEquals("Two REVISED", updated.title)
        assertEquals(listOf("p2-new"), updated.paragraphs)
        assertEquals(3, EpubStore.readBookIndex(book).size)
    }

    @Test
    fun translationSurvivesRoundTripAndCarriedAcrossReappend() {
        // Regression (2026-10-15): the reader auto-appends every displayed
        // chapter; the doc rebuild must carry the stored AI translation
        // across instead of dropping it ("the update lost my translation").
        val book = tempBook("xlate")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(
            doc("https://h/1", "c1", "One", "原文1", "原文2").copy(translation = listOf("Hello 1", "Hello 2"))
        ))
        val stored = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(listOf("Hello 1", "Hello 2"), stored.translation)
        // simulate appendChapter's rebuild: fresh raw doc + prior translation
        val prior = stored.translation
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(
            doc("https://h/1", "c1", "One", "原文1", "原文2").copy(translation = prior)
        ))
        assertEquals(listOf("Hello 1", "Hello 2"), EpubStore.readChapterDoc(book, "https://h/1")!!.translation)
    }

    @Test
    fun unparseableLabelsSortLastButKept() {
        val ordered = EpubStore.orderDocs(listOf(
            doc("https://h/x", "v2 part7", "Extra", "px"),
            doc("https://h/1", "c1", "One", "p1"),
            doc("https://h/2", "c2", "Two", "p2")
        ))
        assertEquals(listOf("c1", "c2", "v2 part7"), ordered.map { it.label })
    }

    @Test
    fun missingBookAndCorruptZipAreEmpty() {
        val missing = File("/tmp/definitely-not-here-xyz.epub")
        assertEquals(0, EpubStore.readBookIndex(missing).size)
        val corrupt = tempBook("corrupt").apply { writeText("this is not a zip") }
        assertEquals(0, EpubStore.readBookIndex(corrupt).size)
        assertEquals(null, EpubStore.readChapterDoc(corrupt, "https://h/1"))
    }

    @Test
    fun coverEmbedsWhenProvided() {
        val book = tempBook("cover")
        val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) + ByteArray(64)
        EpubStore.writeBook(book, "T", fakeJpeg, "image/jpeg", listOf(doc("https://h/1", "c1", "One", "p")))
        ZipFile(book).use { zip ->
            assertNotNull(zip.getEntry("OEBPS/cover.jpg"))
            assertNotNull(zip.getEntry("OEBPS/cover.xhtml"))
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            assertTrue("cover-img" in opf)
        }
    }

    private val ZipEntry_METHOD_STORED = java.util.zip.ZipEntry.STORED

    // --- title page + metadata (3.3, user request 2026-10-11) ---

    private val meta = EpubStore.BookMeta(
        title = "Kuro no Maou",
        description = "A dark fantasy about a boy <reborn> with black magic & a gun.",
        associatedNames = "Black Demon Lord, 黒の魔王",
        type = "Web Novel",
        genres = "Action, Fantasy",
        tags = "Anti-Hero, Demons",
        author = "Hishi Kage Dairi",
        artist = "Miki",
        year = "2014",
        completelyTranslated = "No",
        originalPublisher = "Shousetsuka ni Narou"
    )

    @Test
    fun titlePageWrittenWithMeta() {
        val book = tempBook("meta")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1", "One", "p")), meta)
        ZipFile(book).use { zip ->
            val tp = zip.getInputStream(zip.getEntry("OEBPS/titlepage.xhtml")).readBytes().decodeToString()
            assertTrue("title" in tp && "Kuro no Maou" in tp)
            assertTrue("Associated Names" in tp && "Black Demon Lord" in tp)
            assertTrue("Original Publisher" in tp && "Shousetsuka ni Narou" in tp)
            assertTrue("Completely Translated" in tp && "No" in tp)
            assertTrue("Year" in tp && "2014" in tp)
            assertTrue("Artist" in tp && "Miki" in tp)
            // XML escaping on the hostile description
            assertTrue("&amp;" in tp && "&lt;reborn&gt;" in tp)
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            assertTrue("<dc:creator>Hishi Kage Dairi</dc:creator>" in opf)
            assertTrue("<dc:publisher>Shousetsuka ni Narou</dc:publisher>" in opf)
            assertTrue("<dc:subject>Anti-Hero</dc:subject>" in opf)
            // spine order: cover absent here, titlepage BEFORE chapters
            val spine = Regex("""<itemref idref="([\w-]+)"""").findAll(opf).map { it.groupValues[1] }.toList()
            assertTrue(spine.indexOf("titlepage") < spine.indexOf("c0001"))
        }
    }

    @Test
    fun bookMetaRoundTripsThroughMetaJson() {
        val book = tempBook("keepmeta")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1", "One", "p")), meta)
        // appendChapter passes meta=null when the series page was never
        // scraped — it reuses THIS stored snapshot (verified on-device);
        // here we assert the snapshot read-back that powers it.
        val readBack = EpubStore.readBookMeta(book)
        assertEquals("Kuro no Maou", readBack?.title)
        assertEquals("Hishi Kage Dairi", readBack?.author)
        assertEquals("2014", readBack?.year)
        assertEquals("No", readBack?.completelyTranslated)
        assertEquals("Shousetsuka ni Narou", readBack?.originalPublisher)
        // a book written WITHOUT meta (pre-title-page books) reads as null
        val legacy = tempBook("legacy")
        EpubStore.writeBook(legacy, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1", "One", "p")))
        assertEquals(null, EpubStore.readBookMeta(legacy))
    }

    @Test
    fun coverPageIsFirstSpineItem() {
        val book = tempBook("coverfirst")
        EpubStore.writeBook(book, "T", byteArrayOf(1, 2, 3), "image/jpeg",
            listOf(doc("https://h/1", "c1", "One", "p")), meta)
        ZipFile(book).use { zip ->
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            val spine = Regex("""<itemref idref="([\w-]+)"""").findAll(opf).map { it.groupValues[1] }.toList()
            assertEquals("cover-page", spine.first())
            assertTrue(spine.indexOf("cover-page") < spine.indexOf("titlepage"))
            assertTrue(spine.indexOf("titlepage") < spine.indexOf("c0001"))
        }
    }

    // --- volume/part split (user decision 2026-10-12) ---

    @Test
    fun chapterBucket_volumesAndParts() {
        assertEquals("v2", EpubStore.chapterBucket("v2c220"))
        assertEquals("v10", EpubStore.chapterBucket("v10c595"))
        assertEquals("v1", EpubStore.chapterBucket("Vol. 1 Ch. 12"))
        assertEquals("p7", EpubStore.chapterBucket("c673"))          // (673-1)/100+1 = 7
        assertEquals("p1", EpubStore.chapterBucket("c50"))
        assertEquals("p2", EpubStore.chapterBucket("c101"))
        assertEquals("p1", EpubStore.chapterBucket("no numbers"))
        assertEquals("p6", EpubStore.chapterBucket("595 「Title」"))   // bare 595 → part 6
    }

    @Test
    fun bookDisplayTitle_suffixRules() {
        // lone p1 → plain series title
        assertEquals("Kuro no Maou", EpubStore.bookDisplayTitle("Kuro no Maou", "p1", listOf("p1")))
        // multiple parts → suffixed
        assertEquals("Star — Part 2", EpubStore.bookDisplayTitle("Star", "p2", listOf("p1", "p2")))
        assertEquals("Star — Part 1", EpubStore.bookDisplayTitle("Star", "p1", listOf("p1", "p2")))
        // volumes always suffixed
        assertEquals("Star — Vol 2", EpubStore.bookDisplayTitle("Star", "v2", listOf("v1", "v2")))
        // p1 alongside volumes gets its part name too (it's a real split)
        assertEquals("Star — Part 1", EpubStore.bookDisplayTitle("Star", "p1", listOf("p1", "v2")))
    }

    @Test
    fun translation_survivesBookRoundTrip() {
        val book = tempBook("xlate")
        EpubStore.writeBook(
            book, "T", null, "image/jpeg",
            EpubStore.orderDocs(listOf(
                EpubStore.ChapterDoc("https://h/1", "c1", "One", listOf("元の文", "二番目"), listOf("The first line", "The second"))
            ))
        )
        val back = EpubStore.readAllChapterDocs(book)
        assertEquals(1, back.size)
        assertEquals(listOf("The first line", "The second"), back[0].translation)
        assertEquals(listOf("元の文", "二番目"), back[0].paragraphs)   // original untouched
    }

    @Test
    fun translation_absentIsNull() {
        val book = tempBook("noxlate")
        EpubStore.writeBook(book, "T", null, "image/jpeg",
            EpubStore.orderDocs(listOf(doc("https://h/1", "c1", "One", "p1"))))
        assertNull(EpubStore.readAllChapterDocs(book)[0].translation)
    }

    // --- layout twins (user request 2026-10-18: JP+EN layout → three books) ---

    @Test
    fun bookName_distinguishesCanonicalFromVariantsAndLegacy() {
        // canonical bucket books enumerate…
        assertTrue(EpubStore.BOOK_NAME.matches("123456-v2.epub"))
        assertTrue(EpubStore.BOOK_NAME.matches("123456-p1.epub"))
        // …layout twins, legacy single-file books and junk do NOT
        assertTrue(!EpubStore.BOOK_NAME.matches("123456-v2-jp.epub"))
        assertTrue(!EpubStore.BOOK_NAME.matches("123456-p1-en.epub"))
        assertTrue(!EpubStore.BOOK_NAME.matches("123456.epub"))
        assertTrue(!EpubStore.BOOK_NAME.matches("123456-v2-jp.epub.bak"))
    }

    private fun chapterEntry(book: File): String = ZipFile(book).use { zip ->
        zip.getInputStream(zip.getEntry("OEBPS/chapters/c0001.xhtml")).readBytes().decodeToString()
    }

    /** Rendered body only — the nn-translation sidecar script is stripped. */
    private fun visibleBody(book: File): String = chapterEntry(book).substringBefore("<script")

    @Test
    fun layoutTwinBooks_renderSingleLanguageBodies() {
        val docs = EpubStore.orderDocs(listOf(
            EpubStore.ChapterDoc("https://h/1", "c1", "One", listOf("元の文", "二番目"), listOf("The first line", "The second"))
        ))
        val both = tempBook("both").apply { EpubStore.writeBook(this, "T — Vol 1", null, "image/jpeg", docs, layout = "both") }
        val jp = tempBook("jp").apply { EpubStore.writeBook(this, "T — Vol 1 (JP)", null, "image/jpeg", docs, layout = "jp") }
        val en = tempBook("en").apply { EpubStore.writeBook(this, "T — Vol 1 (EN)", null, "image/jpeg", docs, layout = "en") }

        val bothBody = visibleBody(both)
        assertTrue(bothBody.contains("元の文"))
        assertTrue(bothBody.contains("The first line"))
        assertTrue("interleaved EN carries the marker class", bothBody.contains("nn-en"))

        val jpBody = visibleBody(jp)
        assertTrue(jpBody.contains("元の文"))
        assertTrue("JP twin hides the translation", !jpBody.contains("The first line"))
        assertTrue(!jpBody.contains("nn-en"))
        // parallel data survives in the sidecar — a twin can be re-rendered
        assertTrue(chapterEntry(jp).contains("nn-translation"))

        val enBody = visibleBody(en)
        assertTrue(enBody.contains("The first line"))
        assertTrue("EN twin hides the original", !enBody.contains("元の文"))
        assertTrue(!enBody.contains("nn-en"))
    }

    @Test
    fun enLayout_fallsBackToOriginalForUntranslatedChapters() {
        val docs = EpubStore.orderDocs(listOf(doc("https://h/1", "c1", "One", "未翻訳")))  // no translation
        val en = tempBook("en-fallback").apply { EpubStore.writeBook(this, "T", null, "image/jpeg", docs, layout = "en") }
        // bodyParagraphs' contract: no translation yet → original text
        assertTrue(visibleBody(en).contains("未翻訳"))
    }

    // --- inline illustrations in exported books (user report 2026-10-18) ---

    @Test
    fun images_embedAsMediaEntriesAndRoundTrip() {
        val fakeJpg = byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(32) { 7 }
        val docs = listOf(
            doc("https://h/1", "c1", "One", "p1", "p2").copy(
                images = listOf(0 to "https://cdn/img/a.jpg", 2 to "https://cdn/img/b.jpg")
            )
        )
        val book = tempBook("imgs")
        EpubStore.writeBook(book, "T", null, "image/jpeg", docs,
            mediaLookup = { u -> if (u.endsWith("a.jpg")) fakeJpg else null })
        ZipFile(book).use { zip ->
            // only the resolvable image embeds; the missing one is skipped
            val names = zip.entries().toList().map { it.name }
            val media = names.filter { it.startsWith("OEBPS/media/") }
            assertEquals(1, media.size)
            assertTrue(zip.getInputStream(zip.getEntry(media[0])).readBytes().contentEquals(fakeJpg))
            val body = zip.getInputStream(zip.getEntry("OEBPS/chapters/c0001.xhtml")).readBytes().decodeToString()
            assertTrue("img tag present before its anchor paragraph", body.contains("nn-img"))
            assertTrue(body.contains("src=\"" + media[0].removePrefix("OEBPS/") + "\""))
            assertTrue("missing-byte image leaves no broken img", !body.contains("b.jpg"))
            val opf = zip.getInputStream(zip.getEntry("OEBPS/content.opf")).readBytes().decodeToString()
            assertTrue("manifest lists the media item", Regex("item id=\"img-0\"").containsMatchIn(opf))
        }
        // index/doc round-trip carries the anchors
        val idx = EpubStore.readBookIndex(book)
        assertEquals(listOf(0 to "https://cdn/img/a.jpg", 2 to "https://cdn/img/b.jpg"), idx[0].images)
        val back = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(docs[0].images, back.images)
        assertEquals(listOf("p1", "p2"), back.paragraphs)
    }

    @Test
    fun images_surviveAppendMergeAndServeOffline() {
        val fakePng = byteArrayOf(0x89.toByte(), 0x50.toByte()) + ByteArray(16) { 1 }
        val book = tempBook("merge-img")
        EpubStore.writeBook(book, "T", null, "image/jpeg",
            listOf(doc("https://h/1", "c1", "One", "p1")),
            mediaLookup = { null })
        // re-append the same URL WITH an image — merge must keep it
        EpubStore.writeBook(book, "T", null, "image/jpeg",
            listOf(doc("https://h/1", "c1", "One", "p1-rev").copy(images = listOf(0 to "https://cdn/x.png"))),
            mediaLookup = { u -> if (u.endsWith("x.png")) fakePng else null })
        val docBack = EpubStore.readChapterDoc(book, "https://h/1")
        assertNotNull(docBack)
        assertEquals("p1-rev", docBack!!.paragraphs[0])
        assertEquals(listOf(0 to "https://cdn/x.png"), docBack.images)
    }

    // --- hand-edit markers (Wayne, 2026-11-28: "keep my edits") ---------------

    private fun translationDoc(url: String, vararg translation: String) =
        doc(url, "c1", "One", "p1", "p2").copy(translation = translation.toList())

    private fun entryText(book: File, name: String): String =
        ZipFile(book).use { zip -> zip.getInputStream(zip.getEntry(name)).bufferedReader().readText() }

    /** Swap one zip entry, leaving every other byte as written. */
    private fun replaceEntry(book: File, name: String, bytes: ByteArray) {
        val entries = LinkedHashMap<String, ByteArray>()
        ZipFile(book).use { zip ->
            zip.entries().asSequence().forEach { e -> entries[e.name] = zip.getInputStream(e).readBytes() }
        }
        entries[name] = bytes
        java.io.FileOutputStream(book).use { out ->
            java.util.zip.ZipOutputStream(out).use { zip ->
                entries.forEach { (n, b) ->
                    zip.putNextEntry(java.util.zip.ZipEntry(n)); zip.write(b); zip.closeEntry()
                }
            }
        }
    }

    @Test
    fun editedMarkersRoundTripThroughTheChapterXhtml() {
        val book = tempBook("edited")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(
            translationDoc("https://h/1", "machine a", "MY b").copy(
                translationEdited = listOf(false, true), translationEditedAt = listOf(0L, 55L))
        ))
        val back = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(listOf("machine a", "MY b"), back.translation)
        assertEquals(TranslationEdits.Meta(listOf(false, true), listOf(0L, 55L)), back.translationMeta)
    }

    @Test
    fun aTranslationWithoutEditsWritesNoMarkerBlock() {
        val book = tempBook("noedit")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(translationDoc("https://h/1", "a", "b")))
        val html = entryText(book, "OEBPS/chapters/c0001.xhtml")
        assertTrue(html.contains("id=\"nn-translation\""))
        assertTrue("no marker block expected", !html.contains("nn-translation-edited"))
        assertNull(EpubStore.readChapterDoc(book, "https://h/1")!!.translationMeta)
    }

    @Test
    fun typedTextCannotBreakTheEmbeddedTranslation() {
        // Before the escape, a typed </script> ended the block early (every
        // later re-parse lost the translation) and a bare & or < broke
        // strict XML readers.
        val nasty = "He typed </script><p>owned</p> & left <b>bold</b>"
        val book = tempBook("nasty")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(translationDoc("https://h/1", nasty, "plain")))
        assertEquals(listOf(nasty, "plain"), EpubStore.readChapterDoc(book, "https://h/1")!!.translation)
    }

    @Test
    fun booksWrittenBeforeEditsExistStillParse() {
        // the shape every stored book had before this change: a raw, unescaped block
        val legacy = ("<?xml version=\"1.0\" encoding=\"utf-8\"?>" +
            "<html xmlns=\"http://www.w3.org/1999/xhtml\"><head><title>c1</title></head><body>" +
            "<p>p1</p><p>p2</p>" +
            "<script type=\"application/json\" id=\"nn-translation\">[\"old a\",\"old b\"]</script>" +
            "</body></html>").toByteArray()
        val book = tempBook("legacy")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1", "One", "p1", "p2")))
        replaceEntry(book, "OEBPS/chapters/c0001.xhtml", legacy)
        val back = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(listOf("old a", "old b"), back.translation)
        assertNull(back.translationMeta)
    }

    @Test
    fun aNewMachineTranslationKeepsTheCorrectedParagraph() {
        val stored = translationDoc("https://h/1", "machine a", "MY b").copy(
            translationEdited = listOf(false, true), translationEditedAt = listOf(0L, 55L))
        val merged = stored.withMerged(TranslationEdits.merge(stored.translation, stored.translationMeta, listOf("fresh a", "fresh b")))
        assertEquals(listOf("fresh a", "MY b"), merged.translation)
        assertEquals(listOf(false, true), merged.translationEdited)
        assertEquals(listOf(0L, 55L), merged.translationEditedAt)
    }

    @Test
    fun anUneditedChapterGainsNoMarkersFromANewTranslation() {
        val plain = translationDoc("https://h/1", "a", "b")
        val merged = plain.withMerged(TranslationEdits.merge(plain.translation, plain.translationMeta, listOf("new a", "new b")))
        assertEquals(listOf("new a", "new b"), merged.translation)
        assertNull(merged.translationEdited)
        assertNull(merged.translationEditedAt)
    }

    @Test
    fun aLiftStaysOnRecordThroughTheBookAndItsNextTranslation() {
        val doc = translationDoc("https://h/1", "a", "MY b").copy(
            translationEdited = listOf(false, true), translationEditedAt = listOf(0L, 5L))
        val lifted = doc.withMerged(TranslationEdits.withoutEdit(doc.translation!!, doc.translationMeta, 1, now = 15L))
        // no mark left, but the dated lift is what another device's old edit must lose to
        assertNull(lifted.translationEdited)
        assertEquals(listOf(0L, 15L), lifted.translationLiftedAt)
        assertEquals(15L, lifted.translationUpdatedAt)
        val fresh = lifted.withMerged(
            TranslationEdits.merge(lifted.translation, lifted.translationMeta, listOf("x", "y"), now = 20L))
        assertEquals(listOf("x", "y"), fresh.translation)
        assertEquals(15L, fresh.translationMeta!!.liftTime(1))
        assertEquals(20L, fresh.translationUpdatedAt)
    }

    @Test
    fun theSyncRecordRoundTripsThroughTheChapterXhtml() {
        val recorded = translationDoc("https://h/1", "machine a", "MY b").copy(
            translationEdited = listOf(false, true), translationEditedAt = listOf(0L, 55L),
            translationLiftedAt = listOf(9L, 0L), translationSuperseded = listOf("", "old b"),
            translationUpdatedAt = 77L)
        val book = tempBook("syncrec")
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(recorded))
        val back = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(recorded.syncChapter(), back.syncChapter())
        assertEquals(77L, back.translationUpdatedAt)
    }

    // --- safe writes ------------------------------------------------------------

    @Test
    fun aRewriteKeepsImagesTheMediaCacheNoLongerHas() {
        // Regression: a translation save rebuilt the book from the cache
        // alone, so every image the cache had evicted silently vanished.
        val png = byteArrayOf(0x89.toByte(), 0x50.toByte()) + ByteArray(16) { 7 }
        val book = tempBook("evicted")
        val withImg = doc("https://h/1", "c1", "One", "p1").copy(images = listOf(0 to "https://cdn/y.png"))
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(withImg), mediaLookup = { png })
        // the cache has since dropped it
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(withImg),
            mediaLookup = EpubStore.mediaLookupWithFallback({ null }, book))
        val back = EpubStore.readChapterDoc(book, "https://h/1")!!
        assertEquals(listOf(0 to "https://cdn/y.png"), back.images)
        ZipFile(book).use { zip ->
            val name = zip.entries().asSequence().map { it.name }.first { it.startsWith("OEBPS/media/") }
            assertTrue(png.contentEquals(zip.getInputStream(zip.getEntry(name)).readBytes()))
        }
    }

    @Test
    fun aRewriteWithoutAnyImageSourceStillSkipsTheImage() {
        val book = tempBook("nosource")
        val withImg = doc("https://h/1", "c1", "One", "p1").copy(images = listOf(0 to "https://cdn/gone.png"))
        EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(withImg),
            mediaLookup = EpubStore.mediaLookupWithFallback({ null }, File(book.path + ".missing")))
        ZipFile(book).use { zip ->
            assertTrue(zip.entries().asSequence().none { it.name.startsWith("OEBPS/media/") })
        }
    }

    @Test
    fun writingABookLeavesNoTempFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-epub-" + System.nanoTime()).apply { mkdirs() }
        try {
            val book = File(dir, "book.epub")
            EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1")))
            EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1"), doc("https://h/2", "c2")))
            assertEquals(listOf("book.epub"), dir.list()!!.toList())
            assertEquals(2, EpubStore.readBookIndex(book).size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun aFailedWriteLeavesThePreviousBookIntact() {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-epub-" + System.nanoTime()).apply { mkdirs() }
        try {
            val book = File(dir, "book.epub")
            EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/1", "c1")))
            // Refuse new files in the directory so the temp write fails.
            // (A root JVM can write anyway — then the test proves nothing.)
            assertTrue(dir.setWritable(false))
            val refused = !dir.canWrite()
            if (refused) {
                try {
                    EpubStore.writeBook(book, "T", null, "image/jpeg", listOf(doc("https://h/2", "c2")))
                } catch (_: Exception) {
                    // expected: the write is refused
                }
            }
            assertTrue(dir.setWritable(true))
            if (refused) {
                // the old book is whole, and no half-written temp file is left behind
                assertEquals(1, EpubStore.readBookIndex(book).size)
                assertEquals(listOf("book.epub"), dir.list()!!.toList())
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
