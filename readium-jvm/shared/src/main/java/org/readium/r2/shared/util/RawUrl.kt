package org.readium.r2.shared.util

import java.io.ByteArrayOutputStream
import java.net.URI
import java.net.URISyntaxException

/**
 * The pieces of a raw URL string, each one still percent-encoded.
 *
 * [scheme] has no `:`, [authority] has no `//` (and is the empty string for
 * `file:///path`), [query] has no `?` and [fragment] has no `#`. A missing
 * piece is null.
 *
 * Readium's URL type was built on Android's `Uri`, which keeps the string as
 * written and edits one piece at a time. This is the same idea for a plain
 * JVM: [parse] splits the string with the regular expression of RFC 3986
 * appendix B, [copy] swaps pieces, and `toString()` puts them back together,
 * so a piece that was not touched comes out byte for byte as it went in.
 */
internal class RawUrl(
    val scheme: String?,
    val authority: String?,
    val path: String,
    val query: String?,
    val fragment: String?,
) {

    /** The same URL with some pieces replaced. */
    fun copy(
        scheme: String? = this.scheme,
        authority: String? = this.authority,
        path: String = this.path,
        query: String? = this.query,
        fragment: String? = this.fragment,
    ): RawUrl = RawUrl(scheme, authority, path, query, fragment)

    override fun toString(): String = buildString {
        if (scheme != null) {
            append(scheme)
            append(':')
        }
        if (authority != null) {
            append("//")
            append(authority)
        }
        append(path)
        if (query != null) {
            append('?')
            append(query)
        }
        if (fragment != null) {
            append('#')
            append(fragment)
        }
    }

    companion object {
        // RFC 3986, appendix B: scheme, authority, path, query, fragment.
        private val PATTERN = Regex("""^(([^:/?#]+):)?(//([^/?#]*))?([^?#]*)(\?([^#]*))?(#([\s\S]*))?""")

        fun parse(raw: String): RawUrl {
            val m = checkNotNull(PATTERN.matchEntire(raw)) { "Not a URL: $raw" }
            // An optional piece is absent unless its separator was matched.
            fun piece(separator: Int, value: Int): String? =
                m.groupValues[value].takeIf { m.groupValues[separator].isNotEmpty() }

            return RawUrl(
                scheme = m.groupValues[2].takeIf { it.isNotEmpty() },
                authority = piece(3, 4),
                path = m.groupValues[5],
                query = piece(6, 7),
                fragment = piece(8, 9),
            )
        }
    }
}

private const val HEX = "0123456789ABCDEF"

/**
 * Percent-encodes [s] the way Android's `Uri.encode` does: every UTF-8 byte
 * that is not a letter, a digit, one of `_ - ! . ~ ' ( ) *`, or one of
 * [allow], becomes `%XX` with upper-case digits.
 */
internal fun percentEncode(s: String, allow: String = ""): String {
    val bytes = s.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size)
    for (b in bytes) {
        val v = b.toInt() and 0xFF
        val c = v.toChar()
        val keep = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
            c == '_' || c in "-!.~'()*" || allow.indexOf(c) >= 0
        if (keep) {
            out.append(c)
        } else {
            out.append('%').append(HEX[v shr 4]).append(HEX[v and 0xF])
        }
    }
    return out.toString()
}

/**
 * Percent-decodes [s] as UTF-8, the way Android's `Uri.decode` does: a `%`
 * that does not start an escape is a `%`, and bytes that are not valid UTF-8
 * become U+FFFD. With [plusIsSpace], each `+` is a space, as in a query value.
 */
internal fun percentDecode(s: String, plusIsSpace: Boolean = false): String {
    if (!s.contains('%') && !(plusIsSpace && s.contains('+'))) return s
    val out = ByteArrayOutputStream(s.length)
    var i = 0
    while (i < s.length) {
        val c = s[i]
        if (plusIsSpace && c == '+') {
            out.write(' '.code)
            i++
        } else if (c == '%' && i + 2 < s.length && s[i + 1].isHex() && s[i + 2].isHex()) {
            out.write(s.substring(i + 1, i + 3).toInt(16))
            i += 3
        } else {
            // Not an escape: the character's own UTF-8 bytes (two chars for a surrogate pair).
            val end = if (Character.isHighSurrogate(c) && i + 1 < s.length) i + 2 else i + 1
            val bytes = s.substring(i, end).toByteArray(Charsets.UTF_8)
            out.write(bytes, 0, bytes.size)
            i = end
        }
    }
    return String(out.toByteArray(), Charsets.UTF_8)
}

private fun Byte.isHex(): Boolean =
    (toInt() and 0xFF).toChar().isHex()

private fun Char.isHex(): Boolean =
    this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

/**
 * The last segment of a raw (encoded) path, decoded — null when the path has
 * no segment. Segments are cut on `/` before decoding, as Android's `Uri`
 * does, so an encoded `/` (`%2F`) stays inside its segment.
 */
internal fun lastPathSegment(rawPath: String): String? =
    rawPath.split('/').filter { it.isNotEmpty() }.lastOrNull()?.let(::percentDecode)

/**
 * The parameters of a raw query, in order, as (name, value): `+` is a space
 * and `%XX` is decoded in both; the value is null when the parameter has no
 * `=`. Empty entries are skipped.
 */
internal fun parseQuery(rawQuery: String?): List<Pair<String, String?>> {
    if (rawQuery == null) return emptyList()
    return rawQuery.split('&').filter { it.isNotEmpty() }.map { entry ->
        val equals = entry.indexOf('=')
        if (equals < 0) {
            percentDecode(entry, plusIsSpace = true) to null
        } else {
            percentDecode(entry.substring(0, equals), plusIsSpace = true) to
                percentDecode(entry.substring(equals + 1), plusIsSpace = true)
        }
    }
}

/**
 * Collapses `.` and `..` segments in a DECODED path with `/` as the only
 * separator, the way `File.normalize()` does it on Android — which is what
 * Readium used. That follows the platform's separator, so a Windows desktop
 * would have got backslashes in its URLs.
 */
internal fun normalizeDecodedPath(path: String): String {
    val absolute = path.startsWith('/')
    val segments = ArrayDeque<String>()
    for (segment in path.split('/')) {
        when (segment) {
            "", "." -> {}
            ".." -> {
                if (segments.isNotEmpty() && segments.last() != "..") segments.removeLast()
                else if (!absolute) segments.addLast("..")
            }
            else -> segments.addLast(segment)
        }
    }
    return (if (absolute) "/" else "") + segments.joinToString("/")
}

/**
 * `file:/path` is not a valid file URL: it lacks the empty authority of
 * `file:///path`. Adds it.
 */
internal fun RawUrl.addFileAuthority(): RawUrl =
    if (scheme?.lowercase() != "file" || authority != null) this else copy(authority = "")

/**
 * Quotes the characters a URI may not contain unescaped — a space, `"`, a
 * non-ASCII character, or a `%` that does not start an escape — and leaves
 * everything else, valid escapes included, as written.
 */
internal fun quoteIllegal(raw: String): String {
    val bytes = raw.toByteArray(Charsets.UTF_8)
    val out = StringBuilder(bytes.size)
    var i = 0
    while (i < bytes.size) {
        val v = bytes[i].toInt() and 0xFF
        val c = v.toChar()
        val legal = v < 0x80 && (c.isLetterOrDigit() || c in "-_.~:/?#[]@!$&'()*+,;=")
        val escape = v < 0x80 && c == '%' && i + 2 < bytes.size &&
            bytes[i + 1].isHex() && bytes[i + 2].isHex()
        when {
            legal -> {
                out.append(c)
                i++
            }
            escape -> {
                // The two digits are ASCII, so each byte is the character itself.
                out.append('%')
                    .append(bytes[i + 1].toInt().toChar())
                    .append(bytes[i + 2].toInt().toChar())
                i += 3
            }
            else -> {
                out.append('%').append(HEX[v shr 4]).append(HEX[v and 0xF])
                i++
            }
        }
    }
    return out.toString()
}

/**
 * Parses [raw] as a URI. Unlike Android's `Uri`, `java.net.URI` refuses a
 * string with an illegal character in it, such as the space in the string
 * form of `URL("file:/a b")`. Those are quoted instead ([quoteIllegal]).
 */
internal fun lenientUri(raw: String): URI =
    try {
        URI(raw)
    } catch (e: URISyntaxException) {
        URI(quoteIllegal(raw))
    }
