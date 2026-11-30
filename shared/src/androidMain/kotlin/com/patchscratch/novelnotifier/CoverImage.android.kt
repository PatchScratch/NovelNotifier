package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier

/** Android's image engine: Coil 2, through the app's own image loader — the call the cover tile always made. */
@Composable
actual fun PlatformImage(model: Any?, contentScale: ContentScale, modifier: Modifier) {
    coil.compose.AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier
    )
}
