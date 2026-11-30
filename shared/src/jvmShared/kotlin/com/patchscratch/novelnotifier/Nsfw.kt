package com.patchscratch.novelnotifier

import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

/**
 * The Novel Updates half of SFW/NSFW mode (2026-10-14): which NU titles a
 * flagged reading list hides. The rule is deliberately dumb — a series is
 * hidden iff any list it belongs to is flagged. The phone's NsfwFilter hands
 * these two on (it keeps the JP sites' filters, the biometric unlock and the
 * dialog for a device with no lock — none of those can leave the app).
 */

/**
 * NU titles that live in any hidden reading list (from the snapshot's
 * reverse index). Pure so tests can drive it with a fake map.
 */
fun hiddenNuTitles(novelsByList: Map<String, List<Novel>>, hiddenListIds: Set<String>): Set<String> =
    if (hiddenListIds.isEmpty()) emptySet()
    else hiddenListIds.flatMap { id -> novelsByList[id].orEmpty().map { it.title } }.toSet()

fun filterNu(novels: List<Novel>, hiddenTitles: Set<String>, unlocked: Boolean): List<Novel> =
    if (unlocked || hiddenTitles.isEmpty()) novels
    else novels.filter { it.title !in hiddenTitles }

/**
 * Drawer row for every site home. Always visible in both modes — the row
 * itself must not leak what is hidden, only that hiding exists.
 */
@Composable
fun NsfwToggleRow(unlocked: Boolean, onToggle: () -> Unit) {
    NavigationDrawerItem(
        label = {
            Text(
                if (unlocked) t("Hide hidden (18+)  🙈", "非表示にする（18禁）  🙈")
                else t("Reveal hidden (18+)  🔒", "非表示を表示（18禁）  🔒")
            )
        },
        selected = false,
        onClick = onToggle
    )
}
