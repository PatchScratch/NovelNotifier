package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll

/**
 * Editor for the novel-mill-style translation lock files
 * (filesDir/xlate/…/prompt.txt, glossary.txt, voices.txt). Opened for one
 * series — from the reader, or from a series page (Route.XlateFiles names
 * the series, so this never shows a stale reader target). A blank key
 * edits the global layer only.
 *
 * Every change saves its own file, whole and at once (Batch 4): typing in
 * the prompt no longer rewrites a glossary that a sync or the auto-refine
 * has just extended. When something else writes a file while this screen is
 * open, its field reloads — unless the user is typing in it.
 */
@Composable
fun XlateFilesScreen(
    context: android.content.Context,
    seriesKey: String,
    seriesTitle: String,
    onBack: () -> Unit
) {
    val hasSeries = seriesKey.isNotBlank()

    Column(modifier = Modifier.fillMaxSize().screenInsets().verticalScroll(rememberScrollState())) {
        Row {
            // Everything is already saved; this only leaves.
            TextButton(onClick = onBack) {
                Text("‹ " + t("Save & back", "保存して戻る"))
            }
        }
        Text(
            t("Translation lock files (novel-mill style). The prompt sets the translator's style; a series prompt replaces the global one. Glossary and voice lines stack: global first, series after. Auto-refine appends new lines to the series files after each translated chapter.",
                "翻訳ロックファイル（novel-mill方式）。プロンプトは翻訳者のスタイルを決めます。シリーズのプロンプトは全体設定を置き換えます。用語集と声のメモは全局→シリーズの順に積み重なります。自動精錬は翻訳済みの各話のあと、シリーズファイルに新しい行を追記します。"),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )

        Text(
            t("Global (all series)", "全体（全シリーズ）"),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        )
        LockField(context, "", XlateStack.PROMPT, t("prompt.txt — translator style", "prompt.txt — 翻訳スタイル"))
        LockField(context, "", XlateStack.GLOSSARY, t("glossary.txt — names & terms", "glossary.txt — 人名・用語"))
        LockField(context, "", XlateStack.VOICES, t("voices.txt — character voices", "voices.txt — キャラの声"))
        ConflictNotice(context, "")

        if (hasSeries) {
            Text(
                t("This series", "このシリーズ") + " — " + seriesTitle.take(40),
                style = MaterialTheme.typography.titleMedium,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
            )
            LockField(context, seriesKey, XlateStack.PROMPT, t("prompt.txt (replaces global)", "prompt.txt（全体を置換）"))
            LockField(context, seriesKey, XlateStack.GLOSSARY, t("glossary.txt (appends)", "glossary.txt（追記）"))
            LockField(context, seriesKey, XlateStack.VOICES, t("voices.txt (appends)", "voices.txt（追記）"))
            ConflictNotice(context, seriesKey)
        }
    }
}

/**
 * One line when sync left conflict copies in this layer: the older versions
 * it kept beside the winners of two edited prompts. They are safe and not
 * used; comparing and merging them is the desktop's (Batch 7). Listed anew
 * whenever a lock file is written, which is also when a copy appears.
 */
@Composable
private fun ConflictNotice(context: android.content.Context, seriesKey: String) {
    var copies by remember(seriesKey) { mutableStateOf<List<java.io.File>>(emptyList()) }
    LaunchedEffect(seriesKey, XlateStack.revision) {
        copies = XlateStack.conflictCopies(context, seriesKey)
    }
    if (copies.isEmpty()) return
    val n = copies.size
    Text(
        t(
            "Sync kept $n older ${if (n == 1) "copy" else "copies"} of a file here, unused (latest: ${copies.last().name}).",
            "同期の競合で古いコピー${n}件を保持中（未使用・最新: ${copies.last().name}）。"
        ),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.tertiary,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
    )
}

/**
 * One lock file as a field. Each change writes that file and nothing else;
 * a write from elsewhere reloads it, unless it has focus (the user's own
 * typing must never be pulled out from under them).
 */
@Composable
private fun LockField(context: android.content.Context, seriesKey: String, name: String, label: String) {
    val file = XlateStack.file(context, seriesKey, name)
    var text by remember(file) { mutableStateOf(XlateStack.read(file)) }
    var focused by remember { mutableStateOf(false) }
    var seen by remember { mutableIntStateOf(XlateStack.revision) }

    LaunchedEffect(XlateStack.revision) {
        val revision = XlateStack.revision
        if (revision != seen) {
            seen = revision
            if (!focused) text = XlateStack.read(file)
        }
    }

    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            XlateStack.write(context, seriesKey, name, it)
        },
        label = { Text(label) },
        minLines = 2,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)
            .onFocusChanged { focused = it.isFocused }
    )
}
