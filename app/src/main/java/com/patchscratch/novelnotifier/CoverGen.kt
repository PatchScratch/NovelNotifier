package com.patchscratch.novelnotifier

import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Shared "Generate cover (AI)" button for series detail screens. Shows for
 * cover-less series (and as "Regenerate" when the current cover is one we
 * generated); spins while working; on success the cover lands in CoverStore
 * and [onGenerated] fires so callers can refresh their own state.
 */
@Composable
fun GenerateCoverButton(
    context: Context,
    seriesUrl: String,
    title: String,
    author: String,
    genre: String,
    synopsis: String,
    onGenerated: () -> Unit
) {
    val prefs = context.getSharedPreferences("novel_prefs", Context.MODE_PRIVATE)
    val apiKey = prefs.getString("xlate_key", "").orEmpty()
    if (apiKey.isBlank()) return  // feature appears once the AI key exists
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failReason by remember { mutableStateOf<String?>(null) }

    fun run() {
        busy = true; failReason = null
        scope.launch {
            val model = prefs.getString("xlate_cover_model", CoverGenClient.DEFAULT_MODEL).orEmpty()
                .ifBlank { CoverGenClient.DEFAULT_MODEL }
            when (val result = CoverGenClient.generate(
                prefs.getString("xlate_endpoint", "https://openrouter.ai/api/v1").orEmpty(),
                apiKey, model,
                CoverGenClient.promptFor(
                    title, author, genre, synopsis,
                    prefs.getString("xlate_cover_prompt", "").orEmpty()
                )
            )) {
                is CoverGenClient.CoverResult.Success -> {
                    CoverStore.saveGenerated(context, seriesUrl, result.image, result.ext)
                    onGenerated()
                }
                is CoverGenClient.CoverResult.Failure ->
                    failReason = result.reason
            }
            busy = false
        }
    }

    Row(verticalAlignment = Alignment.CenterVertically) {
        TextButton(
            enabled = !busy,
            onClick = { run() }
        ) {
            Text(
                when {
                    busy -> t("Generating cover…", "カバー生成中…")
                    failReason != null -> t("Cover failed — retry (AI)", "カバー生成失敗 — 再試行（AI）")
                    CoverStore.isGenerated(context, seriesUrl) -> t("Regenerate cover (AI)", "カバーを再生成（AI）")
                    else -> t("Generate cover (AI)", "カバーを生成（AI）")
                }
            )
        }
        if (busy) CircularProgressIndicator(modifier = Modifier.padding(start = 8.dp).size(18.dp))
    }
    failReason?.let { reason ->
        ErrorDialog(
            title = t("Cover generation failed", "カバー生成に失敗しました"),
            message = reason,
            onRetry = { run() },
            onDismiss = { failReason = null }
        )
    }
}
