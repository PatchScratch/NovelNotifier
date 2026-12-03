package com.patchscratch.novelnotifier

import android.content.Context
import java.io.File

/** Android `Context` overloads forwarding to the shared `File`-based Syosetu cache helpers. */
fun saveSyosetuCategories(context: Context, cats: List<SyosetuCategory>) =
    saveSyosetuCategories(context.filesDir, cats)

fun loadSyosetuCategories(context: Context): List<SyosetuCategory> =
    loadSyosetuCategories(context.filesDir)

fun syosetuSeriesCacheFile(context: Context, ncode: String): File =
    syosetuSeriesCacheFile(context.filesDir, ncode)

fun saveSyosetuSeries(context: Context, novel: SyosetuNovel, toc: SyosetuToc) =
    saveSyosetuSeries(context.filesDir, novel, toc)

fun loadSyosetuSeries(
    context: Context,
    ncode: String,
    incomingUpdate: String,
    allowStale: Boolean = false
): SyosetuSeriesCache? =
    loadSyosetuSeries(context.filesDir, ncode, incomingUpdate, allowStale)

fun syosetuBookmarksFile(context: Context): File =
    syosetuBookmarksFile(context.filesDir)

fun saveSyosetuBookmarks(context: Context, bookmarks: List<SyosetuBookmark>) =
    saveSyosetuBookmarks(context.filesDir, bookmarks)

fun loadSyosetuBookmarks(context: Context): List<SyosetuBookmark> =
    loadSyosetuBookmarks(context.filesDir)
