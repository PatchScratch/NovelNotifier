package com.patchscratch.novelnotifier

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Library book ids differ per device, so a book travels under a name built
 * from its title, volume number, chapter count and file size.
 */
class LibraryFingerprintsTest {

    /** "Title, Vol. N" → N; 0 when there is none (the real parser lives in LocalLibraryStore). */
    private val volumes: (String) -> Int = { Regex("""Vol\.?\s*(\d+)""").find(it)?.groupValues?.get(1)?.toIntOrNull() ?: -1 }

    private fun row(id: String, title: String, chapters: Int, bytes: Long) = JSONObject()
        .put("id", id).put("title", title).put("chapters", chapters).put("bytes", bytes)

    private val index = LibraryFingerprints(
        listOf(
            row("a", "Slayers, Vol. 17", 10, 123456L),
            row("b", "Slayers, Vol. 16", 10, 123456L),
            row("c", "Solo Story", 3, 3808L),
            // two copies of one file under different ids (the duplicates the index is known to hold)
            row("d1", "Twin, Vol. 1", 5, 999L),
            row("d2", "Twin, Vol. 1", 5, 999L)
        ),
        volumes
    )

    @Test
    fun aBookIsFoundByItsFullName() {
        assertEquals("a", index.resolve(JSONObject("""{"title":"Slayers, Vol. 17","volume":17,"chapters":10,"bytes":123456}""")))
        assertEquals("b", index.resolve(JSONObject("""{"title":"Slayers, Vol. 16","volume":16,"chapters":10,"bytes":123456}""")))
        // a book with no volume number
        assertEquals("c", index.resolve(JSONObject("""{"title":"Solo Story","volume":-1,"chapters":3,"bytes":3808}""")))
    }

    @Test
    fun aNameThisLibraryDoesNotHoldIsNotGuessed() {
        assertNull(index.resolve(JSONObject("""{"title":"Slayers, Vol. 18","volume":18,"chapters":10,"bytes":123456}""")))
        // same title, different size: another edition
        assertNull(index.resolve(JSONObject("""{"title":"Slayers, Vol. 17","volume":17,"chapters":10,"bytes":99999}""")))
    }

    @Test
    fun anUnmeasuredSizeFallsBackToTitleVolumeAndChaptersWhenUnique() {
        // the sender never measured the size
        assertEquals("a", index.resolve(JSONObject("""{"title":"Slayers, Vol. 17","volume":17,"chapters":10,"bytes":-1}""")))
        // the title's own volume number is used when the name carries none
        assertEquals("c", index.resolve(JSONObject("""{"title":"Solo Story","chapters":3,"bytes":-1}""")))
        // … and when it is THIS library whose size was never stamped
        val fresh = LibraryFingerprints(listOf(row("x", "New, Vol. 2", 4, -1L)), volumes)
        assertEquals("x", fresh.resolve(JSONObject("""{"title":"New, Vol. 2","volume":2,"chapters":4,"bytes":777}""")))
    }

    @Test
    fun anUnmeasuredSizeThatWouldMatchSeveralBooksIsRefused() {
        assertNull(index.resolve(JSONObject("""{"title":"Twin, Vol. 1","volume":1,"chapters":5,"bytes":-1}""")))
        // with the size there is a name, whichever copy it resolves to
        assertEquals("d1", index.resolve(JSONObject("""{"title":"Twin, Vol. 1","volume":1,"chapters":5,"bytes":999}""")))
    }

    @Test
    fun aBooksNameTravelsAndComesBackToTheSameBook() {
        val name = index.of("a")!!
        assertEquals("Slayers, Vol. 17", name.getString("title"))
        assertEquals(17, name.getInt("volume"))
        assertEquals(123456L, name.getLong("bytes"))
        assertEquals("a", index.resolve(name))
        assertNull(index.of("gone"))
    }

    @Test
    fun blankNamesAreRefused() {
        assertNull(index.resolve(JSONObject()))
        assertNull(index.resolve(JSONObject("""{"title":"","chapters":3,"bytes":1}""")))
    }
}
