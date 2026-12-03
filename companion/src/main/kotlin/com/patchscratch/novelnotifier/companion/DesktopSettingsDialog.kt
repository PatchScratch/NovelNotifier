package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.patchscratch.novelnotifier.LocalPrefs
import com.patchscratch.novelnotifier.SiteCookies

/**
 * Unified desktop Settings dialog reachable from This computer's library and
 * the Japanese site drawers: Appearance (Theme + UI Scale), Devices & Pairing,
 * and Site sessions (Novel Updates, Syosetu, Kakuyomu, AlphaPolis).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DesktopSettingsDialog(
    state: AppState,
    onNuSignIn: (() -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val prefs = LocalPrefs.current
    val nu = state.nuHolders().nu
    var syosetuLoggedIn by remember { mutableStateOf(prefs.getBoolean("syosetu_logged_in", false)) }
    var kakuyomuLoggedIn by remember { mutableStateOf(prefs.getBoolean("kakuyomu_logged_in", false)) }
    var alpLoggedIn by remember { mutableStateOf(prefs.getBoolean("alphapolis_logged_in", false)) }
    var xlateUrl by remember { mutableStateOf(prefs.getString("xlate_url", "https://openrouter.ai/api/v1").orEmpty()) }
    var xlateKey by remember { mutableStateOf(prefs.getString("xlate_key", "").orEmpty()) }
    var xlateModel by remember { mutableStateOf(prefs.getString("xlate_model", "gpt-4o-mini").orEmpty()) }
    var xlateCoverModel by remember {
        mutableStateOf(
            prefs.getString("xlate_cover_model", com.patchscratch.novelnotifier.CoverGenClient.DEFAULT_MODEL).orEmpty()
        )
    }
    val libDir = state.config.libraryFolder.takeIf { it.isNotBlank() }?.let { java.io.File(it) }
    var trashInfo by remember(libDir) { mutableStateOf(libDir?.let { state.local.trashSummary(it) } ?: (0 to 0L)) }
    var confirmEmptyTrash by remember { mutableStateOf(false) }

    val themeOptions = listOf(
        "system" to "System",
        "light" to "Light",
        "dark" to "Dark",
        "amoled" to "AMOLED"
    )
    val scaleOptions = listOf(
        0.0 to "Auto",
        1.0 to "100%",
        1.25 to "125%",
        1.5 to "150%",
        1.75 to "175%",
        2.0 to "200%"
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Settings") },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.widthIn(min = 420.dp).verticalScroll(rememberScrollState())
            ) {
                Text("Appearance", style = MaterialTheme.typography.titleSmall)
                Text("Theme", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    themeOptions.forEach { (key, label) ->
                        OutlinedButton(
                            onClick = { state.updateConfig { it.copy(themeMode = key) } },
                            enabled = state.config.themeMode != key
                        ) { Text(label) }
                    }
                }
                Text("UI scale", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    scaleOptions.forEach { (pct, label) ->
                        OutlinedButton(
                            onClick = { state.updateConfig { it.copy(uiScale = pct) } },
                            enabled = state.config.uiScale != pct
                        ) { Text(label) }
                    }
                }

                HorizontalDivider()

                Text("Devices & Pairing", style = MaterialTheme.typography.titleSmall)
                Text(
                    if (state.api != null) "Connected to ${state.status?.device?.ifBlank { null } ?: "paired device"}."
                    else "Pair a phone or tablet over Wi-Fi to sync your library, covers, and translations.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        state.localView = false
                        state.nuView = false
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text(if (state.api != null) "Manage paired devices…" else "Pair a phone…") }

                HorizontalDivider()

                Text("Site sessions", style = MaterialTheme.typography.titleSmall)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text("Novel Updates", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
                    val nuSignedIn = !nu.loginState.startsWith("Not")
                    Text(
                        if (nuSignedIn) "Signed in" else "Signed out",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (nuSignedIn) {
                        OutlinedButton(onClick = { nu.onLoggedOut() }) { Text("Sign out") }
                    } else if (onNuSignIn != null) {
                        OutlinedButton(onClick = { onDismiss(); onNuSignIn() }) { Text("Sign in") }
                    }
                }
                SiteSessionRow("Syosetu", syosetuLoggedIn) {
                    SiteCookies.clear("https://syosetu.com/")
                    prefs.edit { putBoolean("syosetu_logged_in", false) }
                    syosetuLoggedIn = false
                }
                SiteSessionRow("Kakuyomu", kakuyomuLoggedIn) {
                    SiteCookies.clear("https://kakuyomu.jp/")
                    prefs.edit { putBoolean("kakuyomu_logged_in", false) }
                    kakuyomuLoggedIn = false
                }
                SiteSessionRow("AlphaPolis", alpLoggedIn) {
                    SiteCookies.clear("https://www.alphapolis.co.jp/")
                    prefs.edit { putBoolean("alphapolis_logged_in", false) }
                    alpLoggedIn = false
                }

                HorizontalDivider()

                Text("AI (Translation & Covers)", style = MaterialTheme.typography.titleSmall)
                OutlinedTextField(
                    value = xlateUrl,
                    onValueChange = { xlateUrl = it; prefs.edit { putString("xlate_url", it.trim()) } },
                    label = { Text("API base URL") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = xlateKey,
                    onValueChange = { xlateKey = it; prefs.edit { putString("xlate_key", it.trim()) } },
                    label = { Text("API key") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = xlateModel,
                    onValueChange = { xlateModel = it; prefs.edit { putString("xlate_model", it.trim()) } },
                    label = { Text("Translation model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = xlateCoverModel,
                    onValueChange = { xlateCoverModel = it; prefs.edit { putString("xlate_cover_model", it.trim()) } },
                    label = { Text("Cover generation model") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                if (libDir != null) {
                    HorizontalDivider()
                    Text("Trash", style = MaterialTheme.typography.titleSmall)
                    val (tCount, tBytes) = trashInfo
                    val mb = "%.1f MB".format(tBytes / (1024.0 * 1024.0))
                    Text(
                        if (tCount == 0) "Trash is empty." else "$tCount file(s) ($mb) in .Trash.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (tCount > 0) {
                        if (confirmEmptyTrash) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    state.local.emptyTrash(libDir)
                                    trashInfo = state.local.trashSummary(libDir)
                                    confirmEmptyTrash = false
                                }) { Text("Confirm permanent delete") }
                                OutlinedButton(onClick = { confirmEmptyTrash = false }) { Text("Cancel") }
                            }
                        } else {
                            OutlinedButton(onClick = { confirmEmptyTrash = true }) { Text("Empty Trash…") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}

@Composable
private fun SiteSessionRow(name: String, signedIn: Boolean, onSignOut: () -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(name, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Text(
            if (signedIn) "Signed in" else "Signed out",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (signedIn) {
            OutlinedButton(onClick = onSignOut) { Text("Sign out") }
        }
    }
}
