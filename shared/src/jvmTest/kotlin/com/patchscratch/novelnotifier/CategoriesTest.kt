package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shelf rules on the desktop target; the phone runs the same cases against its store. */
class CategoriesTest {

    private fun state(): CategoryState {
        var s = Categories.parse("")
        s = Categories.add(s, "Reading")
        s = Categories.add(s, "Ecchi")
        s = Categories.move(s, "w1", s.cats[0].id)
        s = Categories.move(s, "w2", s.cats[1].id)
        return s
    }

    @Test
    fun json_roundTrip_preservesCatsAssignmentsAndHidden() {
        var s = state()
        s = Categories.setHidden(s, s.cats[1].id, true)
        val parsed = Categories.parse(Categories.toJson(s))
        assertEquals(2, parsed.cats.size)
        assertEquals("Reading", parsed.cats[0].name)
        assertFalse(parsed.cats[0].hidden)
        assertTrue(parsed.cats[1].hidden)
        assertEquals(s.cats[0].id, parsed.assign["w1"])
        assertEquals(s.cats[1].id, parsed.assign["w2"])
    }

    @Test
    fun parse_blankOrBroken_fallsBackToEmpty() {
        assertEquals(CategoryState(), Categories.parse(""))
        assertEquals(CategoryState(), Categories.parse("not json {{{"))
    }

    @Test
    fun add_blankNameIsNoop_idsAreUnique() {
        val base = state()
        val same = Categories.add(base, "   ")
        assertEquals(base, same)
        val grown = Categories.add(Categories.add(base, "Third"), "Third")
        assertEquals(4, grown.cats.size) // duplicate NAMES are allowed; ids differ
        assertEquals(4, grown.cats.map { it.id }.distinct().size)
    }

    @Test
    fun delete_clearsAssignmentsOfThatCategoryOnly() {
        val s = state()
        val gone = s.cats[1].id
        val next = Categories.delete(s, gone)
        assertEquals(listOf("Reading"), next.cats.map { it.name })
        assertEquals(s.cats[0].id, next.assign["w1"])
        assertNull(next.assign["w2"])
    }

    @Test
    fun move_singleMembershipAndClearing() {
        val s = state()
        // Moving w1 to w2's category replaces its old assignment; several
        // works may share a category — membership is single per WORK.
        val moved = Categories.move(s, "w1", s.cats[1].id)
        assertEquals(s.cats[1].id, moved.assign["w1"])
        assertEquals(2, moved.assign.values.count { it == s.cats[1].id })
        // null clears.
        val cleared = Categories.move(moved, "w1", null)
        assertFalse(cleared.assign.containsKey("w1"))
    }

    @Test
    fun move_unknownCategoryIsIgnored() {
        val s = state()
        assertEquals(s, Categories.move(s, "w9", "nope"))
    }

    @Test
    fun rename_keepsAssignmentsAndHidden() {
        var s = state()
        val ecchi = s.cats[1]
        s = Categories.setHidden(s, ecchi.id, true)
        val next = Categories.rename(s, ecchi.id, "Spicy")
        assertEquals("Spicy", next.cats[1].name)
        assertTrue(next.cats[1].hidden)
        assertEquals(ecchi.id, next.assign["w2"])
    }

    // --- per-site file shape (v2) + v1 migration (AlphaPolis, 2026-10-18) ---

    @Test
    fun sitesFile_roundTripsAndKeepsSitesApart() {
        var kaku = Categories.add(CategoryState(), "Reading")
        kaku = Categories.move(kaku, "w1", kaku.cats[0].id)
        var alp = Categories.add(CategoryState(), "Ecchi")
        alp = Categories.move(alp, "a1", alp.cats[0].id)
        val raw = Categories.sitesToJson(mapOf("kakuyomu" to kaku, "alphapolis" to alp))
        val sites = Categories.parseSites(raw)
        assertEquals(2, sites.size)
        assertEquals(listOf("Reading"), sites["kakuyomu"]?.cats?.map { it.name })
        assertEquals(mapOf("w1" to kaku.cats[0].id), sites["kakuyomu"]?.assign)
        assertEquals(mapOf("a1" to alp.cats[0].id), sites["alphapolis"]?.assign)
        // the two sites' ids never leak across
        assertTrue(sites["alphapolis"]?.assign?.containsKey("w1") == false)
    }

    @Test
    fun v1FlatFile_migratesToKakuyomu() {
        var old = Categories.add(CategoryState(), "OldCat")
        old = Categories.move(old, "w9", old.cats[0].id)
        val v1 = Categories.toJson(old)   // flat, no "sites" wrapper
        val sites = Categories.parseSites(v1)
        assertEquals(setOf("kakuyomu"), sites.keys)
        assertEquals(listOf("OldCat"), sites["kakuyomu"]?.cats?.map { it.name })
    }

    @Test
    fun blankAndCorruptSitesFilesAreEmpty() {
        assertEquals(0, Categories.parseSites("").size)
        assertEquals(0, Categories.parseSites("not json {{{").size)
    }
}
