package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v3.4 TTS chunk layer (Moon+ "divide content by") — the splitting and
 * chars-filter logic is pure, so it gets gate tests: a regression here
 * breaks every sentence-level control in the reader.
 */
class TtsChunkTest {

    private val paras = listOf(
        "First sentence. Second one! Third?",
        "Short line",
        "鳥は鳴く。空は青い！海は広い？"
    )

    @Test
    fun `period split keeps delimiters and paragraphs`() {
        val chunks = TtsController.buildChunks(paras, TtsController.DivideBy.PERIOD)
        // 3 from para 0, 1 from para 1, 3 from para 2
        assertEquals(7, chunks.size)
        assertEquals("First sentence.", chunks[0].text)
        assertEquals("Second one!", chunks[1].text)
        assertEquals("Third?", chunks[2].text)
        assertEquals("Short line", chunks[3].text)
        assertEquals("鳥は鳴く。", chunks[4].text)
        // Every chunk knows the paragraph it came from (highlight mapping).
        assertEquals(0, chunks[0].paragraph)
        assertEquals(1, chunks[3].paragraph)
        assertEquals(2, chunks[4].paragraph)
    }

    @Test
    fun `comma split includes jp commas`() {
        val chunks = TtsController.buildChunks(
            listOf("a、b, c；d"),
            TtsController.DivideBy.COMMA
        )
        assertEquals(listOf("a、", "b,", "c；", "d"), chunks.map { it.text })
    }

    @Test
    fun `paragraph mode is one chunk per paragraph`() {
        val chunks = TtsController.buildChunks(paras, TtsController.DivideBy.PARAGRAPH)
        assertEquals(3, chunks.size)
        assertEquals(paras, chunks.map { it.text })
        assertEquals(listOf(0, 1, 2), chunks.map { it.paragraph })
    }

    @Test
    fun `page mode groups into screenful chunks`() {
        val many = (0 until 100).map { "p${it}-" + "x".repeat(99) }   // ~103 chars each
        val chunks = TtsController.buildChunks(many, TtsController.DivideBy.PAGE)
        // 900-char budget → ~10 chunks of ~9 paragraphs each.
        assertTrue("expected grouping, got ${chunks.size}", chunks.size in 8..13)
        assertEquals(0, chunks.first().paragraph)
        // Chunks carry whole paragraphs joined with newlines.
        assertTrue(chunks.first().text.contains("\n"))
        // Group starts are strictly increasing (each chunk starts a new group).
        assertEquals(chunks.map { it.paragraph }, chunks.map { it.paragraph }.sorted())
        // No paragraph lost: every input paragraph rides in exactly one chunk.
        val joined = chunks.joinToString("\n") { it.text }
        (0 until 100).forEach { assertTrue("missing paragraph p$it", joined.contains("p$it-")) }
    }

    @Test
    fun `blank chunks are dropped`() {
        val chunks = TtsController.buildChunks(
            listOf("One.", "", "  ", "Two."),
            TtsController.DivideBy.PERIOD
        )
        assertEquals(listOf("One.", "Two."), chunks.map { it.text })
        // The surviving chunks still map to their ORIGINAL paragraph indexes.
        assertEquals(listOf(0, 3), chunks.map { it.paragraph })
    }

    @Test
    fun `chars filters absent means identity`() {
        // No filters compiled in this JVM instance → identity.
        assertEquals("そのまま", TtsController.applyFilters("そのまま"))
    }
}
