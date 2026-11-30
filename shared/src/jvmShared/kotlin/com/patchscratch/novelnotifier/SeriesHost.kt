package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import java.io.File

/** A chapter the device holds offline, as the series page shows it. */
data class StoredChapter(val url: String, val label: String, val translated: Boolean)

/**
 * What the series page can do beyond the site (Batch 7f). The phone holds
 * chapters offline, downloads them in the background and paints AI covers;
 * a platform without those shows the same page minus their controls: it
 * answers that it holds nothing, the downloads section stays hidden, and
 * the cover slot draws nothing. Each app provides one at its root.
 */
interface SeriesHost {
    /** True where chapters are held offline: the page shows its download controls. */
    val holdsChapters: Boolean get() = false

    /** Every chapter held offline for a series. */
    suspend fun storedChapters(files: File, seriesUrl: String): List<StoredChapter> = emptyList()

    /** Remove every offline chapter of a series; their translations go with them. */
    suspend fun deleteStored(files: File, seriesUrl: String) {}

    /** Download [job]'s chapters in the background. */
    fun startBulk(files: File, job: BulkJob) {}

    /** The AI-cover button for a series' header; nothing where there is no such engine. */
    @Composable
    fun CoverArt(seriesUrl: String, title: String, author: String, genre: String, synopsis: String, onGenerated: () -> Unit) {
    }

    companion object {
        /** Nothing beyond the site. */
        val NONE: SeriesHost = object : SeriesHost {}
    }
}

val LocalSeriesHost = compositionLocalOf<SeriesHost> { SeriesHost.NONE }
