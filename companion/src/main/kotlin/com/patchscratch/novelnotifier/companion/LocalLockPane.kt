package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.patchscratch.novelnotifier.LockFiles
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** One worker, first come first served: two keystrokes in a row land in that order. */
private val lockWrites = Dispatchers.IO.limitedParallelism(1)

/**
 * The translation lock files of this computer's library (Batch 7c): the
 * phone's "Translation files…" screen, for a mouse. Opened for the picked
 * series — its layer under the global one — or, with none picked, for the
 * global layer alone.
 *
 * Every change saves its own file, whole and at once, off the UI thread:
 * typing in the prompt never rewrites a glossary that a sync has just
 * extended. When something else writes a file while this is open, its field
 * reloads — unless the user is typing in it.
 */
@Composable
fun LocalLockFilesEditor(state: AppState) {
    val series = state.localLocksFor
    val locks = state.localLocks
    val seriesKey = series?.let { LocalLockFiles.keyOf(it) }.orEmpty()

    // Not the platform's narrow default width: six fields read better across the room this asks for.
    Dialog(onDismissRequest = { state.localLocksOpen = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.width(760.dp).height(680.dp).verticalScroll(rememberScrollState()).padding(16.dp)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text("Translation files", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    // Everything is already saved; this only leaves.
                    TextButton(onClick = { state.localLocksOpen = false }) { Text("Save & back") }
                }
                Text(
                    "Novel-mill style. The prompt sets the translator's style; a series prompt replaces the " +
                        "global one. Glossary and voice lines stack: global first, series after.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )

                Text("Global (all series)", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 6.dp))
                LockField(state, "", LockFiles.PROMPT, "prompt.txt — translator style")
                LockField(state, "", LockFiles.GLOSSARY, "glossary.txt — names & terms")
                LockField(state, "", LockFiles.VOICES, "voices.txt — character voices")
                ConflictNotice(state, "")

                if (series != null) {
                    Text("This series — ${series.name}", style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(vertical = 6.dp))
                    LockField(state, seriesKey, LockFiles.PROMPT, "prompt.txt (replaces global)")
                    LockField(state, seriesKey, LockFiles.GLOSSARY, "glossary.txt (appends)")
                    LockField(state, seriesKey, LockFiles.VOICES, "voices.txt (appends)")
                    ConflictNotice(state, seriesKey)
                }
            }
        }
    }
}

/**
 * One line when a layer holds conflict copies: older versions a sync kept
 * beside the winners of two edited lock files. They are safe and not used;
 * comparing and merging them is done here, on this computer (Wayne's
 * decision, 2026-11-29), one copy at a time.
 */
@Composable
private fun ConflictNotice(state: AppState, seriesKey: String) {
    var copies by remember(seriesKey) { mutableStateOf<List<java.io.File>>(emptyList()) }
    val locks = state.localLocks
    LaunchedEffect(seriesKey, locks.revision) { copies = locks.conflictCopies(seriesKey) }
    if (copies.isEmpty()) return
    val n = copies.size
    Column {
        Text(
            "Sync kept $n older ${if (n == 1) "copy" else "copies"} of a file here, unused (latest: ${copies.last().name}).",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.tertiary,
            modifier = Modifier.padding(vertical = 4.dp)
        )
        copies.forEach { copy ->
            TextButton(
                onClick = { state.localCompare = CompareRequest(seriesKey, LocalLockFiles.fileOf(copy.name), copy) },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) { Text("Compare ${copy.name}…", style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/**
 * One lock file as a field. Each change writes that file and nothing else;
 * a write from elsewhere reloads it, unless it has focus (the user's own
 * typing must never be pulled out from under them).
 */
@Composable
private fun LockField(state: AppState, seriesKey: String, name: String, label: String) {
    val locks = state.localLocks
    val file = locks.file(seriesKey, name)
    var text by remember(file) { mutableStateOf(locks.read(seriesKey, name)) }
    var focused by remember { mutableStateOf(false) }
    var seen by remember { mutableIntStateOf(locks.revision) }

    LaunchedEffect(locks.revision) {
        val revision = locks.revision
        if (revision != seen) {
            seen = revision
            if (!focused) text = locks.read(seriesKey, name)
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            CoroutineScope(lockWrites).launch { locks.write(seriesKey, name, it) }
        },
        label = { Text(label) },
        minLines = 3,
        modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
            .onFocusChanged { focused = it.isFocused }
    )
}
