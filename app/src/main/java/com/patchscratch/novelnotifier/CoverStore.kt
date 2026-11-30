package com.patchscratch.novelnotifier

import android.content.Context
import java.io.File

/**
 * Cover images as local files (filesDir/covers/<seriesUrlHash>.<ext>). The
 * file level lives in the shared module since Batch 7f — CoverFiles, which
 * the shared cover tile reads directly. This object keeps the app's names
 * and hands every call on with its files root, so no caller changed.
 */
object CoverStore {

    fun dir(context: Context): File = CoverFiles.dir(context.filesDir)

    fun localFile(context: Context, seriesUrl: String): File? = CoverFiles.localFile(context.filesDir, seriesUrl)

    fun hasLocal(context: Context, seriesUrl: String): Boolean = CoverFiles.hasLocal(context.filesDir, seriesUrl)

    fun count(context: Context): Int = CoverFiles.count(context.filesDir)

    /** Drop the index after out-of-band writes (backup restore, sweeps). */
    fun invalidate() = CoverFiles.invalidate()

    /** True when the stored cover came from CoverGenClient (not the site). */
    fun isGenerated(context: Context, seriesUrl: String): Boolean = CoverFiles.isGenerated(context.filesDir, seriesUrl)

    fun saveGenerated(context: Context, seriesUrl: String, bytes: ByteArray, ext: String): File =
        CoverFiles.saveGenerated(context.filesDir, seriesUrl, bytes, ext)

    suspend fun download(context: Context, seriesUrl: String, coverUrl: String): CoverResult =
        CoverFiles.download(context.filesDir, seriesUrl, coverUrl)
}
