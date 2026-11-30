package com.patchscratch.novelnotifier

import android.content.Context
import java.io.File

/**
 * Per-book chapter translations for the LOCAL LIBRARY (v3.0.1): the epub
 * files themselves are never rewritten — translations live beside them as
 * JSON sidecars, exactly like the site books' EpubStore translations.
 * Shape: filesDir/local_translations/<bookId>.json → { index: [paras] }.
 *
 * The file logic lives in :shared (TranslationSidecar) so the desktop gets
 * the same store; this object only resolves the directory. Hand edits to a
 * paragraph are marked there and survive re-translation (Wayne, 2026-11-28).
 */
object LocalTranslationStore {

    /** Where the sidecars live: filesDir/local_translations, made on first use. */
    internal fun dir(context: Context) = File(context.filesDir, "local_translations").apply { mkdirs() }

    /** A stored chapter's translation as it stands, hand corrections included; null when it has none. */
    fun get(context: Context, bookId: String, chapterIndex: Int): List<String>? =
        TranslationSidecar.get(dir(context), bookId, chapterIndex)

    /**
     * Fold another device's translation of one chapter into this book's
     * sidecar (sync, Batch 4; the rule is TranslationSync.mergeChapter). False
     * when nothing changed. [origin] — the peer whose change it is — goes to
     * the journal under that name.
     */
    fun applySynced(
        context: Context, bookId: String, chapterIndex: Int, incoming: TranslationSync.Chapter, origin: String?
    ): Boolean = TranslationSidecar.applySynced(dir(context), bookId, chapterIndex, incoming, origin)

    /** Which paragraphs of a chapter were corrected by hand. */
    fun meta(context: Context, bookId: String, chapterIndex: Int): TranslationEdits.Meta? =
        TranslationSidecar.meta(dir(context), bookId, chapterIndex)

    /** Store fresh machine output, keeping hand-edited paragraphs. Returns what is now stored. */
    fun putMerged(
        context: Context, bookId: String, chapterIndex: Int, paragraphs: List<String>
    ): TranslationEdits.Merged = TranslationSidecar.putMerged(dir(context), bookId, chapterIndex, paragraphs)

    /** Correct one paragraph by hand. Null when the chapter has no translation to edit. */
    fun edit(
        context: Context, bookId: String, chapterIndex: Int, index: Int, text: String
    ): List<String>? = TranslationSidecar.edit(dir(context), bookId, chapterIndex, index, text)

    /** Lift the mark on one paragraph; the next translate may replace it. */
    fun clearEdit(context: Context, bookId: String, chapterIndex: Int, index: Int): List<String>? =
        TranslationSidecar.clearEdit(dir(context), bookId, chapterIndex, index)

    /** Whether the book's chapter carries a translation. */
    fun has(context: Context, bookId: String, chapterIndex: Int): Boolean =
        TranslationSidecar.has(dir(context), bookId, chapterIndex)

    /** How many chapters of the book carry a translation (menu coverage). */
    fun translatedCount(context: Context, bookId: String, chapterCount: Int): Int =
        TranslationSidecar.translatedCount(dir(context), bookId, chapterCount)

    /** Forget every translation of a book — when it leaves the library. Nothing else is touched. */
    fun deleteBook(context: Context, bookId: String) {
        TranslationSidecar.deleteBook(dir(context), bookId)
    }
}
