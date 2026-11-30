package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.patchscratch.novelnotifier.EpubServing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import javax.swing.JFileChooser

/**
 * Run [work] off the UI thread with the busy mark up, and tell the UI what
 * came of it on the UI thread.
 */
private fun inBackground(state: AppState, work: suspend () -> Unit, then: suspend () -> Unit = {}) {
    state.busy = true
    CoroutineScope(Dispatchers.IO).launch {
        try {
            work()
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { state.message = "Library: ${e.message}" }
        } finally {
            withContext(Dispatchers.Main) {
                state.busy = false
                then()
            }
        }
    }
}

/** Scan the chosen folder for books the index does not hold yet, and list the index. */
fun scanLocalLibrary(state: AppState, openFirst: Boolean = false) = inBackground(state, work = {
    val folder = state.config.libraryFolder
    if (folder.isNotBlank() && File(folder).isDirectory) {
        val scan = state.local.scan(File(folder))
        if (scan.failed.isNotEmpty()) state.message = "Could not open: ${scan.failed.joinToString()}"
    }
    val books = state.local.books()
    withContext(Dispatchers.Main) { state.localBooks = books }
}, then = {
    // With one book picked, or none, the first book opens where it was left.
    if (openFirst && state.localBook == null) state.localBooks.firstOrNull()?.let { openLocalBook(state, it) }
})

fun chooseLocalFolder(state: AppState) {
    val chooser = JFileChooser().apply {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isMultiSelectionEnabled = false
        dialogTitle = "Choose the folder of epubs"
    }
    if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return
    val folder = chooser.selectedFile ?: return
    state.config = state.config.copy(libraryFolder = folder.absolutePath)
    CompanionConfig.save(state.config)
    scanLocalLibrary(state, openFirst = true)
}

fun openLocalBook(state: AppState, book: LocalLibrary.Book) = inBackground(state, work = {
    val chapters = state.local.chapters(book)
    withContext(Dispatchers.Main) {
        state.localBook = book
        state.localChapters = chapters
    }
}, then = {
    readLocalChapter(state, book.lastChapter.coerceIn(0, (state.localChapters.size - 1).coerceAtLeast(0)))
})

fun readLocalChapter(state: AppState, index: Int) {
    val book = state.localBook ?: return
    if (index !in state.localChapters.indices) return
    state.localIndex = index
    inBackground(state, work = {
        val doc = state.local.chapter(book, index)
        state.local.markRead(book, index)
        withContext(Dispatchers.Main) {
            state.localDoc = doc
            state.localBook = book.copy(lastChapter = index)
        }
    })
}

/** A chapter in reading order: each picture right before the paragraph the book anchors it to. */
private sealed interface ReadingBlock {
    data class Picture(val bitmap: ImageBitmap) : ReadingBlock
    data class Paragraph(val text: String) : ReadingBlock
}

private fun readingBlocks(chapter: LocalLibrary.Chapter): List<ReadingBlock> = buildList {
    chapter.paragraphs.forEachIndexed { i, text ->
        chapter.images.filter { it.first == i }.forEach { add(ReadingBlock.Picture(it.second)) }
        add(ReadingBlock.Paragraph(text))
    }
    // A page of nothing but pictures — a cover page — shows them where they are anchored.
    if (chapter.paragraphs.isEmpty()) chapter.images.forEach { add(ReadingBlock.Picture(it.second)) }
}

/**
 * The desktop's own library (Batch 7b): the books in the chosen folder, the
 * chapters of the one picked, and the chapter in a scroll reader — the
 * phone's Local Library, to a degree, for a screen with a mouse.
 */
@Composable
fun LocalLibraryPane(state: AppState) {
    LaunchedEffect(state.config.libraryFolder) { scanLocalLibrary(state, openFirst = true) }

    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                Text("This computer's library", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                if (state.busy) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                Text(
                    state.config.libraryFolder.ifBlank { "no folder chosen yet" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                    modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                )
                Text(state.message, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (state.api != null) {
                    TextButton(onClick = { state.localView = false }) { Text("Phone") }
                } else {
                    TextButton(onClick = { state.localView = false }) { Text("Pair a phone…") }
                }
            }
        }

        Row(Modifier.fillMaxSize()) {
            Column(Modifier.width(300.dp).fillMaxHeight()) {
                Row(Modifier.padding(8.dp)) {
                    OutlinedButton(onClick = { chooseLocalFolder(state) }) { Text("Choose folder…") }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { scanLocalLibrary(state) }, enabled = state.config.libraryFolder.isNotBlank()) {
                        Text("Rescan")
                    }
                }
                if (state.localBooks.isEmpty()) {
                    Text(
                        if (state.config.libraryFolder.isBlank()) "Choose a folder of epubs to begin."
                        else "No epubs there that could be opened.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                LazyColumn {
                    items(state.localBooks, key = { it.path }) { book ->
                        val picked = book.path == state.localBook?.path
                        // The cover is decoded once per book and kept; a book without one shows a blank.
                        val cover by produceState<ImageBitmap?>(null, book.path) {
                            value = withContext(Dispatchers.IO) { state.local.cover(book) }
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .background(if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                                .clickable { openLocalBook(state, book) }
                                .padding(horizontal = 12.dp, vertical = 8.dp)
                        ) {
                            Box(Modifier.size(44.dp, 60.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
                                cover?.let {
                                    Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                }
                            }
                            Spacer(Modifier.width(12.dp))
                            Column {
                                Text(book.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    listOfNotNull(book.author.takeIf { it.isNotBlank() }, "${book.chapters} chapters").joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1, overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }
                }
            }

            val book = state.localBook
            if (book == null) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Text("Pick a book.", style = MaterialTheme.typography.bodyLarge)
                }
                return@Row
            }

            VerticalDivider()
            Column(Modifier.width(240.dp).fillMaxHeight()) {
                Text(
                    book.title, style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                )
                LazyColumn {
                    itemsIndexed(state.localChapters, key = { i, entry -> "$i:${entry.second}" }) { i, (title, _) ->
                        Text(
                            title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (i == state.localIndex) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                            maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth()
                                .clickable { readLocalChapter(state, i) }
                                .padding(horizontal = 12.dp, vertical = 6.dp)
                        )
                    }
                }
            }

            VerticalDivider()
            Column(Modifier.weight(1f).fillMaxHeight()) {
                val n = state.localChapters.size
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)
                ) {
                    TextButton(onClick = { readLocalChapter(state, state.localIndex - 1) }, enabled = state.localIndex > 0) { Text("‹ Previous") }
                    Text("${state.localIndex + 1} of $n", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { readLocalChapter(state, state.localIndex + 1) }, enabled = state.localIndex < n - 1) { Text("Next ›") }
                }
                HorizontalDivider()
                val doc = state.localDoc
                if (doc == null) {
                    Text(
                        "This chapter could not be read.", style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.padding(24.dp)
                    )
                } else {
                    // Each chapter starts at its top.
                    val listState = rememberLazyListState()
                    LaunchedEffect(doc.href, state.localIndex) { listState.scrollToItem(0) }
                    val title = remember(doc) { EpubServing.titleOf(doc.text) }
                    val blocks = remember(doc) { readingBlocks(doc) }
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        // A picture keeps its own size until it is wider than the reader.
                        val room = maxWidth
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(horizontal = 32.dp, vertical = 20.dp)) {
                            item {
                                Text(
                                    title.ifBlank { state.localChapters.getOrNull(state.localIndex)?.first.orEmpty() },
                                    style = MaterialTheme.typography.headlineSmall, modifier = Modifier.padding(bottom = 16.dp)
                                )
                            }
                            items(blocks) { block ->
                                when (block) {
                                    is ReadingBlock.Picture -> Image(
                                        bitmap = block.bitmap, contentDescription = null, contentScale = ContentScale.Fit,
                                        modifier = Modifier.widthIn(max = room).heightIn(max = 640.dp).padding(bottom = 12.dp)
                                    )
                                    is ReadingBlock.Paragraph -> Text(
                                        block.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp),
                                        modifier = Modifier.padding(bottom = 12.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
