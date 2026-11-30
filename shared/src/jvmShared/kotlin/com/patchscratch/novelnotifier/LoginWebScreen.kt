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
    DisposableEffect(page) {
        val listener = object : WebSession.Listener {
            override fun onPageFinished(url: String) {
                // Read on every page finish, as the form's redirects land.
                page.cookies("https://www.novelupdates.com") { cookies ->
                    // An answer that arrives after this screen left is nobody's.
                    if (page.listener === this && (cookies ?: "").contains("wordpress_logged_in")) {
                        onLoggedIn(cookies ?: "")
                    }
                }
            }
        }
        page.listener = listener
        page.load("https://www.novelupdates.com/login/")
        onDispose { page.listener = null }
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
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
        WebPane(page = page, modifier = Modifier.fillMaxSize())
    }
}
