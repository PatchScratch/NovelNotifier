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
    val list = ListStateHolder(prefs, files)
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
