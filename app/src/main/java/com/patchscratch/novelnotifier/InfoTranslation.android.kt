package com.patchscratch.novelnotifier

import android.content.Context
import kotlinx.coroutines.flow.StateFlow

/**
 * The shared translated-info composables' engine on the phone: ML Kit
 * through MetadataTranslator, exactly as the screens called it before they
 * moved (Batch 7f). MainActivity provides it once, with the activity's
 * context — the one those screens read themselves.
 */
class AndroidInfoTranslation(private val context: Context) : InfoTranslation {
    override suspend fun translate(text: String): String? = MetadataTranslator.translateInfo(context, text)
    override val pending: StateFlow<Int> get() = MetadataTranslator.pending
}
