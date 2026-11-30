package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.LibraryFingerprints
import com.patchscratch.novelnotifier.LockFiles
import com.patchscratch.novelnotifier.TranslationKeys
import com.patchscratch.novelnotifier.TranslationSidecar
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }

/**
 * The desktop's end of the sync, against a phone that answers from a script:
 * what goes on the wire, what is taken from it, and what the list and the
 * journal remember between syncs.
 */
class LocalSyncTest {

    @get:Rule
    val temporaryFolder = TemporaryFolder()

    /** The phone, answering each request from its script and remembering what it was asked. */
    private class FakePhone {
        val requests = mutableListOf<JSONObject>()
        private val script = ArrayDeque<JSONObject>()
        fun will(reply: JSONObject) { script += reply }
        fun send(request: JSONObject): JSONObject {
            requests += request
            return if (script.isEmpty()) ok() else script.removeFirst()
        }
        fun pushed(i: Int = 0): List<JSONObject> = requests[i].getJSONArray("push").objects()
        companion object {
            fun ok(changes: JSONArray = JSONArray(), skipped: JSONArray = JSONArray(), cursor: Long = 0, more: Boolean = false): JSONObject =
                JSONObject().put("ok", true).put("cursor", cursor).put("more", more)
                    .put("applied", JSONObject().put("site", 0).put("library", 0).put("lock", 0))
                    .put("conflicts", JSONArray()).put("skipped", skipped).put("changes", changes)
        }
    }

    private lateinit var home: File
    private lateinit var library: LocalLibrary
    private lateinit var locks: LocalLockFiles
    private lateinit var sync: LocalSync
    private lateinit var phone: FakePhone
    private lateinit var volume1: LocalLibrary.Book
    private lateinit var volume2: LocalLibrary.Book

    /** Two volumes of one series, and the stores — with no sync attached yet, so that what the test writes is not noted. */
    private fun stores() = runBlocking {
        // An earlier test's sync must not hear this one's writes.
        TranslationSidecar.onChange = null
        home = temporaryFolder.newFolder("home")
        val folder = temporaryFolder.newFolder("books")
        TestEpub.write(File(folder, "a.epub"), "Slayers - Volume 1", "Hajime Kanzaka")
        TestEpub.write(File(folder, "b.epub"), "Slayers - Volume 2", "Hajime Kanzaka")
        library = LocalLibrary(home)
        val added = library.scan(folder).added
        volume1 = added.first { it.title.endsWith("1") }
        volume2 = added.first { it.title.endsWith("2") }
        locks = LocalLockFiles(home)
    }

    /** The sync, attached to the stores: from here every write is noted. */
    private fun attach(): LocalSync {
        phone = FakePhone()
        return LocalSync(home, library, locks).also { sync = it }
    }

    private val seriesKey get() = TranslationKeys.librarySeries(library.series().single().id)

    /** What the phone sends for a chapter of one of our books, named its way. */
    private fun libraryChange(book: LocalLibrary.Book, chapter: Int, vararg paragraphs: String, at: Long = 1L): JSONObject =
        JSONObject().put("kind", "library")
            .put("book", LibraryFingerprints.fingerprint(book.title, runBlocking { library.chapters(book).size }, book.file.length()))
            .put("chapter", chapter).put("at", at)
            .put("translation", JSONObject().put("p", JSONArray(paragraphs.toList())))

    private fun lockChange(scope: String, series: String, name: String, content: String, at: Long) =
        JSONObject().put("kind", "lock").put("scope", scope).put("series", series).put("name", name).put("at", at).put("content", content)

    private fun state() = JSONObject(File(home, "sync.json").readText())

    @Test
    fun aFirstSyncAnnouncesEverythingAndHandsItAllOver() = runBlocking {
        stores()
        // what this computer had before any sync: a translated chapter, a global prompt, a series glossary
        library.putTranslation(volume1, 1, listOf("First.", "Second."))
        LockFiles.write(locks.file("", LockFiles.PROMPT), "persona")
        LockFiles.write(locks.file(seriesKey, LockFiles.GLOSSARY), "リナ = Lina")
        attach()
        phone.will(FakePhone.ok())

        val report = sync.sync(phone::send)

        assertEquals(3, report.handedOver)
        assertTrue(report.skipped.isEmpty())
        val request = phone.requests[0]
        assertEquals(state().getString("clientId"), request.getString("clientId"))
        assertEquals(0L, request.getLong("cursor"))
        assertEquals(LocalSync.PAGE, request.getInt("limit"))
        val push = phone.pushed()
        assertEquals(3, push.size)
        val chapter = push.first { it.getString("kind") == "library" }
        assertEquals(1, chapter.getInt("chapter"))
        assertEquals("First.", chapter.getJSONObject("translation").getJSONArray("p").getString(0))
        // the book travels under its fingerprint, not its id here
        val name = chapter.getJSONObject("book")
        assertEquals("Slayers - Volume 1", name.getString("title"))
        assertEquals(1, name.getInt("volume"))
        assertEquals(2, name.getInt("chapters"))
        assertEquals(volume1.file.length(), name.getLong("bytes"))
        val prompt = push.first { it.optString("name") == LockFiles.PROMPT }
        assertEquals("global", prompt.getString("scope"))
        assertEquals("", prompt.getString("series"))
        assertEquals("persona", prompt.getString("content"))
        val glossary = push.first { it.optString("name") == LockFiles.GLOSSARY }
        // a library series' lock file travels under the series' name
        assertEquals("library", glossary.getString("scope"))
        assertEquals("Slayers", glossary.getString("series"))
        assertEquals("リナ = Lina", glossary.getString("content"))

        // all taken: nothing waits, and the announce never runs again
        assertEquals(0, state().getJSONObject("pending").length())
        assertTrue(state().getBoolean("bootstrapped"))
        // the journal has the three, under our name
        val journal = File(home, "sync/journal.jsonl").readLines()
        assertEquals(3, journal.size)
        assertTrue(journal.all { JSONObject(it).getString("origin") == state().getString("clientId") })

        sync.sync(phone::send)
        assertTrue(phone.pushed(1).isEmpty())
        assertEquals(0, sync.sync(phone::send).handedOver)
    }

    @Test
    fun whatThePhoneRefusesStaysOnTheListForTheNextSync() = runBlocking {
        stores()
        library.putTranslation(volume1, 1, listOf("First."))
        attach()
        phone.will(FakePhone.ok(skipped = JSONArray().put(
            JSONObject().put("kind", "library").put("book", JSONObject().put("title", "Slayers - Volume 1")).put("chapter", "1").put("reason", "chapter not stored here")
        )))
        val report = sync.sync(phone::send)
        assertEquals(0, report.handedOver)
        assertEquals(1, report.skipped.size)
        assertTrue(report.skipped.single().contains("chapter not stored here"))
        assertEquals(1, state().getJSONObject("pending").length())

        // the phone stored it since: the next sync hands it over and it leaves the list
        phone.will(FakePhone.ok())
        assertEquals(1, sync.sync(phone::send).handedOver)
        assertEquals(1, phone.pushed(1).size)
        assertEquals(0, state().getJSONObject("pending").length())
    }

    @Test
    fun thePhonesChangesAreTakenByTheSharedRulesAndNeverHandedBack() = runBlocking {
        stores()
        attach()
        phone.will(FakePhone.ok(changes = JSONArray()
            .put(libraryChange(volume2, 0, "One.", "Two."))
            .put(lockChange("global", "", LockFiles.GLOSSARY, "アナベル = Anabel", System.currentTimeMillis()))
            .put(JSONObject().put("kind", "site").put("series", "https://syosetu.com/n123ab/").put("chapter", "https://syosetu.com/n123ab/1/")
                .put("translation", JSONObject().put("p", JSONArray().put("x"))))
            .put(JSONObject().put("kind", "library").put("chapter", 0)
                .put("book", JSONObject().put("title", "A Book Not Here")).put("translation", JSONObject().put("p", JSONArray().put("y"))))
            .put(lockChange("site", "https://syosetu.com/n123ab/", LockFiles.PROMPT, "p", 1L))
        ))

        val report = sync.sync(phone::send)

        assertEquals(1, report.applied.getInt("library"))
        assertEquals(1, report.applied.getInt("lock"))
        // what this computer cannot take is said, not created
        assertEquals(3, report.skipped.size)
        assertTrue(report.skipped.any { it.contains("no book here named A Book Not Here") })
        assertEquals(listOf("One.", "Two."), library.translationOf(hashOf(volume2), 0)!!.first)
        assertEquals("アナベル = Anabel", LockFiles.read(locks.file("", LockFiles.GLOSSARY)))
        // the phone's own changes are journaled under the phone's name, and nothing is handed back
        val journal = File(home, "sync/journal.jsonl").readLines().map { JSONObject(it) }
        assertEquals(2, journal.size)
        assertTrue(journal.all { it.getString("origin") == LocalSync.PEER })
        // nothing was pending, so nothing was handed over in that request
        assertTrue(phone.pushed(0).isEmpty())
        sync.sync(phone::send)
        assertTrue(phone.pushed(1).isEmpty())
        assertEquals(0, state().getJSONObject("pending").length())
    }

    private fun hashOf(book: LocalLibrary.Book): String = com.patchscratch.novelnotifier.SeriesNameIndex.hashOf(book.path)

    @Test
    fun aLineOfOursTheMergeKeepsIsNewsToThePhone() = runBlocking {
        stores()
        attach()
        // a glossary of ours, written here: it goes on the list
        locks.write("", LockFiles.GLOSSARY, "a\nc")
        phone.will(FakePhone.ok(changes = JSONArray().put(lockChange("global", "", LockFiles.GLOSSARY, "a\nb", System.currentTimeMillis()))))
        phone.will(FakePhone.ok())

        sync.sync(phone::send)
        // merged by lines: ours in order, then the phone's new one
        assertEquals("a\nc\nb", LockFiles.read(locks.file("", LockFiles.GLOSSARY)))

        // the merge kept a line of ours: the file is ours to report, and goes back
        sync.sync(phone::send)
        val back = phone.pushed(1).single()
        assertEquals(LockFiles.GLOSSARY, back.getString("name"))
        assertEquals("a\nc\nb", back.getString("content"))
    }

    @Test
    fun aLineDeletedHereIsNotHandedBackByThePhonesCopy() = runBlocking {
        stores()
        attach()
        locks.write("", LockFiles.GLOSSARY, "a\nb")
        locks.write("", LockFiles.GLOSSARY, "a")
        phone.will(FakePhone.ok(changes = JSONArray().put(lockChange("global", "", LockFiles.GLOSSARY, "a\nb", System.currentTimeMillis()))))
        phone.will(FakePhone.ok())

        sync.sync(phone::send)
        assertEquals("a", LockFiles.read(locks.file("", LockFiles.GLOSSARY)))
    }

    @Test
    fun theOlderOfTwoPromptsIsKeptBesideTheNewerOne() = runBlocking {
        stores()
        attach()
        locks.write("", LockFiles.PROMPT, "ours")
        val now = System.currentTimeMillis()
        phone.will(FakePhone.ok(changes = JSONArray().put(lockChange("global", "", LockFiles.PROMPT, "theirs, older", now - 100_000))))

        val report = sync.sync(phone::send)
        // ours is newer: it stays, theirs is kept beside it
        assertEquals(1, report.conflicts)
        assertEquals("ours", LockFiles.read(locks.file("", LockFiles.PROMPT)))
        val copy = locks.conflictCopies("").single()
        assertEquals("theirs, older", copy.readText())
        assertTrue(LockFiles.isConflictCopy(copy.name))

        // and a newer one from the phone wins, ours kept beside it
        phone.will(FakePhone.ok(changes = JSONArray().put(lockChange("global", "", LockFiles.PROMPT, "theirs, newer", now + 100_000))))
        assertEquals(1, sync.sync(phone::send).conflicts)
        assertEquals("theirs, newer", LockFiles.read(locks.file("", LockFiles.PROMPT)))
        assertEquals(2, locks.conflictCopies("").size)
        assertTrue(locks.conflictCopies("").any { it.readText() == "ours" })
    }

    @Test
    fun theCursorFollowsThePhonesLog() = runBlocking {
        stores()
        attach()
        phone.will(FakePhone.ok(cursor = 5, more = true))
        phone.will(FakePhone.ok(cursor = 9))

        sync.sync(phone::send)
        assertEquals(2, phone.requests.size)
        assertEquals(0L, phone.requests[0].getLong("cursor"))
        assertEquals(5L, phone.requests[1].getLong("cursor"))
        assertEquals(9L, state().getLong("cursor"))
    }
}
