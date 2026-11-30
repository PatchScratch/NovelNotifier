package com.patchscratch.novelnotifier

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The desktop's key/value store, through the shared helpers: what Prefs.kt
 * writes must read back the same, and a new instance — what a restart sees —
 * must see it too.
 */
class KeyValueStoreTest {

    private fun newFile() = Files.createTempDirectory("nn-prefs").toFile().resolve("prefs.json")

    @Test
    fun `every type round-trips, also through the shared helpers`() {
        val file = newFile()
        val store = JsonPrefs(file)
        saveCoverCache(store, mapOf("Title" to "https://x/c.jpg", "七歳の王子" to "https://x/j.jpg"))
        saveLastRead(store, mapOf("Title" to ("c5" to "")))
        store.edit {
            putInt("reader_font_size", 20)
            putLong("last_list_sync", 1_700_000_000_000L)
            putBoolean("cf_needed", true)
            putString("rss_url", "https://rss.example/?unq=abc")
        }
        val again = JsonPrefs(file)
        assertEquals(mapOf("Title" to "https://x/c.jpg", "七歳の王子" to "https://x/j.jpg"), loadCoverCache(again))
        assertEquals(mapOf("Title" to ("c5" to "")), loadLastRead(again))
        assertEquals(20, again.getInt("reader_font_size", 17))
        assertEquals(1_700_000_000_000L, again.getLong("last_list_sync", 0L))
        assertTrue(again.getBoolean("cf_needed", false))
        assertEquals("https://rss.example/?unq=abc", again.getString("rss_url", null))
        assertTrue(again.contains("cf_needed"))
        assertFalse(again.contains("nothing"))
    }

    @Test
    fun `a string set keeps its rows and gives callers a copy`() {
        val store = JsonPrefs(newFile())
        store.edit { putStringSet("last_read", setOf("A|||c1|||", "B|||c2|||u")) }
        val read = store.getStringSet("last_read", emptySet())!!
        assertEquals(setOf("A|||c1|||", "B|||c2|||u"), read)
        // The store hands out a copy: what a caller does with it must not reach the store.
        (read as MutableSet<String>).clear()
        assertEquals(2, store.getStringSet("last_read", emptySet())!!.size)
    }

    @Test
    fun `defaults come back for what was never written`() {
        val store = JsonPrefs(newFile())
        assertEquals("grid", store.getString("layout_mode", "grid"))
        assertNull(store.getString("never", null))
        assertEquals(emptySet<String>(), store.getStringSet("last_read", emptySet()))
        assertEquals(0L, store.getLong("last_list_sync", 0L))
        assertFalse(store.getBoolean("cf_needed", false))
    }

    @Test
    fun `remove drops a key of any type`() {
        val file = newFile()
        val store = JsonPrefs(file)
        store.edit {
            putString("a", "x"); putInt("b", 1); putLong("c", 2L); putBoolean("d", true)
            putStringSet("e", setOf("y"))
        }
        store.edit { remove("a"); remove("b"); remove("c"); remove("d"); remove("e") }
        val again = JsonPrefs(file)
        assertFalse(again.contains("a") || again.contains("b") || again.contains("c") ||
            again.contains("d") || again.contains("e"))
    }

    @Test
    fun `a missing or corrupt file starts empty`() {
        assertEquals("never synced", lastListSyncLabel(JsonPrefs(newFile())))
        val torn = newFile().apply { writeText("{\"string\": {\"rss_url\": \"https://x") }
        val store = JsonPrefs(torn)
        assertNull(store.getString("rss_url", null))
        // and the next edit writes a whole file over the torn one
        store.edit { putString("rss_url", "https://y") }
        assertEquals("https://y", JsonPrefs(torn).getString("rss_url", null))
    }

    @Test
    fun `an edit that changes nothing leaves the file alone`() {
        val file = newFile()
        val store = JsonPrefs(file)
        store.edit { putString("a", "x") }
        val before = file.readBytes()
        val time = file.lastModified()
        store.edit { remove("nothing-here") }
        assertTrue(file.readBytes().contentEquals(before))
        assertEquals(time, file.lastModified())
    }

    @Test
    fun `a write leaves only the file behind, never its temp`() {
        val file = newFile()
        val store = JsonPrefs(file)
        store.edit { putString("a", "x") }
        assertEquals(listOf("prefs.json"), file.parentFile!!.list()!!.toList())
    }
}
