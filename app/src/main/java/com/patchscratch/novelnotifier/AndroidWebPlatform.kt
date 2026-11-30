package com.patchscratch.novelnotifier

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.WebView

/**
 * SiteClient's platform on Android (Batch 6): one headless WebView per site,
 * driven from the main thread, sharing the app's cookie jar. Everything
 * above it — the queue, pacing and Cloudflare logic — is SiteClient's, in
 * :shared.
 *
 * The WebView itself is the shared AndroidPage since Batch 7f — the same
 * class the visible screens draw — made headless only by never being put in
 * a layout.
 */
class AndroidWebPlatform(context: Context) : WebPlatform {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())

    override fun post(block: () -> Unit) {
        mainHandler.post(block)
    }

    override fun postDelayed(delayMs: Long, block: () -> Unit) {
        mainHandler.postDelayed(block, delayMs)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun newSession(): WebSession = AndroidPage(WebView(appContext)).also { page ->
        // Same UA the challenge pane uses: Cloudflare fingerprints the UA, so
        // the shared scraper must not differ from what the user solves the
        // challenge with.
        page.userAgent = chromeMobileUserAgent(page.userAgent)
    }
}
