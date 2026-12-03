package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.InfoTranslation
import com.patchscratch.novelnotifier.KeyValueStore
import com.patchscratch.novelnotifier.TranslationClient
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/**
 * Desktop [InfoTranslation] engine for Japanese series titles, authors,
 * synopses, and tags rendered by `SeriesDetailScreen` / `TranslatedInfoText`.
 * Uses the user's configured OpenAI-compatible AI Translation settings
 * (`xlate_url`, `xlate_key`, `xlate_model`) with an in-memory cache so each
 * string is translated at most once per session.
 */
class DesktopInfoTranslation(private val prefs: KeyValueStore) : InfoTranslation {
    private val cache = ConcurrentHashMap<String, String>()
    private val _pending = MutableStateFlow(0)
    override val pending: StateFlow<Int> = _pending

    override suspend fun translate(text: String): String? {
        val clean = text.trim()
        if (clean.isBlank()) return null
        cache[clean]?.let { return it }
        val apiKey = prefs.getString("xlate_key", "").orEmpty().trim()
        if (apiKey.isBlank()) return null
        val apiUrl = prefs.getString("xlate_url", "https://api.openai.com/v1").orEmpty().trim()
        val model = prefs.getString("xlate_model", "gpt-4o-mini").orEmpty().trim()
        _pending.update { it + 1 }
        return try {
            val out = TranslationClient.translate(
                endpointBase = apiUrl,
                apiKey = apiKey,
                model = model,
                paragraphs = listOf(clean)
            )?.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
            if (out != null) cache[clean] = out
            out
        } finally {
            _pending.update { (it - 1).coerceAtLeast(0) }
        }
    }
}
