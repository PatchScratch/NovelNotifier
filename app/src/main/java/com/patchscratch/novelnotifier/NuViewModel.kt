package com.patchscratch.novelnotifier

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * NU-library state on the phone: the shared [NuStore] behind a ViewModel, so
 * it lives in the activity's store as it always has. Every member forwards to
 * the store; what stays here is the phone's own — the deep link that names a
 * series, and [AndroidNuHost]: the sync engine, the WebView cookies and the
 * scheduled checks (Batch 7f).
 */
class NuViewModel private constructor(app: Application, val store: NuStore) :
    AndroidViewModel(app), NuState by store {

    constructor(app: Application) : this(
        app,
        NuStore(
            app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE).store,
            app.filesDir,
            AndroidNuHost(app)
        )
    )

    /** Notification deep link: enough to construct the entry Novel; the
     *  detail screen loads everything else (lists, releases, cover) itself. */
    fun openFromNotification(link: MainActivity.SeriesDeepLink) {
        MainActivity.openSeriesRequested = null
        store.openSeries(link.title, link.chapter, link.url)
    }

    override fun onCleared() {
        store.close()
        super.onCleared()
    }
}

/** What the NU state needs from the phone: its sync engine, its cookies, its scheduled checks. */
private class AndroidNuHost(private val app: Application) : NuHost {
    /** A login arrived: a sync queue parked on a missing session resumes with the fresh one. */
    override suspend fun onSessionRestored() {
        if (withContext(Dispatchers.IO) { SyncQueue.pending(app) }.isNotEmpty()) {
            SyncEngineService.resume(app)
        }
    }

    override fun onSignedOut() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
    }

    override fun scheduleChecks(checkHours: Int) = scheduleUpdateChecks(app, checkHours)
}
