package com.patchscratch.novelnotifier

import android.content.Context

/** Installs Android's `SharedPreferences("alp_viewer_toc")` backend into [AlpTocStore]. */
fun AlpTocStore.install(context: Context) {
    val prefs = context.applicationContext.getSharedPreferences("alp_viewer_toc", Context.MODE_PRIVATE)
    install(
        readAll = { prefs.all.mapNotNull { (k, v) -> v?.toString()?.let { k to it } }.toMap() },
        writeOne = { k, v -> prefs.edit().putString(k, v).apply() }
    )
}

/**
 * Auto-download catch-up (Wayne's rule 2026-10-19: "auto download
 * anything new offline"): after a bookshelf sync, any series whose episode
 * count grew AND that already has stored chapters (the per-series offline
 * opt-in marker) gets a bulk job covering the FULL episode list — the bulk
 * service skips stored URLs instantly, so only the new chapters fetch.
 */
internal suspend fun alpOfflineCatchUp(
    context: Context,
    before: List<AlpWork>,
    after: List<AlpWork>
) {
    val jobs = mutableListOf<BulkJob>()
    for (fresh in after) {
        val old = before.firstOrNull { it.id == fresh.id } ?: continue
        if (fresh.episodeCount <= old.episodeCount) continue
        if (EpubStore.storedChapters(context, fresh.url).isEmpty()) continue
        val detail = runCatching { parseAlpWorkPage(alpFetch(fresh.url)) }.getOrNull() ?: continue
        val ordered = applyAlpDispOrder(detail.episodes, AlpTocStore.forSeries(fresh.url))
        if (ordered.isEmpty()) continue
        DebugLog.log(
            "ALP",
            "offline catch-up: ${fresh.title} ${old.episodeCount}→${fresh.episodeCount}, enqueue ${ordered.size} episodes"
        )
        jobs.add(
            BulkJob(
                seriesTitle = fresh.title,
                seriesUrl = fresh.url,
                chapters = ordered.mapIndexed { i, ep ->
                    BulkChapter(ep.url, alpEpisodeLabel(ep.title, i + 1))
                },
                meta = null
            )
        )
    }
    if (jobs.isNotEmpty()) EpubBulkService.startMany(context, jobs)
}
