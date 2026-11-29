package com.patchscratch.novelnotifier

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The sync journal names what changed; a cursor walks it forward, a thing
 * appears once at its latest state, and a caller's own work never comes back.
 */
class SyncJournalTest {

    private var now = 1000L
    private fun journal(setup: (File) -> Unit = {}, test: (SyncJournal, File) -> Unit) {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-journal-" + System.nanoTime()).apply { mkdirs() }
        try {
            val file = File(dir, "sync/journal.jsonl")
            setup(file)
            test(SyncJournal(file) { now }, file)
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun siteKey(series: String, chapter: String) =
        SyncJournal.key("series" to series, "chapter" to chapter)

    private fun chapters(page: SyncJournal.Page) =
        page.entries.map { it.key.optString("chapter") }

    @Test
    fun entriesAreNumberedAndReadBackOldestFirst() = journal { j, _ ->
        assertEquals(listOf(1L, 2L, 3L), listOf(
            j.append("me", "site", siteKey("s", "c1")),
            j.append("me", "site", siteKey("s", "c2")),
            j.append("me", "lock", SyncJournal.key("scope" to "global", "name" to "glossary.txt"))
        ).map { it.seq })
        val page = j.since(0L)
        assertEquals(listOf("c1", "c2", "glossary.txt"),
            page.entries.map { it.key.optString("chapter").ifEmpty { it.key.optString("name") } })
        assertEquals(3L, page.cursor)
        assertFalse(page.more)
        assertEquals(1000L, page.entries[0].at)
    }

    @Test
    fun aThingAppearsOnceAtItsLatestState() = journal { j, _ ->
        j.append("me", "site", siteKey("s", "c1"))
        now = 2000L
        j.append("me", "site", siteKey("s", "c1"))
        j.append("me", "site", siteKey("s", "c1"))
        val page = j.since(0L)
        assertEquals(1, page.entries.size)
        assertEquals(3L, page.entries[0].seq)
        assertEquals(2000L, page.entries[0].at)
        // a cursor past that state asks again and gets nothing new
        val again = j.since(page.cursor)
        assertTrue(again.entries.isEmpty())
        assertEquals(3L, again.cursor)
    }

    @Test
    fun aCallersOwnWorkIsLeftOutAndTheCursorStillMovesToTheEnd() = journal { j, _ ->
        j.append("me", "site", siteKey("s", "mine"))
        j.append("them", "site", siteKey("s", "theirs"))
        val page = j.since(0L, excludeOrigin = "them")
        assertEquals(listOf("mine"), chapters(page))
        assertEquals(2L, page.cursor)
        // only their own entries after the cursor: nothing to hand over, cursor at the end
        j.append("them", "site", siteKey("s", "later"))
        val none = j.since(2L, excludeOrigin = "them")
        assertTrue(none.entries.isEmpty())
        assertEquals(3L, none.cursor)
    }

    @Test
    fun pagesAreBoundedAndPickUpWhereTheyStopped() = journal { j, _ ->
        for (i in 1..5) j.append("me", "site", siteKey("s", "c$i"))
        val first = j.since(0L, limit = 2)
        assertEquals(listOf("c1", "c2"), chapters(first))
        assertTrue(first.more)
        assertEquals(2L, first.cursor)
        val second = j.since(first.cursor, limit = 2)
        assertEquals(listOf("c3", "c4"), chapters(second))
        assertTrue(second.more)
        val third = j.since(second.cursor, limit = 2)
        assertEquals(listOf("c5"), chapters(third))
        assertFalse(third.more)
        assertEquals(5L, third.cursor)
    }

    @Test
    fun theLatestStateOfAThingIsNeverSplitAcrossPages() = journal { j, _ ->
        // c1 changed early and again late: it travels with its late entry
        j.append("me", "site", siteKey("s", "c1"))
        j.append("me", "site", siteKey("s", "c2"))
        j.append("me", "site", siteKey("s", "c1"))
        j.append("me", "site", siteKey("s", "c3"))
        val first = j.since(0L, limit = 2)
        assertEquals(listOf("c2", "c1"), chapters(first))
        assertEquals(listOf(2L, 3L), first.entries.map { it.seq })
    }

    @Test
    fun compactionKeepsTheLatestEntryOfEachThingWithItsSeq() = journal { j, f ->
        for (round in 1..3) for (i in 1..4) j.append("me", "site", siteKey("s", "c$i"))
        assertEquals(12, f.readLines().size)
        assertEquals(8, j.compact())
        assertEquals(4, f.readLines().size)
        assertEquals(listOf(9L, 10L, 11L, 12L), j.since(0L).entries.map { it.seq })
        // a cursor that predates the dropped lines still sees the latest state
        assertEquals(4, j.since(3L).entries.size)
        // and numbering carries on
        assertEquals(13L, j.append("me", "site", siteKey("s", "c9")).seq)
    }

    @Test
    fun aLogOfManyDifferentThingsIsNotRewrittenOnEveryAppend() = journal { j, f ->
        // A bootstrap names thousands of DIFFERENT things: a compaction
        // cannot shrink that, and must not then rewrite it on every append.
        val above = SyncJournal.COMPACT_ABOVE_LINES
        for (i in 1..above + 1) j.append("me", "site", siteKey("s", "c$i"))
        for (i in 1..100) j.append("me", "site", siteKey("s", "d$i"))
        assertEquals(1, j.compactions)
        assertEquals(above + 101, f.readLines().size)
        // A good many more appends leave it alone…
        for (i in 1..above / 8) j.append("me", "site", siteKey("s", "e$i"))
        assertEquals(1, j.compactions)
        // …until a quarter more has gathered.
        for (i in 1..above / 4 + 50) j.append("me", "site", siteKey("s", "f$i"))
        assertEquals(2, j.compactions)
        val named = above + 1 + 100 + above / 8 + above / 4 + 50
        assertEquals(named, j.since(0L, limit = 100_000).entries.size)
        assertEquals(named, f.readLines().size)
    }

    @Test
    fun aTornLastLineIsSkippedAndNumberingCarriesOn() = journal(setup = { f ->
        f.parentFile.mkdirs()
        f.writeText("""{"seq":1,"at":5,"origin":"me","kind":"site","key":{"series":"s","chapter":"c1"}}""" + "\n" +
            """{"seq":2,"at":6,"origin":"me","kind":"si""")
    }) { j, _ ->
        assertEquals(listOf(1L), j.since(0L).entries.map { it.seq })
        // the torn line counts for nothing: its number is used again
        j.append("me", "site", siteKey("s", "c2"))
        assertEquals(listOf(1L, 2L), j.since(0L).entries.map { it.seq })
    }

    @Test
    fun fieldOrderNeverMakesTwoThingsOfOne() = journal { j, _ ->
        j.append("me", "library", SyncJournal.key("book" to "b", "chapter" to 0))
        j.append("me", "library", SyncJournal.key("chapter" to 0, "book" to "b"))
        assertEquals(1, j.since(0L).entries.size)
        // nested too
        j.append("me", "library", SyncJournal.key("book" to JSONObject().put("title", "T").put("bytes", 5), "chapter" to 1))
        j.append("me", "library", SyncJournal.key("book" to JSONObject().put("bytes", 5).put("title", "T"), "chapter" to 1))
        assertEquals(2, j.since(0L).entries.size)
    }

    @Test
    fun aMissingJournalIsEmptyAndTheFirstAppendCreatesIt() = journal { j, f ->
        val page = j.since(0L)
        assertTrue(page.entries.isEmpty())
        assertFalse(page.more)
        assertEquals(1L, j.append("me", "lock", SyncJournal.key("scope" to "global", "name" to "prompt.txt")).seq)
        assertEquals(1, j.since(0L).entries.size)
        assertTrue(f.isFile)
    }

    @Test
    fun anAbsentFieldIsLeftOutNotWrittenAsNull() = journal { j, _ ->
        // the global lock layer has no series: the field is absent, and reads back empty
        j.append("me", "lock", SyncJournal.key("series" to null, "name" to "glossary.txt"))
        val key = j.since(0L).entries[0].key
        assertFalse(key.has("series"))
        assertEquals("", key.optString("series"))
    }
}
