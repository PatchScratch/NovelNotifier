package com.patchscratch.novelnotifier

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.Modifier
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.disk.DiskCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import okio.Path.Companion.toOkioPath

/** The desktop's image engine: Coil 3, with the one loader below. */
@Composable
actual fun PlatformImage(model: Any?, contentScale: ContentScale, modifier: Modifier) {
    val files = LocalFiles.current
    remember(files) { DesktopImages.prepare(files) }
    coil3.compose.AsyncImage(
        model = model,
        contentDescription = null,
        contentScale = contentScale,
        modifier = modifier
    )
}

/**
 * The desktop's one image loader (Batch 7f): Coil 3 needs telling how to
 * reach the network and where to keep what it fetched. Covers are cached
 * under the files root, so a restart does not ask the site for them again
 * — the phone's Coil 2 keeps its own cache the same way.
 */
private object DesktopImages {
    private val ready = AtomicBoolean(false)

    fun prepare(files: File) {
        // The first composition to draw an image decides for the process.
        if (!ready.compareAndSet(false, true)) return
        SingletonImageLoader.setSafe { context ->
            ImageLoader.Builder(context)
                .components { add(OkHttpNetworkFetcherFactory()) }
                .diskCache {
                    DiskCache.Builder()
                        .directory(files.resolve("image_cache").toOkioPath())
                        .maxSizeBytes(256L * 1024 * 1024)
                        .build()
                }
                .build()
        }
    }
}
