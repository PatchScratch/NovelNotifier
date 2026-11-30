package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** One conflict copy to look at: in which layer, of which file, and the copy itself. */
data class CompareRequest(val seriesKey: String, val name: String, val copy: File)

/**
 * Compare and merge (Batch 7d, Wayne's decision of 2026-11-29): the file as
 * it stands and the older copy a sync kept beside it, side by side, and a
 * result field that starts from what a line merge would make of the two.
 * The person decides — the result as written, the current text as it
 * stands, or the copy's text — and the copy goes: it was kept for this look.
 * A write here is noted like any other, so the phone learns of it.
 */
@Composable
fun LocalCompareDialog(state: AppState) {
    val request = state.localCompare ?: return
    val locks = state.localLocks
    // Read when the dialog opens: the files do not change under it.
    val current = remember(request) { locks.read(request.seriesKey, request.name) }
    val older = remember(request) { com.patchscratch.novelnotifier.LockFiles.read(request.copy) }
    val merged = remember(request) { locks.mergedText(request.seriesKey, request.name, request.copy) }
    var result by remember(request) { mutableStateOf(merged) }
    var confirmDiscard by remember { mutableStateOf(false) }
    val kept = remember(request) { LocalLockFiles.keptAt(request.copy.name) }

    fun finish(with: String?) {
        val r = request
        state.localCompare = null
        CoroutineScope(Dispatchers.IO).launch {
            locks.resolve(r.seriesKey, r.name, r.copy, with)
        }
    }

    // Not the platform's narrow default width: the two files and the row of decisions need the room.
    Dialog(onDismissRequest = { state.localCompare = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge, tonalElevation = 6.dp) {
            Column(Modifier.width(900.dp).height(720.dp).padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Compare and merge", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClick = { state.localCompare = null }) { Text("Close") }
                }
                Text(
                    "${request.name}: this computer's file as it stands, and an older copy the sync kept" +
                        (kept?.let { " on ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date(it))}" } ?: "") +
                        ". Only the file is used; the copy waits here for your decision.",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(bottom = 8.dp)
                )
                Row(Modifier.fillMaxWidth().height(230.dp)) {
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Text("Current file", style = MaterialTheme.typography.labelLarge)
                        PaneText(current, Modifier.weight(1f))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f).fillMaxHeight()) {
                        Text("Older copy — ${request.copy.name}", style = MaterialTheme.typography.labelLarge)
                        PaneText(older, Modifier.weight(1f))
                    }
                }
                Text("Result — what the file will say", style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 8.dp))
                OutlinedTextField(
                    value = result, onValueChange = { result = it },
                    // The colour is named: a style of its own would otherwise leave the text colourless.
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.onSurface),
                    minLines = 4,
                    modifier = Modifier.fillMaxWidth().weight(1f)
                )
                // The decisions. Discarding without a save is the one that loses
                // something, so it asks first — here, not in a dialog over this one
                // (which this desktop does not show).
                if (confirmDiscard) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        Text(
                            "Keep the file as it is and delete the copy for good?",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { confirmDiscard = false }) { Text("Keep the copy") }
                        Spacer(Modifier.width(8.dp))
                        Button(
                            onClick = { confirmDiscard = false; finish(null) },
                            colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                        ) { Text("Delete the copy") }
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                        TextButton(onClick = { result = merged }, enabled = result != merged) { Text("Both sets of lines") }
                        TextButton(onClick = { result = older }, enabled = result != older) { Text("Take the copy's text") }
                        Spacer(Modifier.weight(1f))
                        // The current text stands; the copy goes.
                        OutlinedButton(onClick = { confirmDiscard = true }) { Text("Keep the file, discard the copy") }
                        Spacer(Modifier.width(8.dp))
                        Button(onClick = { finish(result) }, enabled = result.isNotBlank()) { Text("Save result, discard the copy") }
                    }
                }
            }
        }
    }
}

/** A file's text as it is, in a box that scrolls: for reading, not editing. */
@Composable
private fun PaneText(text: String, modifier: Modifier = Modifier) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceVariant,
        modifier = modifier.fillMaxWidth().padding(top = 4.dp)
    ) {
        Text(
            text.ifBlank { "(empty)" },
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(8.dp)
        )
    }
}
