package com.patchscratch.novelnotifier

/**
 * A web-novel reading session handed to the desktop site reader: the series
 * identity, the ascending chapter list (group-filtered or harvested ToC),
 * where to start, and optional metadata for the header.
 *
 * Named [SiteReaderTarget] to stay distinct from Android's `ReaderTarget`
 * in `ReaderScreen.kt` while both live in the same package.
 */
data class SiteReaderTarget(
    val seriesTitle: String,
    val seriesUrl: String,
    val chapters: List<Release>,
    val startIndex: Int,
    val meta: BookMeta? = null
)
