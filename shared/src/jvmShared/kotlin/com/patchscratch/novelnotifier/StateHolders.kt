package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf

/**
 * The NU screens' state, wherever it lives (Batch 7f). Each app provides
 * the three once, at its root: the phone gives its ViewModels — kept in the
 * activity's store, so they survive rotation and end with the app — and
 * the desktop gives its own holders (NuHolders). A screen asks for one by
 * name and never knows which.
 */
val LocalListState = compositionLocalOf<ListState> {
    error("LocalListState was not provided: the app's root composable provides the NU list state.")
}
val LocalNovelDetailState = compositionLocalOf<NovelDetailState> {
    error("LocalNovelDetailState was not provided: the app's root composable provides the series page state.")
}
val LocalSearchState = compositionLocalOf<SearchState> {
    error("LocalSearchState was not provided: the app's root composable provides the search state.")
}

@Composable
fun rememberListStateHolder(): ListState = LocalListState.current

@Composable
fun rememberNovelDetailStateHolder(): NovelDetailState = LocalNovelDetailState.current

@Composable
fun rememberSearchStateHolder(): SearchState = LocalSearchState.current
