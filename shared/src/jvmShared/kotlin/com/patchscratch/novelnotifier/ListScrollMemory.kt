package com.patchscratch.novelnotifier

/**
 * Session-scoped scroll positions for list screens (Wayne, 2026-10-30:
 * "remember list position when navigating back from series page —
 * inconvenient to scroll all the way back in a large library"). Opening a
 * series replaces the list composable, and a `remember`-held state dies
 * with it; states keyed by list identity live here instead and survive the
 * round trip. LRU-capped so wandering through many lists can't grow it
 * unbounded; state objects are plain holders, safe to re-attach to a fresh
 * lazy layout on return.
 */
object ListScrollMemory {
    private const val MAX = 16
    private val grids = LinkedHashMap<String, androidx.compose.foundation.lazy.grid.LazyGridState>()
    private val lists = LinkedHashMap<String, androidx.compose.foundation.lazy.LazyListState>()

    fun grid(key: String): androidx.compose.foundation.lazy.grid.LazyGridState = synchronized(this) {
        grids.remove(key)?.let { grids[key] = it; return it }
        while (grids.size >= MAX) grids.remove(grids.keys.first())
        androidx.compose.foundation.lazy.grid.LazyGridState().also { grids[key] = it }
    }

    fun list(key: String): androidx.compose.foundation.lazy.LazyListState = synchronized(this) {
        lists.remove(key)?.let { lists[key] = it; return it }
        while (lists.size >= MAX) lists.remove(lists.keys.first())
        androidx.compose.foundation.lazy.LazyListState().also { lists[key] = it }
    }
}
