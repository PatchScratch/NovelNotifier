package com.patchscratch.novelnotifier

/**
 * A bulk chapter download, as the series page asks for one and the phone's
 * EpubBulkService runs it (Batch 7f: shared and top-level, so the series
 * page can name it on any platform).
 */
data class BulkChapter(val url: String, val label: String)

data class BulkJob(
    val seriesTitle: String,
    val seriesUrl: String,
    val chapters: List<BulkChapter>,
    val meta: BookMeta?,
    // Re-scrape chapters that are ALREADY stored (library refresh after
    // extractor fixes): appendChapter replaces by URL and carries stored
    // AI translations, so a refresh re-captures text AND illustrations.
    val refresh: Boolean = false
)
