package com.patchscratch.novelnotifier

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap

/**
 * Cover images as local files (<files root>/covers/<seriesUrlHash>.<ext>), not
 * just URLs. Two reasons: offline-first grid, and backups/transfers that carry
 * the actual artwork so a new device does not re-download 1,400 images.
 *
 * The file level of the phone's CoverStore, which hands its calls on here;
 * the shared cover tile reads it directly. [files] is the files root — the
 * phone's filesDir, the companion's home directory.
 *
 * Files come straight from NU's CDN, which serves plain HTTP clients (verified
 * 2026-10-09) — no WebView pacing needed, but downloads stay sequential and
 * size-capped to be polite.
 */
object CoverFiles {

    private const val MAX_BYTES = 8 * 1024 * 1024
    private val COVER_UA = "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0"

    fun dir(files: File): File = files.resolve("covers").apply { mkdirs() }

    /** Filename prefix for a series — matches the series_cache hashing scheme. */
    private fun prefix(seriesUrl: String) = seriesUrl.hashCode().toUInt().toString()

    // Prefix→file index over the covers dir: ONE listing, then O(1) lookups.
    // localFile() used to listFiles() per call — harmless one-off, lethal on
    // the grid: lazy-grid prefetch composes tiles in bursts, each tile's
    // CoverThumb asked for its cover, and on a ~5K-cover library every scroll
    // allocated millions of File objects on MAIN until the heap ceiling put
    // the UI thread into a permanent GC (live ANR 2026-10-27, tablet).
    // Readers may hit this map from any thread: ConcurrentHashMap, rebuilt
    // by atomic swap (never mutated mid-flight), refreshed on a miss at most
    // once every 10s so cover-less grids can't listing-storm either.
    @Volatile private var coverIndex: ConcurrentHashMap<String, File>? = null
    @Volatile private var indexBuiltAt = 0L

    /** The root the index was built from: an index of one root is no use under another. */
    @Volatile private var indexedRoot: File? = null

    private fun index(files: File): ConcurrentHashMap<String, File> =
        coverIndex?.takeIf { indexedRoot == files } ?: rebuildIndex(files)

    private fun rebuildIndex(files: File): ConcurrentHashMap<String, File> =
        synchronized(this) {
            coverIndex?.takeIf { indexedRoot == files }?.let { return it }
            val fresh = ConcurrentHashMap<String, File>()
            dir(files).listFiles()?.forEach { fresh[it.name.substringBefore('.')] = it }
            coverIndex = fresh
            indexedRoot = files
            indexBuiltAt = System.currentTimeMillis()
            fresh
        }

    /** Drop the index after out-of-band writes (backup restore, sweeps). */
    fun invalidate() {
        coverIndex = null
        indexedRoot = null
    }

    fun localFile(files: File, seriesUrl: String): File? {
        if (seriesUrl.isBlank()) return null
        val p = prefix(seriesUrl)
        index(files)[p]?.let { if (it.exists()) return it }
        // Not indexed (or deleted since): maybe an out-of-band write landed.
        // At most one rebuild per 10s — misses are common (cover-less series)
        // and each rebuild is a full directory read.
        if (System.currentTimeMillis() - indexBuiltAt > 10_000) {
            coverIndex = null
            return index(files)[p]?.takeIf { it.exists() }
        }
        return null
    }

    fun hasLocal(files: File, seriesUrl: String): Boolean =
        localFile(files, seriesUrl) != null

    fun count(files: File): Int = dir(files).listFiles()?.size ?: 0

    // --- AI-generated covers ----------------------------------------------------
    // Provenance marker lives OUTSIDE covers/ (a covers/<hash>.ai file would
    // collide with localFile()'s prefix match and inflate count()).

    private fun genMarker(files: File, seriesUrl: String): File =
        files.resolve("covers_ai").apply { mkdirs() }.resolve(prefix(seriesUrl))

    /** True when the stored cover came from CoverGenClient (not the site). */
    fun isGenerated(files: File, seriesUrl: String): Boolean =
        seriesUrl.isNotBlank() && genMarker(files, seriesUrl).exists()

    /**
     * Store generated [bytes] as the cover for [seriesUrl] (extension [ext]),
     * replacing any earlier file for the series, and mark its provenance.
     */
    fun saveGenerated(files: File, seriesUrl: String, bytes: ByteArray, ext: String): File {
        val p = prefix(seriesUrl)
        dir(files).listFiles()?.forEach { if (it.name.startsWith("$p.")) it.delete() }
        val file = dir(files).resolve("$p.$ext")
        file.writeBytes(bytes)
        coverIndex?.put(p, file)
        genMarker(files, seriesUrl).writeText("1")
        DebugLog.log("COVER", "stored generated ${file.name} (${bytes.size}B) '$seriesUrl'")
        return file
    }

    /**
     * Download [coverUrl] into the store for [seriesUrl]. [CoverResult.file]
     * is null for blank/placeholder URLs, HTTP errors, or junk responses;
     * [CoverResult.httpFailed] distinguishes transport failures (the server
     * pushed back — callers cool down) from "no cover exists".
     */
    suspend fun download(files: File, seriesUrl: String, coverUrl: String): CoverResult {
        if (seriesUrl.isBlank() || usableCoverUrl(coverUrl).isBlank()) return CoverResult(null, false)
        if (hasLocal(files, seriesUrl)) return CoverResult(localFile(files, seriesUrl), false)
        return withContext(Dispatchers.IO) {
            try {
                val connection = URL(coverUrl).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("User-Agent", COVER_UA)
                if (connection.responseCode !in 200..299) {
                    DebugLog.log("COVER", "HTTP ${connection.responseCode} '$coverUrl'")
                    return@withContext CoverResult(null, true)
                }
                val ext = extension(connection.contentType, coverUrl)
                val bytes = connection.inputStream.use { it.readBytes() }
                if (bytes.isEmpty() || bytes.size > MAX_BYTES) return@withContext CoverResult(null, false)
                val file = dir(files).resolve("${prefix(seriesUrl)}.$ext")
                file.writeBytes(bytes)
                coverIndex?.put(prefix(seriesUrl), file)
                DebugLog.log("COVER", "stored ${file.name} (${bytes.size}B) '$seriesUrl'")
                CoverResult(file, false)
            } catch (e: Exception) {
                DebugLog.log("COVER", "download failed '$coverUrl'", e)
                CoverResult(null, true)
            }
        }
    }

    private fun extension(contentType: String?, url: String): String {
        val fromUrl = url.substringAfterLast('.', "").lowercase()
        if (fromUrl.length in 2..4 && fromUrl.all { it.isLetterOrDigit() }) return fromUrl
        return when {
            contentType?.contains("png") == true -> "png"
            contentType?.contains("webp") == true -> "webp"
            contentType?.contains("gif") == true -> "gif"
            else -> "jpg"
        }
    }
}

/** Outcome of a cover download; see [CoverFiles.download]. */
data class CoverResult(val file: File?, val httpFailed: Boolean)

/** True when [f] carries a real image magic — the v1 detector saved
 *  cover.XHTML documents as "covers" (id="cover" often points at the
 *  cover PAGE), which render as gray tiles. */
fun looksLikeImage(f: File): Boolean {
    if (!f.isFile || f.length() < 12) return false
    return runCatching {
        java.io.RandomAccessFile(f, "r").use { raf ->
            ByteArray(12).also { raf.readFully(it) }
        }
    }.getOrNull()?.let { h ->
        (h[0] == 0xFF.toByte() && h[1] == 0xD8.toByte()) ||                // JPEG
            (h[0] == 0x89.toByte() && h[1] == 0x50.toByte()) ||            // PNG
            (String(h, 0, 4) == "RIFF" && String(h, 8, 4) == "WEBP") ||    // WebP
            String(h, 0, 3) == "GIF" ||                                    // GIF
            (h[0] == 0x42.toByte() && h[1] == 0x4D.toByte())               // BMP
    } ?: false
}
