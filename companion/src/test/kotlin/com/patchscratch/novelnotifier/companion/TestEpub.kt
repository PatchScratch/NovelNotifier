package com.patchscratch.novelnotifier.companion

import java.io.File
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * A small EPUB built in the test: a cover, two chapters with pictures, a
 * ToC with a heading that is not a chapter. Enough for the parser, the
 * serving and the cover service; harmless to commit.
 */
object TestEpub {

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

    fun write(file: File, title: String, author: String) {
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
}
