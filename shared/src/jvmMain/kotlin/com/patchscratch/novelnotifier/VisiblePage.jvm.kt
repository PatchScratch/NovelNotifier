package com.patchscratch.novelnotifier

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Who makes a visible page on the desktop, and who draws it: both are the
 * companion's (its painted browser, Batch 7f). A composition with neither
 * gets a page that goes nowhere and a pane that says so — never a crash in
 * a screen that cannot work yet.
 */
val LocalVisiblePageFactory = compositionLocalOf<(key: Any?) -> VisiblePage> { { _ -> NowherePage() } }

val LocalWebPaneHost = compositionLocalOf<(@Composable (VisiblePage, Modifier) -> Unit)?> { null }

@Composable
actual fun PlatformRememberVisiblePage(key: Any?): VisiblePage {
    val factory = LocalVisiblePageFactory.current
    val page = remember(factory, key) { factory(key) }
    // Released when the composition leaves.
    DisposableEffect(page) { onDispose { page.destroy() } }
    return page
}

@Composable
actual fun PlatformWebPane(page: VisiblePage, modifier: Modifier) {
    val host = LocalWebPaneHost.current
    if (host != null) {
        host(page, modifier)
    } else {
        Box(
            modifier.background(MaterialTheme.colorScheme.surfaceVariant),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "This page needs the embedded browser.",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.fillMaxWidth().padding(16.dp)
            )
        }
    }
}

/** The page a composition gets where no factory was provided, or the desktop's engine is not up yet: it loads nothing. */
class NowherePage : VisiblePage {
    override var listener: WebSession.Listener? = null
    override fun load(url: String) = DebugLog.log("PAGE", "no browser to show $url on")
    override fun evaluateJavascript(script: String, callback: (String?) -> Unit) = callback(null)
    override fun currentUrl(): String? = null
    override var userAgent: String = ""
    override fun cookies(url: String, callback: (String?) -> Unit) = callback(null)
    override fun destroy() {}
}
