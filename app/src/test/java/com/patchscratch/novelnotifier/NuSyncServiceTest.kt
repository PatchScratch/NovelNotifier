package com.patchscratch.novelnotifier

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The phone's end of the Novel Updates data sync, on the JSON the LAN API
 * hands it: the manifest and the snapshot it serves, the entries it answers,
 * the bundle it merges — and the two refusals, a key that is not a key and a
 * pull that asks for too much.
 */
class NuSyncServiceTest {

    /** A key/value store in memory: what the service sees of the app's prefs. */
    private class MemoryStore : KeyValueStore {
        private val strings = mutableMapOf<String, String>()
        private val sets = mutableMapOf<String, Set<String>>()
        private val longs = mutableMapOf<String, Long>()
        private val ints = mutableMapOf<String, Int>()
        private val bools = mutableMapOf<String, Boolean>()

        override fun getString(key: String, def: String?): String? = strings[key] ?: def
        override fun getStringSet(key: String, def: Set<String>?): Set<String>? = sets[key] ?: def
        override fun getInt(key: String, def: Int): Int = ints[key] ?: def
        override fun getLong(key: String, def: Long): Long = longs[key] ?: def
        override fun getBoolean(key: String, def: Boolean): Boolean = bools[key] ?: def
        override fun contains(key: String): Boolean =
            key in strings || key in sets || key in longs || key in ints || key in bools

        override fun edit(block: KeyValueStore.Edit.() -> Unit) {
            val e = object : KeyValueStore.Edit {
                override fun putString(key: String, value: String?) { if (value == null) strings.remove(key) else strings[key] = value }
                override fun putStringSet(key: String, value: Set<String>?) { if (value == null) sets.remove(key) else sets[key] = value }
                override fun putInt(key: String, value: Int) { ints[key] = value }
                override fun putLong(key: String, value: Long) { longs[key] = value }
                override fun putBoolean(key: String, value: Boolean) { bools[key] = value }
                override fun remove(key: String) { strings.remove(key); sets.remove(key); longs.remove(key); ints.remove(key); bools.remove(key) }
            }
            e.block()
        }
    }

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var files: File
    private lateinit var prefs: MemoryStore
    private lateinit var service: NuSyncService
    private val url = "https://www.novelupdates.com/series/a/"
    private val key = seriesCacheKey(url)

    @org.junit.Before
    fun setUp() {
        files = tmp.newFolder()
        prefs = MemoryStore()
        service = NuSyncService(files, prefs)
    }

    @Test
    fun theManifestAndTheSnapshotSpeakTheWireShape() {
        writeSeriesEntry(files, key, seriesEntryJson(SeriesPage(title = "A", description = "d"), 2, 1_000L))
        NuCacheSync.saveCover(files, key, byteArrayOf(1, 2), "jpg")
        saveListSnapshot(files, ListSnapshot(novelsByList = mapOf("7" to listOf(Novel(title = "A", latestChapter = "c1", seriesUrl = url)))))
        prefs.edit { putStringSet("read_titles", setOf("A")); putLong("last_walk", 5_000L) }

        val manifest = service.manifest()
        assertEquals(1, manifest.getJSONArray("series").length())
        val item = manifest.getJSONArray("series").getJSONObject(0)
        assertEquals(key, item.getString("key"))
        assertEquals(1_000L, item.getLong("at"))
        assertEquals(2, item.getInt("pages"))
        assertTrue(item.getLong("bytes") > 0)
        assertEquals(key, manifest.getJSONArray("covers").getString(0))
        assertEquals(5_000L, manifest.getJSONObject("stamps").getLong("lastWalk"))

        val snapshot = service.snapshot()
        assertEquals(1, snapshot.getJSONObject("list").getJSONObject("novels").getJSONArray("7").length())
        assertEquals("A", snapshot.getJSONObject("prefs").getJSONArray("read_titles").getString(0))
        assertEquals(5_000L, snapshot.getJSONObject("stamps").getLong("lastWalk"))
    }

    @Test
    fun aPullAnswersTheAskedEntriesAndSkipsWhatIsNotAKey() {
        writeSeriesEntry(files, key, seriesEntryJson(SeriesPage(title = "A", description = "d"), 1, 1_000L))

        val reply = service.pull(JSONObject().put("keys", JSONArray(listOf(key, "../../etc/passwd", "7", "")))
            .put("maxBytes", NuCacheSync.PAGE_BYTES))

        assertEquals(1, reply.getJSONArray("entries").length())
        assertEquals(key, reply.getJSONArray("entries").getJSONObject(0).getString("key"))
        assertEquals("A", reply.getJSONArray("entries").getJSONObject(0).getJSONObject("json")
            .getJSONObject("page").getString("title"))
        assertEquals(0, reply.getJSONArray("more").length())
    }

    @Test
    fun aBudgetOverTheCapIsClampedToIt() {
        writeSeriesEntry(files, key, seriesEntryJson(SeriesPage(title = "A", description = "x".repeat(60_000)), 1, 1_000L))

        val reply = service.pull(JSONObject().put("keys", JSONArray(listOf(key))).put("maxBytes", Int.MAX_VALUE))

        assertTrue(reply.toString().length <= NuCacheSync.MAX_BYTES)
    }

    @Test
    fun aPullForTooManyKeysIsRefusedBeforeAnythingIsRead() {
        val keys = JSONArray()
        repeat(NuCacheSync.MAX_KEYS + 1) { keys.put("$it") }
        try {
            service.pull(JSONObject().put("keys", keys))
            fail("a pull for too many keys must be refused")
        } catch (e: IllegalArgumentException) {
            assertEquals("too many keys", e.message)
        }
    }

    @Test
    fun aPushIsMergedAndAnswered() {
        val other = tmp.newFolder("other")
        writeSeriesEntry(other, key, seriesEntryJson(SeriesPage(title = "A", description = "d"), 1, 1_000L))
        prefs.edit { putStringSet("read_titles", setOf("A")) }

        // A sender speaks in its own clock, which here is this one's.
        val sent = System.currentTimeMillis()
        val bundle = JSONObject(NuCacheSync.entries(other, listOf(key), now = sent).toString())
            .put("prefs", JSONObject().put("read_titles", JSONArray(listOf("A", "B"))).put("nu_cookies", JSONArray(listOf("no"))))
            .put("stamps", JSONObject().put("lastWalk", sent - 500L))
        val reply = service.push(bundle)

        assertEquals(1, reply.getJSONObject("applied").getInt("series"))
        assertEquals(1, reply.getJSONObject("applied").getInt("prefs"))
        assertEquals(1, reply.getJSONObject("applied").getInt("stamps"))
        assertEquals("A", parseSeriesPage(readSeriesEntry(files, key)!!.getJSONObject("page").toString()).title)
        assertEquals(setOf("A", "B"), prefs.getStringSet("read_titles", emptySet()))
        assertTrue("the other device's walk time is kept as it was",
            prefs.getLong("last_walk", 0L) in (sent - 600L)..(sent - 400L))
        assertNull("the login is never taken from a bundle", prefs.getString("nu_cookies", null))
    }

    @Test
    fun theSnapshotNeverCarriesTheLoginOrTheFeeds() {
        prefs.edit {
            putString("nu_cookies", "session-secret")
            putString("rss_url", "https://rss.example/?unq=feed-secret")
            putString("rss_read_url", "https://rss.example/read-secret")
        }

        val wire = service.snapshot().toString() + service.manifest().toString()
        assertFalse(wire.contains("session-secret"))
        assertFalse(wire.contains("feed-secret"))
        assertFalse(wire.contains("read-secret"))
        assertFalse(wire.contains("nu_cookies"))
        assertFalse(wire.contains("rss_"))
    }
}
