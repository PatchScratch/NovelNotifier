package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import java.io.File
import kotlinx.coroutines.flow.StateFlow

/**
 * System back as a composable (Batch 7f): the phone's back gesture and the
 * companion's back key both arrive here, and whichever enabled handler was
 * composed last — the screen on top — handles it first.
 */
@Composable
fun AppBackHandler(enabled: Boolean = true, onBack: () -> Unit) = PlatformBackHandler(enabled, onBack)

/** Each platform's own back hook: Android's activity BackHandler, the desktop's dispatcher. */
@Composable
expect fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit)

/**
 * The files root — the phone's filesDir, the companion's home directory —
 * for the shared screens' own file reads. Each app provides it once, at its
 * root, where the store helpers' callers hand the same directory in.
 */
val LocalFiles = compositionLocalOf<File> {
    error("LocalFiles was not provided: the app's root composable provides the files root.")
}

/** The app's key/value store ("novel_prefs" on the phone), for the shared screens' preference reads. */
val LocalPrefs = compositionLocalOf<KeyValueStore> {
    error("LocalPrefs was not provided: the app's root composable provides its key/value store.")
}

/**
 * The engine that translates Japanese site info (synopses, titles) for the
 * translated-info composables. The phone provides ML Kit through its
 * MetadataTranslator; a platform without one shows the original only.
 */
interface InfoTranslation {
    /** The English for [text], or null when the engine is off or has nothing. */
    suspend fun translate(text: String): String?

    /** Titles still queued — the "still translating" caption's count. */
    val pending: StateFlow<Int>
}

/** Null, or the app's engine; provided once at the root. */
val LocalInfoTranslation = compositionLocalOf<InfoTranslation?> { null }
