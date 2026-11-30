package com.patchscratch.novelnotifier

import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * AlphaPolis login (B4): the one place a browser is needed — a visible
 * WebView on the site's login page; every headless fetch elsewhere shares
 * the cookie jar this fills (premium chapters the account paid for flow
 * through the same episode_body POST).
 *
 * Login detection: the SITE decides, through the bookshelf. After each page
 * load this asks the question the sync asks — can the session read
 * /mypage/favorite? ([fetchAlpShelf]) — and reports success only on a
 * member's answer.
 *
 * The rule used to be "a cookie whose name contains `remember_` or
 * `session` exists". Guests are handed `alpl_v2_front_session` and
 * `XSRF-TOKEN` on their first page (checked against the live site,
 * 2026-11-29), so it fired before anyone typed anything: the screen
 * declared success and closed on a guest, and the app then sat on a
 * "logged in" flag no sync could ever honour.
 */
@Composable
fun AlphaPolisLoginScreen(
    onLoggedIn: () -> Unit,
    onCancel: () -> Unit,
    // The page to open; defaults to the login page. Pointing it at a
    // logged-in-only page doubles as a session viewer (already logged in
    // → the bookshelf check passes as soon as the page has loaded).
    startUrl: String = "https://www.alphapolis.co.jp/login"
) {
    val scope = rememberCoroutineScope()
    // One check in flight at a time: a login POST redirects through several
    // pages, and each of them finishes here.
    var checking by remember { mutableStateOf(false) }

    Column(modifier = Modifier.fillMaxSize().screenInsets()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = t("Log in to AlphaPolis", "アルファポリスにログイン"),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = onCancel) { Text(t("Cancel", "キャンセル")) }
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { context ->
                WebView(context).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (url == null || checking) return
                            checking = true
                            scope.launch {
                                val member = withContext(Dispatchers.IO) {
                                    fetchAlpShelf() is AlpShelf.Works
                                }
                                checking = false
                                if (member) onLoggedIn()
                            }
                        }
                    }
                    loadUrl(startUrl)
                }
            }
        )
    }
}
