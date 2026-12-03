package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import com.patchscratch.novelnotifier.BackDispatcher
import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.JsonPrefs
import com.patchscratch.novelnotifier.KeyValueStore
import com.patchscratch.novelnotifier.LocalBackDispatcher
import com.patchscratch.novelnotifier.LocalFiles
import com.patchscratch.novelnotifier.LocalListState
import com.patchscratch.novelnotifier.LocalNovelDetailState
import com.patchscratch.novelnotifier.LocalPrefs
import com.patchscratch.novelnotifier.LocalSearchState
import com.patchscratch.novelnotifier.LocalVisiblePageFactory
import com.patchscratch.novelnotifier.LocalNuSync
import com.patchscratch.novelnotifier.NuHolders
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.type
import com.patchscratch.novelnotifier.LocalWebPaneHost
import com.patchscratch.novelnotifier.NowherePage
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.File
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import kotlin.math.max
import kotlin.math.min
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import org.jetbrains.skia.Image
import java.text.SimpleDateFormat
import java.util.Date

/**
 * NovelNotifier desktop companion — pre-release.
 *
 * MANAGEMENT-FIRST (Wayne's desktop vision, 2026-10-31): the phone is the
 * source of truth; this app is a big-screen remote control for shelves,
 * series grouping and merging. Every mutation goes through the phone's
 * /api/v1 LAN API, which itself only calls the app's locked store paths —
 * as a remote control the companion has no library logic of its own and no
 * local index. It is also growing a library of its own on this computer
 * (LocalLibrary, in development), which needs no phone.
 *
 * Run:   companion/gradlew run       (Linux first; same on Windows)
 * Test:  companion/gradlew test
 */

// ---------------------------------------------------------------- state

/** A shelf rail's filter: every series, the unshelved, or one shelf's. */
sealed interface Filter {
    data object All : Filter
    data object Unshelved : Filter
    data class Shelf(val id: String) : Filter
}

/** How the series list orders itself. */
enum class SeriesSort(val label: String) {
    NAME("Name"), RECENT("Recently added"), VOLUMES("Volume count")
}

/**
 * Everything the screens show, in snapshot state so that a change redraws.
 * The phone is the source of truth: `api` and `status` null means "not
 * paired", and the connect screen is what is shown.
 */
class AppState {
    var config by mutableStateOf(CompanionConfig.load())
    // Several phones, one in use (Wayne, 2026-12-01): the active one's library is
    // what the screens show; the cover cache and the translation sync keep a
    // state per phone.
    val active: PairedDevice? get() = config.active
    /** Change the config and save it at once: the file on disk is never behind what the screens show. */
    fun updateConfig(edit: (CompanionConfig) -> CompanionConfig) {
        config = edit(config)
        CompanionConfig.save(config)
    }
    /** Change one paired phone in place — its place in the list kept; a phone that is not there changes nothing. */
    fun updateDevice(id: String, edit: (PairedDevice) -> PairedDevice) =
        updateConfig { c -> c.devices.firstOrNull { it.id == id }?.let { c.withDevice(edit(it)) } ?: c }
    /** Make [id] the phone in use; what the screens showed of the one before is dropped. */
    fun selectDevice(id: String) {
        disconnect()
        updateConfig { it.copy(activeId = id) }
    }
    /**
     * Forget [id]: its token is dropped from this computer. The phone keeps
     * it until it is revoked there, under Paired desktops in its Settings.
     */
    fun forgetDevice(id: String) {
        if (active?.id == id) disconnect()
        updateConfig { c -> c.copy(devices = c.devices.filterNot { it.id == id }, activeId = if (c.activeId == id) "" else c.activeId) }
    }
    /** Drop the phone in use: back to the connect screen, nothing of its library held. */
    fun disconnect() {
        api = null
        status = null
        data = null
        selection = emptySet()
        detailId = null
    }
    /** The translation sync, set on the phone in use. */
    fun localSyncFor(phone: CompanionApi): LocalSync {
        localSync.usePeer(if (phone.deviceId == CompanionConfig.LEGACY_DEVICE_ID) null else phone.deviceId)
        return localSync
    }
    var api by mutableStateOf<CompanionApi?>(null)
    var status by mutableStateOf<DeviceStatus?>(null)
    var data by mutableStateOf<LibraryData?>(null)
    var filter by mutableStateOf<Filter>(Filter.All)
    var query by mutableStateOf("")
    var sort by mutableStateOf(SeriesSort.NAME)
    var selection by mutableStateOf<Set<String>>(emptySet())
    var detailId by mutableStateOf<String?>(null)
    var message by mutableStateOf("")
    var busy by mutableStateOf(false)
    var showSuggestions by mutableStateOf(false)
    var showMergePicker by mutableStateOf(false)

    // Batch 7: the desktop's own library, which needs no phone. Its index
    // lives under the home directory; the books stay where they are.
    /** Default startup view is This computer's library unless overridden via `-Dnovelnotifier.startView=nu|connect`. */
    var localView by mutableStateOf(System.getProperty("novelnotifier.startView") !in setOf("nu", "connect"))
    var localSeries by mutableStateOf<List<LocalLibrary.Series>>(emptyList())
    var localSeriesPicked by mutableStateOf<LocalLibrary.Series?>(null)
    // A series of several volumes, before one is picked: its volumes are listed.
    var localVolumes by mutableStateOf<List<LocalLibrary.Book>?>(null)
    var localBook by mutableStateOf<LocalLibrary.Book?>(null)
    var localChapters by mutableStateOf<List<Pair<String, String>>>(emptyList())
    var localIndex by mutableStateOf(0)
    var localDoc by mutableStateOf<LocalLibrary.Chapter?>(null)
    // Its shelves and the rail's own filter, query and selection — the
    // phone's drawer and multi-select, for the series of this computer.
    var localShelves by mutableStateOf(com.patchscratch.novelnotifier.CategoryState())
    var localFilter by mutableStateOf<Filter>(Filter.All)
    var localQuery by mutableStateOf("")
    var localSelection by mutableStateOf<Set<String>>(emptySet())
    val local by lazy { LocalLibrary(File(System.getProperty("user.home"), ".novelnotifier-desktop")) }
    // The lock-file editor: open for the picked series, or for the global layer alone.
    var localLocksOpen by mutableStateOf(false)
    var localLocksFor by mutableStateOf<LocalLibrary.Series?>(null)
    val localLocks by lazy { LocalLockFiles(File(System.getProperty("user.home"), ".novelnotifier-desktop")) }
    // Made at once, not on first use: from the first moment it hears every
    // write of a translation or a lock file, as the phone's journal does.
    val localSync = LocalSync(File(System.getProperty("user.home"), ".novelnotifier-desktop"), local, localLocks)
    // The embedded browser (Batch 7e): Chromium brought up on the first start
    // — a download then — and SiteClient's platform on it once it is.
    val browser: BrowserEngine by lazy { BrowserEngine(File(System.getProperty("user.home"), ".cache/novelnotifier/companion")) }
    val web: JcefPlatform by lazy { JcefPlatform(browser) }
    // Novel Updates on this computer (Batch 7f): the shared NU screens over this
    // computer's store, files and holders, in the engine's cookie jar.
    // A verification launch can start in a view of its own (-Dnovelnotifier.startView=library|nu),
    // which never shows the connect screen and its token.
    var nuView by mutableStateOf(System.getProperty("novelnotifier.startView") == "nu")
    /** Active web-site workspace when [nuView] is true: `"nu"`, `"syosetu"`, `"kakuyomu"`, or `"alphapolis"`. */
    var activeSite by mutableStateOf("nu")
    val desktopHome = File(System.getProperty("user.home"), ".novelnotifier-desktop")
    val nuPrefs: KeyValueStore by lazy { JsonPrefs(File(desktopHome, "prefs.json")) }
    // Rebuilt after a sync with the phone, so the screens read what was taken.
    var nu by mutableStateOf<NuHolders?>(null)
        private set
    /** The NU state holders, made on first use and kept; [rebuildNu] replaces them after a sync. */
    fun nuHolders(): NuHolders = nu ?: NuHolders(nuPrefs, desktopHome, DesktopNuHost()).also { nu = it }
    /**
     * New holders after a sync. The NU screens are composed keyed on the
     * holders, so each starts again on what was taken instead of what it held.
     */
    fun rebuildNu() {
        nu?.close()
        nu = NuHolders(nuPrefs, desktopHome, DesktopNuHost())
    }
    // The Novel Updates data sync (Batch 8): the phone's lists, series pages and
    // covers are taken on connect, so this computer asks the site for nothing the
    // phone already read; then this computer's fresher pages are given back.
    val nuSync: LocalNuSync by lazy { LocalNuSync(desktopHome, nuPrefs) }
    /** What the NU data sync is doing — the line the NU pane shows. */
    var nuSyncState by mutableStateOf<NuSyncUi>(NuSyncUi.Idle)
    /** The data-first gate: open from a connect until the first sync after it ends, is given up on, or stalls. */
    var nuTakePhoneData by mutableStateOf(false)
    // System back on the desktop: Escape, routed to whichever screen is on top.
    val back = BackDispatcher()
    // The conflict copy being compared, in the lock files; null when no dialog is up.
    var localCompare by mutableStateOf<CompareRequest?>(null)
    // The translated paragraph being corrected, in the open chapter; null when no dialog is up.
    var localEditing by mutableStateOf<Int?>(null)
}

/** What the NU data sync is doing: the NU pane's line, and the data-first gate. */
sealed interface NuSyncUi {
    data object Idle : NuSyncUi
    data class Running(val line: String) : NuSyncUi
    data class Done(val report: LocalNuSync.Report, val at: Long) : NuSyncUi
    data class Failed(val message: String, val at: Long) : NuSyncUi
}

/** Raised by the stall watchdog and by "use this computer's data instead"; the sync reads it between its steps. */
private val nuSyncCancel = AtomicBoolean(false)

/** A sync that makes no progress this long stops, and the NU pane proceeds on this computer's data. */
private const val NU_SYNC_STALL_MS = 60_000L

/**
 * One NU data sync with the paired phone. On a connect it opens the
 * data-first gate, which closes when the sync ends, is given up on, or
 * stalls. Blocking work runs on IO; the state is set on the main thread.
 */
fun syncNuNow(state: AppState, onConnect: Boolean) {
    val api = state.api ?: return
    if (state.nuSyncState is NuSyncUi.Running) return
    if (onConnect) state.nuTakePhoneData = true
    state.nuSyncState = NuSyncUi.Running("Taking the phone's Novel Updates data…")
    nuSyncCancel.set(false)
    val lastProgress = AtomicLong(System.currentTimeMillis())
    val stall = CoroutineScope(Dispatchers.Main).launch {
        while (state.nuSyncState is NuSyncUi.Running) {
            delay(5_000)
            if (System.currentTimeMillis() - lastProgress.get() > NU_SYNC_STALL_MS) {
                DebugLog.log("NU-SYNC", "no progress for ${NU_SYNC_STALL_MS / 1000} s — stopping the sync")
                nuSyncCancel.set(true)
                break
            }
        }
    }
    CoroutineScope(Dispatchers.IO).launch {
        val report = state.nuSync.sync(
            api,
            progress = { line ->
                lastProgress.set(System.currentTimeMillis())
                CoroutineScope(Dispatchers.Main).launch {
                    if (state.nuSyncState is NuSyncUi.Running) state.nuSyncState = NuSyncUi.Running(line)
                }
            },
            cancelled = { nuSyncCancel.get() }
        )
        stall.cancel()
        withContext(Dispatchers.Main) {
            state.rebuildNu()
            val failed = report.failed
            state.nuSyncState = if (failed != null) {
                NuSyncUi.Failed(failed, System.currentTimeMillis())
            } else {
                NuSyncUi.Done(report, System.currentTimeMillis())
            }
            state.nuTakePhoneData = false
        }
    }
}

/** "Use this computer's data instead": the gate closes, and a running sync stops at its next step. */
fun useOwnNuData(state: AppState) {
    nuSyncCancel.set(true)
    state.nuTakePhoneData = false
}

/** With a phone saved and none connected, one quiet attempt: a failure changes nothing. */
private fun connectAtStart(state: AppState) {
    val device = state.active ?: return
    if (state.api != null) return
    connectToPhone(state, device, quiet = true)
}

/**
 * Connect to a paired phone: the status probe, hard-capped at ten seconds.
 * On success the phone becomes the one in use and is noted as seen, under
 * the name its own status gives. With [quiet], a failure says nothing (the
 * attempt at start); otherwise [onError] hears why.
 */
fun connectToPhone(state: AppState, device: PairedDevice, quiet: Boolean = false, onError: (String) -> Unit = {}, onDone: () -> Unit = {}) {
    CoroutineScope(Dispatchers.IO).launch {
        try {
            val candidate = CompanionApi(device.baseUrl, device.token, device.id)
            val status = withTimeout(10_000) { candidate.status(timeoutMs = 8_000) }
            withContext(Dispatchers.Main) {
                state.api = candidate
                state.status = status
                state.updateDevice(device.id) { it.copy(name = status.device.ifBlank { it.name }, lastSeen = System.currentTimeMillis()) }
                onDone()
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // MUST precede CancellationException — it subclasses it.
            if (!quiet) withContext(Dispatchers.Main) { onError("Timed out after 10 s — is ${device.address} this phone, and its companion server on?") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            if (!quiet) withContext(Dispatchers.Main) { onError(e.message ?: "Connection failed") }
        }
    }
}

/** Shown in place of the NU pane while the phone's data is being taken after a connect. */
@Composable
private fun NuDataGate(state: AppState) {
    Column(Modifier.fillMaxSize().padding(24.dp)) {
        Text("Novel Updates", style = MaterialTheme.typography.titleMedium)
        Text(
            (state.nuSyncState as? NuSyncUi.Running)?.line ?: "Taking the phone's Novel Updates data…",
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 8.dp)
        )
        Text(
            "The phone's lists, series pages and covers are taken before this computer " +
                "asks the site for anything (Wayne's rule, 2026-12-01).",
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(top = 4.dp)
        )
        OutlinedButton(onClick = { useOwnNuData(state) }, modifier = Modifier.padding(top = 8.dp)) {
            Text("Use this computer's data instead")
        }
    }
}

/** Series currently visible under filter+query+sort (pure in-memory). */
fun visibleSeries(state: AppState): List<SeriesRow> {
    val d = state.data ?: return emptyList()
    val q = state.query.trim().lowercase()
    return d.series.asSequence()
        .filter { s ->
            when (val f = state.filter) {
                Filter.All -> true
                Filter.Unshelved -> d.assignments[s.id] == null
                is Filter.Shelf -> d.assignments[s.id] == f.id
            }
        }
        .filter { s ->
            q.isEmpty() || s.name.lowercase().contains(q) ||
                s.volumes.any { it.title.lowercase().contains(q) || it.author.lowercase().contains(q) }
        }
        .sortedWith(
            when (state.sort) {
                SeriesSort.NAME -> compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }
                SeriesSort.RECENT -> compareByDescending { it.lastAdded }
                SeriesSort.VOLUMES -> compareByDescending { it.volumeCount }
            }
        )
        .toList()
}

// ---------------------------------------------------------------- actions

/**
 * Every mutation: run on IO, refresh the library afterwards so the screen
 * reflects the phone's post-write state, surface errors in the status line.
 */
fun mutate(state: AppState, label: String, block: CompanionApi.() -> Unit) {
    val api = state.api ?: return
    val data = state.data
    state.busy = true
    state.message = "$label…"
    CoroutineScope(Dispatchers.IO).launch {
        try {
            block(api)
            val fresh = api.library(data?.library?.id ?: state.active?.libraryId.orEmpty())
            withContext(Dispatchers.Main) {
                state.data = fresh
                // Prune selection/detail that no longer exist.
                val ids = fresh.series.map { it.id }.toSet()
                state.selection = state.selection.intersect(ids)
                if (state.detailId != null && state.detailId !in ids) state.detailId = null
                state.busy = false
                state.message = "$label — done"
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                state.busy = false
                state.message = "$label failed: ${e.message}"
            }
        }
    }
}

// ---------------------------------------------------------------- covers

/** In-memory cover cache; the phone serves cache-only bytes (fast + safe). */
object CoverCache {
    private val map = object : LinkedHashMap<String, ImageBitmap>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>) =
            size > 400
    }

    suspend fun fetch(api: CompanionApi?, bookId: String): ImageBitmap? {
        if (bookId.isBlank() || api == null) return null
        // Two phones may number a book alike: the cache is per phone.
        val key = "${api.deviceId}|$bookId"
        synchronized(map) { map[key] }?.let { return it }
        val bytes = withContext(Dispatchers.IO) { runCatching { api.cover(bookId) }.getOrNull() }
            ?: return null
        return runCatching {
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }.getOrNull()?.also {
            synchronized(map) { map[key] = it }
        }
    }
}

/** A cover from the memory cache, else from the phone; blank until it arrives. */
@Composable
fun CoverImage(api: CompanionApi?, bookId: String, modifier: Modifier = Modifier) {
    var bitmap by remember(bookId) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(api, bookId) { bitmap = CoverCache.fetch(api, bookId) }
    Surface(
        tonalElevation = 2.dp,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
    ) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(
                bitmap = bitmap!!,
                contentDescription = "cover",
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Box(Modifier.fillMaxSize()) {
                Text("…", Modifier.align(Alignment.Center), style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}

// ---------------------------------------------------------------- dialogs

@Composable
fun TextEditDialog(
    title: String,
    initial: String,
    confirmLabel: String = "Save",
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var value by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            OutlinedTextField(value, { value = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
        },
        confirmButton = {
            TextButton(onClick = { if (value.isNotBlank()) onConfirm(value.trim()) }) { Text(confirmLabel) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** A yes/no dialog; with [danger] the confirming button says so. Nothing happens without the yes. */
@Composable
fun ConfirmDialog(
    title: String,
    body: String,
    danger: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(body) },
        confirmButton = {
            TextButton(onClick = onConfirm) {
                Text("Confirm", color = if (danger) MaterialTheme.colorScheme.error else Color.Unspecified)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/**
 * Picker for merge targets / volume moves. Library-scale list ⇒ LazyColumn
 * + search field (same rule as the phone's SeriesPickerDialog).
 */
@Composable
fun SeriesPickerDialog(
    title: String,
    candidates: List<SeriesRow>,
    excludeId: String,
    onPick: (SeriesRow) -> Unit,
    onDismiss: () -> Unit,
    excludeIds: Set<String> = emptySet()
) {
    var q by remember { mutableStateOf("") }
    val excluded = remember(excludeId, excludeIds) { excludeIds + excludeId }
    val filtered = remember(q, candidates, excluded) {
        val needle = q.trim().lowercase()
        if (needle.isEmpty()) candidates
        else candidates.filter { it.name.lowercase().contains(needle) }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 480.dp)) {
                OutlinedTextField(
                    q, { q = it }, placeholder = { Text("Search series") },
                    singleLine = true, modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                )
                LazyColumn {
                    items(filtered.filter { it.id !in excluded }, key = { it.id }) { s ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(s) }
                                .padding(vertical = 6.dp, horizontal = 4.dp)
                        ) {
                            Text(
                                s.name,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                "${s.volumeCount} vol",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

/** Picker for cross-library moves: the phone's library list. */
@Composable
fun LibraryPickerDialog(
    title: String,
    libraries: List<LibRef>,
    excludeId: String,
    onPick: (LibRef) -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 360.dp)) {
                Text(
                    "The series and all its volumes move; epub files stay where they are and it lands Unshelved in the target.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                LazyColumn {
                    items(libraries.filter { it.id != excludeId }, key = { it.id }) { lib ->
                        Text(
                            lib.name,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onPick(lib) }
                                .padding(vertical = 8.dp, horizontal = 4.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } }
    )
}

// ---------------------------------------------------------------- screens

/**
 * The phone screens' door (Batch 8): the phones this computer knows, each
 * one tap away; and, for a new one, pairing by code — the desktop shows a
 * QR code and the phone scans it (Wayne, 2026-12-01: "android devices have
 * cameras, not all desktops do"). Typing an address and a token stays as it
 * was, for a phone whose camera is not to hand.
 */
@Composable
fun ConnectScreen(state: AppState) {
    var typing by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var connecting by remember { mutableStateOf(false) }
    var connectJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    // A pairing file that could not be read is said once, here, where the phones would be.
    var saidRecovered by remember { mutableStateOf(false) }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("NovelNotifier Companion", style = MaterialTheme.typography.headlineMedium)
        Text(
            "Big-screen management for the library on your phone.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp, bottom = 20.dp)
        )
        if (state.config.recovered && !saidRecovered) {
            Text(
                "The pairing file could not be read. Its text was copied to a backup " +
                    "(.novelnotifier-companion.json.bak-…) beside it; pair the phones again here.",
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(bottom = 12.dp)
            )
        }
        state.config.devices.forEach { device ->
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                Column(Modifier.width(320.dp)) {
                    Text(device.name.ifBlank { "Android" }, style = MaterialTheme.typography.bodyLarge, maxLines = 1)
                    Text(device.address, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Button(
                    onClick = {
                        connecting = true; error = ""
                        connectJob = connectToPhoneJob(state, device) { why ->
                            connecting = false
                            error = why
                        }
                    },
                    enabled = !connecting
                ) { Text(if (connecting) "Connecting…" else "Connect") }
                Spacer(Modifier.width(8.dp))
                OutlinedButton(onClick = { state.forgetDevice(device.id) }, enabled = !connecting) { Text("Forget") }
            }
        }
        if (state.config.devices.isNotEmpty()) {
            HorizontalDivider(Modifier.fillMaxWidth(0.8f).padding(vertical = 12.dp))
        }
        if (typing) {
            TypedPairingForm(
                state,
                enabled = !connecting,
                onCancel = { typing = false },
                onPaired = { device, api, status ->
                    connecting = false
                    state.api = api
                    state.status = status
                    state.updateConfig { it.withDevice(device) }
                },
                onError = { connecting = false; error = it }
            )
        } else {
            Text("Add a phone", style = MaterialTheme.typography.titleMedium)
            PairingPanel(
                version = APP_VERSION,
                onPaired = { device ->
                    state.updateConfig { it.withDevice(device) }
                    connectJob = connectToPhoneJob(state, device) { why -> error = why }
                },
                onTypeInstead = { typing = true }
            )
        }
        if (error.isNotEmpty()) {
            Text(
                error, color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(top = 12.dp)
            )
        }
        // The desktop works without a phone too (Batch 7): its own library.
        OutlinedButton(onClick = { state.localView = true }, modifier = Modifier.padding(top = 20.dp)) {
            Text("This computer's library")
        }
        // Here too, not only in the main window: this screen is the first thing seen, and
        // at a scale or theme that is hard to read there would be no way to change it.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 20.dp)) {
            ScaleMenu(state)
            ThemeMenu(state)
        }
    }
}

/** The status probe for a paired phone, as a job the caller may cancel; [onError] hears why it failed. */
private fun connectToPhoneJob(state: AppState, device: PairedDevice, onError: (String) -> Unit): kotlinx.coroutines.Job =
    CoroutineScope(Dispatchers.IO).launch {
        try {
            val candidate = CompanionApi(device.baseUrl, device.token, device.id)
            // 8s probe + a 10s wall clock cap covering DNS and anything the socket timeouts don't reach.
            val st = withTimeout(10_000) { candidate.status(timeoutMs = 8_000) }
            withContext(Dispatchers.Main) {
                state.api = candidate
                state.status = st
                state.updateDevice(device.id) { it.copy(name = st.device.ifBlank { it.name }, lastSeen = System.currentTimeMillis()) }
            }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            // MUST precede CancellationException — it subclasses it.
            withContext(Dispatchers.Main) { onError("Timed out after 10 s — is ${device.address} this phone, and its companion server on?") }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { onError(e.message ?: "Connection failed") }
        }
    }

/** The phone in use, that its last-open library is remembered under its own id. */
private fun apiId(state: AppState): String = state.active?.id ?: ""

/** Pairing by hand, as before several phones: the address and the token from the phone's Settings. */
@Composable
internal fun TypedPairingForm(
    state: AppState,
    enabled: Boolean,
    onCancel: () -> Unit,
    onPaired: (PairedDevice, CompanionApi, DeviceStatus) -> Unit,
    onError: (String) -> Unit
) {
    var address by remember { mutableStateOf("") }
    var token by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth(0.8f), horizontalAlignment = Alignment.CenterHorizontally) {
        OutlinedTextField(
            address, { address = it },
            label = { Text("Phone address (e.g. 192.168.0.217:8790)") },
            singleLine = true, modifier = Modifier.fillMaxWidth(),
            enabled = enabled
        )
        OutlinedTextField(
            token, { token = it },
            label = { Text("Pairing token (phone: Settings → Desktop companion)") },
            singleLine = true, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            enabled = enabled
        )
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
            Button(
                onClick = {
                    val (host, port) = CompanionConfig.splitAddress(address)
                    scope.launch(Dispatchers.IO) {
                        try {
                            val candidate = CompanionApi("http://$host:$port", token.trim())
                            val st = withTimeout(10_000) { candidate.status(timeoutMs = 8_000) }
                            val device = PairedDevice(
                                CompanionConfig.newDeviceId(), st.device.ifBlank { "Android" },
                                host, port, token.trim(), addedAt = System.currentTimeMillis()
                            )
                            // The client carries the phone's id: the cover cache and the
                            // translation sync are kept per phone.
                            val paired = CompanionApi("http://$host:$port", token.trim(), device.id)
                            withContext(Dispatchers.Main) { onPaired(device, paired, st) }
                        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
                            withContext(Dispatchers.Main) { onError("Timed out after 10 s — is the address right and the phone's companion server on?") }
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            withContext(Dispatchers.Main) { onError(e.message ?: "Connection failed") }
                        }
                    }
                },
                enabled = enabled && address.isNotBlank() && token.isNotBlank()
            ) { Text("Connect") }
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onCancel, enabled = enabled) { Text("Scan a code instead") }
        }
    }
}

/** The phone in use, its menu: switch, add, forget. */
@Composable
private fun DeviceMenu(state: AppState, connected: DeviceStatus?) {
    var open by remember { mutableStateOf(false) }
    var confirmForget by remember { mutableStateOf(false) }
    val active = state.active
    Box {
        OutlinedButton(onClick = { open = true }) {
            Text(
                "NovelNotifier Companion — ${active?.name?.ifBlank { "Android" } ?: "no phone"}" +
                    (connected?.let { " (v${it.appVersion})" } ?: "") + " ▾",
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            state.config.devices.forEach { device ->
                DropdownMenuItem(
                    text = { Text((if (device.id == active?.id) "✓ " else "") + device.name.ifBlank { "Android" } + " · " + device.address) },
                    onClick = {
                        open = false
                        if (device.id == active?.id) return@DropdownMenuItem
                        state.selectDevice(device.id)
                        state.message = "Connecting to ${device.name.ifBlank { "Android" }}…"
                        connectToPhone(state, device, onError = { state.message = it }, onDone = { state.message = "" })
                    }
                )
            }
            DropdownMenuItem(
                text = { Text("Add a phone…") },
                onClick = { open = false; state.disconnect() }
            )
            if (active != null) {
                DropdownMenuItem(
                    text = { Text("Forget ${active.name.ifBlank { "this phone" }}") },
                    onClick = { open = false; confirmForget = true }
                )
            }
        }
    }
    if (confirmForget && active != null) {
        val device = active
        AlertDialog(
            onDismissRequest = { confirmForget = false },
            title = { Text("Forget ${device.name.ifBlank { "this phone" }}?") },
            text = { Text("This computer drops its pairing. The phone keeps this computer in its own list until you revoke it there (Settings → Desktop companion).") },
            confirmButton = { TextButton(onClick = { confirmForget = false; state.forgetDevice(device.id) }) { Text("Forget") } },
            dismissButton = { TextButton(onClick = { confirmForget = false }) { Text("Cancel") } }
        )
    }
}

/**
 * The Size control: follow the desktop, or a fixed factor. It is kept in the config, so it
 * holds from one run to the next. [UiScale] has what "the desktop" is read from.
 */
@Composable
fun ScaleMenu(state: AppState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val desktopDpi = remember {
        UiScale.desktopFontDpi { java.awt.Toolkit.getDefaultToolkit().getDesktopProperty(it) }
    }
    val setting = state.config.uiScale

    // What is drawn now. Read off the desktop and Java, not off the density around this
    // composable, which is already the overridden one.
    val shown = if (setting > 0.0) setting else (desktopDpi?.let { max(1.0, it / 96.0 / UiScale.javaScale()) } ?: 1.0)

    fun pick(value: Double) {
        state.config = state.config.copy(uiScale = value)
        CompanionConfig.save(state.config)
        open = false
    }

    Box(modifier) {
        OutlinedButton(onClick = { open = true }) { Text("Size ${UiScale.percent(shown)}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(
                text = {
                    Text(
                        desktopDpi?.let { "Follow the desktop (${UiScale.percent(it / 96.0)})" }
                            ?: "Follow the desktop (none detected, so 100%)"
                    )
                },
                onClick = { pick(UiScale.AUTO) },
                leadingIcon = { if (setting == UiScale.AUTO) Icon(Icons.Filled.Check, contentDescription = null) }
            )
            UiScale.PRESETS.forEach { preset ->
                DropdownMenuItem(
                    text = { Text(UiScale.percent(preset)) },
                    onClick = { pick(preset) },
                    leadingIcon = { if (setting == preset) Icon(Icons.Filled.Check, contentDescription = null) }
                )
            }
        }
    }
}

/** The theme picker: System, Light, Dark, or AMOLED black — matching the mobile app. */
@Composable
fun ThemeMenu(state: AppState, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val current = state.config.themeMode
    Box(modifier) {
        OutlinedButton(onClick = { open = true }) { Text("Theme: ${CompanionThemes.label(current)}") }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            CompanionThemes.OPTIONS.forEach { (mode, label) ->
                DropdownMenuItem(
                    text = { Text(label) },
                    onClick = {
                        state.updateConfig { it.copy(themeMode = mode) }
                        open = false
                    },
                    leadingIcon = { if (current == mode) Icon(Icons.Filled.Check, contentDescription = null) }
                )
            }
        }
    }
}

/** The left rail: every shelf with its count, and the All / Unshelved filters. */
@Composable
fun ShelvesPane(state: AppState, width: Modifier) {
    val d = state.data ?: return
    Column(
        width
            .fillMaxHeight()
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f))
            .padding(8.dp)
    ) {
        Text("Libraries", style = MaterialTheme.typography.labelLarge)
        LibraryMenu(state)
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Shelves", style = MaterialTheme.typography.labelLarge)

        var newShelf by remember { mutableStateOf(false) }
        var renameShelf by remember { mutableStateOf<Shelf?>(null) }
        var deleteShelf by remember { mutableStateOf<Shelf?>(null) }

        FilterRow("All series (${d.series.size})", state.filter == Filter.All) {
            state.filter = Filter.All
        }
        FilterRow("Unshelved (${d.unshelvedCount})", state.filter == Filter.Unshelved) {
            state.filter = Filter.Unshelved
        }
        d.shelves.forEach { shelf ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                FilterRow(
                    "${shelf.name} (${d.countIn(shelf.id)})",
                    state.filter == Filter.Shelf(shelf.id),
                    Modifier.weight(1f)
                ) { state.filter = Filter.Shelf(shelf.id) }
                IconButton(
                    onClick = { renameShelf = shelf },
                    modifier = Modifier.size(22.dp)
                ) {
                    Icon(Icons.Filled.Edit, "Rename shelf", Modifier.size(14.dp))
                }
                IconButton(
                    onClick = { deleteShelf = shelf },
                    modifier = Modifier.size(22.dp)
                ) {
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
                mutate(state, "Creating shelf") { shelfCreate(d.library.id, name) }
            }, onDismiss = { newShelf = false })
        }
        renameShelf?.let { shelf ->
            TextEditDialog("Rename shelf", shelf.name, onConfirm = { name ->
                renameShelf = null
                mutate(state, "Renaming shelf") { shelfRename(d.library.id, shelf.id, name) }
            }, onDismiss = { renameShelf = null })
        }
        deleteShelf?.let { shelf ->
            ConfirmDialog(
                "Delete shelf \"${shelf.name}\"?",
                "Series on it fall back to Unshelved. No books are deleted.",
                danger = true,
                onConfirm = {
                    val s = shelf; deleteShelf = null
                    mutate(state, "Deleting shelf") { shelfDelete(d.library.id, s.id) }
                },
                onDismiss = { deleteShelf = null }
            )
        }
    }
}

/** One line of a shelf rail: the label, marked as the one shown when [selected]. */
@Composable
fun FilterRow(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Surface(
        color = if (selected) MaterialTheme.colorScheme.secondaryContainer else Color.Transparent,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier.fillMaxWidth().padding(vertical = 1.dp)
    ) {
        Text(
            label,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

/** Which of the phone's libraries is shown, and its rename. */
@Composable
fun LibraryMenu(state: AppState) {
    val st = state.status ?: return
    var open by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    val current = st.libraries.firstOrNull { it.id == state.active?.libraryId }
        ?: st.libraries.firstOrNull()
    Box {
        TextButton(onClick = { open = true }) {
            Text("${current?.name ?: "Library"} ▾")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            st.libraries.forEach { lib ->
                DropdownMenuItem(
                    text = { Text(lib.name) },
                    onClick = {
                        open = false
                        state.updateDevice(apiId(state)) { it.copy(libraryId = lib.id) }
                        loadLibrary(state, lib.id)
                    }
                )
            }
            HorizontalDivider()
            DropdownMenuItem(text = { Text("Rename library…") }, onClick = {
                open = false; rename = true
            })
        }
        if (rename) {
            TextEditDialog("Rename library", current?.name ?: "", onConfirm = { name ->
                rename = false
                mutate(state, "Renaming library") { libraryRename(current?.id ?: "", name) }
            }, onDismiss = { rename = false })
        }
    }
}

/** Fetch a library from the phone into the state, off the UI thread; a failure lands in the status line. */
fun loadLibrary(state: AppState, id: String) {
    val api = state.api ?: return
    state.busy = true
    state.message = "Loading library…"
    kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
        try {
            val lib = api.library(id)
            withContext(Dispatchers.Main) {
                state.data = lib
                state.selection = emptySet()
                state.detailId = null
                state.filter = Filter.All
                state.busy = false
                state.message = ""
            }
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                state.busy = false
                state.message = "Load failed: ${e.message}"
            }
        }
    }
}

/** The middle column: search, sort, the series rows and the selection bar. */
@Composable
fun SeriesListPane(state: AppState, modifier: Modifier) {
    val d = state.data ?: return
    val visible = remember(state.data, state.filter, state.query, state.sort) { visibleSeries(state) }

    Column(modifier.padding(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                state.query, { state.query = it },
                placeholder = { Text("Search series, volumes, authors") },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(Modifier.width(8.dp))
            var sortOpen by remember { mutableStateOf(false) }
            Box {
                OutlinedButton(onClick = { sortOpen = true }) { Text("Sort: ${state.sort.label} ▾") }
                DropdownMenu(sortOpen, { sortOpen = false }) {
                    SeriesSort.values().forEach { s ->
                        DropdownMenuItem(
                            text = { Text(s.label) },
                            onClick = { state.sort = s; sortOpen = false }
                        )
                    }
                }
            }
        }
        Text(
            "${visible.size} series shown · ${state.selection.size} selected",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp)
        )

        LazyColumn(Modifier.weight(1f)) {
            items(visible, key = { it.id }) { s ->
                val checked = s.id in state.selection
                Surface(
                    color = if (state.detailId == s.id)
                        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                    else Color.Transparent,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                state.detailId = if (state.detailId == s.id) null else s.id
                            }
                            .padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { on ->
                                state.selection =
                                    if (on) state.selection + s.id else state.selection - s.id
                            }
                        )
                        Text(
                            s.name,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            "${s.volumeCount} vol",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(start = 8.dp)
                        )
                        val shelf = d.shelfOf(s.id)
                        Text(
                            shelf?.name ?: "—",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 12.dp).width(140.dp)
                        )
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }

        // Bulk bar
        if (state.selection.isNotEmpty()) {
            var mergeTarget by remember(state.selection) { mutableStateOf<SeriesRow?>(null) }
            var confirmMerge by remember(state.selection) { mutableStateOf<SeriesRow?>(null) }
            Surface(tonalElevation = 4.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text("${state.selection.size} selected", style = MaterialTheme.typography.labelLarge)
                    Spacer(Modifier.width(12.dp))
                    var assignOpen by remember { mutableStateOf(false) }
                    Box {
                        Button(onClick = { assignOpen = true }, enabled = d.shelves.isNotEmpty()) {
                            Text("Move to shelf…")
                        }
                        DropdownMenu(assignOpen, { assignOpen = false }) {
                            d.shelves.forEach { shelf ->
                                DropdownMenuItem(
                                    text = { Text(shelf.name) },
                                    onClick = {
                                        assignOpen = false
                                        val ids = state.selection.toList()
                                        mutate(state, "Shelving ${ids.size} series") {
                                            shelfAssign(d.library.id, ids, shelf.id)
                                        }
                                    }
                                )
                            }
                            if (d.shelves.isNotEmpty()) HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("Unshelve") },
                                onClick = {
                                    assignOpen = false
                                    val ids = state.selection.toList()
                                    mutate(state, "Unshelving ${ids.size} series") {
                                        shelfAssign(d.library.id, ids, null)
                                    }
                                }
                            )
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    var moveLibOpen by remember { mutableStateOf(false) }
                    val otherLibraries = (state.status?.libraries ?: emptyList())
                        .filter { it.id != d.library.id }
                    Box {
                        OutlinedButton(
                            onClick = { moveLibOpen = true },
                            enabled = otherLibraries.isNotEmpty()
                        ) { Text("Move to library…") }
                        DropdownMenu(moveLibOpen, { moveLibOpen = false }) {
                            otherLibraries.forEach { lib ->
                                DropdownMenuItem(
                                    text = { Text(lib.name) },
                                    onClick = {
                                        moveLibOpen = false
                                        val ids = state.selection.toList()
                                        mutate(state, "Moving ${ids.size} series to ${lib.name}") {
                                            ids.forEach { seriesMoveToLibrary(it, lib.id) }
                                        }
                                    }
                                )
                            }
                        }
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { state.showMergePicker = true }) {
                        Text("Merge into…")
                    }
                    Spacer(Modifier.width(8.dp))
                    OutlinedButton(onClick = { state.selection = emptySet() }) { Text("Clear") }
                }
            }
            // Multi-select merge: pick ONE target, every selected series
            // merges into it (same-library only, like all merges).
            if (state.showMergePicker) {
                SeriesPickerDialog(
                    "Merge ${state.selection.size} series into…",
                    d.series, excludeId = "",
                    excludeIds = state.selection,
                    onPick = { target ->
                        state.showMergePicker = false
                        confirmMerge = target
                    },
                    onDismiss = { state.showMergePicker = false }
                )
            }
            confirmMerge?.let { target ->
                val ids = state.selection.filter { it != target.id }
                ConfirmDialog(
                    "Merge ${ids.size} series into \"${target.name}\"?",
                    "Every selected series' volumes move into \"${target.name}\" and the emptied entries go away. No files are touched.",
                    danger = true,
                    onConfirm = {
                        val t = target
                        confirmMerge = null
                        mutate(state, "Merging ${ids.size} series into \"${t.name}\"") {
                            ids.forEach { seriesMerge(it, t.id) }
                        }
                    },
                    onDismiss = { confirmMerge = null }
                )
            }
        }
    }
}

/** The right column: one series — its name, description, volumes, merge and delete. */
@Composable
fun DetailPane(state: AppState, modifier: Modifier) {
    val d = state.data ?: return
    val id = state.detailId ?: return
    val s = d.series.firstOrNull { it.id == id }
    if (s == null) {
        Box(modifier) { Text("Series removed", Modifier.align(Alignment.Center)) }
        return
    }

    var rename by remember { mutableStateOf(false) }
    var editDesc by remember { mutableStateOf(false) }
    var mergeInto by remember { mutableStateOf(false) }
    var moveToLibrary by remember { mutableStateOf(false) }
    var deleteSeries by remember { mutableStateOf<String?>(null) } // "remove" | "trash"
    var moveVolume by remember { mutableStateOf<Volume?>(null) }
    var deleteVolume by remember { mutableStateOf<Pair<Volume, String>?>(null) } // volume to mode
    var renameSuggested by remember { mutableStateOf<SeriesRow?>(null) }

    Column(modifier.fillMaxHeight().verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row {
            CoverImage(state.api, s.coverRef, Modifier.size(width = 96.dp, height = 140.dp))
            Column(Modifier.padding(start = 12.dp)) {
                Text(s.name, style = MaterialTheme.typography.titleMedium)
                Text(
                    "${s.volumeCount} volumes · shelf ${d.shelfOf(s.id)?.name ?: "none"}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                    OutlinedButton(onClick = { rename = true }) { Text("Rename") }
                    OutlinedButton(onClick = { editDesc = true }) { Text("Description") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    OutlinedButton(onClick = { mergeInto = true }) { Text("Merge into…") }
                    OutlinedButton(onClick = { moveToLibrary = true }) { Text("Move to library…") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 4.dp)) {
                    OutlinedButton(
                        onClick = { deleteSeries = "trash" },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Move to Trash") }
                    OutlinedButton(
                        onClick = { deleteSeries = "remove" },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error)
                    ) { Text("Remove") }
                }
            }
        }

        if (s.description.isNotBlank()) {
            Text(
                s.description,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(vertical = 8.dp)
            )
        }

        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Volumes", style = MaterialTheme.typography.titleSmall)
        val fmt = remember { SimpleDateFormat("yyyy-MM-dd") }
        s.volumes.forEach { v ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(v.title, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(
                        buildString {
                            append(v.chapters).append(" ch")
                            if (v.pos > 0) append(" · reading ep ").append(v.pos + 1)
                            if (v.linked) append(" · linked")
                            append(" · ").append(fmt.format(Date(v.addedAt)))
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = { moveVolume = v }, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Filled.Edit, "Move to another series", Modifier.size(15.dp))
                }
                IconButton(onClick = { deleteVolume = v to "trash" }, modifier = Modifier.size(26.dp)) {
                    Icon(Icons.Filled.Delete, "Move volume to Trash", Modifier.size(15.dp),
                        tint = MaterialTheme.colorScheme.error)
                }
            }
        }

        // Suggestions that involve this series.
        val involving = remember(d) {
            MergeSuggestions.forSeries(d.series).filter { it.from.id == s.id || it.into.id == s.id }
        }
        if (involving.isNotEmpty()) {
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text("Merge suggestions (✎ renames either side)", style = MaterialTheme.typography.titleSmall)
            involving.take(8).forEach { sug ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp)
                ) {
                    Text(
                        "\"${sug.from.name}\" ↔ \"${sug.into.name}\" (${sug.reason})",
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2, overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { renameSuggested = sug.from },
                        modifier = Modifier.size(24.dp)
                    ) { Icon(Icons.Filled.Edit, "Rename \"${sug.from.name}\"", Modifier.size(14.dp)) }
                    IconButton(
                        onClick = { renameSuggested = sug.into },
                        modifier = Modifier.size(24.dp)
                    ) { Icon(Icons.Filled.Edit, "Rename \"${sug.into.name}\"", Modifier.size(14.dp)) }
                    TextButton(onClick = {
                        mutate(state, "Merging series") { seriesMerge(sug.from.id, sug.into.id) }
                    }) { Text("Merge") }
                }
            }
        }
    }

    if (rename) {
        TextEditDialog("Rename series", s.name, onConfirm = { name ->
            rename = false
            mutate(state, "Renaming series") { seriesRename(s.id, name) }
        }, onDismiss = { rename = false })
    }
    if (editDesc) {
        TextEditDialog("Series description", s.description, onConfirm = { desc ->
            editDesc = false
            mutate(state, "Saving description") { seriesSetDescription(s.id, desc) }
        }, onDismiss = { editDesc = false })
    }
    if (moveToLibrary) {
        LibraryPickerDialog(
            "Move \"${s.name}\" to library…",
            state.status?.libraries ?: emptyList(),
            excludeId = d.library.id,
            onPick = { lib ->
                moveToLibrary = false
                mutate(state, "Moving \"${s.name}\" to ${lib.name}") {
                    seriesMoveToLibrary(s.id, lib.id)
                }
            },
            onDismiss = { moveToLibrary = false }
        )
    }
    if (mergeInto) {
        SeriesPickerDialog(
            "Merge \"${s.name}\" into…", d.series, excludeId = s.id,
            onPick = { target ->
                mergeInto = false
                mutate(state, "Merging into \"${target.name}\"") { seriesMerge(s.id, target.id) }
            },
            onDismiss = { mergeInto = false }
        )
    }
    deleteSeries?.let { mode ->
        val trash = mode == "trash"
        ConfirmDialog(
            if (trash) "Move series to Trash?" else "Remove series from library?",
            "\"${s.name}\" (${s.volumeCount} volumes). " + if (trash)
                "Volume files move to the phone's .Trash folders; Empty Trash stays on the phone."
            else
                "Entries are removed; linked files stay where they are.",
            danger = true,
            onConfirm = {
                deleteSeries = null
                mutate(state, if (trash) "Trashing series" else "Removing series") {
                    seriesDelete(s.id, trash)
                }
            },
            onDismiss = { deleteSeries = null }
        )
    }
    moveVolume?.let { v ->
        SeriesPickerDialog(
            "Move \"${v.title}\" to series…", d.series, excludeId = "",
            onPick = { target ->
                moveVolume = null
                mutate(state, "Moving volume") { moveBook(v.id, target.id) }
            },
            onDismiss = { moveVolume = null }
        )
    }
    deleteVolume?.let { (v, mode) ->
        val trash = mode == "trash"
        ConfirmDialog(
            if (trash) "Move volume to Trash?" else "Remove volume?",
            "\"${v.title}\"" + if (trash)
                " — the epub moves to the phone's .Trash (Empty Trash stays on the phone)."
            else " — the entry is removed; a linked file stays where it is.",
            danger = true,
            onConfirm = {
                deleteVolume = null
                mutate(state, if (trash) "Trashing volume" else "Removing volume") {
                    bookDelete(v.id, trash)
                }
            },
            onDismiss = { deleteVolume = null }
        )
    }
    renameSuggested?.let { target ->
        TextEditDialog("Rename series", target.name, onConfirm = { name ->
            val t = target
            renameSuggested = null
            mutate(state, "Renaming \"${t.name}\"") { seriesRename(t.id, name) }
        }, onDismiss = { renameSuggested = null })
    }
}

/** The merge suggestions: each pair with a rename-in-place ✎, and a confirm before any merge. */
@Composable
fun SuggestionsPanel(state: AppState, onDismiss: () -> Unit) {
    val d = state.data ?: return onDismiss()
    val suggestions = remember(d) { MergeSuggestions.forSeries(d.series) }
    // Rename-in-place (Wayne, 2026-11-03): some suggestions are better fixed
    // by renaming one side than by merging — the pair falls out of the list
    // when the refreshed names no longer match.
    var renaming by remember { mutableStateOf<SeriesRow?>(null) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Merge suggestions (${suggestions.size})") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 520.dp)) {
                Text(
                    "Title-similarity candidates only — every merge needs your confirm. ✎ renames either side instead of merging.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                LazyColumn {
                    items(suggestions, key = { it.from.id + it.into.id }) { sug ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text("${sug.from.name}  →  ${sug.into.name}",
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                                Text(
                                    "${sug.from.volumeCount} vol + ${sug.into.volumeCount} vol · ${sug.reason}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            IconButton(
                                onClick = { renaming = sug.from },
                                modifier = Modifier.size(28.dp)
                            ) { Icon(Icons.Filled.Edit, "Rename \"${sug.from.name}\"", Modifier.size(15.dp)) }
                            IconButton(
                                onClick = { renaming = sug.into },
                                modifier = Modifier.size(28.dp)
                            ) { Icon(Icons.Filled.Edit, "Rename \"${sug.into.name}\"", Modifier.size(15.dp)) }
                            TextButton(onClick = {
                                mutate(state, "Merging \"${sug.from.name}\"") {
                                    seriesMerge(sug.from.id, sug.into.id)
                                }
                            }) { Text("Merge") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
    renaming?.let { target ->
        TextEditDialog("Rename series", target.name, onConfirm = { name ->
            val t = target
            renaming = null
            mutate(state, "Renaming \"${t.name}\"") { seriesRename(t.id, name) }
        }, onDismiss = { renaming = null })
    }
}

// ---------------------------------------------------------------- window

/**
 * What is happening with the embedded browser, told only while something
 * is: the download of the first start, or a failure — one a retry may mend,
 * or one that needs the companion started again. Nothing is blocked —
 * everything that needs no browser works meanwhile.
 */
@Composable
private fun BrowserBanner(state: AppState) {
    val browserState by state.browser.state.collectAsState()
    val shown = when (val s = browserState) {
        BrowserState.Ready -> null
        is BrowserState.Preparing -> Triple(
            "Embedded browser: ${s.phase}${s.fraction?.let { " — ${(it * 100).toInt()}%" } ?: "…"}. This computer's library works meanwhile.",
            s.fraction, false
        )
        is BrowserState.Failed -> Triple(
            "The embedded browser could not start: ${s.reason.take(200)}" + if (s.again) "" else " Start the companion again.",
            null, s.again
        )
    } ?: return
    Surface(tonalElevation = 6.dp, color = if (shown.third) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
            Text(shown.first, style = MaterialTheme.typography.bodySmall)
            if (shown.third) {
                OutlinedButton(onClick = { state.browser.prepare() }, modifier = Modifier.padding(top = 4.dp)) { Text("Try again") }
            } else {
                val fraction = shown.second
                if (fraction != null) {
                    LinearProgressIndicator(progress = { fraction }, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                }
            }
        }
    }
}

@Composable
fun App(state: AppState) {
    // The embedded browser is brought up at the start: a download the first
    // time, told by the banner; SiteClient's platform stands on it from then on.
    LaunchedEffect(state.browser) {
        com.patchscratch.novelnotifier.SiteClient.initialize(state.web)
        com.patchscratch.novelnotifier.SiteCookies.reader = { url -> state.web.cookiesBlocking(url) }
        com.patchscratch.novelnotifier.SiteCookies.clearer = { url -> state.web.clearCookies(url) }
        state.browser.prepare()
    }
    val browserState by state.browser.state.collectAsState()
    LaunchedEffect(browserState) {
        if (browserState == BrowserState.Ready) {
            state.browser.readDefaultUserAgent()
            BrowserSmoke.maybeRun(state.web)
        }
    }
    // With a phone saved and none connected, one quiet attempt to connect — a
    // failure changes nothing, and the connect screen stays as it was.
    LaunchedEffect(Unit) { connectAtStart(state) }
    CompanionTheme(state.config.themeMode) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        // A page on screen (Batch 7f): the desktop's browsers come from the engine,
        // and Compose paints them — until Chromium is up, a page goes nowhere.
        // A new factory once Chromium is up: a page made before that was going nowhere,
        // and is made again now that it can go somewhere.
        val paintedPageFactory = remember(browserState) {
            { key: Any? ->
                if (browserState is BrowserState.Ready) state.web.newPaintedSession() else NowherePage()
            }
        }
        // The NU holders, and the composition keyed on them: after a sync with the
        // phone rebuilds them, every screen starts again on what was taken.
        val holders = state.nuHolders()
        CompositionLocalProvider(
            LocalVisiblePageFactory provides paintedPageFactory,
            LocalWebPaneHost provides { page, modifier -> PaintedPage(page, modifier) },
            // What the shared NU screens read; the phone's MainActivity provides the same at its root.
            LocalFiles provides state.desktopHome,
            LocalPrefs provides state.nuPrefs,
            com.patchscratch.novelnotifier.LocalInfoTranslation provides remember(state.nuPrefs) { DesktopInfoTranslation(state.nuPrefs) },
            LocalListState provides holders.list,
            LocalNovelDetailState provides holders.detail,
            LocalSearchState provides holders.search,
            com.patchscratch.novelnotifier.LocalSeriesHost provides remember {
                object : com.patchscratch.novelnotifier.SeriesHost {
                    @Composable
                    override fun CoverArt(
                        seriesUrl: String,
                        title: String,
                        author: String,
                        genre: String,
                        synopsis: String,
                        onGenerated: () -> Unit
                    ) = DesktopGenerateCoverButton(seriesUrl, title, author, genre, synopsis, onGenerated)
                }
            },
            LocalBackDispatcher provides state.back
        ) {
            // A verification launch only: the painted page under a bar of the app's own.
            val paintedSmoke = System.getProperty("novelnotifier.paintedSmoke").orEmpty().trim()
            if (paintedSmoke.isNotEmpty()) {
                PaintedSmoke(paintedSmoke)
            } else {
                // Only NuPane is keyed on holders (inside AppBody): keying the whole
                // AppBody tore down dropdowns and re-triggered LaunchedEffect(state.api)
                // after every NU sync in an infinite loop (Wayne, 2026-12-02).
                Box(Modifier.fillMaxSize()) {
                    AppBody(state, browserState is BrowserState.Ready)
                    Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) { BrowserBanner(state) }
                }
            }
        }
        }
    }
}

/** The screens; the browser banner sits over them at the bottom. */
@Composable
private fun AppBody(state: AppState, browserReady: Boolean) {
    // Novel Updates: its own workspace, like the computer's library. Nothing of it composes
    // before Chromium is up — its first composition scrapes, and there is no browser to scrape
    // with until then (the phone's WebView is always there; the desktop's is not).
    if (state.nuView) {
        when {
            !browserReady -> Text("Bringing up the browser…", Modifier.padding(24.dp))
            // The phone's data first: while it is being taken after a connect, nothing of
            // NU composes — and so nothing scrapes or walks the site.
            state.nuTakePhoneData -> NuDataGate(state)
            // Keyed on the holders so NU screens start fresh after a sync rebuilds them.
            else -> key(state.nuHolders()) { NuPane(state) }
        }
        return
    }
    // The desktop's own library stands on its own — with or without a phone.
    if (state.localView) {
        LocalLibraryPane(state)
        return
    }
    if (state.api == null || state.status == null) {
        ConnectScreen(state)
        return
    }
    val connected = state.status
    // First library load.
    LaunchedEffect(state.api) {
        val id = state.active?.libraryId.orEmpty().ifBlank {
            connected?.libraries?.firstOrNull()?.id ?: "default"
        }
        if (state.data == null) loadLibrary(state, id)
        // The phone's Novel Updates data is taken first (Wayne, 2026-12-01): once per
        // connect, where the phone's app serves it.
        if ((connected?.nu ?: 0) >= 1) syncNuNow(state, onConnect = true)
    }

    Scaffold(
        topBar = {
            Surface(tonalElevation = 3.dp) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)
                ) {
                    DeviceMenu(state, connected)
                    if (state.busy) {
                        Spacer(Modifier.width(8.dp))
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    }
                    // The message takes whatever is left and ellipsizes —
                    // the action buttons stay pinned right and visible at
                    // any window width (Disconnect used to get pushed out
                    // by long status text).
                    Text(
                        state.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End,
                        modifier = Modifier.weight(1f).padding(horizontal = 12.dp)
                    )
                    OutlinedButton(onClick = { state.showSuggestions = true }) { Text("Merge suggestions") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { state.localView = true }) { Text("This computer") }
                    Spacer(Modifier.width(6.dp))
                    OutlinedButton(onClick = { state.nuView = true }) { Text("Novel Updates") }
                    Spacer(Modifier.width(6.dp))
                    ScaleMenu(state)
                    Spacer(Modifier.width(6.dp))
                    ThemeMenu(state)
                    IconButton(onClick = { state.data?.library?.let { loadLibrary(state, it.id) } }) {
                        Icon(Icons.Filled.Refresh, "Refresh")
                    }
                    Spacer(Modifier.width(4.dp))
                    OutlinedButton(onClick = { state.disconnect() }) { Text("Disconnect") }
                }
            }
        }
    ) { padding ->
        Row(Modifier.fillMaxSize().padding(padding)) {
            ShelvesPane(state, Modifier.width(260.dp))
            SeriesListPane(state, Modifier.weight(1f))
            if (state.detailId != null) {
                DetailPane(state, Modifier.width(400.dp))
            }
        }
        if (state.showSuggestions) {
            SuggestionsPanel(state) { state.showSuggestions = false }
        }
    }
}

/** Keep in sync with packageVersion in build.gradle.kts — shown in the
 *  window title and error messages so a screenshot names its build. */
const val APP_VERSION = "0.3.0"

fun main() {
    application {
        val state = remember { AppState() }
        // Read once: the desktop's scaling does not change under a running app.
        val desktopDpi = remember {
            UiScale.desktopFontDpi { java.awt.Toolkit.getDefaultToolkit().getDesktopProperty(it) }
        }
        val javaScale = remember { UiScale.javaScale() }
        // In Java's own pixels, which is what Compose's density turns dp into here.
        val screen = remember { java.awt.Toolkit.getDefaultToolkit().screenSize }

        // The window opens at 1400 × 880 at the app's scale, and never larger than the screen:
        // at 150% that would be 2100 × 1320, more than a 1920 × 1080 display has.
        val initial = UiScale.factor(state.config.uiScale, desktopDpi, javaScale)
        val windowState = rememberWindowState(
            size = DpSize(
                min(1400.0 * initial, screen.width * 0.94).dp,
                min(880.0 * initial, screen.height * 0.90).dp
            )
        )

        Window(
            title = "NovelNotifier Companion $APP_VERSION",
            state = windowState,
            onCloseRequest = { state.browser.shutdown(); exitApplication() },
            onPreviewKeyEvent = { event ->
                // Escape is back on the desktop, for whichever screen is on top.
                if (event.type == KeyEventType.KeyDown && event.key == Key.Escape) state.back.back() else false
            },
            // The TASKBAR shows the WINDOW's icon (_NET_WM_ICON on Linux) —
            // without this the dock falls back to the generic Java mark even
            // though the menu entry carries the right one (live report,
            // Wayne 2026-11-02).
            icon = androidx.compose.ui.res.painterResource("icon.png")
        ) {
            // Java scales windows only in whole steps, and applies none on a desktop that
            // scales its text by a fraction, so the scale is Compose's density here.
            val system = LocalDensity.current
            val factor = UiScale.factor(state.config.uiScale, desktopDpi, system.density.toDouble())

            // The window's size is Java's pixels. When the scale changes, the window follows
            // by the same ratio, within the screen, so the layout keeps its proportions.
            var lastFactor by remember { mutableStateOf(factor) }
            LaunchedEffect(factor) {
                val ratio = factor / lastFactor
                lastFactor = factor
                if (ratio.isFinite() && ratio != 1.0) {
                    val maxWidth = screen.width * 0.94 / system.density
                    val maxHeight = screen.height * 0.90 / system.density
                    windowState.size = DpSize(
                        min(windowState.size.width.value * ratio, maxWidth).dp,
                        min(windowState.size.height.value * ratio, maxHeight).dp
                    )
                }
            }

            CompositionLocalProvider(
                LocalDensity provides Density(system.density * factor.toFloat(), system.fontScale)
            ) {
                App(state)
            }
        }
    }
}
