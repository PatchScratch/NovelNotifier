package com.patchscratch.novelnotifier

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Wayne's sync rules: never delete, keep the winner, preserve the loser,
 * and a hand correction is never overwritten automatically.
 */
class TranslationSyncTest {

    private fun machine(vararg p: String, at: Long = 10L) =
        TranslationSync.Chapter(p.toList(), TranslationEdits.Meta(emptyList(), emptyList(), updatedAt = at))

    private fun edited(vararg p: String, index: Int, at: Long, loser: String = "", updatedAt: Long = at) =
        TranslationSync.Chapter(
            p.toList(),
            TranslationEdits.Meta(
                edited = List(p.size) { it == index },
                editedAt = List(p.size) { if (it == index) at else 0L },
                superseded = List(p.size) { if (it == index) loser else "" },
                updatedAt = updatedAt
            )
        )

    /** "Use machine translation again" at [at]: the text stays, the mark is gone. */
    private fun lifted(vararg p: String, index: Int, at: Long) =
        TranslationSync.Chapter(
            p.toList(),
            TranslationEdits.Meta(emptyList(), emptyList(), liftedAt = List(p.size) { if (it == index) at else 0L }, updatedAt = at)
        )

    private fun losers(c: TranslationSync.Chapter) = c.meta.superseded

    @Test
    fun aChapterThisDeviceDoesNotHaveIsTakenAsIs() {
        val incoming = edited("a", "MY b", index = 1, at = 5L)
        assertSame(incoming, TranslationSync.mergeChapter(null, incoming))
    }

    @Test
    fun identicalRecordsReturnTheLocalInstance() {
        val local = edited("a", "MY b", index = 1, at = 5L, loser = "old")
        assertSame(local, TranslationSync.mergeChapter(local, local.copy()))
        // a record whose lists were padded by an earlier merge is still the same record
        val padded = local.copy(meta = local.meta.padded(2))
        assertSame(padded, TranslationSync.mergeChapter(padded, local))
    }

    @Test
    fun anEditBeatsMachineOutputWhateverTheTime() {
        val local = edited("a", "MY b", index = 1, at = 5L)
        val remote = machine("a", "fresh b", at = 900L)
        assertSame(local, TranslationSync.mergeChapter(local, remote))
        // and the other way round: the remote edit lands here
        assertEquals("MY b", TranslationSync.mergeChapter(remote, local).paragraphs[1])
    }

    @Test
    fun theNewerOfTwoEditsWinsAndTheOlderIsKept() {
        val local = edited("a", "MY b", index = 1, at = 5L)
        val remote = edited("a", "THEIR b", index = 1, at = 9L)
        val merged = TranslationSync.mergeChapter(local, remote)
        assertEquals("THEIR b", merged.paragraphs[1])
        assertEquals(listOf("", "MY b"), losers(merged))
        assertEquals(9L, merged.meta.updatedAt)
        // the reverse merge on the other device agrees
        val theirs = TranslationSync.mergeChapter(remote, local)
        assertEquals("THEIR b", theirs.paragraphs[1])
        assertEquals(listOf("", "MY b"), losers(theirs))
    }

    @Test
    fun theSameEditArrivingAgainKeepsTheLoserAlreadyOnRecord() {
        // the other device holds the winner's own copy, without the edit it beat here
        val local = edited("a", "THEIR b", index = 1, at = 9L, loser = "MY b")
        val remote = edited("a", "THEIR b", index = 1, at = 9L)
        assertSame(local, TranslationSync.mergeChapter(local, remote))
    }

    @Test
    fun theSameCorrectionTypedTwiceIsOneEditNotAConflict() {
        val local = edited("a", "SAME b", index = 1, at = 5L)
        val remote = edited("a", "SAME b", index = 1, at = 8L)
        val merged = TranslationSync.mergeChapter(local, remote)
        assertEquals("", merged.meta.loser(1))
    }

    @Test
    fun everyLoserIsKeptAcrossSequentialConflicts() {
        var here = edited("a", "FIRST b", index = 1, at = 10L)
        here = TranslationSync.mergeChapter(here, edited("a", "SECOND b", index = 1, at = 20L))
        assertEquals("SECOND b", here.paragraphs[1])
        assertEquals(listOf("", "FIRST b"), losers(here))
        here = TranslationSync.mergeChapter(here, edited("a", "THIRD b", index = 1, at = 30L))
        assertEquals("THIRD b", here.paragraphs[1])
        assertEquals(listOf("", "FIRST b\nSECOND b"), losers(here))
        // the oldest arriving late again: kept once, not twice
        here = TranslationSync.mergeChapter(here, edited("a", "FIRST b", index = 1, at = 10L))
        assertEquals("THIRD b", here.paragraphs[1])
        assertEquals(listOf("", "FIRST b\nSECOND b"), losers(here))
    }

    @Test
    fun aWinnerArrivingFromElsewhereBringsItsOwnLoserAlong() {
        // they already beat "OLD b" and kept it; my correction is older than their edit
        val here = edited("a", "MINE b", index = 1, at = 15L)
        val theirs = edited("a", "THEIRS b", index = 1, at = 25L, loser = "OLD b")
        val merged = TranslationSync.mergeChapter(here, theirs)
        assertEquals("THEIRS b", merged.paragraphs[1])
        assertEquals(listOf("", "OLD b\nMINE b"), losers(merged))
        // and when their copy comes back without my loser, mine stays on record
        val again = TranslationSync.mergeChapter(merged, theirs)
        assertEquals(listOf("", "OLD b\nMINE b"), losers(again))
    }

    @Test
    fun anOlderEditDoesNotDisplaceANewerOneButIsKept() {
        val local = edited("a", "MINE b", index = 1, at = 9L)
        val merged = TranslationSync.mergeChapter(local, edited("a", "old b", index = 1, at = 4L))
        assertEquals("MINE b", merged.paragraphs[1])
        assertEquals(listOf("", "old b"), losers(merged))
        // the chapter is not a new version: nothing came from the other side
        assertEquals(9L, merged.meta.updatedAt)
    }

    @Test
    fun equalClocksConvergeOnTheSameWinner() {
        val a = edited("a", "AAA b", index = 1, at = 7L)
        val b = edited("a", "ZZZ b", index = 1, at = 7L)
        assertEquals("ZZZ b", TranslationSync.mergeChapter(a, b).paragraphs[1])
        assertEquals("ZZZ b", TranslationSync.mergeChapter(b, a).paragraphs[1])
        assertEquals(listOf("", "AAA b"), losers(TranslationSync.mergeChapter(b, a)))
    }

    @Test
    fun aLaterLiftBeatsAnOlderEdit() {
        // I lifted the mark at 9; the other device still holds the edit made at 5.
        // The text is the same (a lift keeps it), so nothing changes here …
        val liftedHere = lifted("a", "MY b", index = 1, at = 9L)
        val stillEdited = edited("a", "MY b", index = 1, at = 5L)
        assertSame(liftedHere, TranslationSync.mergeChapter(liftedHere, stillEdited))
        // … and there the lift wins: the mark goes, the text stays.
        val theirs = TranslationSync.mergeChapter(stillEdited, liftedHere)
        assertEquals("MY b", theirs.paragraphs[1])
        assertEquals(false, theirs.meta.edited[1])
        assertEquals(9L, theirs.meta.liftTime(1))
    }

    @Test
    fun aLiftSurvivesAReTranslateAndStillBeatsTheStaleEdit() {
        val liftedHere = lifted("a", "MY b", index = 1, at = 9L)
        val fresh = TranslationEdits.merge(liftedHere.paragraphs, liftedHere.meta, listOf("a", "fresh b"), now = 20L)
        val retranslated = TranslationSync.Chapter(fresh.paragraphs, fresh.meta)
        assertEquals("fresh b", retranslated.paragraphs[1])
        // the other device's old edit loses; its text is kept on record
        val merged = TranslationSync.mergeChapter(retranslated, edited("a", "MY b", index = 1, at = 5L))
        assertEquals("fresh b", merged.paragraphs[1])
        assertEquals(false, merged.meta.edited[1])
        assertEquals(listOf("", "MY b"), losers(merged))
    }

    @Test
    fun aNewerEditBeatsAnOlderLift() {
        val local = lifted("a", "MY b", index = 1, at = 3L)
        val remote = edited("a", "FIXED b", index = 1, at = 8L)
        val merged = TranslationSync.mergeChapter(local, remote)
        assertEquals("FIXED b", merged.paragraphs[1])
        assertEquals(true, merged.meta.edited[1])
    }

    @Test
    fun machineAgainstMachineTakesTheNewerTranslation() {
        val older = machine("a", "old b", at = 10L)
        val newer = machine("a", "new b", at = 30L)
        assertEquals("new b", TranslationSync.mergeChapter(older, newer).paragraphs[1])
        // seen from the device that has the newer one, nothing changes
        assertSame(newer, TranslationSync.mergeChapter(newer, older))
    }

    @Test
    fun aParagraphOnlyOneSideHasIsKept() {
        val local = machine("a", "b")
        val remote = machine("a", "b", "c", at = 1L)
        assertEquals(listOf("a", "b", "c"), TranslationSync.mergeChapter(local, remote).paragraphs)
        assertEquals(listOf("a", "b", "c"), TranslationSync.mergeChapter(remote, local).paragraphs)
    }

    @Test
    fun theRecordedTimeMovesOnOnlyWhenTheOtherSideBringsSomething() {
        val local = machine("a", "old b", at = 10L)
        assertEquals(30L, TranslationSync.mergeChapter(local, machine("a", "new b", at = 30L)).meta.updatedAt)
        // the very same text, written later over there, is not a new version here
        assertSame(local, TranslationSync.mergeChapter(local, machine("a", "old b", at = 30L)))
    }

    @Test
    fun aChapterTravelsThroughJsonWithEverythingOnRecord() {
        val c = edited("a", "MY b", index = 1, at = 5L, loser = "old b", updatedAt = 50L)
        val back = TranslationSync.chapterFromJson(JSONObject(TranslationSync.chapterToJson(c).toString()))
        assertEquals(c.copy(meta = c.meta.padded(2)), back.copy(meta = back.meta.padded(2)))
        assertEquals(50L, back.meta.updatedAt)
        assertEquals("old b", back.meta.loser(1))
    }

    @Test
    fun aJsonChapterWithoutAMetaBlockIsPlainMachineOutput() {
        val back = TranslationSync.chapterFromJson(JSONObject().put("p", org.json.JSONArray(listOf("a", "b"))))
        assertEquals(listOf("a", "b"), back.paragraphs)
        assertEquals(false, back.meta.recorded)
    }

    // --- lock files -----------------------------------------------------------

    private fun lock(content: String, at: Long = 0L) = TranslationSync.LockFile(content, at)

    @Test
    fun theNewerLockFileWinsAndTheOlderIsHandedBack() {
        val (winner, loser) = TranslationSync.mergeLock(lock("mine", 10L), lock("theirs", 20L))
        assertEquals("theirs", winner.content)
        assertEquals("mine", loser?.content)
        val (kept, theirOlder) = TranslationSync.mergeLock(lock("mine", 30L), lock("theirs", 20L))
        assertEquals("mine", kept.content)
        assertEquals("theirs", theirOlder?.content)
    }

    @Test
    fun identicalLockFilesHaveNoLoser() {
        val (winner, loser) = TranslationSync.mergeLock(lock("same", 10L), lock("same", 99L))
        assertEquals(10L, winner.updatedAt)
        assertNull(loser)
    }

    @Test
    fun equalClocksKeepTheLocalFile() {
        val (winner, loser) = TranslationSync.mergeLock(lock("mine", 10L), lock("theirs", 10L))
        assertEquals("mine", winner.content)
        assertEquals("theirs", loser?.content)
    }

    @Test
    fun anEmptyFileIsNoLoser() {
        // the file was blank here; their content simply takes it
        val (winner, loser) = TranslationSync.mergeLock(lock("", 10L), lock("theirs", 20L))
        assertEquals("theirs", winner.content)
        assertNull(loser)
        // and a blank arriving over content loses without becoming a "copy"
        val (kept, theirBlank) = TranslationSync.mergeLock(lock("mine", 30L), lock("", 20L))
        assertEquals("mine", kept.content)
        assertNull(theirBlank)
    }

    // --- lock files that merge line by line (Wayne, 2026-11-29) ---------------

    private val glossary = TranslationSync.LockRule.LINES
    private val voices = TranslationSync.LockRule.LINES_IF_LIST
    private val prompt = TranslationSync.LockRule.WHOLE

    @Test
    fun theGlossaryKeepsEveryLineOfBothSidesOursFirst() {
        val (winner, loser) = TranslationSync.mergeLock(lock("a\nb", 10L), lock("a\nc", 30L), glossary)
        assertEquals("a\nb\nc", winner.content)
        assertNull(loser)
        assertEquals(30L, winner.updatedAt)
        // The older side's lines count for just as much.
        val (older, none) = TranslationSync.mergeLock(lock("a\nb", 30L), lock("a\nc", 10L), glossary)
        assertEquals("a\nb\nc", older.content)
        assertNull(none)
    }

    @Test
    fun aLineMergeThatBringsNothingNewLeavesTheFileAlone() {
        // A re-ordering on the other side does not cross either.
        val mine = lock("a\nb", 10L)
        val (winner, loser) = TranslationSync.mergeLock(mine, lock("b\na", 99L), glossary)
        assertSame(mine, winner)
        assertNull(loser)
    }

    @Test
    fun linesAreToldApartTrimmedAndNeverDuplicated() {
        val (winner, _) = TranslationSync.mergeLock(
            lock("リナ => Lina\n  ガウリイ => Gourry", 1L),
            lock("リナ => Lina\nガウリイ => Gourry\nアメリア => Amelia\nアメリア => Amelia"), glossary
        )
        assertEquals("リナ => Lina\n  ガウリイ => Gourry\nアメリア => Amelia", winner.content)
    }

    @Test
    fun aLineDeletedHereStaysDeletedOnceItIsRemembered() {
        val mine = lock("a\nc", 30L)
        // With nothing remembered, the other side's copy of the line would come back…
        val (back, _) = TranslationSync.mergeLock(mine, lock("a\nb\nc", 10L), glossary)
        assertEquals("a\nc\nb", back.content)
        // …remembered, it stays out, and the merge brings nothing: the file is left alone
        val (kept, loser) = TranslationSync.mergeLock(mine, lock("a\nb\nc", 10L), glossary, removed = setOf("b"))
        assertSame(mine, kept)
        assertNull(loser)
        // a changed version of the line is a different line, and comes
        val (edited, _) = TranslationSync.mergeLock(mine, lock("a\nb!\nc", 10L), glossary, removed = setOf("b"))
        assertEquals("a\nc\nb!", edited.content)
    }

    @Test
    fun voicesMergeByLinesOnlyWhenBothSidesAreLists() {
        val (lists, loser) = TranslationSync.mergeLock(
            lock("リナ: 明るい\nガウリイ: 低い", 10L), lock("リナ: 明るい\nアメリア: 高い", 20L), voices
        )
        assertEquals("リナ: 明るい\nガウリイ: 低い\nアメリア: 高い", lists.content)
        assertNull(loser)

        // Prose on either side — a blank line between paragraphs — is a whole file: newer wins.
        val prose = "リナは明るい。\n\nガウリイは低い。"
        val (theirs, mine) = TranslationSync.mergeLock(lock(prose, 10L), lock("アメリアは高い。", 20L), voices)
        assertEquals("アメリアは高い。", theirs.content)
        assertEquals(prose, mine?.content)
        val (kept, theirProse) = TranslationSync.mergeLock(lock("リナ: 明るい", 30L), lock(prose, 20L), voices)
        assertEquals("リナ: 明るい", kept.content)
        assertEquals(prose, theirProse?.content)
    }

    @Test
    fun thePromptStaysAWholeFile() {
        val (winner, loser) = TranslationSync.mergeLock(lock("a\nb", 10L), lock("a\nc", 20L), prompt)
        assertEquals("a\nc", winner.content)
        assertEquals("a\nb", loser?.content)
    }

    @Test
    fun eachLockFileHasItsRule() {
        assertEquals(TranslationSync.LockRule.WHOLE, TranslationSync.lockRule("prompt.txt"))
        assertEquals(TranslationSync.LockRule.LINES, TranslationSync.lockRule("glossary.txt"))
        assertEquals(TranslationSync.LockRule.LINES_IF_LIST, TranslationSync.lockRule("voices.txt"))
        assertEquals(TranslationSync.LockRule.WHOLE, TranslationSync.lockRule("notes.txt"))
    }

    @Test
    fun onlyAResultExactlyAsSentMayCarryTheSendersName() {
        assertTrue(TranslationSync.echoes(lock("a", 1L), lock("a", 9L)))
        assertFalse(TranslationSync.echoes(lock("a\nb"), lock("a\nb\nc")))
        val theirs = machine("a", "b")
        assertTrue(TranslationSync.echoes(theirs, machine("a", "b", at = 99L)))
        assertFalse(TranslationSync.echoes(theirs, edited("a", "MY b", index = 1, at = 5L)))
        // our record beneath the same text rides along unremarked
        assertTrue(TranslationSync.echoes(theirs, lifted("a", "b", index = 1, at = 5L)))
    }
}
