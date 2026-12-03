package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Flag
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
import com.patchscratch.novelnotifier.Categories
import com.patchscratch.novelnotifier.CategoryState
import com.patchscratch.novelnotifier.EpubServing
import com.patchscratch.novelnotifier.LocalCategory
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
    val series = state.local.series()
    val shelves = state.local.shelves()
    withContext(Dispatchers.Main) {
        state.localSeries = series
        state.localShelves = shelves
        // Nothing selected or shown that the library no longer has.
        val ids = series.map { it.id }.toSet()
        state.localSelection = state.localSelection.intersect(ids)
        val shelfIds = shelves.cats.map { it.id }.toSet()
        val filter = state.localFilter
        if (filter is Filter.Shelf && filter.id !in shelfIds) state.localFilter = Filter.All
    }
}, then = {
    // With nothing picked, the first series opens where the reader left it.
    if (openFirst && state.localSeriesPicked == null) state.localSeries.firstOrNull()?.let { openLocalSeries(state, it) }
})

/**
 * Change the library's shelves by [change] — one of the shared rules, which
 * takes the shelves as they are and returns them as they should be — off the
 * UI thread, then show them. A deleted shelf takes the rail off it.
 */
fun editLocalShelves(state: AppState, change: (CategoryState) -> CategoryState) {
    var kept: CategoryState? = null
    inBackground(state, work = { kept = state.local.setShelves(change(state.local.shelves())) }, then = {
        kept?.let { shelves ->
            state.localShelves = shelves
            val filter = state.localFilter
            if (filter is Filter.Shelf && shelves.cats.none { it.id == filter.id }) state.localFilter = Filter.All
        }
    })
}

/** The series the rail lists under its filter and its query (pure in-memory, as the phone's list is). */
fun visibleLocalSeries(state: AppState): List<LocalLibrary.Series> {
    val q = state.localQuery.trim().lowercase()
    return seriesUnder(state.localFilter, state.localSeries, state.localShelves).filter { s ->
        q.isEmpty() || s.name.lowercase().contains(q) ||
            s.volumes.any { it.title.lowercase().contains(q) || it.author.lowercase().contains(q) }
    }
}

/**
 * One sync with the paired phone (Batch 7d): its translations and lock
 * files and ours meet through the shared rules, and the status line says
 * what came of it. What it took shows at once — the open chapter is read
 * again, and the lock editor's fields reload on their own.
 */
fun syncNow(state: AppState) {
    val api = state.api ?: return
    inBackground(state, work = {
        val report = state.localSyncFor(api).sync(api::sync)
        state.message = "Sync: ${report.summary()}"
    }, then = {
        if (state.localBook != null) readLocalChapter(state, state.localIndex)
    })
}

/** Open a series: straight to its chapters when it is one volume, to its volumes when it is several. */
fun openLocalSeries(state: AppState, series: LocalLibrary.Series) {
    state.localSeriesPicked = series
    val only = series.volumes.singleOrNull()
    if (only != null) {
        state.localVolumes = null
        state.localBook = null
        state.localChapters = emptyList()
        state.localDoc = null
        openLocalBook(state, only)
    } else {
        state.localVolumes = series.volumes
        state.localBook = null
        state.localChapters = emptyList()
        state.localDoc = null
    }
}

/** The native folder chooser; the choice is kept in the config and scanned at once. */
fun chooseLocalFolder(state: AppState) {
    val chooser = JFileChooser().apply {
        fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
        isMultiSelectionEnabled = false
        dialogTitle = "Choose the folder of epubs"
    }
    if (chooser.showOpenDialog(null) != JFileChooser.APPROVE_OPTION) return
    val folder = chooser.selectedFile ?: return
    state.updateConfig { it.copy(libraryFolder = folder.absolutePath) }
    scanLocalLibrary(state, openFirst = true)
}

/** Pick a volume: its chapters load, then the chapter where the reader left it. */
fun openLocalBook(state: AppState, book: LocalLibrary.Book) = inBackground(state, work = {
    val chapters = state.local.chapters(book)
    withContext(Dispatchers.Main) {
        state.localBook = book
        state.localChapters = chapters
    }
}, then = {
    readLocalChapter(state, book.lastChapter.coerceIn(0, (state.localChapters.size - 1).coerceAtLeast(0)))
})

/** Show chapter [index] of the picked volume, and remember it as where the reader is. */
fun readLocalChapter(state: AppState, index: Int) {
    val book = state.localBook ?: return
    if (index !in state.localChapters.indices) return
    state.localIndex = index
    state.localEditing = null
    inBackground(state, work = {
        val doc = state.local.chapter(book, index)
        state.local.markRead(book, index)
        withContext(Dispatchers.Main) {
            state.localDoc = doc
            state.localBook = book.copy(lastChapter = index)
        }
    })
}

/**
 * Change the open chapter's translation by [change] — a correction, or
 * giving a paragraph back to the machine — off the UI thread, then show the
 * chapter as it reads now.
 */
fun editLocalTranslation(state: AppState, change: (LocalLibrary, LocalLibrary.Book, Int) -> Unit) {
    val book = state.localBook ?: return
    val index = state.localIndex
    inBackground(state, work = { change(state.local, book, index) }, then = { readLocalChapter(state, index) })
}

/** A chapter in reading order: each picture right before the paragraph the book anchors it to. */
private sealed interface ReadingBlock {
    /** An illustration, before the paragraph the book anchors it to. */
    data class Picture(val bitmap: ImageBitmap) : ReadingBlock
    /** A paragraph of the chapter's text, with its translation under it when the book has one. */
    data class Paragraph(val index: Int, val text: String, val translation: String?, val corrected: Boolean) : ReadingBlock
}

private fun readingBlocks(chapter: LocalLibrary.Chapter): List<ReadingBlock> = buildList {
    chapter.paragraphs.forEachIndexed { i, text ->
        chapter.images.filter { it.first == i }.forEach { add(ReadingBlock.Picture(it.second)) }
        add(ReadingBlock.Paragraph(i, text, chapter.translation?.getOrNull(i), chapter.edited.getOrNull(i) == true))
    }
    // A page of nothing but pictures — a cover page — shows them where they are anchored.
    if (chapter.paragraphs.isEmpty()) chapter.images.forEach { add(ReadingBlock.Picture(it.second)) }
}

/** A cover as a small tile; a book without one shows a blank tile. The cover is decoded once and kept. */
@Composable
private fun CoverTile(state: AppState, book: LocalLibrary.Book, width: Int, height: Int) {
    val cover by produceState<ImageBitmap?>(null, book.path) {
        value = withContext(Dispatchers.IO) { state.local.cover(book) }
    }
    Box(Modifier.size(width.dp, height.dp).background(MaterialTheme.colorScheme.surfaceVariant)) {
        cover?.let {
            Image(bitmap = it, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
    }
}

/** The name of the shelf a series sits on, or null when it sits on none. */
private fun CategoryState.shelfNameOf(seriesId: String): String? =
    assign[seriesId]?.let { id -> cats.firstOrNull { it.id == id }?.name }

/**
 * The rail's shelves, as the phone's drawer and the companion's own shelf
 * rail show them: All and Unshelved with their counts, every shelf with its
 * count and its rename and delete, and a new one to make.
 */
@Composable
private fun LocalShelfRail(state: AppState) {
    val shelves = state.localShelves
    var newShelf by remember { mutableStateOf(false) }
    var renameShelf by remember { mutableStateOf<LocalCategory?>(null) }
    var deleteShelf by remember { mutableStateOf<LocalCategory?>(null) }

    Text("Shelves", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(start = 8.dp, top = 4.dp))
    FilterRow("All series (${state.localSeries.size})", state.localFilter == Filter.All) {
        state.localFilter = Filter.All
    }
    FilterRow("Unshelved (${unshelved(state.localSeries, shelves)})", state.localFilter == Filter.Unshelved) {
        state.localFilter = Filter.Unshelved
    }
    shelves.cats.forEach { shelf ->
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            FilterRow(
                "${shelf.name} (${seriesOn(shelf.id, state.localSeries, shelves)})",
                state.localFilter == Filter.Shelf(shelf.id),
                Modifier.weight(1f)
            ) { state.localFilter = Filter.Shelf(shelf.id) }
            IconButton(onClick = { renameShelf = shelf }, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Filled.Edit, "Rename shelf", Modifier.size(14.dp))
            }
            IconButton(onClick = { deleteShelf = shelf }, modifier = Modifier.size(22.dp)) {
                Icon(Icons.Filled.Delete, "Delete shelf", Modifier.size(14.dp))
            }
        }
    }
    TextButton(onClick = { newShelf = true }) {
        Icon(Icons.Filled.Add, null, Modifier.size(16.dp)); Text(" New shelf", style = MaterialTheme.typography.bodySmall)
    }

    if (newShelf) {
        TextEditDialog("New shelf", "", confirmLabel = "Create", onConfirm = { name ->
            newShelf = false
            editLocalShelves(state) { Categories.add(it, name) }
        }, onDismiss = { newShelf = false })
    }
    renameShelf?.let { shelf ->
        TextEditDialog("Rename shelf", shelf.name, onConfirm = { name ->
            renameShelf = null
            editLocalShelves(state) { Categories.rename(it, shelf.id, name) }
        }, onDismiss = { renameShelf = null })
    }
    deleteShelf?.let { shelf ->
        ConfirmDialog(
            "Delete shelf \"${shelf.name}\"?",
            "Series on it fall back to Unshelved. No books are deleted.",
            danger = true,
            onConfirm = {
                val s = shelf; deleteShelf = null
                editLocalShelves(state) { Categories.delete(it, s.id) }
            },
            onDismiss = { deleteShelf = null }
        )
    }
}

/** The menu that moves the selected series to a shelf, or off theirs — the rail's bulk bar. */
@Composable
private fun BulkShelfMenu(state: AppState) {
    val shelves = state.localShelves
    var open by remember { mutableStateOf(false) }
    Box {
        Button(onClick = { open = true }, enabled = shelves.cats.isNotEmpty()) { Text("Move to shelf…") }
        DropdownMenu(open, { open = false }) {
            shelves.cats.forEach { shelf ->
                DropdownMenuItem(text = { Text(shelf.name) }, onClick = {
                    open = false
                    val ids = state.localSelection.toList()
                    editLocalShelves(state) { s -> ids.fold(s) { acc, id -> Categories.move(acc, id, shelf.id) } }
                })
            }
            DropdownMenuItem(text = { Text("Unshelve") }, onClick = {
                open = false
                val ids = state.localSelection.toList()
                editLocalShelves(state) { s -> ids.fold(s) { acc, id -> Categories.move(acc, id, null) } }
            })
        }
    }
}

/**
 * The series page's shelf button, as the phone's ⚑: it names the shelf the
 * series sits on, and its menu moves the series — to a shelf, off it, or to
 * a shelf made on the spot when there is none yet.
 */
@Composable
private fun ShelfMenu(state: AppState, series: LocalLibrary.Series) {
    val shelves = state.localShelves
    val current = shelves.shelfNameOf(series.id)
    var open by remember { mutableStateOf(false) }
    var newShelf by remember { mutableStateOf(false) }
    Box {
        TextButton(
            onClick = { open = true },
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
            modifier = Modifier.widthIn(max = 150.dp)
        ) {
            Icon(Icons.Filled.Flag, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.tertiary)
            Spacer(Modifier.width(4.dp))
            Text(
                current ?: "Shelf…", style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(open, { open = false }) {
            if (shelves.cats.isEmpty()) {
                DropdownMenuItem(text = { Text("New shelf…") }, onClick = { open = false; newShelf = true })
            }
            shelves.cats.forEach { shelf ->
                DropdownMenuItem(text = { Text(shelf.name) }, onClick = {
                    open = false
                    editLocalShelves(state) { Categories.move(it, series.id, shelf.id) }
                })
            }
            if (current != null) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Unshelve") }, onClick = {
                    open = false
                    editLocalShelves(state) { Categories.move(it, series.id, null) }
                })
            }
        }
    }
    if (newShelf) {
        TextEditDialog("New shelf", "", confirmLabel = "Create", onConfirm = { name ->
            newShelf = false
            // The series goes onto the shelf that was just made for it.
            editLocalShelves(state) { s ->
                val made = Categories.add(s, name)
                Categories.move(made, series.id, made.cats.last().id)
            }
        }, onDismiss = { newShelf = false })
    }
}

/**
 * The desktop's own library (Batch 7b): the shelves and the series the
 * chosen folder's books name, the volumes of the one picked (straight to its
 * chapters when it has but one), and a chapter in a scroll reader — the
 * phone's Local Library, to a degree, for a screen with a mouse.
 */
@Composable
fun LocalLibraryPane(state: AppState) {
    LaunchedEffect(state.config.libraryFolder) { scanLocalLibrary(state, openFirst = true) }
    val drawerState = androidx.compose.material3.rememberDrawerState(androidx.compose.material3.DrawerValue.Closed)
    val drawerScope = rememberCoroutineScope()
    var showSettings by remember { mutableStateOf(false) }
    var localSort by remember { mutableStateOf(LocalSort.TITLE_ASC) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    val switchSite: (String) -> Unit = { id ->
        drawerScope.launch { drawerState.close() }
        if (id == "local:this-computer") {
            state.nuView = false
            state.localView = true
        } else {
            state.activeSite = id
            state.nuView = true
            state.localView = false
        }
    }

    androidx.compose.material3.ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            androidx.compose.material3.ModalDrawerSheet {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("NovelNotifier", style = MaterialTheme.typography.titleMedium)
                    com.patchscratch.novelnotifier.SiteSwitcherChips(
                        activeSite = "local:this-computer",
                        onSwitchSite = switchSite,
                        localLibraries = listOf("this-computer" to "This computer"),
                        onNewLibrary = null
                    )
                    HorizontalDivider()
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            chooseLocalFolder(state)
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Choose folder…") }
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            scanLocalLibrary(state)
                        },
                        enabled = state.config.libraryFolder.isNotBlank(),
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Rescan library") }
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            state.localLocksFor = state.localSeriesPicked
                            state.localLocksOpen = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Translation files…") }
                    HorizontalDivider()
                    OutlinedButton(
                        onClick = {
                            drawerScope.launch { drawerState.close() }
                            showSettings = true
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Settings") }
                }
            }
        }
    ) {
    Column(Modifier.fillMaxSize()) {
        Surface(tonalElevation = 3.dp) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
            ) {
                androidx.compose.material3.IconButton(
                    onClick = { drawerScope.launch { drawerState.open() } }
                ) {
                    Text("☰", style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.width(4.dp))
                Text("This computer's library", style = MaterialTheme.typography.titleMedium, maxLines = 1)
                if (state.busy) {
                    Spacer(Modifier.width(8.dp))
                    CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                }
                // The folder and the status line share what is left and each
                // ellipsize: a long status (a sync names what it skipped) must
                // never push the buttons off the window.
                Text(
                    state.config.libraryFolder.ifBlank { "no folder chosen yet" },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.End,
                    modifier = Modifier.weight(0.35f).padding(horizontal = 12.dp)
                )
                Text(
                    state.message, style = MaterialTheme.typography.bodySmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(0.65f)
                )
                // Site switcher dropdown: switch directly between This computer, NU, Syosetu, Kakuyomu, and AlphaPolis.
                Box(Modifier.width(210.dp)) {
                    com.patchscratch.novelnotifier.SiteSwitcherChips(
                        activeSite = "local:this-computer",
                        onSwitchSite = { id ->
                            if (id == "local:this-computer") {
                                state.nuView = false
                                state.localView = true
                            } else {
                                state.activeSite = id
                                state.nuView = true
                                state.localView = false
                            }
                        },
                        localLibraries = listOf("this-computer" to "This computer"),
                        onNewLibrary = null
                    )
                }
                Spacer(Modifier.width(6.dp))
                // Translations meet the phone's only when asked for (Wayne's default: a manual "Sync now").
                if (state.api != null) {
                    OutlinedButton(onClick = { syncNow(state) }, enabled = !state.busy) { Text("Sync now") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { state.localView = false }) { Text("Phone") }
                } else {
                    OutlinedButton(onClick = { showSettings = true }) { Text("Settings") }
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
                // The lock files: the picked series' layer under the global one, or the global one alone.
                OutlinedButton(
                    onClick = { state.localLocksFor = state.localSeriesPicked; state.localLocksOpen = true },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                ) { Text("Translation files…") }
                LocalShelfRail(state)
                OutlinedTextField(
                    state.localQuery, { state.localQuery = it },
                    placeholder = { Text("Search this library") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)
                )
                Row(
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    LocalSort.entries.forEach { s ->
                        OutlinedButton(
                            onClick = { localSort = s },
                            enabled = localSort != s,
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 2.dp),
                            modifier = Modifier.weight(1f)
                        ) { Text(s.label, maxLines = 1, style = MaterialTheme.typography.labelSmall) }
                    }
                }
                // The bulk bar: shelf, merge (when ≥2 selected), or trash-first delete.
                if (state.localSelection.isNotEmpty()) {
                    Surface(tonalElevation = 4.dp) {
                        Column(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                                Text("${state.localSelection.size} selected", style = MaterialTheme.typography.labelLarge)
                                Spacer(Modifier.weight(1f))
                                BulkShelfMenu(state)
                                Spacer(Modifier.width(4.dp))
                                TextButton(onClick = { state.localSelection = emptySet() }) { Text("Clear") }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                if (state.localSelection.size >= 2) {
                                    OutlinedButton(
                                        onClick = { showMergeDialog = true },
                                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                        modifier = Modifier.weight(1f)
                                    ) { Text("Merge…") }
                                }
                                OutlinedButton(
                                    onClick = { showDeleteDialog = true },
                                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                                    modifier = Modifier.weight(1f)
                                ) { Text("Delete…") }
                            }
                        }
                    }
                }
                if (state.localSeries.isEmpty()) {
                    Text(
                        if (state.config.libraryFolder.isBlank()) "Choose a folder of epubs to begin."
                        else "No epubs there that could be opened.",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                val visible = remember(state.localSeries, state.localShelves, state.localFilter, state.localQuery, localSort) {
                    localSort.apply(visibleLocalSeries(state))
                }
                val shelves = state.localShelves
                LazyColumn(Modifier.weight(1f)) {
                    items(visible, key = { it.id }) { series ->
                        val picked = series.id == state.localSeriesPicked?.id
                        val first = series.volumes.first()
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                                .background(if (picked) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surface)
                        ) {
                            Checkbox(
                                checked = series.id in state.localSelection,
                                onCheckedChange = { on ->
                                    state.localSelection = if (on) state.localSelection + series.id else state.localSelection - series.id
                                },
                                modifier = Modifier.padding(start = 2.dp)
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                                    .clickable { openLocalSeries(state, series) }
                                    .padding(horizontal = 4.dp, vertical = 8.dp)
                            ) {
                                CoverTile(state, first, 44, 60)
                                Spacer(Modifier.width(12.dp))
                                Column {
                                    Text(series.name, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    val count = if (series.volumes.size == 1) "1 volume · ${first.chapters} chapters" else "${series.volumes.size} volumes"
                                    // The shelf leads the line: last, a long author or count cut it off.
                                    Text(
                                        listOfNotNull(
                                            shelves.shelfNameOf(series.id),
                                            series.volumes.firstOrNull { it.author.isNotBlank() }?.author,
                                            count
                                        ).joinToString(" · "),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1, overflow = TextOverflow.Ellipsis
                                    )
                                }
                            }
                        }
                    }
                }
            }

            val volumes = state.localVolumes
            val book = state.localBook
            val picked = state.localSeriesPicked
            if (picked == null) {
                Box(Modifier.weight(1f).fillMaxHeight(), contentAlignment = Alignment.Center) {
                    Text("Pick a series.", style = MaterialTheme.typography.bodyLarge)
                }
                return@Row
            }

            VerticalDivider()
            Column(Modifier.width(240.dp).fillMaxHeight()) {
                // The series' own row: its name and its shelf, as the phone's series page heads it.
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                    Text(
                        picked.name, style = MaterialTheme.typography.titleSmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(start = 12.dp, top = 10.dp, bottom = 10.dp)
                    )
                    ShelfMenu(state, picked)
                }
                when {
                    // a series of several volumes, before one is picked
                    book == null && volumes != null -> LazyColumn {
                        items(volumes.orEmpty(), key = { it.path }) { volume ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                                    .clickable { openLocalBook(state, volume) }
                                    .padding(horizontal = 12.dp, vertical = 6.dp)
                            ) {
                                CoverTile(state, volume, 28, 40)
                                Spacer(Modifier.width(10.dp))
                                Text(volume.title, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                            }
                        }
                    }
                    // a series of one volume while its chapters load: the header says which, that is all
                    book == null -> {}
                    else -> {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            // Back to the volumes of a series that has several.
                            if (volumes != null) {
                                TextButton(
                                    onClick = { state.localBook = null; state.localDoc = null; state.localChapters = emptyList() },
                                    contentPadding = PaddingValues(horizontal = 8.dp)
                                ) { Text("‹ Volumes") }
                            }
                            Text(
                                book.title, style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            )
                        }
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
                    TextButton(onClick = { readLocalChapter(state, state.localIndex - 1) }, enabled = book != null && state.localIndex > 0) { Text("‹ Previous") }
                    Text(if (book == null) "" else "${state.localIndex + 1} of $n", style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { readLocalChapter(state, state.localIndex + 1) }, enabled = book != null && state.localIndex < n - 1) { Text("Next ›") }
                }
                HorizontalDivider()
                val doc = state.localDoc
                if (doc == null) {
                    Text(
                        when {
                            book == null && volumes != null -> "Pick a volume."
                            book == null -> "Opening…"
                            else -> "This chapter could not be read."
                        },
                        style = MaterialTheme.typography.bodyLarge, modifier = Modifier.padding(24.dp)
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
                                    is ReadingBlock.Paragraph -> Column(Modifier.padding(bottom = 12.dp)) {
                                        Text(block.text, style = MaterialTheme.typography.bodyLarge.copy(lineHeight = 26.sp))
                                        // The translation under its paragraph, as the phone shows it; a click on it corrects it.
                                        block.translation?.let { translated ->
                                            Text(
                                                translated, style = MaterialTheme.typography.bodyMedium.copy(lineHeight = 22.sp),
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(top = 2.dp).clickable { state.localEditing = block.index }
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
    }
    }
    if (showMergeDialog) {
        val picked = state.localSeries.filter { it.id in state.localSelection }
        AlertDialog(
            onDismissRequest = { showMergeDialog = false },
            title = { Text("Merge ${picked.size} series into…") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        "Choose the target series. All volumes from the other selected series will move into it.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    picked.forEach { target ->
                        OutlinedButton(
                            onClick = {
                                val moved = state.local.mergeSeries(state.localSelection, target.id)
                                state.localSeries = state.local.series()
                                state.localShelves = state.local.shelves()
                                state.localSelection = emptySet()
                                state.message = "Merged $moved volume(s) into ${target.name}."
                                showMergeDialog = false
                            },
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(target.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = { showMergeDialog = false }) { Text("Cancel") } }
        )
    }
    if (showDeleteDialog) {
        val count = state.localSelection.size
        AlertDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = { Text("Remove $count series?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Nothing is permanently deleted here. Move to Trash puts the ePub files into .Trash (empty it in Settings), or Remove only keeps the files where they are.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedButton(
                        onClick = {
                            val (removed, failed) = state.local.removeSeries(state.localSelection, moveToTrash = true)
                            state.localSeries = state.local.series()
                            state.localShelves = state.local.shelves()
                            state.localSelection = emptySet()
                            state.message = if (failed > 0) "Moved $removed book(s) to Trash; $failed could not be moved and stayed." else "Moved $removed book(s) to Trash."
                            showDeleteDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Move to Trash") }
                    OutlinedButton(
                        onClick = {
                            val (removed, _) = state.local.removeSeries(state.localSelection, moveToTrash = false)
                            state.localSeries = state.local.series()
                            state.localShelves = state.local.shelves()
                            state.localSelection = emptySet()
                            state.message = "Removed $removed book(s) from library (files kept)."
                            showDeleteDialog = false
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) { Text("Remove from library only") }
                }
            },
            confirmButton = { TextButton(onClick = { showDeleteDialog = false }) { Text("Cancel") } }
        )
    }
    if (showSettings) DesktopSettingsDialog(state) { showSettings = false }
    if (state.localLocksOpen) LocalLockFilesEditor(state)
    state.localCompare?.let { LocalCompareDialog(state) }
    state.localEditing?.let { CorrectTranslationDialog(state, it) }
}

/**
 * Correct one translated paragraph: the phone's dialog. The original sits
 * above the field for reference; what is saved is marked as a hand edit and
 * stands through every later translation. "Use machine translation again"
 * lifts that mark, so the next translation may replace the paragraph.
 */
@Composable
private fun CorrectTranslationDialog(state: AppState, paragraph: Int) {
    val doc = state.localDoc ?: return
    val original = doc.paragraphs.getOrNull(paragraph).orEmpty()
    val corrected = doc.edited.getOrNull(paragraph) == true
    var text by remember(doc, paragraph) { mutableStateOf(doc.translation?.getOrNull(paragraph).orEmpty()) }
    AlertDialog(
        onDismissRequest = { state.localEditing = null },
        title = { Text("Correct translation") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (original.isNotBlank()) {
                    Text(
                        original, style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                }
                OutlinedTextField(
                    value = text, onValueChange = { text = it },
                    label = { Text("Your translation") },
                    minLines = 3, maxLines = 12, modifier = Modifier.fillMaxWidth()
                )
                Text(
                    "Saved corrections are kept when this chapter is translated again.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (corrected) {
                    TextButton(
                        onClick = {
                            state.localEditing = null
                            editLocalTranslation(state) { library, book, index -> library.useMachineTranslationAgain(book, index, paragraph) }
                        },
                        contentPadding = PaddingValues(0.dp)
                    ) { Text("Use machine translation again") }
                    // Lifting the mark changes nothing on screen yet — say so.
                    Text(
                        "Your correction stays until the chapter is next translated.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    state.localEditing = null
                    editLocalTranslation(state) { library, book, index -> library.correctTranslation(book, index, paragraph, text) }
                },
                enabled = text.isNotBlank()
            ) { Text("Save") }
        },
        dismissButton = { TextButton(onClick = { state.localEditing = null }) { Text("Cancel") } }
    )
}
