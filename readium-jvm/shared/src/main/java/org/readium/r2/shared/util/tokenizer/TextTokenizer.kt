/*
 * Copyright 2022 Readium Foundation. All rights reserved.
 * Use of this source code is governed by the BSD-style license
 * available in the top-level LICENSE file of the project.
 */

package org.readium.r2.shared.util.tokenizer

import java.text.BreakIterator
import java.util.*
import org.readium.r2.shared.ExperimentalReadiumApi
import org.readium.r2.shared.util.Language

/** A tokenizer splitting a String into range tokens (e.g. words, sentences, etc.). */
@ExperimentalReadiumApi
public typealias TextTokenizer = Tokenizer<String, IntRange>

/** A text token unit which can be used with a [TextTokenizer]. */
@ExperimentalReadiumApi
public enum class TextUnit {
    Word,
    Sentence,
    Paragraph,
}

/**
 * A default cluster [TextTokenizer] taking advantage of the best capabilities of the platform.
 */
@ExperimentalReadiumApi
public class DefaultTextContentTokenizer private constructor(
    private val tokenizer: TextTokenizer,
) : TextTokenizer by tokenizer {
    public constructor(unit: TextUnit, language: Language?) : this(
        IcuTextTokenizer(language = language, unit = unit)
    )
}

/**
 * Implementation of a [TextTokenizer] taking into account languages specificities.
 *
 * The name is kept from Android, where it used ICU. On a desktop JVM it is backed by the
 * JDK's `java.text.BreakIterator`, whose rules are close to ICU's but not the same, so
 * the tokens can differ for some languages.
 */
@ExperimentalReadiumApi
public class IcuTextTokenizer(language: Language?, unit: TextUnit) : TextTokenizer {

    private val unit = unit

    private val iterator: BreakIterator

    init {
        val loc = language?.locale ?: Locale.ROOT
        iterator = when (unit) {
            TextUnit.Word -> BreakIterator.getWordInstance(loc)
            TextUnit.Sentence -> BreakIterator.getSentenceInstance(loc)
            TextUnit.Paragraph -> throw IllegalArgumentException(
                "IcuTextTokenizer does not handle TextContentUnit.Paragraph"
            )
        }
    }

    override fun tokenize(data: String): List<IntRange> {
        if (unit != TextUnit.Sentence) {
            return tokenizePart(data, offset = 0)
        }

        // ICU, and with it Android, ends a sentence at a line break. The JDK's iterator does
        // not, so each line is tokenized on its own. The line terminator stays with the
        // sentence before it, and [sanitizeRange] trims it off.
        return buildList {
            var offset = 0
            for (line in LINES.findAll(data)) {
                addAll(tokenizePart(line.value, offset))
                offset += line.value.length
            }
        }
    }

    /** Tokenizes [text], which begins at [offset] of the whole content. */
    private fun tokenizePart(text: String, offset: Int): List<IntRange> {
        iterator.setText(text)
        var start: Int = iterator.first()
        var end: Int = iterator.next()
        return buildList {
            while (end != BreakIterator.DONE) {
                text.sanitizeRange(start, end)
                    ?.let { add(offset + it.first until (offset + it.last + 1)) }

                start = end
                end = iterator.next()
            }
        }
    }

    private companion object {
        /** The lines of a text, each with its terminator, if it has one. */
        val LINES = Regex("""[^\n]*\n|[^\n]+""")
    }
}

/**
 * A naive [Tokenizer] relying on java.text.BreakIterator to split the content.
 *
 * It is the same iterator as [IcuTextTokenizer], with the default locale instead of the
 * publication's language. Use [IcuTextTokenizer] for better results.
 */
@ExperimentalReadiumApi
public class NaiveTextTokenizer(unit: TextUnit) : TextTokenizer {
    private val iterator: java.text.BreakIterator = when (unit) {
        TextUnit.Word -> java.text.BreakIterator.getWordInstance()
        TextUnit.Sentence -> java.text.BreakIterator.getSentenceInstance()
        TextUnit.Paragraph -> throw IllegalArgumentException(
            "NaiveTextTokenizer does not handle TextContentUnit.Paragraph"
        )
    }

    override fun tokenize(data: String): List<IntRange> {
        iterator.setText(data)
        var start: Int = iterator.first()
        var end: Int = iterator.next()
        return buildList {
            while (end != java.text.BreakIterator.DONE) {
                data.sanitizeRange(start, end)
                    ?.let { add(it) }

                start = end
                end = iterator.next()
            }
        }
    }
}

/**
 * Returns a substring range from the given [start] and [end] indices, after checking that
 * the token is not blank and trimming trailing whitespaces.
 */
private fun String.sanitizeRange(start: Int, end: Int): IntRange? {
    val token = substring(start, end)
    val trimmedToken = token.trimEnd()
    if (!trimmedToken.any { it.isLetterOrDigit() }) {
        return null
    }
    return start until (start + trimmedToken.length)
}
