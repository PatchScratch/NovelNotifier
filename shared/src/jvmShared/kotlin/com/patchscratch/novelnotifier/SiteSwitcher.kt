package com.patchscratch.novelnotifier

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * The site switcher, shared by every drawer (NU, Syosetu, Kakuyomu,
 * AlphaPolis) so switching stays one menu from any workspace. A dropdown
 * since 2026-10-18 — four chips already filled the drawer's width and
 * more sites are coming; the button carries the ACTIVE site (short label)
 * and the menu lists the rest.
 *
 * Local libraries (Wayne, 2026-10-21) are sites in the dropdown too — the
 * "libraries ≈ sites" mapping. Each app hands its libraries in as
 * (id, name) pairs, and [onNewLibrary] creates one: null hides that row,
 * on a platform where the library is not this app's to make.
 */
@Composable
fun SiteSwitcherChips(
    activeSite: String,
    onSwitchSite: (String) -> Unit,
    localLibraries: List<Pair<String, String>>,
    onNewLibrary: (() -> Unit)?
) {
    var open by remember { mutableStateOf(false) }
    val sites = listOf(
        Triple("nu", "NU", "Novel Updates"),
        Triple("syosetu", t("Syosetu", "なろう"), "Syosetu"),
        Triple("kakuyomu", t("Kakuyomu", "カクヨム"), "Kakuyomu"),
        Triple("alphapolis", t("AlphaPolis", "アルファポリス"), "AlphaPolis")
    )
    val activeLib = localLibraries.firstOrNull { "local:${it.first}" == activeSite }
    val active = sites.firstOrNull { it.first == activeSite }?.second
        ?: activeLib?.second?.let { "📖 $it" }
        ?: activeSite
    Box(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp)
    ) {
        TextButton(
            onClick = { open = !open },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                t("Site", "サイト") + ": " + active + "  ▾",
                style = MaterialTheme.typography.titleSmall
            )
        }
        DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false }
        ) {
            sites.forEach { (id, label, full) ->
                DropdownMenuItem(
                    text = { Text((if (id == activeSite) "✓ " else "") + label + " · $full") },
                    onClick = {
                        open = false
                        if (id != activeSite) onSwitchSite(id)
                    }
                )
            }
            if (localLibraries.isNotEmpty()) {
                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }
            localLibraries.forEach { (id, name) ->
                val libId = "local:$id"
                DropdownMenuItem(
                    text = { Text((if (libId == activeSite) "✓ " else "") + "📖 " + name) },
                    onClick = {
                        open = false
                        if (libId != activeSite) onSwitchSite(libId)
                    }
                )
            }
            if (onNewLibrary != null) {
                DropdownMenuItem(
                    text = { Text("＋ " + t("New library…", "新しいライブラリ…")) },
                    onClick = {
                        open = false
                        // Create + switch — the new library opens empty and
                        // ready for its first import.
                        onNewLibrary()
                    }
                )
            }
        }
    }
}
