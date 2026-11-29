package com.patchscratch.novelnotifier

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * SiteClient's platform on Android (Batch 6): one headless WebView per site,
 * driven from the main thread, sharing the app's cookie jar. Everything
 * above it — the queue, pacing and Cloudflare logic — is SiteClient's, in
 * :shared.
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
    override fun newSession(): WebSession = WebViewSession(WebView(appContext))
}

/** A WebView as SiteClient's browser: one forwarding WebViewClient, whoever the listener is. */
private class WebViewSession(private val view: WebView) : WebSession {

    override var listener: WebSession.Listener? = null

    init {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        // Same UA the screens use: Cloudflare fingerprints the UA, so the
        // shared scraper must not differ from what the user solves the
        // challenge with.
        view.settings.userAgentString = chromeMobileUserAgent(view.settings.userAgentString)
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                if (url != null) listener?.onPageStarted(url)
                super.onPageStarted(view, url, favicon)
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                if (url != null) listener?.onPageFinished(url)
            }

            override fun onReceivedError(
                view: WebView?,
                errorCode: Int,
                description: String?,
                failingUrl: String?
            ) {
                listener?.onError(errorCode, description)
            }

            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val target = request?.url?.toString() ?: return false
                val replacement = listener?.intercept(target)
                if (replacement != null && replacement != target) {
                    view?.loadUrl(replacement)
                    return true
                }
                return false // let the WebView load normally
            }
        }
    }

    override fun load(url: String) {
        view.loadUrl(url)
    }

    override fun evaluateJavascript(script: String, callback: (String?) -> Unit) {
        view.evaluateJavascript(script) { callback(it) }
    }

    override fun currentUrl(): String? = view.url

    override var userAgent: String
        get() = view.settings.userAgentString
        set(value) {
            view.settings.userAgentString = value
        }

    override fun destroy() {
        view.destroy()
    }
}
