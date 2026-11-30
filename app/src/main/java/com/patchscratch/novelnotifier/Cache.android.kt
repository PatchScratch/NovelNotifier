package com.patchscratch.novelnotifier

import android.content.Context

/** The phone's door into the shared Cache.kt: the same names, a Context where
 *  the shared functions take the files root. One-line handovers, so no caller
 *  in the app changed when the functions moved (Batch 7f). */

fun moveTitleToList(context: Context, title: String, seriesUrl: String, listId: String, listName: String) =
    moveTitleToList(context.filesDir, title, seriesUrl, listId, listName)

fun loadListSnapshot(context: Context): ListSnapshot =
    loadListSnapshot(context.filesDir)

fun saveListSnapshot(context: Context, snapshot: ListSnapshot) =
    saveListSnapshot(context.filesDir, snapshot)

fun loadSeriesCache(context: Context, seriesUrl: String): Pair<SeriesPage, Int>? =
    loadSeriesCache(context.filesDir, seriesUrl)

fun seriesIsScribbleHosted(context: Context, seriesUrl: String): Boolean =
    seriesIsScribbleHosted(context.filesDir, seriesUrl)

fun saveSeriesCache(context: Context, seriesUrl: String, page: SeriesPage, loadedPage: Int) =
    saveSeriesCache(context.filesDir, seriesUrl, page, loadedPage)

fun cachedChapter(context: Context, seriesUrl: String): String =
    cachedChapter(context.filesDir, seriesUrl)

fun seriesNeedsRefresh(context: Context, novel: Novel): Boolean =
    seriesNeedsRefresh(context.filesDir, novel)

fun applyListChapter(context: Context, title: String, chapter: String) =
    applyListChapter(context.filesDir, title, chapter)

fun rssUpdatesToFetch(context: Context, rssNovels: List<Novel>): List<Novel> =
    rssUpdatesToFetch(context.filesDir, rssNovels)

fun listsToHydrate(context: Context, updateOff: Set<String>): List<ReadingList> =
    listsToHydrate(context.filesDir, updateOff)

fun missingCoverQueue(context: Context, coverCache: Map<String, String>, updateOff: Set<String>): List<Novel> =
    missingCoverQueue(context.filesDir, coverCache, updateOff)
