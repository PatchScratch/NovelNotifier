package org.readium.r2.shared.util

import org.readium.r2.shared.InternalReadiumApi

/**
 * A memory observer reacts to a device reclaiming memory by releasing unused resources.
 *
 * On Android the system reports memory pressure through ComponentCallbacks2 and
 * offers an adapter for it. A desktop JVM has no such callback, so the observer
 * keeps only the parts that do not depend on it; a host app can still call
 * [onTrimMemory] itself, for example from a MemoryPoolMXBean notification.
 */
@InternalReadiumApi
public interface MemoryObserver {

    /**
     * Level of memory trim.
     */
    public enum class Level {
        /**
         * The process has gone on to the LRU list. This is a good opportunity to clean up resources
         * that can efficiently and quickly be re-built if the user returns to the app.
         */
        Background,

        /**
         * The process had been showing a user interface, and is no longer doing so. Large
         * allocations with the UI should be released at this point to allow memory to be better
         * managed.
         */
        UiHidden,
    }

    /**
     * Called when memory needs to be freed.
     *
     * Release unused resources according to the level.
     */
    public fun onTrimMemory(level: Level)
}
