package com.patchscratch.novelnotifier

import java.io.File

/**
 * The NU screens' state on the desktop (Batch 7f): one set per app, made
 * once and handed to the composition through the three locals in
 * StateHolders.kt — the phone keeps the same holders in its ViewModel
 * store. The NU-wide store rides along (the home screen reads it through
 * its parameters). [close] ends them all.
 */
class NuHolders(prefs: KeyValueStore, files: File, host: NuHost = NuHost.NONE) {
    // No sync engine walks the series pages here yet, so the list holder
    // walks a synced list's stale series itself — at most once every three
    // hours: Scribble Hub series are blocked on the desktop as completely as
    // on the phone, without asking the site again needlessly.
    val list = ListStateHolder(prefs, files, walkSeriesPages = true)
    val detail = NovelDetailStateHolder(prefs, files)
    val search = SearchStateHolder()
    val nu = NuStore(prefs, files, host)

    fun close() {
        list.close()
        detail.close()
        search.close()
        nu.close()
    }
}
