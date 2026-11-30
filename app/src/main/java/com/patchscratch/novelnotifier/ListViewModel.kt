package com.patchscratch.novelnotifier

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel

/**
 * The NU reading-list home's state on the phone: the shared [ListStateHolder]
 * behind a ViewModel, so it lives in the activity's store — surviving
 * rotation, ending with the app — as it always has. Every member forwards to
 * the holder; nothing else is here (Batch 7f).
 */
class ListViewModel private constructor(app: Application, val holder: ListStateHolder) :
    AndroidViewModel(app), ListState by holder {

    constructor(app: Application) : this(
        app,
        ListStateHolder(app.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE).store, app.filesDir)
    )

    override fun onCleared() {
        holder.close()
        super.onCleared()
    }
}
