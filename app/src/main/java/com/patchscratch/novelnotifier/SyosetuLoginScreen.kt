package com.patchscratch.novelnotifier

import android.webkit.CookieManager
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.launch

/**
 * Syosetu login: an in-app WebView over syosetu.com/login — credentials land
 * in the app's shared cookie jar (NOT the external browser), powering
 * bookmark-category sync.
 *
 * When is it done? The SITE says so, never the address bar: after every page
 * load this asks for the bookmark list exactly as the sync does
 * ([fetchSyosetuSessionPage]) and reports success only when it is answered
 * instead of bounced to /login/.
 *
 * It used to be "any syosetu.com page that is not under /login". A sign-in
 * can pass through several pages, and Syosetu's verification-code step —
 * /user2stepauth/input/authtoken/…/ — is on the site's own domain and NOT
 * under /login: the screen took the code prompt for success and closed
 * while the site was still waiting for the code, then the sync bounced and
 * the app reported "session expired" (S20+, 2026-11-29 — three tries, no
 * chance to type anything). The status line says what the page is
 * waiting for, so the screen can no longer fail silently.
 */
@Composable
fun SyosetuLoginScreen(
    onLoggedIn: () -> Unit,
    onCancel: () -> Unit
) {
    val scope = rememberCoroutineScope()
    // One check in flight at a time: a sign-in POST redirects through
    // several pages, each of which finishes here.
    var checking by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf("") }
    // A step that needs the user is information; a failure is not.
    var noteIsError by remember { mutableStateOf(false) }
    var currentUrl by remember { mutableStateOf("") }

    fun say(text: String, isError: Boolean) {
        note = text
        noteIsError = isError
    }

    /** Ask the site whether this session is a member's; close only on yes. */
    fun checkSession(manual: Boolean) {
        if (checking) return
        checking = true
        scope.launch {
            val page = fetchSyosetuSessionPage(SYOSETU_BOOKMARK_LIST_URL)
            checking = false
            if (!page.loginRequired && page.html.isNotBlank()) {
                onLoggedIn()
            } else if (manual) {
                say(t(
                    "Not signed in yet — finish signing in on the page below first.",
                    "まだログインできていません — 先に下のページでログインを完了してください。"
                ), isError = true)
            } else if (syosetuLoginPage(currentUrl) == SyosetuLoginPage.OTHER) {
                // Off the login form and off the code page, yet still a
                // guest: some other step of the flow is waiting.
                say(t(
                    "Still signed out — finish signing in on the page below.",
                    "まだログインしていません — 下のページでログインを完了してください。"
                ), isError = true)
            }
        }
    }

    BackHandler { onCancel() }

    Column(modifier = Modifier.fillMaxSize().screenInsets()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            Text(
                "Syosetu ログイン — sign in; the app closes this when done.",
                modifier = Modifier.weight(1f).padding(start = 8.dp),
                style = MaterialTheme.typography.bodySmall
            )
            // The override for a session the check cannot see: it asks the
            // site the same question instead of taking the tap's word.
            TextButton(onClick = { checkSession(manual = true) }) { Text("Done") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        if (note.isNotBlank()) {
            Text(
                note,
                style = MaterialTheme.typography.bodySmall,
                color = if (noteIsError) MaterialTheme.colorScheme.error
                else MaterialTheme.colorScheme.onSurface,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            )
        }
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                WebView(ctx).apply {
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    CookieManager.getInstance().setAcceptCookie(true)
                    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                    webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (url == null) return
                            currentUrl = url
                            DebugLog.log("SYOSETU", "login page finished: " + syosetuLoginUrlForLog(url))
                            // The code prompt is the step that needs the
                            // user: say so, and stay open for it.
                            if (syosetuLoginPage(url) == SyosetuLoginPage.VERIFICATION) {
                                say(t(
                                    "Syosetu sent a verification code — enter it on the page below.",
                                    "Syosetuから確認コードが送られています — 下のページに入力してください。"
                                ), isError = false)
                            }
                            checkSession(manual = false)
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: WebResourceRequest?,
                            error: WebResourceError?
                        ) {
                            // Sub-resource failures are noise; only the page
                            // itself failing leaves the user stuck.
                            if (request?.isForMainFrame != true) return
                            DebugLog.log(
                                "SYOSETU",
                                "login page error ${error?.errorCode} ${error?.description} at " +
                                    syosetuLoginUrlForLog(request.url.toString())
                            )
                            say(
                                t("Couldn't load the page", "ページを読み込めませんでした") +
                                    " (${error?.description ?: error?.errorCode ?: "?"})",
                                isError = true
                            )
                        }
                    }
                    loadUrl("https://syosetu.com/login/input/")
                }
            }
        )
    }
}
