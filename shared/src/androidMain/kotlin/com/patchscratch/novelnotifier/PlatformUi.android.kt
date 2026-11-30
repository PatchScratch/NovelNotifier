package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable

/** Android's own back handling — the activity's dispatcher, as the screens always used it. */
@Composable
actual fun PlatformBackHandler(enabled: Boolean, onBack: () -> Unit) {
    androidx.activity.compose.BackHandler(enabled = enabled, onBack = onBack)
}
