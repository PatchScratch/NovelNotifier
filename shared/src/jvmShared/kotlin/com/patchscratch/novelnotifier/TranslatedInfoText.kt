package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp

/**
 * A piece of Japanese site info (synopsis, catchphrase, tag line) with its
 * English translation beneath, dimmed — the same visual contract as chapter
 * translations. Original always leads; the translation appears when the
 * site-info engine (Settings) provides one and never replaces the native
 * text (display-layer only, per the boundary rule).
 *
 * The engine comes from [LocalInfoTranslation]: on the phone ML Kit, as
 * before; where no engine is provided the original stands alone.
 */
@Composable
fun TranslatedInfoText(
    text: String,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    translatedColor: Color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
    modifier: Modifier = Modifier
) {
    val engine = LocalInfoTranslation.current
    var translation by remember(text) { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        translation = engine?.translate(text)
    }
    androidx.compose.foundation.layout.Column(modifier) {
        Text(text = text, style = style)
        if (!translation.isNullOrBlank() && translation != text) {
            Text(
                text = translation!!,
                style = style,
                color = translatedColor,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

/**
 * English-only hint line for Discover ranking rows: the Japanese title is
 * already displayed by the row, so this renders just the dimmed machine
 * translation underneath (ML Kit free/on-device by default). Nothing shows
 * when the engine is off or produces nothing.
 */
@Composable
fun TranslatedHint(
    text: String,
    style: TextStyle = MaterialTheme.typography.bodySmall,
    modifier: Modifier = Modifier
) {
    val engine = LocalInfoTranslation.current
    var translation by remember(text) { mutableStateOf<String?>(null) }
    LaunchedEffect(text) {
        if (engine == null) return@LaunchedEffect
        translation = engine.translate(text)
        // a fling-cancellation or transient miss gets two quiet retries —
        // blank rows otherwise stick until the row recomposes again
        var attempt = 0
        while (translation.isNullOrBlank() && attempt < 2) {
            kotlinx.coroutines.delay(1500)
            translation = engine.translate(text)
            attempt++
        }
    }
    if (!translation.isNullOrBlank() && translation != text) {
        Text(
            text = translation!!,
            style = style,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.68f),
            modifier = modifier
        )
    }
}


/**
 * One-line "still translating" caption for Discover lists — visible while
 * titles are queued through the (serialized) on-device engine, gone when
 * the queue drains. Turns silent lag into visible progress.
 */
@Composable
fun TranslatingCaption() {
    val pending = LocalInfoTranslation.current?.pending?.collectAsState()?.value ?: 0
    if (pending > 0) {
        Text(
            t("Translating titles… (", "タイトル翻訳中…（") + pending + t(" queued)", "件待ち") +
                " — ML Kit translates ~1–2/s",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.55f),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp)
        )
    }
}
