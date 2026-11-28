package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/**
 * Correct one machine-translated paragraph (Wayne, 2026-11-28). The original
 * sits above the field for reference; the saved text is marked as a hand
 * edit and survives a re-translate. "Use machine translation again" lifts
 * that mark, so the next translate may replace the paragraph.
 */
@Composable
fun TranslationEditDialog(
    original: String,
    current: String,
    edited: Boolean,
    onSave: (String) -> Unit,
    onUseMachineAgain: () -> Unit,
    onDismiss: () -> Unit
) {
    var text by remember { mutableStateOf(current) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("Correct translation", "翻訳を修正")) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (original.isNotBlank()) {
                    Text(
                        text = original,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 6,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(bottom = 12.dp)
                    )
                }
                OutlinedTextField(
                    value = text,
                    onValueChange = { text = it },
                    label = { Text(t("Your translation", "あなたの翻訳")) },
                    minLines = 3,
                    maxLines = 12,
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = t(
                        "Saved corrections are kept when this chapter is translated again.",
                        "保存した修正は、この話を再翻訳しても保持されます。"
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp)
                )
                if (edited) {
                    // Lives in the body, not beside Cancel: in the button row
                    // this label starved Cancel of width and it wrapped
                    // mid-word ("Can cel" — S20+ rig, 2026-11-29).
                    TextButton(
                        onClick = onUseMachineAgain,
                        contentPadding = PaddingValues(0.dp)
                    ) {
                        Text(t("Use machine translation again", "機械翻訳に戻す"))
                    }
                    // Lifting the mark changes nothing on screen yet — say so.
                    Text(
                        text = t(
                            "Your correction stays until the chapter is next translated.",
                            "次にこの話を翻訳するまで、修正はそのまま表示されます。"
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onSave(text) }, enabled = text.isNotBlank()) {
                Text(t("Save", "保存"))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Cancel", "キャンセル")) }
        }
    )
}
