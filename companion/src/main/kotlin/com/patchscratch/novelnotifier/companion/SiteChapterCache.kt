package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.ChapterExtract
import com.patchscratch.novelnotifier.SeriesNameIndex
import com.patchscratch.novelnotifier.TranslationEdits
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Atomic on-disk offline cache for extracted site chapters on Desktop.
 * Stored under `<home>/site_chapters/<seriesHash>/<chapterHash>.json` so
 * re-opening any previously read chapter loads instantly with zero network hits.
 */
object SiteChapterCache {
    private fun chapterFile(home: File, seriesUrl: String, chapterUrl: String): File {
        val sHash = SeriesNameIndex.hashOf(seriesUrl)
        val cHash = SeriesNameIndex.hashOf(chapterUrl)
        return File(File(File(home, "site_chapters"), sHash), "$cHash.json")
    }

    /** Loads a previously stored chapter extract, or returns `null` if not cached. */
    fun load(home: File, seriesUrl: String, chapterUrl: String): ChapterExtract? {
        val f = chapterFile(home, seriesUrl, chapterUrl)
        if (!f.isFile) return null
        return runCatching {
            val o = JSONObject(f.readText())
            val title = o.optString("title")
            val pArr = o.optJSONArray("paragraphs") ?: return null
            val paragraphs = (0 until pArr.length()).map { pArr.optString(it) }
            if (paragraphs.isEmpty()) return null
            val iArr = o.optJSONArray("images")
            val images = if (iArr != null) {
                (0 until iArr.length()).mapNotNull { i ->
                    val pair = iArr.optJSONArray(i) ?: return@mapNotNull null
                    pair.optInt(0) to pair.optString(1)
                }
            } else emptyList()
            ChapterExtract(title = title, paragraphs = paragraphs, images = images)
        }.getOrNull()
    }

    /** Atomically saves [extract] to the offline cache. */
    fun save(home: File, seriesUrl: String, chapterUrl: String, extract: ChapterExtract) {
        if (extract.paragraphs.isEmpty()) return
        runCatching {
            val f = chapterFile(home, seriesUrl, chapterUrl)
            f.parentFile?.mkdirs()
            val o = JSONObject()
                .put("title", extract.title)
                .put("paragraphs", JSONArray(extract.paragraphs))
                .put("images", JSONArray().apply {
                    extract.images.forEach { (idx, url) -> put(JSONArray().put(idx).put(url)) }
                })
                .put("savedAt", System.currentTimeMillis())
            TranslationEdits.writeTextAtomic(f, o.toString())
        }
    }
}
