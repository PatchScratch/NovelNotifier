package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState

/**
 * Back on the desktop (Batch 7f): the app gives one dispatcher to its root
 * and routes its back key to [back]. Handlers register while composed; the
 * one composed last — the screen on top — answers first, as on the phone.
 */
class BackDispatcher {
    private val handlers = mutableListOf<() -> Unit>()

    /** Run the top handler. False when none is registered — the app decides what back means then. */
    fun back(): Boolean {
        val handler = synchronized(handlers) { handlers.lastOrNull() } ?: return false
        if (handler == null) return false
        handler()
        return true
    }

    internal fun add(handler: () -> Unit) = synchronized(handlers) { handlers.add(handler) }
    internal fun remove(handler: () -> Unit) = synchronized(handlers) { handlers.remove(handler) }
}

/** The desktop app's dispatcher; a composition outside one has no back hook. */
val LocalBackDispatcher = compositionLocalOf<BackDispatcher?> { null }

@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    val dispatcher = LocalBackDispatcher.current
    val current by rememberUpdatedState(onBack)
    DisposableEffect(dispatcher, enabled) {
        val handler: () -> Unit = { current() }
        if (dispatcher != null && enabled) dispatcher.add(handler)
        onDispose { if (dispatcher != null && enabled) dispatcher.remove(handler) }
    }
}
