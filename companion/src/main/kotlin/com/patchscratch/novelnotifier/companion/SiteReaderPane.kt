package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.patchscratch.novelnotifier.AppBackHandler
import com.patchscratch.novelnotifier.ChapterExtract
import com.patchscratch.novelnotifier.CoverImage
import com.patchscratch.novelnotifier.LocalFiles
import com.patchscratch.novelnotifier.LocalPrefs
import com.patchscratch.novelnotifier.READER_VIEW_TEXT
import com.patchscratch.novelnotifier.READER_VIEW_WEB
import com.patchscratch.novelnotifier.Release
import com.patchscratch.novelnotifier.SiteChapterExtractor
import com.patchscratch.novelnotifier.SiteReaderTarget
import com.patchscratch.novelnotifier.WebPane
import com.patchscratch.novelnotifier.loadReaderFontSize
import com.patchscratch.novelnotifier.loadReaderSerif
import com.patchscratch.novelnotifier.loadReaderTheme
import com.patchscratch.novelnotifier.loadReaderView
import com.patchscratch.novelnotifier.rememberVisiblePage
import com.patchscratch.novelnotifier.saveReaderFontSize
import com.patchscratch.novelnotifier.saveReaderSerif
import com.patchscratch.novelnotifier.saveReaderTheme
import com.patchscratch.novelnotifier.saveReaderView
import java.awt.Desktop
import java.net.URI

/**
 * Desktop site reader for web-novel chapters (Novel Updates first): extracts
 * clean chapter text via [SiteChapterExtractor] over a [rememberVisiblePage]
 * JCEF session, and falls back to rendering the live page in [WebPane] while
 * loading, during Cloudflare checks, on image-only chapters, or when the user
 * switches to Web view.
 */
@Composable
fun SiteReaderPane(
    target: SiteReaderTarget,
    onMarkRead: (Release) -> Unit,
    onBack: () -> Unit,
    headlessLoader: (suspend (Release) -> ChapterExtract?)? = null
) {
    val files = LocalFiles.current
    val prefs = LocalPrefs.current
    val scope = rememberCoroutineScope()

    var index by remember(target) {
        mutableIntStateOf(target.startIndex.coerceIn(0, maxOf(0, target.chapters.lastIndex)))
    }
    val chapter = target.chapters.getOrNull(index)

    var viewMode by remember {
        mutableStateOf(
            loadReaderView(prefs).let { if (it == READER_VIEW_WEB) READER_VIEW_WEB else READER_VIEW_TEXT }
        )
    }
    var readerTheme by remember { mutableStateOf(loadReaderTheme(prefs)) }
    var serif by remember { mutableStateOf(loadReaderSerif(prefs)) }
    var fontSize by remember { mutableIntStateOf(loadReaderFontSize(prefs)) }
    var displayOpen by remember { mutableStateOf(false) }
    var chaptersOpen by remember { mutableStateOf(false) }

    val page = rememberVisiblePage("site-reader:${target.seriesUrl}")
    val extractor = remember(page, target.seriesUrl) {
        SiteChapterExtractor(page, files, target.seriesTitle, target.seriesUrl, scope)
    }
    DisposableEffect(extractor) {
        onDispose { extractor.close() }
    }
    val extractState by extractor.state.collectAsState()
    var headlessExtract by remember(target.seriesUrl, index) { mutableStateOf<ChapterExtract?>(null) }
    var headlessBusy by remember(target.seriesUrl, index) { mutableStateOf(false) }

    LaunchedEffect(extractor, index, headlessLoader) {
        headlessExtract = null
        if (chapter == null) return@LaunchedEffect
        if (headlessLoader != null) {
            headlessBusy = true
            val direct = runCatching { kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { headlessLoader(chapter) } }.getOrNull()
            headlessBusy = false
            if (direct != null && direct.paragraphs.isNotEmpty()) {
                headlessExtract = direct
                return@LaunchedEffect
            }
        }
        extractor.load(chapter)
    }

    AppBackHandler { onBack() }

    val activeExtract = headlessExtract ?: (extractState as? SiteChapterExtractor.State.Extracted)?.chapter
    val showText = viewMode == READER_VIEW_TEXT && activeExtract != null

    Column(Modifier.fillMaxSize()) {
        // Top toolbar
        Surface(tonalElevation = 3.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                OutlinedButton(onClick = onBack) { Text("← Back") }
                Column(Modifier.weight(1f).padding(horizontal = 8.dp)) {
                    Text(
                        target.seriesTitle,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        chapter?.let { "${it.chapter}${if (it.group.isNotBlank()) " · ${it.group}" else ""}" } ?: "",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (chapter != null) {
                    OutlinedButton(onClick = { onMarkRead(chapter) }) { Text("Mark read") }
                }
                OutlinedButton(onClick = {
                    val next = if (viewMode == READER_VIEW_TEXT) READER_VIEW_WEB else READER_VIEW_TEXT
                    viewMode = next
                    saveReaderView(prefs, next)
                }) {
                    Text(if (viewMode == READER_VIEW_TEXT) "Web view" else "Text view")
                }
                OutlinedButton(onClick = { extractor.retryExtract() }) { Text("Retry") }
                Box {
                    OutlinedButton(onClick = { displayOpen = true }) { Text("Display") }
                    DropdownMenu(expanded = displayOpen, onDismissRequest = { displayOpen = false }) {
                        listOf("sepia" to "Sepia", "light" to "Light", "dark" to "Dark").forEach { (key, label) ->
                            DropdownMenuItem(
                                text = { Text((if (readerTheme == key) "✓ " else "   ") + label) },
                                onClick = {
                                    readerTheme = key
                                    saveReaderTheme(prefs, key)
                                    displayOpen = false
                                }
                            )
                        }
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = { Text(if (serif) "Font: Serif (switch to Sans)" else "Font: Sans (switch to Serif)") },
                            onClick = {
                                serif = !serif
                                saveReaderSerif(prefs, serif)
                                displayOpen = false
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Font size + (${fontSize}pt)") },
                            onClick = {
                                fontSize = (fontSize + 1).coerceAtMost(28)
                                saveReaderFontSize(prefs, fontSize)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("Font size − (${fontSize}pt)") },
                            onClick = {
                                fontSize = (fontSize - 1).coerceAtLeast(12)
                                saveReaderFontSize(prefs, fontSize)
                            }
                        )
                    }
                }
                OutlinedButton(onClick = { chaptersOpen = true }) { Text("Chapters") }
                val openUrl = when (val st = extractState) {
                    is SiteChapterExtractor.State.Extracted -> st.resolvedUrl
                    is SiteChapterExtractor.State.Fallback -> st.url
                    is SiteChapterExtractor.State.Cloudflare -> st.url
                    is SiteChapterExtractor.State.Loading -> st.url
                    is SiteChapterExtractor.State.Prohibited -> st.url
                }.ifBlank { chapter?.url.orEmpty() }
                if (openUrl.startsWith("http")) {
                    OutlinedButton(onClick = { openInBrowser(openUrl) }) { Text("Open in browser") }
                }
            }
        }

        // Main reading surface
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                extractState is SiteChapterExtractor.State.Prohibited -> {
                    val p = extractState as SiteChapterExtractor.State.Prohibited
                    Column(
                        Modifier.fillMaxSize().padding(32.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            "${p.host} cannot be read inside the app.",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Spacer(Modifier.height(12.dp))
                        OutlinedButton(onClick = { openInBrowser(p.url) }) { Text("Open in browser") }
                    }
                }

                showText && activeExtract != null -> {
                    ExtractedTextView(
                        extract = activeExtract,
                        fallbackTitle = chapter?.chapter.orEmpty(),
                        themeKey = readerTheme,
                        serif = serif,
                        fontSize = fontSize
                    )
                }

                else -> {
                    Column(Modifier.fillMaxSize()) {
                        ReaderStatusBanner(extractState)
                        WebPane(page = page, modifier = Modifier.weight(1f).fillMaxWidth())
                    }
                }
            }
        }

        // Bottom Prev / Next bar
        Surface(tonalElevation = 3.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                OutlinedButton(
                    onClick = { if (index > 0) index-- },
                    enabled = index > 0
                ) { Text("‹ Prev") }
                Text(
                    "${index + 1} / ${target.chapters.size}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = { if (index < target.chapters.lastIndex) index++ },
                    enabled = index < target.chapters.lastIndex
                ) { Text("Next ›") }
            }
        }
    }

    if (chaptersOpen) {
        AlertDialog(
            onDismissRequest = { chaptersOpen = false },
            title = { Text("Chapters (${target.chapters.size})") },
            text = {
                LazyColumn(Modifier.fillMaxWidth().height(420.dp)) {
                    itemsIndexed(target.chapters) { i, rel ->
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .clickable {
                                    index = i
                                    chaptersOpen = false
                                }
                                .padding(horizontal = 8.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                (if (i == index) "▶ " else "") + rel.chapter,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (i == index) FontWeight.Bold else FontWeight.Normal,
                                modifier = Modifier.weight(1f)
                            )
                            if (rel.group.isNotBlank()) {
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    rel.group,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { chaptersOpen = false }) { Text("Close") } }
        )
    }
}

/** Slim banner above the live web pane explaining why the website is shown. */
@Composable
private fun ReaderStatusBanner(state: SiteChapterExtractor.State) {
    val (text, spinner) = when (state) {
        is SiteChapterExtractor.State.Loading -> "Loading chapter…" to true
        is SiteChapterExtractor.State.Cloudflare -> "Cloudflare check — complete it below and the chapter will extract automatically." to true
        is SiteChapterExtractor.State.Fallback -> state.reason to false
        else -> return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceVariant, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
        ) {
            if (spinner) {
                CircularProgressIndicator(Modifier.width(14.dp).height(14.dp), strokeWidth = 2.dp)
                Spacer(Modifier.width(8.dp))
            }
            Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** Themed native Compose scroll surface for an extracted chapter's text and inline images. */
@Composable
private fun ExtractedTextView(
    extract: ChapterExtract,
    fallbackTitle: String,
    themeKey: String,
    serif: Boolean,
    fontSize: Int
) {
    val (bg, fg) = when (themeKey) {
        "sepia" -> Color(0xFFF4ECD8) to Color(0xFF3B2F23)
        "light" -> Color(0xFFFFFFFF) to Color(0xFF1A1A1A)
        else -> Color(0xFF121412) to Color(0xFFE0E2DA)
    }
    val family = if (serif) FontFamily.Serif else FontFamily.SansSerif
    val imagesByPara = remember(extract) { extract.images.groupBy({ it.first }, { it.second }) }
    val scroll = rememberScrollState()

    Box(
        Modifier.fillMaxSize().background(bg),
        contentAlignment = Alignment.TopCenter
    ) {
        Column(
            Modifier
                .widthIn(max = 760.dp)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .padding(horizontal = 32.dp, vertical = 28.dp)
        ) {
            Text(
                extract.title.ifBlank { fallbackTitle },
                color = fg,
                fontFamily = family,
                fontSize = (fontSize + 5).sp,
                fontWeight = FontWeight.SemiBold,
                lineHeight = ((fontSize + 5) * 1.35f).sp,
                modifier = Modifier.padding(bottom = 20.dp)
            )
            extract.paragraphs.forEachIndexed { i, para ->
                Text(
                    para,
                    color = fg,
                    fontFamily = family,
                    fontSize = fontSize.sp,
                    lineHeight = (fontSize * 1.65f).sp,
                    modifier = Modifier.padding(bottom = 14.dp)
                )
                imagesByPara[i]?.forEach { url ->
                    CoverImage(
                        model = url,
                        contentScale = ContentScale.FillWidth,
                        modifier = Modifier.fillMaxWidth().padding(bottom = 16.dp)
                    )
                }
            }
        }
    }
}

/** Open [url] in the desktop's default web browser. */
private fun openInBrowser(url: String) {
    runCatching {
        if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
            Desktop.getDesktop().browse(URI(url))
        }
    }
}
