package com.patchscratch.novelnotifier

import android.content.Context
import android.content.SharedPreferences

/** Android `Context` / `SharedPreferences` overloads forwarding to shared Kakuyomu helpers. */
fun saveKakuyomuDetail(context: Context, d: KakuyomuWorkDetail) =
    saveKakuyomuDetail(context.filesDir, d)

fun loadKakuyomuDetail(context: Context, workId: String): KakuyomuWorkDetail? =
    loadKakuyomuDetail(context.filesDir, workId)

fun loadKakuyomuBookmarks(prefs: SharedPreferences): List<KakuyomuWork> =
    loadKakuyomuBookmarks(prefs.store)

fun saveKakuyomuBookmarks(prefs: SharedPreferences, works: List<KakuyomuWork>) =
    saveKakuyomuBookmarks(prefs.store, works)
