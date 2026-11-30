package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/**
 * A page on screen (Batch 7f): the browser behind the login page, the
 * site-page editors and the Cloudflare pane. It is a [WebSession] — the
 * same load, evaluate and listener the headless scraper has — plus the
 * cookies a request would carry, which is how the login page learns of a
 * sign-in. Android's is a visible WebView; the desktop's is the companion's
 * painted browser. The cookie jar is the app's, so a sign-in here is a
 * sign-in for every hidden session.
 */
interface VisiblePage : WebSession {
    /** The Cookie header a request to [url] would carry — null when it has none. */
    fun cookies(url: String, callback: (String?) -> Unit)
}

/**
 * A page for this composition. [key] starts a fresh one, as a new challenge
 * does; it is released when the composition leaves.
 */
@Composable
fun rememberVisiblePage(key: Any? = null): VisiblePage = PlatformRememberVisiblePage(key)

/** Draw [page] where it belongs in the layout. */
@Composable
fun WebPane(page: VisiblePage, modifier: Modifier = Modifier) = PlatformWebPane(page, modifier)

/** Each platform's page and the way it is drawn on screen. */
@Composable
expect fun PlatformRememberVisiblePage(key: Any?): VisiblePage

@Composable
expect fun PlatformWebPane(page: VisiblePage, modifier: Modifier)
