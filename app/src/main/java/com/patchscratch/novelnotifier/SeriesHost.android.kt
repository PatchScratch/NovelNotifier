package com.patchscratch.novelnotifier

import android.content.Context
import androidx.compose.runtime.Composable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The phone's series-page host: chapters held offline in EpubStore,
 * downloads run by EpubBulkService, covers painted by GenerateCoverButton —
 * the calls the series screen made itself before it moved into the shared
 * module (Batch 7f).
 */
class AndroidSeriesHost(private val context: Context) : SeriesHost {
    override val holdsChapters: Boolean = true

    override suspend fun storedChapters(files: File, seriesUrl: String): List<StoredChapter> =
        withContext(Dispatchers.IO) {
            EpubStore.readAllStoredDocs(context, seriesUrl).map {
                StoredChapter(it.url, it.label, !it.translation.isNullOrEmpty())
            }
        }

    override suspend fun deleteStored(files: File, seriesUrl: String) {
        withContext(Dispatchers.IO) { EpubStore.deleteSeries(context, seriesUrl) }
    }

    override fun startBulk(files: File, job: BulkJob) = EpubBulkService.start(context, job)

    @Composable
    override fun CoverArt(
        seriesUrl: String,
        title: String,
        author: String,
        genre: String,
        synopsis: String,
        onGenerated: () -> Unit
    ) = GenerateCoverButton(context, seriesUrl, title, author, genre, synopsis, onGenerated)
}
