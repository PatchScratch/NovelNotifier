package com.patchscratch.novelnotifier

/**
 * How a book's title names its series and volume — one rule for the phone's
 * Local Library and the desktop's own (Batch 7), so both group the same
 * files the same way.
 */
object LibraryTitles {

    /**
     * Auto-grouping key: the title with its trailing volume token stripped
     * ("Re:Zero −Starting Life− Vol. 2" → "Re:Zero −Starting Life−").
     * Lowercased for MATCHING only — display name = [strippedTitle].
     */
    fun seriesKey(title: String): String = strippedTitle(title).lowercase()

    /** [title] without its volume token and edition qualifier — the series name a book's title declares. */
    fun strippedTitle(title: String): String {
        var t = title.trim()
        // Explicit markers: Vol./Volume/v/Book/第 + digits (+ optional 巻/卷).
        t = Regex(
            """\s*[-–—:：]?\s*(?:Vol(?:ume)?\.?|v\.?|Book|第)\s*\d+\s*[巻卷]?\s*$""",
            RegexOption.IGNORE_CASE
        ).replace(t, "")
        // Trailing "(4)" / "[4]".
        t = Regex("""\s*[\(\[]\s*\d+\s*[\)\]]\s*$""").replace(t, "")
        // Bare trailing number ("Title 12") — only when a real name remains
        // (the series "86" must not collapse to "").
        t = Regex("""\s+\d{1,3}\s*$""").replace(t, "")
        // Edition qualifiers that differ across volumes of one work
        // ("… (Light Novel) Vol. 6" vs plain "…") split the auto key.
        t = Regex("""\s*\((?:light novel|novel|ln)\)\s*$""", RegexOption.IGNORE_CASE).replace(t, "")
        // Punctuation drift between rips ("Ms. Elf!," vs "Ms. Elf!") must
        // not split keys either.
        return t.trim().trimEnd(',', ':', '，', '：').trim()
    }

    /** Volume ordinal for ordering; MAX_VALUE when absent → addedAt order. */
    fun volumeNumber(title: String): Int = Regex(
        """(?:Vol(?:ume)?\.?|v\.?|Book|第)\s*(\d+)|[\(\[]\s*(\d+)\s*[\)\]]|\s(\d{1,3})\s*$""",
        RegexOption.IGNORE_CASE
    ).find(title)?.let { m ->
        (m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { m.groupValues[3] })
            .toIntOrNull()
    } ?: Int.MAX_VALUE
}
