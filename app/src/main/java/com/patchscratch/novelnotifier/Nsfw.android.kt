package com.patchscratch.novelnotifier

import android.content.Intent
import android.provider.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

/**
 * SFW/NSFW mode (2026-10-14): one biometric-gated master switch that hides
 * user-flagged lists/categories and all R18 surfaces until unlocked.
 *
 * The rule is deliberately dumb — a series is hidden iff any list/category
 * it belongs to is flagged. Hidden units are the site-native groupings
 * (NU reading lists, Syosetu 分類) plus client-side categories for flat-
 * follow sites (Kakuyomu; see CategoryStore). Unlock state lives only in
 * AppViewModel memory: fresh processes and ON_STOP re-lock, so the app
 * always wakes up in SFW mode.
 */
object NsfwFilter {

    // The NU rules live in the shared module since Batch 7f (the NU list
    // screen renders there); these hand the call on, so no caller changed.
    fun hiddenNuTitles(novelsByList: Map<String, List<Novel>>, hiddenListIds: Set<String>): Set<String> =
        com.patchscratch.novelnotifier.hiddenNuTitles(novelsByList, hiddenListIds)

    fun filterNu(novels: List<Novel>, hiddenTitles: Set<String>, unlocked: Boolean): List<Novel> =
        com.patchscratch.novelnotifier.filterNu(novels, hiddenTitles, unlocked)

    fun filterSyosetu(bookmarks: List<SyosetuBookmark>, hiddenCats: Set<String>, unlocked: Boolean): List<SyosetuBookmark> =
        if (unlocked || hiddenCats.isEmpty()) bookmarks
        else bookmarks.filter { it.category !in hiddenCats }

    /** Kakuyomu works assigned to a hidden client-side category. */
    fun hiddenKakuyomuWorkIds(cats: CategoryState): Set<String> {
        val hiddenIds = cats.cats.filter { it.hidden }.map { it.id }.toSet()
        if (hiddenIds.isEmpty()) return emptySet()
        return cats.assign.filterValues { it in hiddenIds }.keys
    }

    fun filterKakuyomu(works: List<KakuyomuWork>, hiddenWorkIds: Set<String>, unlocked: Boolean): List<KakuyomuWork> =
        if (unlocked || hiddenWorkIds.isEmpty()) works
        else works.filter { it.id !in hiddenWorkIds }

    /** AlphaPolis works in hidden client-side categories (same layer). */
    fun hiddenAlpWorkIds(cats: CategoryState): Set<String> = hiddenKakuyomuWorkIds(cats)

    fun filterAlphapolis(works: List<AlpWork>, hiddenWorkIds: Set<String>, unlocked: Boolean): List<AlpWork> =
        if (unlocked || hiddenWorkIds.isEmpty()) works
        else works.filter { it.id !in hiddenWorkIds }
}


/**
 * Shown when the unlock attempt finds no lockscreen credential at all:
 * hiding content behind nothing would be a lie, so offer the way out.
 */
@Composable
fun NeedsDeviceLockDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(t("No screen lock set", "画面ロックが未設定です")) },
        text = {
            Text(
                t(
                    "Hidden (18+) content is locked with your fingerprint or screen lock. Set one up in Android security settings to use it.",
                    "非表示（18禁）コンテンツは指紋または画面ロックで保護されます。使用するにはAndroidのセキュリティ設定でロックを設定してください。"
                )
            )
        },
        confirmButton = {
            TextButton(onClick = {
                onDismiss()
                context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS))
            }) { Text(t("Open security settings", "セキュリティ設定を開く")) }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(t("Close", "閉じる")) }
        }
    )
}
