package com.patchscratch.novelnotifier

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel

/**
 * The series page's state on the phone: the shared [NovelDetailStateHolder]
 * behind a ViewModel, so it lives in the activity's store as it always has.
 * Every member forwards to the holder (Batch 7f).
 */
class NovelDetailViewModel private constructor(app: Application, val holder: NovelDetailStateHolder) :
    AndroidViewModel(app), NovelDetailState by holder {

    constructor(app: Application) : this(
        app,
        NovelDetailStateHolder(app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE).store, app.filesDir)
    )

    override fun onCleared() {
        holder.close()
        super.onCleared()
    }
}
