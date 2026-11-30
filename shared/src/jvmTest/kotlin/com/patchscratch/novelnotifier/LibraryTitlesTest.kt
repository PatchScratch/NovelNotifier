package com.patchscratch.novelnotifier

import org.junit.Assert.assertEquals
import org.junit.Test

/** The title rules the phone's Local Library groups and orders by; the desktop's library shares them. */
class LibraryTitlesTest {

    @Test
    fun `a volume marker is stripped from the series name`() {
        assertEquals("Re:Zero −Starting Life−", LibraryTitles.strippedTitle("Re:Zero −Starting Life− Vol. 2"))
        assertEquals("Slayers", LibraryTitles.strippedTitle("Slayers - Volume 1"))
        assertEquals("Slayers", LibraryTitles.strippedTitle("Slayers v. 3"))
        assertEquals("Overlord", LibraryTitles.strippedTitle("Overlord: Book 12"))
        assertEquals("オーバーロード", LibraryTitles.strippedTitle("オーバーロード 第3巻"))
    }

    @Test
    fun `bracketed and bare trailing numbers count as the volume`() {
        assertEquals("KonoSuba", LibraryTitles.strippedTitle("KonoSuba (4)"))
        assertEquals("KonoSuba", LibraryTitles.strippedTitle("KonoSuba [4]"))
        assertEquals("Title", LibraryTitles.strippedTitle("Title 12"))
        // a series whose whole name is a number keeps it
        assertEquals("86", LibraryTitles.strippedTitle("86"))
    }

    @Test
    fun `edition qualifiers and punctuation drift do not split a series`() {
        // Wayne's 10-30 case: the qualifier sits after the volume
        assertEquals(
            "By the Grace of the Gods",
            LibraryTitles.strippedTitle("By the Grace of the Gods (Light Novel) Vol. 6")
        )
        assertEquals(LibraryTitles.seriesKey("By the Grace of the Gods"), LibraryTitles.seriesKey("By the Grace of the Gods (LN) Vol. 6"))
        assertEquals(LibraryTitles.seriesKey("Ms. Elf!,"), LibraryTitles.seriesKey("Ms. Elf!"))
    }

    @Test
    fun `the volume number orders the volumes`() {
        assertEquals(2, LibraryTitles.volumeNumber("Re:Zero −Starting Life− Vol. 2"))
        assertEquals(12, LibraryTitles.volumeNumber("Overlord: Book 12"))
        assertEquals(4, LibraryTitles.volumeNumber("KonoSuba (4)"))
        assertEquals(4, LibraryTitles.volumeNumber("KonoSuba [4]"))
        assertEquals(12, LibraryTitles.volumeNumber("Title 12"))
        assertEquals(3, LibraryTitles.volumeNumber("オーバーロード 第3巻"))
        // no volume at all sorts by when it was added
        assertEquals(Int.MAX_VALUE, LibraryTitles.volumeNumber("Slayers"))
    }
}
