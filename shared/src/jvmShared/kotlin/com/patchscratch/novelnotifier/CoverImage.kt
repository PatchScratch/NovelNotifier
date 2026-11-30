package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier

/**
 * An image loaded from a file or a URL, by each platform's image engine:
 * Coil 2 on Android through the app's own image loader, Coil 3 on the
 * desktop. Covers are decoration beside their title, so none has a
 * description.
 */
@Composable
fun CoverImage(model: Any?, contentScale: ContentScale, modifier: Modifier = Modifier) =
    PlatformImage(model, contentScale, modifier)

/** Each platform's image engine behind [CoverImage]. */
@Composable
expect fun PlatformImage(model: Any?, contentScale: ContentScale, modifier: Modifier)
