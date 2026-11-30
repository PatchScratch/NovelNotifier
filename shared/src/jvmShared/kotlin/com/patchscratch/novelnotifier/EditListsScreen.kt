package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Full site page on screen so the user can create/rename things on the
 * site itself (NU reading lists, Syosetu 分類 via /favnovelmain/editcategory/)
 * — a WebView on the phone, the companion's painted browser on the desktop
 * (Batch 7f: through [rememberVisiblePage]).
 * We do not scrape here — Done just closes. The next refresh picks up site changes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditListsScreen(
    url: String = "https://www.novelupdates.com/reading-list/",
    title: String = "Edit Lists",
    onBack: () -> Unit
) {
    // Keyed by the URL: another page starts another browser, as the route always did.
    val page = rememberVisiblePage(url)
    DisposableEffect(page) {
        page.load(url)
        onDispose { page.listener = null }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
            }
        },
        bottomBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                TextButton(onClick = onBack, modifier = Modifier.fillMaxWidth()) { Text("Done") }
            }
        }
    ) { innerPadding ->
        WebPane(
            page = page,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        )
    }
}
