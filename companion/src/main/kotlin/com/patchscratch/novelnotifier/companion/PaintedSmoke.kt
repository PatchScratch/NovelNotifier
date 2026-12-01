package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.rememberVisiblePage
import com.patchscratch.novelnotifier.unwrapJsResult
import kotlinx.coroutines.delay

/**
 * A development check of the painted page, composed when the app starts with
 * `-Dnovelnotifier.paintedSmoke=<url>`: one page on screen under a bar of
 * the app's own — the scale buttons, a menu, and what the page reports (its
 * focus, an input's value, its scroll, its devicePixelRatio) — so a person at
 * the window can click, type and scroll and read the result. The report comes
 * from a `window.__probe()` the page defines; a page without one reports
 * nothing. Not a user's screen: a verification launch only.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PaintedSmoke(url: String) {
    val page = rememberVisiblePage()
    // 0 = the app's own density (it follows the desktop); else a fixed scale, as the Size menu offers.
    var scale by remember { mutableStateOf(0f) }
    val system = LocalDensity.current
    val density = if (scale > 0f) Density(scale, system.fontScale) else system
    var report by remember { mutableStateOf("") }
    var menu by remember { mutableStateOf(false) }

    DisposableEffect(page) {
        page.load(url)
        onDispose { page.listener = null }
    }
    LaunchedEffect(page) {
        var last = ""
        while (true) {
            delay(500)
            page.evaluateJavascript("window.__probe ? JSON.stringify(window.__probe()) : null") { raw ->
                val text = unwrapJsResult(raw ?: "null")
                report = text
                if (text != last) DebugLog.log("PAINTED-SMOKE", text)
                last = text
            }
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("Painted page — a development check") },
                actions = {
                    TextButton(onClick = { scale = 1.0f }) { Text("100%") }
                    TextButton(onClick = { scale = 1.5f }) { Text("150%") }
                    TextButton(onClick = { scale = 2.0f }) { Text("200%") }
                    TextButton(onClick = { scale = 0f }) { Text("App") }
                    Box {
                        TextButton(onClick = { menu = true }) { Text("Menu") }
                        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                            listOf("An item over the page", "Another").forEach { label ->
                                DropdownMenuItem(text = { Text(label) }, onClick = { menu = false })
                            }
                        }
                    }
                }
            )
        }
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            CompositionLocalProvider(LocalDensity provides density) {
                PaintedPage(page, Modifier.fillMaxSize())
            }
            Surface(
                color = Color(0xCC101820),
                contentColor = Color(0xFFB6F2C6),
                modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth()
            ) {
                Text(
                    text = report,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)
                )
            }
        }
    }
}

