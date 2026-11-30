package com.patchscratch.novelnotifier

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView

/**
 * A visible page on Android: a WebView in the layout, with JavaScript, DOM
 * storage and cookies on — the settings the login page, the site-page
 * editors and the Cloudflare pane always gave their own WebViews.
 */
@Composable
actual fun PlatformRememberVisiblePage(key: Any?): VisiblePage {
    val context = LocalContext.current
    val page = remember(key) { AndroidPage(WebView(context)) }
    // Released when the composition leaves, as the challenge pane always did.
    DisposableEffect(page) { onDispose { page.destroy() } }
    return page
}

@Composable
actual fun PlatformWebPane(page: VisiblePage, modifier: Modifier) {
    AndroidView(modifier = modifier, factory = { (page as AndroidPage).view })
}

/**
 * A WebView as a [WebSession]: one forwarding WebViewClient, whoever the
 * listener is — on screen through [PlatformWebPane], or headless behind
 * SiteClient (the app's AndroidWebPlatform makes its sessions from it).
 */
class AndroidPage(val view: WebView) : VisiblePage {

    override var listener: WebSession.Listener? = null

    init {
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
        view.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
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

    /** The WebView's own User-Agent unless a screen sets one — the challenge pane matches its scraper's. */
    override var userAgent: String
        get() = view.settings.userAgentString
        set(value) {
            view.settings.userAgentString = value
        }

    override fun cookies(url: String, callback: (String?) -> Unit) {
        callback(CookieManager.getInstance().getCookie(url))
    }

    override fun destroy() {
        view.destroy()
    }
}
