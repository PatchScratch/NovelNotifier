package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Library-book translation sidecars: the file shape the reader and the bulk
 * translator have always written, plus hand-edit markers.
 */
class TranslationSidecarTest {

    private fun newDir(): File = File(System.getProperty("java.io.tmpdir"), "nn-sidecar-" + System.nanoTime())
        .apply { mkdirs() }

    private fun withDir(test: (File) -> Unit) {
        val dir = newDir()
        try {
            test(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun putThenGetRoundTrips() = withDir { dir ->
        assertNull(TranslationSidecar.get(dir, "b1", 0))
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("one", "two"))
        TranslationSidecar.putMerged(dir, "b1", 3, listOf("four"))
        assertEquals(listOf("one", "two"), TranslationSidecar.get(dir, "b1", 0))
        assertEquals(listOf("four"), TranslationSidecar.get(dir, "b1", 3))
        assertNull(TranslationSidecar.get(dir, "b1", 1))
        assertTrue(TranslationSidecar.has(dir, "b1", 0))
        assertFalse(TranslationSidecar.has(dir, "b1", 1))
    }

    @Test
    fun aHandEditSurvivesTheNextMachineTranslation() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 2, listOf("machine a", "machine b"))
        val edited = TranslationSidecar.edit(dir, "b1", 2, 1, "MY b", now = 7L)
        assertEquals(listOf("machine a", "MY b"), edited)
        assertEquals(TranslationEdits.Meta(listOf(false, true), listOf(0L, 7L), updatedAt = 7L), TranslationSidecar.meta(dir, "b1", 2))

        val merged = TranslationSidecar.putMerged(dir, "b1", 2, listOf("fresh a", "fresh b"))
        assertEquals(listOf("fresh a", "MY b"), merged.paragraphs)
        assertEquals(listOf("fresh a", "MY b"), TranslationSidecar.get(dir, "b1", 2))
    }

    @Test
    fun liftingTheMarkLetsTheNextTranslationReplaceIt() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("a", "b"))
        TranslationSidecar.edit(dir, "b1", 0, 1, "MY b", now = 1L)
        val lifted = TranslationSidecar.clearEdit(dir, "b1", 0, 1)
        assertEquals(listOf("a", "MY b"), lifted)
        // no mark left, but the dated lift stays on record (sync needs it)
        val meta = TranslationSidecar.meta(dir, "b1", 0)!!
        assertFalse(meta.anyEdited)
        assertTrue(meta.liftTime(1) > 0L)
        assertEquals(listOf("new a", "new b"), TranslationSidecar.putMerged(dir, "b1", 0, listOf("new a", "new b")).paragraphs)
        assertEquals(meta.liftTime(1), TranslationSidecar.meta(dir, "b1", 0)!!.liftTime(1))
    }

    @Test
    fun aTranslationFromAnotherDeviceFoldsInByTheSyncRule() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("machine a", "machine b"))
        TranslationSidecar.edit(dir, "b1", 0, 1, "MY b", now = 5L)
        // their newer correction wins; mine is kept as the loser
        val theirs = TranslationSync.Chapter(
            listOf("machine a", "THEIR b"),
            TranslationEdits.Meta(listOf(false, true), listOf(0L, 9L), updatedAt = 9L)
        )
        assertTrue(TranslationSidecar.applySynced(dir, "b1", 0, theirs))
        assertEquals(listOf("machine a", "THEIR b"), TranslationSidecar.get(dir, "b1", 0))
        assertEquals("MY b", TranslationSidecar.meta(dir, "b1", 0)!!.loser(1))
        // the same thing again changes nothing
        assertFalse(TranslationSidecar.applySynced(dir, "b1", 0, theirs))
        // a chapter never translated here is taken as it comes
        assertTrue(TranslationSidecar.applySynced(dir, "b1", 2, theirs))
        assertEquals("THEIR b", TranslationSidecar.get(dir, "b1", 2)!![1])
    }

    @Test
    fun theSidecarsAndTheirChaptersCanBeListed() = withDir { dir ->
        assertTrue(TranslationSidecar.books(dir).isEmpty())
        TranslationSidecar.putMerged(dir, "b2", 5, listOf("five"))
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("a", "b"))
        TranslationSidecar.edit(dir, "b1", 0, 1, "MY b")
        TranslationSidecar.putMerged(dir, "b1", 2, listOf("c"))
        assertEquals(listOf("b1", "b2"), TranslationSidecar.books(dir))
        assertEquals(listOf(0, 2), TranslationSidecar.chapters(dir, "b1"))
        assertEquals(listOf(5), TranslationSidecar.chapters(dir, "b2"))
        assertTrue(TranslationSidecar.chapters(dir, "none").isEmpty())
    }

    @Test
    fun everyWriteReportsTheChapterAndWhoseChangeItWas() = withDir { dir ->
        val heard = mutableListOf<Triple<String, Int, String?>>()
        val before = TranslationSidecar.onChange
        TranslationSidecar.onChange = { book, chapter, origin -> heard.add(Triple(book, chapter, origin)) }
        try {
            TranslationSidecar.putMerged(dir, "b1", 0, listOf("a", "b"))
            TranslationSidecar.edit(dir, "b1", 0, 1, "MY b")
            TranslationSidecar.clearEdit(dir, "b1", 0, 1)
            assertEquals(listOf(0, 0, 0), heard.map { it.second })
            assertTrue(heard.all { it.first == "b1" && it.third == null })
            heard.clear()
            // a peer's change carries the peer's name, so its own pull skips it
            // (dated after ours, or the merge would rightly keep ours)
            val theirs = TranslationSync.Chapter(
                listOf("x", "y"), TranslationEdits.Meta(emptyList(), emptyList(), updatedAt = System.currentTimeMillis() + 60_000L)
            )
            TranslationSidecar.applySynced(dir, "b1", 0, theirs, origin = "peer-1")
            assertEquals(listOf(Triple("b1", 0, "peer-1")), heard)
            // …but a correction of ours that the merge kept is news to the
            // peer: the result is not what it sent, so the entry is ours.
            heard.clear()
            TranslationSidecar.edit(dir, "b1", 0, 0, "MY x")
            heard.clear()
            val older = TranslationSync.Chapter(listOf("THEIR x", "y", "new"), TranslationEdits.Meta(emptyList(), emptyList(), updatedAt = 1L))
            TranslationSidecar.applySynced(dir, "b1", 0, older, origin = "peer-1")
            assertEquals(listOf("MY x", "y", "new"), TranslationSidecar.get(dir, "b1", 0))
            assertEquals(listOf(Triple("b1", 0, null)), heard)
        } finally {
            TranslationSidecar.onChange = before
        }
    }

    @Test
    fun editingATranslationThatDoesNotExistChangesNothing() = withDir { dir ->
        assertNull(TranslationSidecar.edit(dir, "b1", 0, 0, "x"))
        assertNull(TranslationSidecar.clearEdit(dir, "b1", 0, 0))
        assertFalse(TranslationSidecar.file(dir, "b1").exists())
    }

    @Test
    fun sidecarsWrittenBeforeEditsExistStillRead() = withDir { dir ->
        // the exact shape LocalTranslationStore wrote before this change
        TranslationSidecar.file(dir, "old").writeText(JSONObject().put("5", JSONArray(listOf("legacy"))).toString())
        assertEquals(listOf("legacy"), TranslationSidecar.get(dir, "old", 5))
        assertNull(TranslationSidecar.meta(dir, "old", 5))
        assertFalse(TranslationSidecar.hasAnyEdits(TranslationSidecar.file(dir, "old")))
        assertEquals(1, TranslationSidecar.translatedCount(dir, "old", 9))
    }

    @Test
    fun translatedCountIgnoresMetaKeys() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("a", "b"))
        TranslationSidecar.putMerged(dir, "b1", 1, listOf("c"))
        TranslationSidecar.edit(dir, "b1", 0, 0, "A", now = 1L)
        assertEquals(2, TranslationSidecar.translatedCount(dir, "b1", 99))
        assertEquals(1, TranslationSidecar.translatedCount(dir, "b1", 1))
        assertTrue(TranslationSidecar.hasAnyEdits(TranslationSidecar.file(dir, "b1")))
    }

    @Test
    fun nothingIsStoredUntilAMachineTranslationArrives() = withDir { dir ->
        // putMerged on a book with no sidecar creates one; an empty count elsewhere
        assertEquals(0, TranslationSidecar.translatedCount(dir, "none", 9))
    }

    @Test
    fun deleteBookRemovesOnlyThatSidecar() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("a"))
        TranslationSidecar.putMerged(dir, "b2", 0, listOf("a"))
        TranslationSidecar.deleteBook(dir, "b1")
        assertNull(TranslationSidecar.get(dir, "b1", 0))
        assertEquals(listOf("a"), TranslationSidecar.get(dir, "b2", 0))
    }

    @Test
    fun restoreAddsMissingChaptersAndNeverDeletes() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("mine a", "mine b"))
        TranslationSidecar.edit(dir, "b1", 0, 1, "MY b", now = 5L)

        val backup = JSONObject()
            .put("0", JSONArray(listOf("backup a", "backup b")))            // device has it, with an edit → keep mine
            .put("1", JSONArray(listOf("backup only")))                      // device lacks it → add
            .put("2", JSONArray(listOf("plain")))
            .put("2:meta", TranslationEdits.metaToJsonObject(TranslationEdits.Meta(listOf(true), listOf(9L))))
            .put("9", JSONObject())                                 // not a chapter
        assertEquals(2, TranslationSidecar.mergeInto(dir, "b1", backup.toString()))

        assertEquals(listOf("mine a", "MY b"), TranslationSidecar.get(dir, "b1", 0))
        assertEquals(listOf("backup only"), TranslationSidecar.get(dir, "b1", 1))
        assertEquals(listOf("plain"), TranslationSidecar.get(dir, "b1", 2))
        // a second restore finds nothing left to take
        assertEquals(0, TranslationSidecar.mergeInto(dir, "b1", backup.toString()))

        // on a device that translated chapter 2 with plain machine text,
        // the backup's hand edit wins
        TranslationSidecar.putMerged(dir, "b2", 2, listOf("machine"))
        assertEquals(3, TranslationSidecar.mergeInto(dir, "b2", backup.toString()))
        assertEquals(listOf("plain"), TranslationSidecar.get(dir, "b2", 2))
        assertTrue(TranslationSidecar.meta(dir, "b2", 2)!!.anyEdited)
    }

    @Test
    fun restoreOfGarbageIsIgnored() = withDir { dir ->
        assertEquals(0, TranslationSidecar.mergeInto(dir, "b1", "{not json"))
        assertFalse(TranslationSidecar.file(dir, "b1").exists())
    }

    @Test
    fun writesLeaveNoTempFileBehind() = withDir { dir ->
        TranslationSidecar.putMerged(dir, "b1", 0, listOf("a", "b"))
        TranslationSidecar.edit(dir, "b1", 0, 1, "B")
        assertEquals(listOf("b1.json"), dir.list()!!.toList())
    }
}
