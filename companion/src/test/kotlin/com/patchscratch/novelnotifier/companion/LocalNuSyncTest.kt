package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.KeyValueStore
import com.patchscratch.novelnotifier.NuCacheSync
import com.patchscratch.novelnotifier.JsonPrefs
import com.patchscratch.novelnotifier.ListSnapshot
import com.patchscratch.novelnotifier.Novel
import com.patchscratch.novelnotifier.Release
import com.patchscratch.novelnotifier.ReadingList
import com.patchscratch.novelnotifier.SeriesPage
import com.patchscratch.novelnotifier.loadLastRead
import com.patchscratch.novelnotifier.loadListSnapshot
import com.patchscratch.novelnotifier.parseSeriesPage
import com.patchscratch.novelnotifier.readSeriesEntry
import com.patchscratch.novelnotifier.saveListSnapshot
import com.patchscratch.novelnotifier.saveLastRead
import com.patchscratch.novelnotifier.seriesCacheKey
import com.patchscratch.novelnotifier.seriesEntryJson
import com.patchscratch.novelnotifier.seriesFetchedAt
import com.patchscratch.novelnotifier.seriesIndexEntry
import com.patchscratch.novelnotifier.writeSeriesEntry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The desktop's end of the NU data sync, against a phone made of the same
 * stores and answering through the same rules: a fresh install takes the
 * phone's lists, pages and covers and then asks for nothing more; what the
 * desktop reads fresher goes back; a sync stopped or cut off is reported,
 * never thrown, and the next one continues.
 */
class LocalNuSyncTest {

    @get:Rule val tmp = TemporaryFolder()

    /** A phone over real files, answering as the phone's service does. */
    private class FakePhone(val files: File, val prefs: KeyValueStore) : NuPhone {
        val pulls = mutableListOf<List<String>>()
        val pushes = mutableListOf<JSONObject>()
        var coverCalls = 0
        var down = false

        override fun nuManifest(): JSONObject {
            if (down) throw IllegalStateException("Cannot reach the phone (connection refused)")
            return NuCacheSync.manifest(files, prefs)
        }
        override fun nuSnapshot() = NuCacheSync.snapshot(files, prefs)
        override fun nuPull(keys: List<String>, maxBytes: Int) = NuCacheSync.entries(files, keys, maxBytes).also { pulls.add(keys) }
        override fun nuPush(bundle: JSONObject) = NuCacheSync.apply(files, prefs, bundle).also { pushes.add(bundle) }
        override fun nuCover(key: String): ByteArray? {
            coverCalls++
            return NuCacheSync.coverFile(files, key)?.readBytes()
        }
    }

    private lateinit var phoneHome: File
    private lateinit var desktopHome: File
    private lateinit var phone: FakePhone
    private lateinit var desktop: LocalNuSync
    private lateinit var phonePrefs: JsonPrefs
    private lateinit var desktopPrefs: JsonPrefs
    private val urlA = "https://www.novelupdates.com/series/a/"
    private val urlB = "https://www.novelupdates.com/series/b/"
    private val keyA = seriesCacheKey(urlA)
    private val keyB = seriesCacheKey(urlB)
    private val t0 = 1_800_000_000_000L

    @org.junit.Before
    fun setUp() {
        phoneHome = tmp.newFolder("phone")
        desktopHome = tmp.newFolder("desktop")
        // One store per file, as in the app: a second would not see the first's writes.
        phonePrefs = JsonPrefs(File(phoneHome, "prefs.json"))
        desktopPrefs = JsonPrefs(File(desktopHome, "prefs.json"))
        phone = FakePhone(phoneHome, phonePrefs)
        desktop = LocalNuSync(desktopHome, desktopPrefs)
        // The phone holds a list, two series pages, a cover and a read mark.
        saveListSnapshot(phoneHome, ListSnapshot(lists = listOf(ReadingList("7", "Ongoing")),
            novelsByList = mapOf("7" to listOf(Novel(title = "A", latestChapter = "c2", seriesUrl = urlA), Novel(title = "B", latestChapter = "c9", seriesUrl = urlB))),
            listSyncedAt = mapOf("7" to t0)))
        writeSeriesEntry(phoneHome, keyA, seriesEntryJson(SeriesPage(title = "A", description = "d", releases = listOf(Release(chapter = "c1", group = "g", date = "", url = "https://x/1"), Release(chapter = "c2", group = "g", date = "", url = "https://x/2"))), 1, t0 - 1000))
        writeSeriesEntry(phoneHome, keyB, seriesEntryJson(SeriesPage(title = "B", description = "d"), 3, t0 - 2000))
        NuCacheSync.saveCover(phoneHome, keyA, byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 1, 2), "jpg")
        saveLastRead(phonePrefs, mapOf("A" to ("c2" to "https://x/2")))
    }

    @Test
    fun aFreshInstallTakesThePhonesListsPagesAndCovers() {
        val lines = mutableListOf<String>()
        val report = desktop.sync(phone, progress = { lines.add(it) })

        assertNull(report.failed)
        assertFalse(report.stopped)
        assertEquals(2, report.seriesTaken)
        assertEquals(1, report.coversTaken)
        assertTrue(report.listsTaken)
        assertTrue(report.prefsTaken)
        // …with the phone's own read times (shifted by the clocks' difference), so nothing here counts as stale.
        assertTrue(Math.abs(seriesFetchedAt(desktopHome, urlA) - (t0 - 1000)) <= NuCacheSync.SAME_TIME_MS)
        assertEquals(3, seriesIndexEntry(desktopHome, keyB)!!.second)
        assertEquals(listOf(urlA, urlB), loadListSnapshot(desktopHome).novelsByList["7"]!!.map { it.seriesUrl })
        assertTrue(Math.abs(loadListSnapshot(desktopHome).listSyncedAt["7"]!! - t0) <= NuCacheSync.SAME_TIME_MS)
        assertEquals(listOf(keyA), NuCacheSync.coverKeys(desktopHome))
        assertEquals(mapOf("A" to ("c2" to "https://x/2")), loadLastRead(desktopPrefs))
        assertEquals(1, phone.coverCalls)
        // The phases were announced, and the report kept.
        assertTrue(lines.any { it.startsWith("Taking the phone's series pages… 2 of 2") })
        assertTrue(lines.any { it.startsWith("Taking the phone's covers… 1 of 1") })
        val last = desktop.last()
        assertNotNull(last)
        assertEquals(report.seriesTaken, last!!.report.seriesTaken)
        assertTrue(last.report.summary().contains("2 series pages taken"))
    }

    @Test
    fun aSecondSyncMovesNothing() {
        desktop.sync(phone)
        phone.pulls.clear()

        val again = desktop.sync(phone)

        assertEquals(0, again.seriesTaken)
        assertEquals(0, again.coversTaken)
        assertFalse(again.listsTaken)
        assertFalse(again.prefsTaken)
        assertEquals("nothing left to ask for", 0, phone.pulls.size)
    }

    @Test
    fun whatTheDesktopReadFresherGoesBack() {
        desktop.sync(phone)
        // The desktop reads A again an hour later, and finds a new release.
        val fresh = parseSeriesPage(readSeriesEntry(desktopHome, keyA)!!.getJSONObject("page").toString())
        writeSeriesEntry(desktopHome, keyA, seriesEntryJson(fresh.copy(
            description = "the new description",
            releases = fresh.releases + Release(chapter = "c3", group = "g", date = "", url = "https://x/3")), 1, t0 + 3_600_000))

        val report = desktop.sync(phone)

        assertEquals(1, report.seriesGiven)
        assertEquals(0, report.seriesTaken)
        val onPhone = parseSeriesPage(readSeriesEntry(phoneHome, keyA)!!.getJSONObject("page").toString())
        assertEquals("the new description", onPhone.description)
        assertEquals(setOf("c1", "c2", "c3"), onPhone.releases.map { it.chapter }.toSet())
        assertTrue(Math.abs(seriesFetchedAt(phoneHome, urlA) - (t0 + 3_600_000)) <= NuCacheSync.SAME_TIME_MS)
        // The desktop did not take its own page back: it is still the fresher there.
        assertEquals(t0 + 3_600_000, seriesFetchedAt(desktopHome, urlA))
    }

    @Test
    fun aCoverNoListNamesIsNotTaken() {
        // A long-lived phone gathers covers for series no list names any more.
        val stray = seriesCacheKey("https://www.novelupdates.com/series/stray/")
        NuCacheSync.saveCover(phoneHome, stray, byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte()), "png")

        val report = desktop.sync(phone)

        assertEquals(1, report.coversTaken)
        assertEquals(listOf(keyA), NuCacheSync.coverKeys(desktopHome))
    }

    @Test
    fun aStoppedSyncIsReportedAndTheNextOneContinues() {
        val stopped = desktop.sync(phone, cancelled = { true })

        assertTrue(stopped.stopped)
        assertNull(stopped.failed)
        assertEquals(0, stopped.seriesTaken)
        assertTrue("nothing was written", desktopHome.resolve("series_cache").listFiles().orEmpty().none { it.name.endsWith(".json") && it.name != "_index.json" })

        val report = desktop.sync(phone)
        assertEquals(2, report.seriesTaken)
        assertFalse(report.stopped)
    }

    @Test
    fun anUnreachablePhoneIsReportedNotThrown() {
        phone.down = true

        val report = desktop.sync(phone)

        assertTrue(report.failed?.contains("Cannot reach the phone") == true)
        assertEquals(0, report.seriesTaken)
        assertEquals("NU sync stopped: Cannot reach the phone (connection refused) · 0 series pages taken, 0 given, 0 covers", report.summary())
        assertTrue(desktop.last()!!.report.failed != null)
    }
}
