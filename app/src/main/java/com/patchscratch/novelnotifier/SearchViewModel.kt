package com.patchscratch.novelnotifier

import android.app.Application
import androidx.lifecycle.AndroidViewModel

/**
 * The site search's state on the phone: the shared [SearchStateHolder]
 * behind a ViewModel, so it lives in the activity's store as it always has.
 * Every member forwards to the holder (Batch 7f).
 */
class SearchViewModel private constructor(app: Application, val holder: SearchStateHolder) :
    AndroidViewModel(app), SearchState by holder {

    constructor(app: Application) : this(app, SearchStateHolder())

    override fun onCleared() {
        holder.close()
        super.onCleared()
    }
}
