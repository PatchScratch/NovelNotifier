package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Visible page of novelupdates.com/login/ — a WebView on the phone, the
 * companion's painted browser on the desktop (Batch 7f: through
 * [rememberVisiblePage]).
 * When the wordpress_logged_in cookie appears, we save it and close this screen.
 * Cookies are app-wide, so later hidden sessions are already logged in.
 */
@Composable
fun LoginWebScreen(
    onLoggedIn: (String) -> Unit,
    onCancel: () -> Unit
) {
    val page = rememberVisiblePage()
    fun checkCookies(listener: WebSession.Listener) {
        page.cookies("https://www.novelupdates.com/") { cookies ->
            val resolved = cookies?.takeIf { it.contains("wordpress_logged_in") }
                ?: SiteCookies.get("https://www.novelupdates.com/")
            if (page.listener === listener && (resolved ?: "").contains("wordpress_logged_in")) {
                onLoggedIn(resolved ?: "")
            }
        }
    }
    var activeListener: WebSession.Listener? = null
    DisposableEffect(page) {
        val listener = object : WebSession.Listener {
            override fun onPageFinished(url: String) {
                // Read on every page finish, as the form's redirects land.
                checkCookies(this)
            }
        }
        activeListener = listener
        page.listener = listener
        page.load("https://www.novelupdates.com/login/")
        onDispose {
            activeListener = null
            page.listener = null
        }
    }
    Column(modifier = Modifier.fillMaxSize().screenInsets()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Log in",
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.weight(1f)
            )
            TextButton(onClick = {
                val cookies = SiteCookies.get("https://www.novelupdates.com/")
                if ((cookies ?: "").contains("wordpress_logged_in")) {
                    onLoggedIn(cookies ?: "")
                } else {
                    activeListener?.let { checkCookies(it) }
                }
            }) { Text("I've signed in") }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        WebPane(page = page, modifier = Modifier.fillMaxSize())
    }
}
