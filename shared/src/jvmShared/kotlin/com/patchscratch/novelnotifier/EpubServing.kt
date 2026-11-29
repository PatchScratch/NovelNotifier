package com.patchscratch.novelnotifier

import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.Url

/**
 * What the reader takes out of an opened epub (Batch 6): its chapter list, a
 * chapter's document, and the paragraphs and illustrations inside it.
 *
 * Pure functions over Readium's [Publication], so Android runs them against
 * the official artifacts and the desktop against readium-jvm. Nothing here
 * touches a file system or a platform: opening a publication and caching
 * illustration bytes stay with the platform (on Android, ReadiumEngine and
 * LocalLibraryStore).
 */
object EpubServing {

    /**
     * The book's OWN table of contents (nav/NCX), flattened with nesting
     * order preserved — (title, href) pairs. Empty when the epub declares
     * none; callers fall back to the reading order. This is what "the
     * internal ePub ToC working" means (Wayne, 2026-10-22): the chapter
     * list shows the titles the BOOK declares, in the book's order.
     *
     * A heading with no document of its own — `<li><span>Part One</span>`,
     * which Readium gives the href "#" — is not a chapter: it has nothing
     * behind it to serve, and as a row it only ever failed (Wayne,
     * 2026-11-29: "do it"). Its children are still walked.
     */
    fun toc(pub: Publication): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        fun walk(links: List<Link>) {
            links.forEach { link ->
                val title = link.title?.takeIf { it.isNotBlank() }
                val href = link.href.toString()
                if (title != null && href.substringBefore('#').isNotBlank()) out.add(title to href)
                walk(link.children)
            }
        }
        walk(pub.tableOfContents)
        return out
    }

    /**
     * THE chapter list: the ToC when the book declares one; the reading
     * order otherwise. Titles AND serving both index into this list — one
     * source of truth.
     */
    fun chapterList(pub: Publication): List<Pair<String, String>> {
        val toc = toc(pub)
        if (toc.isNotEmpty()) return toc
        return pub.readingOrder.mapNotNull { link ->
            val href = link.href.toString()
            if (href.isBlank()) null
            else (link.title?.takeIf { it.isNotBlank() } ?: href.substringAfterLast('/')) to href
        }
    }

    /** A chapter's document: the in-book href it was read from, and its text. */
    data class ChapterDocument(val href: String, val text: String)

    /**
     * The document behind entry [index] of [chapterList]. A ToC href is
     * resolved to its spine resource (fragments ignored — an entry anchors
     * inside its document) and read as a chapter; anything else is read
     * directly by href. Null when there is no such entry or it cannot be
     * read.
     */
    suspend fun chapterDocument(
        pub: Publication, chapterList: List<Pair<String, String>>, index: Int
    ): ChapterDocument? {
        if (index !in chapterList.indices) return null
        val bare = chapterList[index].second.substringBefore("#")
        val spineIndex = pub.readingOrder.indexOfFirst { it.href.toString() == bare }
        val (href, bytes) = if (spineIndex >= 0) {
            pub.readingOrder[spineIndex].href.toString() to chapterBytes(pub, spineIndex)
        } else {
            bare to bytesByHref(pub, bare)
        }
        return ChapterDocument(href, (bytes ?: return null).toString(Charsets.UTF_8))
    }

    /** Chapter resource bytes by spine index; null on any failure. */
    suspend fun chapterBytes(pub: Publication, index: Int): ByteArray? {
        val link = pub.readingOrder.getOrNull(index) ?: return null
        val res = runCatching { pub.get(link) }.getOrNull() ?: return null
        return runCatching { res.read().getOrNull() }.getOrNull()
    }

    /** Bytes by in-book href (images, styles — illustration extraction without any zip handling). */
    suspend fun bytesByHref(pub: Publication, href: String): ByteArray? {
        val url = runCatching { Url(href) }.getOrNull() ?: return null
        val res = runCatching { pub.get(url) }.getOrNull() ?: return null
        return runCatching { res.read().getOrNull() }.getOrNull()
    }

    /**
     * The document's `<title>`, blank when it has none, with the same
     * entities decoded the paragraphs get — a title reading "One &amp; Only"
     * was shown just like that (Wayne, 2026-11-29: "do it").
     */
    fun titleOf(doc: String): String {
        val raw = Regex("<title[^>]*>([^<]*)</title>").find(doc)?.groupValues?.get(1) ?: ""
        return decodeEntities(raw).trim()
    }

    /** What sits inside `<body>`; the document itself when it has no body. */
    fun bodyOf(doc: String): String = doc.substringAfter("<body", doc).substringAfter(">", doc)

    /** The entities an XHTML document writes for characters markup needs. */
    private fun decodeEntities(raw: String): String = raw
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")

    /**
     * The paragraphs of a chapter: every `<p>` of its body with the tags
     * cleaned off, or — a body with no `<p>` at all — its lines.
     */
    fun paragraphs(html: String): List<String> {
        fun cleanXml(raw: String): String = decodeEntities(
            raw.replace(Regex("<br\\s*/?>"), "\n").replace(Regex("<[^>]+>"), "")
        ).trim()
        val body = bodyOf(html)
        var paras = Regex("<p[^>]*>([\\s\\S]*?)</p>").findAll(body)
            .map { m -> cleanXml(m.groupValues[1]) }
            .filter { it.isNotBlank() && it.length > 1 }.toList()
        if (paras.isEmpty()) {
            paras = cleanXml(body).split(Regex("\n\\s*\n|\\n"))
                .map { it.trim() }.filter { it.isNotBlank() && it.length > 1 }
        }
        return paras
    }

    /** An illustration in a chapter: the paragraph it sits before, its in-book href and its file extension. */
    data class Illustration(val paragraph: Int, val href: String, val extension: String)

    /**
     * The `<img>` and SVG-wrapped `<image>` elements of a chapter body, in
     * document order. Their src resolves against the chapter's own directory
     * through [zipPath]: chapter files sit in subfolders and reference
     * "../images/x.jpg", and a naive join gives a path the book never held
     * (Wayne, 2026-10-21: "images are still not showing in the reader").
     * Remote images are left out.
     *
     * The paragraph anchor is how many `<p>` opens precede the image, so
     * art sits between the paragraphs it visually belongs to. Trailing art
     * (after the last `<p>`) clamps onto the last paragraph — the render
     * loop only walks existing indices and dropped it before.
     */
    fun illustrations(body: String, chapterHref: String, paragraphCount: Int): List<Illustration> {
        val base = chapterHref.substringBeforeLast("/", "")
        val pOpens = Regex("<p\\b").findAll(body).map { it.range.first }.toList()
        val lastIdx = maxOf(paragraphCount - 1, 0)
        val out = mutableListOf<Illustration>()
        val imgTag = Regex("""<img[^>]+src="([^"]+)"|<image[^>]+(?:xlink:)?href="([^"]+)"""")
        imgTag.findAll(body).forEach { m ->
            val src = (m.groupValues[1].ifBlank { m.groupValues[2] }).substringBefore("?")
            if (src.isBlank() || src.startsWith("http")) return@forEach
            val full = zipPath(base, src)
            val ext = full.substringAfterLast('.', "jpg").lowercase()
                .takeIf { it.length in 2..4 && it.all { c -> c.isLetterOrDigit() } } ?: "jpg"
            out.add(Illustration(minOf(pOpens.count { it < m.range.first }, lastIdx), full, ext))
        }
        return out
    }

    /**
     * Resolve an epub-internal href against the chapter/OPF base into a
     * real zip entry path: chapter files sit in subfolders and reference
     * "../images/x.jpg" / "./img/x.jpg" — a naive join produces paths the
     * zip never contained, so illustrations silently vanished (Wayne,
     * 2026-10-21: "images are still not showing in the reader").
     */
    fun zipPath(base: String, src: String): String {
        val joined = if (base.isBlank()) src else "$base/$src"
        val parts = ArrayDeque<String>()
        joined.split("/").forEach { seg ->
            when (seg) {
                "", "." -> {}
                ".." -> if (parts.isNotEmpty()) parts.removeLast()
                else -> parts.addLast(seg)
            }
        }
        return parts.joinToString("/")
    }
}
