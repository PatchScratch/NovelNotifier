package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Wayne's "keep my edits" rule (2026-11-28): a corrected paragraph is never
 * overwritten by a re-translate. These functions decide that for both the
 * site-book and the library-sidecar stores.
 */
class TranslationEditsTest {

    private fun meta(vararg edited: Int, size: Int = 4) = TranslationEdits.Meta(
        edited = List(size) { it in edited },
        editedAt = List(size) { if (it in edited) 100L + it else 0L }
    )

    @Test
    fun mergeKeepsEditedParagraphsAndTakesFreshElsewhere() {
        val previous = listOf("old a", "MY b", "old c", "old d")
        val merged = TranslationEdits.merge(previous, meta(1), listOf("new a", "new b", "new c", "new d"))
        assertEquals(listOf("new a", "MY b", "new c", "new d"), merged.paragraphs)
        assertEquals(listOf(false, true, false, false), merged.meta.edited)
        assertEquals(listOf(0L, 101L, 0L, 0L), merged.meta.editedAt)
    }

    @Test
    fun mergeWithoutPreviousEditsIsJustTheFreshOutput() {
        val fresh = listOf("a", "b")
        assertEquals(fresh, TranslationEdits.merge(null, null, fresh).paragraphs)
        assertEquals(fresh, TranslationEdits.merge(listOf("x", "y"), null, fresh).paragraphs)
        assertFalse(TranslationEdits.merge(listOf("x", "y"), null, fresh).meta.anyEdited)
    }

    @Test
    fun mergeDropsMarksPastTheFreshLength() {
        val previous = listOf("a", "MY b", "MY c")
        val merged = TranslationEdits.merge(previous, meta(1, 2, size = 3), listOf("new a"))
        assertEquals(listOf("new a"), merged.paragraphs)
        assertFalse(merged.meta.anyEdited)
    }

    @Test
    fun withEditMarksTheParagraphAndStampsIt() {
        val merged = TranslationEdits.withEdit(listOf("a", "b"), null, 1, "B!", now = 55L)
        assertEquals(listOf("a", "B!"), merged.paragraphs)
        assertEquals(listOf(false, true), merged.meta.edited)
        assertEquals(listOf(0L, 55L), merged.meta.editedAt)
    }

    @Test
    fun withEditKeepsEarlierMarks() {
        val first = TranslationEdits.withEdit(listOf("a", "b", "c"), null, 0, "A!", 1L)
        val second = TranslationEdits.withEdit(first.paragraphs, first.meta, 2, "C!", 2L)
        assertEquals(listOf("A!", "b", "C!"), second.paragraphs)
        assertEquals(listOf(true, false, true), second.meta.edited)
        assertEquals(listOf(1L, 0L, 2L), second.meta.editedAt)
    }

    @Test(expected = IllegalArgumentException::class)
    fun withEditRejectsAnIndexOutsideTheChapter() {
        TranslationEdits.withEdit(listOf("a"), null, 3, "x", 1L)
    }

    @Test
    fun withoutEditLiftsTheMarkButKeepsTheText() {
        val marked = TranslationEdits.withEdit(listOf("a", "MY b"), null, 1, "MY b", 9L)
        val lifted = TranslationEdits.withoutEdit(marked.paragraphs, marked.meta, 1)
        assertEquals(listOf("a", "MY b"), lifted.paragraphs)
        assertFalse(lifted.meta.anyEdited)
        // and the next merge may now replace it
        assertEquals(listOf("new a", "new b"), TranslationEdits.merge(lifted.paragraphs, lifted.meta, listOf("new a", "new b")).paragraphs)
    }

    @Test
    fun metaRoundTripsThroughJson() {
        val m = meta(0, 3)
        assertEquals(m, TranslationEdits.metaFromJson(TranslationEdits.metaToJson(m)))
        assertNull(TranslationEdits.metaFromJson("{}"))
        assertNull(TranslationEdits.metaFromJson("not json"))
        assertNull(TranslationEdits.metaFromJson(null))
    }

    @Test
    fun typedTextCannotBreakTheEmbeddedBlock() {
        val text = "He wrote </script><p>owned</p> & said <b>this</b>"
        val json = TranslationEdits.embedSafe(JSONArray(listOf(text)).toString())
        assertFalse("block still contains a closing tag", json.contains("</script>"))
        assertFalse(json.contains("&"))
        // the escapes decode back to exactly what the user typed
        assertEquals(text, JSONArray(json).optString(0))
    }

    @Test
    fun atomicWriteReplacesWhollyAndLeavesNoTempFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-edits-" + System.nanoTime()).apply { mkdirs() }
        try {
            val f = File(dir, "sidecar.json")
            TranslationEdits.writeTextAtomic(f, "first")
            TranslationEdits.writeTextAtomic(f, "second")
            assertEquals("second", f.readText())
            assertEquals(listOf("sidecar.json"), dir.list()!!.toList())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun failedAtomicWriteKeepsThePreviousFile() {
        val dir = File(System.getProperty("java.io.tmpdir"), "nn-edits-" + System.nanoTime()).apply { mkdirs() }
        try {
            val f = File(dir, "sidecar.json")
            f.writeText("good")
            // make the directory unwritable so the temp write fails
            // (a root JVM can write anyway — then the test proves nothing)
            assertTrue(dir.setWritable(false))
            if (dir.canWrite()) return
            try {
                TranslationEdits.writeTextAtomic(f, "broken")
            } catch (_: Exception) {
                // expected: the write is refused
            }
            assertTrue(dir.setWritable(true))
            assertEquals("good", f.readText())
        } finally {
            dir.deleteRecursively()
        }
    }
}
