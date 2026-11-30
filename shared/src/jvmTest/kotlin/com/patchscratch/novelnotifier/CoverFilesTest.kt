package com.patchscratch.novelnotifier

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The cover files, as both apps read them: a cover is found by its series
 * hash, an index of one files root is no use under another, and out-of-band
 * writes are seen after an invalidate — as a backup restore does on the phone.
 */
class CoverFilesTest {

    private fun root() = Files.createTempDirectory("nn-covers").toFile()

    private fun prefix(seriesUrl: String) = seriesUrl.hashCode().toUInt().toString()

    @Test
    fun `a stored cover is found by its series, and nothing else is`() {
        val files = root()
        val series = "https://www.novelupdates.com/series/x/"
        // Written before the first lookup: the index is built once per root,
        // and a lookup inside ten seconds of that does not list the dir again.
        val stored = CoverFiles.dir(files).resolve(prefix(series) + ".jpg")
        stored.writeBytes(ByteArray(64) { 0xFF.toByte() })
        CoverFiles.invalidate()
        assertTrue(CoverFiles.hasLocal(files, series))
        assertEquals(stored, CoverFiles.localFile(files, series))
        assertNull(CoverFiles.localFile(files, "https://www.novelupdates.com/series/y/"))
        assertNull(CoverFiles.localFile(files, ""))
        assertEquals(1, CoverFiles.count(files))
    }

    @Test
    fun `a file written behind the index is seen after invalidate`() {
        val files = root()
        CoverFiles.invalidate()
        val series = "https://www.novelupdates.com/series/z/"
        assertNull(CoverFiles.localFile(files, series)) // builds the index, empty
        val late = CoverFiles.dir(files).resolve(prefix(series) + ".png")
        late.writeBytes(ByteArray(64))
        CoverFiles.invalidate()
        assertEquals(late, CoverFiles.localFile(files, series))
    }

    @Test
    fun `two roots keep two indexes`() {
        val a = root()
        val b = root()
        CoverFiles.invalidate()
        val series = "https://www.novelupdates.com/series/two/"
        CoverFiles.dir(a).resolve(prefix(series) + ".jpg").writeBytes(ByteArray(64))
        assertTrue(CoverFiles.hasLocal(a, series))
        assertFalse(CoverFiles.hasLocal(b, series))
        assertTrue(CoverFiles.hasLocal(a, series))
    }

    @Test
    fun `a generated cover is marked and a site cover is not`() {
        val files = root()
        val series = "https://www.novelupdates.com/series/gen/"
        CoverFiles.saveGenerated(files, series, ByteArray(64) { 0xD8.toByte() }, "jpg")
        assertTrue(CoverFiles.isGenerated(files, series))
        assertFalse(CoverFiles.isGenerated(files, "https://www.novelupdates.com/series/other/"))
        assertTrue(CoverFiles.localFile(files, series)!!.name.endsWith(".jpg"))
    }

    @Test
    fun `looksLikeImage reads the magic bytes`() {
        val dir = root()
        fun file(name: String, bytes: ByteArray) = dir.resolve(name).also { it.writeBytes(bytes) }
        assertTrue(looksLikeImage(file("a.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte()) + ByteArray(12))))
        assertTrue(looksLikeImage(file("a.png", byteArrayOf(0x89.toByte(), 0x50.toByte()) + ByteArray(12))))
        assertTrue(looksLikeImage(file("a.webp", "RIFFxxxxWEBP".toByteArray())))
        assertTrue(looksLikeImage(file("a.gif", "GIF89a".toByteArray() + ByteArray(12))))
        assertTrue(looksLikeImage(file("a.bmp", byteArrayOf(0x42.toByte(), 0x4D.toByte()) + ByteArray(12))))
        // an XHTML "cover" — the gray-tile era — is not an image
        assertFalse(looksLikeImage(file("cover.xhtml", "<html><body>".toByteArray() + ByteArray(12))))
        assertFalse(looksLikeImage(file("tiny.jpg", byteArrayOf(0xFF.toByte(), 0xD8.toByte()))))
        assertFalse(looksLikeImage(dir.resolve("missing.jpg")))
    }
}
