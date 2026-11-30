package com.patchscratch.novelnotifier

/**
 * The key a series' translation lock files (prompt.txt / glossary.txt /
 * voices.txt) live under. The reader, the lock-file editor and the bulk
 * translators must agree on it, or they quietly edit different files.
 *
 * A site series has one name — its URL. A LIBRARY volume has two: its own
 * page opens the reader under `locallib://<bookId>`, its series page under
 * `locallib://series/<id>`, and the series page's Translate-all reads the
 * latter. So a volume that belongs to a series carries the series key for
 * its lock files while its stored chapters keep the name it was opened
 * under — re-naming those would orphan them.
 */
object TranslationKeys {
    const val LIBRARY_SCHEME = "locallib://"
    private const val LIBRARY_SERIES_PREFIX = "locallib://series/"

    /** The three lock files, by the names they are stored and synced under. */
    const val LOCK_PROMPT = "prompt.txt"
    const val LOCK_GLOSSARY = "glossary.txt"
    const val LOCK_VOICES = "voices.txt"

    /** A library series' key: its page, its Translate-all and its editor. */
    fun librarySeries(seriesId: String): String = LIBRARY_SERIES_PREFIX + seriesId

    /** A library volume's own key — its lock files only when it belongs to no series. */
    fun libraryVolume(bookId: String): String = LIBRARY_SCHEME + bookId

    /** A library key — a volume's own or a series'. */
    fun isLibrary(key: String): Boolean = key.startsWith(LIBRARY_SCHEME)

    /** A library series' key (its page's), not a volume's. */
    fun isLibrarySeries(key: String): Boolean = key.startsWith(LIBRARY_SERIES_PREFIX)

    /**
     * The lock-file key for a session stored under [seriesUrl]: the series
     * key its opener knows ([lockSeriesKey]) when it gave one, else the
     * storage key itself.
     */
    fun lockKey(seriesUrl: String, lockSeriesKey: String): String =
        lockSeriesKey.ifBlank { seriesUrl }
}
