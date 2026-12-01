package com.patchscratch.novelnotifier

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * The Novel Updates data two devices share, merged by the same rules on
 * both sides: whichever read a page last wins, releases and equal lists are
 * unioned, nothing is deleted, the login and the feeds never travel, a key
 * is digits only and nothing is larger than the cap.
 */
class NuCacheSyncTest {

    @get:Rule val tmp = TemporaryFolder()
    private lateinit var phone: File
    private lateinit var desktop: File
    private lateinit var phonePrefs: KeyValueStore
    private lateinit var desktopPrefs: KeyValueStore

    private val urlA = "https://www.novelupdates.com/series/a/"
    private val urlB = "https://www.novelupdates.com/series/b/"
    private val urlC = "https://www.novelupdates.com/series/c/"
    private val keyA = seriesCacheKey(urlA)
    private val keyB = seriesCacheKey(urlB)
    private val keyC = seriesCacheKey(urlC)
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        phone = tmp.newFolder("phone")
        desktop = tmp.newFolder("desktop")
        phonePrefs = JsonPrefs(File(phone, "prefs.json"))
        desktopPrefs = JsonPrefs(File(desktop, "prefs.json"))
    }

    /** A series entry as the store keeps it: a title, a description and one release per (chapter, url). */
    private fun entry(title: String, at: Long, vararg chapters: String, pages: Int = 1): JSONObject =
        seriesEntryJson(
            SeriesPage(
                title = title,
                description = "the description of $title",
                maxPage = pages,
                releases = chapters.map { Release(chapter = it, group = "g", date = "01-01-2026", url = "https://x/$it") }
            ),
            pages,
            at
        )

    private fun chaptersOf(files: File, key: String): Set<String> {
        val json = readSeriesEntry(files, key) ?: return emptySet()
        return parseSeriesPage(json.optJSONObject("page").toString()).releases.map { it.chapter }.toSet()
    }

    private fun titleOf(files: File, key: String): String =
        parseSeriesPage(readSeriesEntry(files, key)!!.optJSONObject("page").toString()).title

    private fun rows(vararg urls: String): List<Novel> = urls.map { Novel(title = it.trimEnd('/').substringAfterLast('/'), latestChapter = "c1", seriesUrl = it) }

    @Test
    fun anEntryReachesADeviceThatLacksItWithItsReadTime() {
        writeSeriesEntry(phone, keyA, entry("A", at = now, "c1", "c2", pages = 3))

        val bundle = NuCacheSync.entries(phone, listOf(keyA), now = now)
        val result = NuCacheSync.apply(desktop, desktopPrefs, bundle, now)

        assertEquals(1, result.getJSONObject("applied").getInt("series"))
        assertEquals("A", titleOf(desktop, keyA))
        assertEquals(now, seriesFetchedAt(desktop, urlA))
        assertEquals(3, seriesIndexEntry(desktop, keyA)!!.second)
        assertEquals("c1", cachedChapter(desktop, urlA))
    }

    @Test
    fun theFresherReadWinsTheFieldsAndTheReleasesAreUnioned() {
        writeSeriesEntry(desktop, keyA, entry("Old", at = now - 10_000, "c1", "c2", pages = 2))
        writeSeriesEntry(phone, keyA, entry("New", at = now, "c2", "c3", pages = 5))

        // The phone's bundle lands on the desktop, whose read is the older.
        NuCacheSync.apply(desktop, desktopPrefs, NuCacheSync.entries(phone, listOf(keyA), now = now), now)

        assertEquals("New", titleOf(desktop, keyA))
        assertEquals(setOf("c1", "c2", "c3"), chaptersOf(desktop, keyA))
        assertEquals(5, seriesIndexEntry(desktop, keyA)!!.second)
        assertEquals(now, seriesFetchedAt(desktop, urlA))
    }

    @Test
    fun anOlderReadStillHandsOverTheRowsThisDeviceLacked() {
        writeSeriesEntry(desktop, keyA, entry("New", at = now, "c2", "c3"))
        writeSeriesEntry(phone, keyA, entry("Old", at = now - 10_000, "c1", "c2"))

        val result = NuCacheSync.apply(desktop, desktopPrefs, NuCacheSync.entries(phone, listOf(keyA), now = now), now)

        // Ours stays the fresher's… but the row only the phone had arrives.
        assertEquals("New", titleOf(desktop, keyA))
        assertEquals(setOf("c1", "c2", "c3"), chaptersOf(desktop, keyA))
        assertEquals(now, seriesFetchedAt(desktop, urlA))
        assertEquals("and the phone is told its entry was the older", keyA, result.getJSONArray("fresher").getString(0))
    }

    @Test
    fun aFresherListIsTakenWholeSoARemovedRowStaysRemoved() {
        saveListSnapshot(desktop, ListSnapshot(lists = listOf(ReadingList("7", "Ongoing")),
            novelsByList = mapOf("7" to rows(urlA, urlB)), listSyncedAt = mapOf("7" to now - 100_000)))
        val fresher = ListSnapshot(novelsByList = mapOf("7" to rows(urlA)), listSyncedAt = mapOf("7" to now))

        assertTrue(NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now).put("list", listJson(fresher)), now)
            .getJSONObject("applied").getInt("lists") == 1)

        val snap = loadListSnapshot(desktop)
        assertEquals(listOf(urlA), snap.novelsByList["7"]!!.map { it.seriesUrl })
        assertEquals(now, snap.listSyncedAt["7"])
    }

    @Test
    fun anOlderListChangesNothing() {
        saveListSnapshot(desktop, ListSnapshot(novelsByList = mapOf("7" to rows(urlA)), listSyncedAt = mapOf("7" to now)))
        val older = ListSnapshot(novelsByList = mapOf("7" to rows(urlA, urlB)), listSyncedAt = mapOf("7" to now - 100_000))

        val result = NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now).put("list", listJson(older)), now)

        assertEquals(0, result.getJSONObject("applied").getInt("lists"))
        assertEquals(listOf(urlA), loadListSnapshot(desktop).novelsByList["7"]!!.map { it.seriesUrl })
    }

    @Test
    fun listsWithNoKnownReadTimeAreUnioned() {
        saveListSnapshot(desktop, ListSnapshot(lists = listOf(ReadingList("7", "Ongoing")), novelsByList = mapOf("7" to rows(urlA))))
        val other = ListSnapshot(lists = listOf(ReadingList("7", "Ongoing"), ReadingList("8", "Completed")),
            novelsByList = mapOf("7" to rows(urlB), "8" to rows(urlC)))

        NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now).put("list", listJson(other)), now)

        val snap = loadListSnapshot(desktop)
        assertEquals(listOf(urlA, urlB), snap.novelsByList["7"]!!.map { it.seriesUrl })
        assertEquals(listOf(urlC), snap.novelsByList["8"]!!.map { it.seriesUrl })
        assertEquals(listOf("7", "8"), snap.lists.map { it.id })
    }

    @Test
    fun applyingTheSameListsAgainChangesNothing() {
        // Two lists naming one series, no read time known: unioned, each on its own.
        val other = ListSnapshot(
            lists = listOf(ReadingList("7", "A"), ReadingList("8", "B")),
            novelsByList = mapOf("7" to rows(urlA, urlB), "8" to rows(urlB, urlC))
        )
        NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now).put("list", listJson(other)), now)
        val first = loadListSnapshot(desktop)
        assertEquals(listOf(urlA, urlB), first.novelsByList["7"]!!.map { it.seriesUrl })
        assertEquals(listOf(urlB, urlC), first.novelsByList["8"]!!.map { it.seriesUrl })

        // The same snapshot again, from a clock a moment on: still.
        val again = NuCacheSync.apply(desktop, desktopPrefs,
            JSONObject().put("now", now + 50).put("list", listJson(other)), now + 50)
        assertEquals(0, again.getJSONObject("applied").getInt("lists"))
        assertEquals(first.novelsByList, loadListSnapshot(desktop).novelsByList)
    }

    @Test
    fun prefsUnionByRuleAndTheStampsTakeTheLater() {
        desktopPrefs.edit {
            putStringSet("last_read", setOf("A|||c3|||https://x/3"))
            putStringSet("cover_cache", setOf("A|||https://img/a-mine.jpg"))
            putStringSet("read_titles", setOf("A"))
            putStringSet("list_update_off", setOf("9"))
            putString("nu_cookies", "desktop-session")
            putString("rss_url", "https://rss.example/desktop")
            putLong("last_walk", now - 50_000)
            putLong("last_list_sync", now)
        }
        phonePrefs.edit {
            putStringSet("last_read", setOf("A|||c5|||https://x/5", "B|||c1|||https://x/1"))
            putStringSet("cover_cache", setOf("A|||https://img/a-theirs.jpg", "B|||https://img/b.jpg"))
            putStringSet("read_titles", setOf("A", "B"))
            putStringSet("list_update_off", setOf("8", "9"))
            putStringSet("hidden_lists", setOf("7"))
            putString("nu_cookies", "phone-session")
            putString("rss_url", "https://rss.example/phone")
            putLong("last_walk", now)
            putLong("last_list_sync", now - 999_999)
        }

        val result = NuCacheSync.apply(desktop, desktopPrefs, NuCacheSync.snapshot(phone, phonePrefs, now), now)

        assertEquals("the higher chapter wins, the other title arrives",
            mapOf("A" to ("c5" to "https://x/5"), "B" to ("c1" to "https://x/1")), loadLastRead(desktopPrefs))
        assertEquals("our cover URL stays for a title we know; a new title arrives",
            setOf("A|||https://img/a-mine.jpg", "B|||https://img/b.jpg"), desktopPrefs.getStringSet("cover_cache", emptySet()))
        assertEquals(setOf("A", "B"), desktopPrefs.getStringSet("read_titles", emptySet()))
        assertEquals(setOf("8", "9"), desktopPrefs.getStringSet("list_update_off", emptySet()))
        assertEquals(setOf("7"), desktopPrefs.getStringSet("hidden_lists", emptySet()))
        assertEquals(now, desktopPrefs.getLong("last_walk", 0L))
        assertEquals("a later list sync is kept", now, desktopPrefs.getLong("last_list_sync", 0L))
        assertEquals("and the phone keeps its own older stamps", now - 999_999, phonePrefs.getLong("last_list_sync", 0L))
        assertEquals(1, result.getJSONObject("applied").getInt("stamps"))
    }

    @Test
    fun theLoginAndTheFeedsNeverTravel() {
        phonePrefs.edit {
            putString("nu_cookies", "phone-session-secret")
            putString("rss_url", "https://rss.example/phone?unq=secret-unq")
            putString("rss_read_url", "https://rss.example/read?secret")
            putInt("check_hours", 6)
            putBoolean("onboarding_done", true)
            putBoolean("cf_needed", true)
        }

        val snapshot = NuCacheSync.snapshot(phone, phonePrefs, now)
        val manifest = NuCacheSync.manifest(phone, phonePrefs, now)
        val wire = snapshot.toString() + manifest.toString()
        listOf("nu_cookies", "rss_url", "rss_read_url", "check_hours", "onboarding_done", "cf_needed",
            "phone-session-secret", "secret-unq", "rss.example").forEach {
            assertFalse("$it must never be on the wire", wire.contains(it))
        }

        // Nor does a bundle that insists on them change anything here.
        NuCacheSync.apply(desktop, desktopPrefs, JSONObject()
            .put("now", now)
            .put("prefs", JSONObject()
                .put("nu_cookies", JSONArray().put("stolen"))
                .put("rss_url", JSONArray().put("https://evil/feed"))
                .put("check_hours", JSONArray().put("1"))), now)
        assertNull(desktopPrefs.getString("nu_cookies", null))
        assertNull(desktopPrefs.getString("rss_url", null))
        assertEquals(0, desktopPrefs.getInt("check_hours", 0))
    }

    @Test
    fun clocksThatDifferStillAgreeOnWhatIsFresher() {
        writeSeriesEntry(desktop, keyA, entry("A", at = now))
        writeSeriesEntry(phone, keyA, entry("A", at = now, "c1"))
        writeSeriesEntry(phone, keyB, entry("B", at = now - 60_000))

        // The phone's clock runs ten minutes ahead of the desktop's: the same
        // real moment reads 600_000 ms later there.
        val phoneNow = now + 600_000
        val manifest = NuCacheSync.manifest(phone, phonePrefs, phoneNow)
        val offset = now - phoneNow

        assertEquals("a read at the same real time is not fresher", listOf(keyB), NuCacheSync.wantedFrom(desktop, manifest, offset))
    }

    @Test
    fun wantedAndFresherAreTwoHalvesOfOneComparison() {
        writeSeriesEntry(desktop, keyA, entry("A", at = now))
        writeSeriesEntry(desktop, keyB, entry("B", at = now - 500_000))
        writeSeriesEntry(phone, keyA, entry("A", at = now - 500_000))
        writeSeriesEntry(phone, keyB, entry("B", at = now))
        writeSeriesEntry(phone, keyC, entry("C", at = now))

        val phoneManifest = NuCacheSync.manifest(phone, phonePrefs, now)
        assertEquals(listOf(keyB, keyC), NuCacheSync.wantedFrom(desktop, phoneManifest, 0L))

        val ours = NuCacheSync.fresherBundle(desktop, phoneManifest, 0L, now = now)
        val entries = ours.getJSONArray("entries")
        assertEquals(1, entries.length())
        assertEquals(keyA, entries.getJSONObject(0).getString("key"))
    }

    @Test
    fun aKeyIsOnlyEverDigits() {
        writeSeriesEntry(phone, keyA, entry("A", at = now))

        assertEquals(1, NuCacheSync.entries(phone, listOf(keyA, "../prefs", "x", "1/2", "", "../../etc"), now = now)
            .getJSONArray("entries").length())
        assertNull(seriesEntryFile(phone, "../prefs"))
        assertNull(seriesEntryFile(phone, "abc"))
        assertNotNull(seriesEntryFile(phone, "1234567890"))

        val result = NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now)
            .put("entries", JSONArray().put(JSONObject().put("key", "../escape").put("json", entry("X", at = now)))), now)
        assertEquals(0, result.getJSONObject("applied").getInt("series"))
        assertEquals(0, homeFiles(desktop))
    }

    @Test
    fun entriesRespectTheByteBudgetAndNameWhatDidNotFit() {
        // Entries large enough that a budget between them is above the floor.
        val big = "x".repeat(50_000)
        writeSeriesEntry(phone, keyA, entry("A", at = now, "c1").also { it.getJSONObject("page").put("description", big) })
        writeSeriesEntry(phone, keyB, entry("B", at = now, "c1").also { it.getJSONObject("page").put("description", big) })
        val each = readSeriesEntry(phone, keyA)!!.toString().length

        // Room for one and a half: the first goes whole, the second is named to be asked again.
        val page = NuCacheSync.entries(phone, listOf(keyA, keyB), maxBytes = each + each / 2, now = now)
        assertEquals(1, page.getJSONArray("entries").length())
        assertEquals(each, page.getJSONArray("entries").getJSONObject(0).getJSONObject("json").toString().length)
        assertEquals(keyB, page.getJSONArray("more").getString(0))

        // A budget under the floor still carries one entry…
        assertEquals(1, NuCacheSync.entries(phone, listOf(keyA, keyB), maxBytes = 1, now = now).getJSONArray("entries").length())
        // …and one over the cap is clamped to it.
        val huge = NuCacheSync.entries(phone, listOf(keyA, keyB), maxBytes = NuCacheSync.MAX_BYTES * 10, now = now)
        assertEquals(2, huge.getJSONArray("entries").length())
        assertTrue(huge.toString().length <= NuCacheSync.MAX_BYTES)
    }

    @Test
    fun aCoverIsStoredWholeAndNeverOverOneAlreadyThere() {
        assertTrue(NuCacheSync.saveCover(desktop, keyA, byteArrayOf(1, 2, 3), "jpg"))
        assertEquals(listOf(keyA), NuCacheSync.coverKeys(desktop))
        assertEquals(byteArrayOf(1, 2, 3).toList(), NuCacheSync.coverFile(desktop, keyA)!!.readBytes().toList())

        assertFalse(NuCacheSync.saveCover(desktop, keyA, byteArrayOf(9), "png"))
        assertEquals("the first cover stays", byteArrayOf(1, 2, 3).toList(), NuCacheSync.coverFile(desktop, keyA)!!.readBytes().toList())
        assertFalse(NuCacheSync.saveCover(desktop, "../x", byteArrayOf(9), "jpg"))
        assertFalse(NuCacheSync.saveCover(desktop, keyB, byteArrayOf(9), "jpg/../../x"))
        assertFalse(NuCacheSync.saveCover(desktop, keyB, byteArrayOf(), "jpg"))
        assertEquals(listOf(keyA), NuCacheSync.coverKeys(desktop))
    }

    @Test
    fun anOldEntryWithoutAFetchedAtCountsAsNeverRead() {
        writeSeriesEntry(phone, keyA, entry("A", at = now).apply { remove("fetchedAt") })
        assertEquals(0L, seriesFetchedAt(phone, urlA))

        // No time known, but a page the desktop lacks all the same: it is asked for…
        assertEquals(listOf(keyA), NuCacheSync.wantedFrom(desktop, NuCacheSync.manifest(phone, phonePrefs, now), 0L))
        // …and once here it counts as never read, so the next walk reads it again.
        NuCacheSync.apply(desktop, desktopPrefs, NuCacheSync.entries(phone, listOf(keyA), now = now), now)
        assertEquals("A", titleOf(desktop, keyA))
        assertEquals(0L, seriesFetchedAt(desktop, urlA))

        // The other way too: a page this device holds, time or no time, goes to one that lacks it.
        val nowhere = tmp.newFolder("nowhere")
        val theirs = NuCacheSync.manifest(nowhere, JsonPrefs(File(nowhere, "prefs.json")), now)
        val sent = NuCacheSync.fresherBundle(desktop, theirs, 0L, now = now).getJSONArray("entries")
        assertEquals(1, sent.length())
        assertEquals(keyA, sent.getJSONObject(0).getString("key"))
    }

    @Test
    fun aBadEntryIsRefusedNotStored() {
        val result = NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now)
            .put("entries", JSONArray()
                .put(JSONObject().put("key", keyA).put("json", JSONObject().put("nothing", 1)))
                .put(JSONObject().put("key", keyB))), now)

        assertEquals(0, result.getJSONObject("applied").getInt("series"))
        assertEquals(0, homeFiles(desktop))
    }

    @Test
    fun theStoreLockKeepsAWriteAndAnApplyFromInterleaving() {
        val stop = AtomicBoolean(false)
        val bothStarted = CountDownLatch(2)
        val writer = Thread {
            bothStarted.countDown()
            var i = 0
            while (!stop.get() && i < 400) {
                saveSeriesCache(desktop, urlA, SeriesPage(title = "w$i", description = "d", releases = listOf(Release(chapter = "c$i", group = "g", date = "01-01-2026", url = "https://x/$i"))), 1, now + i)
                i++
            }
        }
        val pusher = Thread {
            bothStarted.countDown()
            var i = 0
            while (!stop.get() && i < 400) {
                NuCacheSync.apply(desktop, desktopPrefs, JSONObject().put("now", now)
                    .put("entries", JSONArray().put(JSONObject().put("key", keyA).put("json", entry("p$i", at = now, "c$i")))), now)
                i++
            }
        }
        writer.start(); pusher.start(); bothStarted.await()
        writer.join(); stop.set(true); pusher.join()

        // Every write whole: the entry parses, and its index stamp matches what it says of itself.
        val json = readSeriesEntry(desktop, keyA)!!
        assertTrue(parseSeriesPage(json.getJSONObject("page").toString()).releases.isNotEmpty())
        assertEquals(json.getLong("fetchedAt"), seriesIndexEntry(desktop, keyA)!!.first)
    }

    private fun homeFiles(root: File): Int = root.walkTopDown().filter { it.isFile }.count()
}
