package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patchscratch.novelnotifier.LockFiles

/**
 * Dialog for editing a JP series' translation lock files (`prompt.txt`,
 * `glossary.txt`, `voices.txt`) via [AppState.localLocks] (shared atomic
 * storage + sync journal).
 */
@Composable
fun JpLockFilesDialog(
    state: AppState,
    seriesKey: String,
    seriesTitle: String,
    onDismiss: () -> Unit
) {
    val files = listOf(
        LockFiles.PROMPT to "Prompt",
        LockFiles.GLOSSARY to "Glossary",
        LockFiles.VOICES to "Voices"
    )
    var tab by remember { mutableIntStateOf(0) }
    val (fileName, label) = files[tab]
    var text by remember(seriesKey, fileName) {
        mutableStateOf(state.localLocks.read(seriesKey, fileName))
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Translation files — $seriesTitle", maxLines = 1) },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.widthIn(min = 520.dp).verticalScroll(rememberScrollState())
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    files.forEachIndexed { i, (_, title) ->
                        OutlinedButton(onClick = { tab = i }, enabled = tab != i) { Text(title) }
                    }
                }
                Text(
                    "Editing $fileName for this series (saved automatically).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = text,
                    onValueChange = { next ->
                        text = next
                        state.localLocks.write(seriesKey, fileName, next)
                    },
                    label = { Text(label) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 240.dp)
                )
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
