package com.patchscratch.novelnotifier

/**
 * Title-page metadata drawn from the Novel Updates series page (3.3):
 * title, description, associated names, type, genre, tags, author,
 * artist, year, completely-translated flag, original publisher. Blank
 * fields are omitted from the title page rows.
 */
data class BookMeta(
    val title: String,
    val description: String = "",
    val associatedNames: String = "",
    val type: String = "",
    val genres: String = "",
    val tags: String = "",
    val author: String = "",
    val artist: String = "",
    val year: String = "",
    val completelyTranslated: String = "",
    val originalPublisher: String = ""
) {
    companion object {
        fun from(page: SeriesPage, fallbackTitle: String): BookMeta = BookMeta(
            title = page.title.ifBlank { fallbackTitle },
            description = page.description,
            associatedNames = page.associatedNames,
            type = page.type,
            genres = page.genres,
            tags = page.tags,
            author = page.author,
            artist = page.artist,
            year = page.year,
            completelyTranslated = page.completelyTranslated,
            originalPublisher = page.originalPublisher
        )
    }
}

/**
 * [BookMeta] names the series a reader target belongs to; it moved out of
 * the phone's EpubStore into the shared module with Batch 7f, so the series
 * page can hand it to a reader on any platform.
 */
