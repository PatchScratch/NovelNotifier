/*
 * Written for the JVM port (see PORT.md), not part of Readium's own tests.
 *
 * RawUrl does on the raw string what Android's Uri did for Readium: split, replace a piece,
 * put back. These pin the pieces of Android's behaviour the port relies on, as read from
 * AOSP's Uri, UriCodec and UrlQuerySanitizer.
 */

package org.readium.r2.shared.util

import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Test

class RawUrlTest {

    @Test
    fun `a URL is split into its pieces and put back unchanged`() {
        roundTrips("http://user:p@host:8080/a/b?q=1&r=2#frag")
        roundTrips("https://example.com")
        roundTrips("/absolute/path")
        roundTrips("../relative/path")
        roundTrips("?query=param")
        roundTrips("#fragment")
        roundTrips("")
        roundTrips("//host/path?q#f")
        roundTrips("http://example.com/a%2Fb%20c")
    }

    @Test
    fun `the pieces are the raw, still encoded ones`() {
        val url = RawUrl.parse("HTTP://user:p@host:8080/a%20b/c?q=1+2&r=%C3%A9#fr%20ag")
        assertEquals("HTTP", url.scheme)
        assertEquals("user:p@host:8080", url.authority)
        assertEquals("/a%20b/c", url.path)
        assertEquals("q=1+2&r=%C3%A9", url.query)
        assertEquals("fr%20ag", url.fragment)
    }

    @Test
    fun `a missing piece is null, and a present but empty one is the empty string`() {
        RawUrl.parse("file:///tmp/x").let {
            assertEquals("file", it.scheme)
            assertEquals("", it.authority)
            assertEquals("/tmp/x", it.path)
            assertNull(it.query)
            assertNull(it.fragment)
        }
        RawUrl.parse("http://example.com/path?").let {
            assertEquals("", it.query)
            assertNull(it.fragment)
        }
        RawUrl.parse("http://example.com/path#").let {
            assertEquals("", it.fragment)
        }
        RawUrl.parse("relative/path").let {
            assertNull(it.scheme)
            assertNull(it.authority)
        }
    }

    @Test
    fun `replacing a piece leaves the others byte for byte`() {
        val url = RawUrl.parse("http://HOST/A%20b?q=1&r=%2F#Top")
        assertEquals("http://HOST/A%20b#Top", url.copy(query = null).toString())
        assertEquals("http://HOST/A%20b?q=1&r=%2F", url.copy(fragment = null).toString())
        assertEquals("http://HOST/Other?q=1&r=%2F#Top", url.copy(path = "/Other").toString())
        assertEquals("https://HOST/A%20b?q=1&r=%2F#Top", url.copy(scheme = "https").toString())
        // An empty authority is not a missing one: `file:///` must stay `file:///`.
        assertEquals("file:///A%20b", RawUrl.parse("file:///A%20b").copy(query = null).toString())
    }

    @Test
    fun `encoding keeps what Android's Uri keeps`() {
        // Letters, digits and `_-!.~'()*` are never encoded.
        assertEquals("aZ09_-!.~'()*", percentEncode("aZ09_-!.~'()*"))
        // Everything else is, as UTF-8, with upper-case digits, unless allowed.
        assertEquals("a%20b%2Fc%3Ad%2Be%3Ff%23g", percentEncode("a b/c:d+e?f#g"))
        assertEquals("a%20b/c%3Ad%2Be%3Ff%23g", percentEncode("a b/c:d+e?f#g", "/"))
        assertEquals("%C3%A9", percentEncode("é"))
        assertEquals("%E6%97%A5%E6%9C%AC", percentEncode("日本"))
        assertEquals("100%25", percentEncode("100%"))
        assertEquals("%3Cscript%3E", percentEncode("<script>"))
    }

    @Test
    fun `decoding does what Android's Uri does`() {
        assertEquals("a b/c", percentDecode("a%20b%2Fc"))
        // A plus is a plus, unless asked otherwise.
        assertEquals("a+b", percentDecode("a+b"))
        assertEquals("a b", percentDecode("a+b", plusIsSpace = true))
        // An escape that is not one is left alone.
        assertEquals("100% x %1z", percentDecode("100% x %1z"))
        assertEquals("é", percentDecode("%C3%A9"))
        assertEquals("日本", percentDecode("%E6%97%A5%E6%9C%AC"))
        // Bytes that are not UTF-8 become U+FFFD.
        assertEquals("\uFFFD", percentDecode("%C3"))
        // Lower-case digits are escapes too.
        assertEquals("é", percentDecode("%c3%a9"))
    }

    @Test
    fun `the last path segment is cut on the encoded path, then decoded`() {
        assertEquals("c.html", lastPathSegment("a/b/c.html"))
        assertEquals("b/c.html", lastPathSegment("a/b%2Fc.html"))
        assertEquals("with space.html", lastPathSegment("/a/with%20space.html"))
        assertNull(lastPathSegment(""))
        assertNull(lastPathSegment("/"))
        // The segment before a trailing slash is still the last one. `Url.filename` is what
        // returns null for such a path, before it gets here.
        assertEquals("b", lastPathSegment("a/b/"))
    }

    @Test
    fun `a query is parsed the way a form is`() {
        assertEquals(
            listOf("query" to "param", "fruit" to "banana", "query" to "other", "empty" to null),
            parseQuery("query=param&fruit=banana&query=other&empty")
        )
        // `+` is a space in a value and in a name; empty entries are skipped.
        assertEquals(listOf("a" to "1 2", "b c" to "x y"), parseQuery("a=1+2&&b+c=x%20y"))
        assertEquals(listOf("a" to null), parseQuery("a"))
        assertEquals(listOf("a" to ""), parseQuery("a="))
        assertEquals(emptyList(), parseQuery(""))
        assertEquals(emptyList(), parseQuery(null))
        assertEquals(listOf("k" to "1", "k" to "2"), parseQuery("k=1&k=2"))
    }

    @Test
    fun `dot segments collapse as File_normalize did on Android`() {
        assertEquals("/a/c", normalizeDecodedPath("/a/b/../c"))
        assertEquals("/a/c", normalizeDecodedPath("/a/./b/../c"))
        assertEquals("b", normalizeDecodedPath("a/../b"))
        assertEquals("../b", normalizeDecodedPath("a/../../b"))
        assertEquals("../baz", normalizeDecodedPath("foo/./bar/../../../baz"))
        // A leading `..` of an absolute path has nothing to climb over.
        assertEquals("/a", normalizeDecodedPath("/../a"))
        assertEquals("a/b", normalizeDecodedPath("a//b"))
        assertEquals("", normalizeDecodedPath("."))
        assertEquals("", normalizeDecodedPath("a/.."))
        assertEquals("/", normalizeDecodedPath("/"))
    }

    @Test
    fun `a lenient URI quotes only what a URI may not contain`() {
        assertEquals("file:/tmp/a%20b", lenientUri("file:/tmp/a b").toString())
        // A valid escape is kept; a stray percent is encoded.
        assertEquals("http://x/a%20b%20c", lenientUri("http://x/a%20b c").toString())
        assertEquals("file:/tmp/100%25%20x", lenientUri("file:/tmp/100% x").toString())
        // A valid string comes back exactly as written.
        assertEquals("HTTP://Example.COM/A%20b?q#f", lenientUri("HTTP://Example.COM/A%20b?q#f").toString())
        // `java.net.URI` accepts characters outside ASCII, so alone they are kept, as Android's
        // `Uri` kept them. Only when something else forces quoting are they encoded too.
        assertEquals("http://x/école", lenientUri("http://x/école").toString())
        assertEquals("http://x/%C3%A9cole%20a", lenientUri("http://x/école a").toString())
        // What quoting does when it runs.
        // ... and a valid escape after a non-ASCII character is still a valid escape.
        assertEquals("a%20b%22c%3Cd%3Ee%5Cf%7Bg%7Dh%7Ci%5Ej%60k%C3%A9l%20", quoteIllegal("a b\"c<d>e\\f{g}h|i^j`kél%20"))
        assertEquals("%C3%A9%25", quoteIllegal("é%"))
    }

    @Test
    fun `a file URL gets its empty authority`() {
        assertEquals("file:///tmp/a%20b", RawUrl.parse("file:/tmp/a%20b").addFileAuthority().toString())
        assertEquals("file:///tmp/x", RawUrl.parse("file:///tmp/x").addFileAuthority().toString())
        // Only a file URL without an authority.
        assertEquals("http://tmp/x", RawUrl.parse("http://tmp/x").addFileAuthority().toString())
        assertEquals("FILE:///tmp/x", RawUrl.parse("FILE:/tmp/x").addFileAuthority().toString())
        assertEquals("file://host/x", RawUrl.parse("file://host/x").addFileAuthority().toString())
    }

    private fun roundTrips(raw: String) {
        assertEquals(raw, RawUrl.parse(raw).toString(), raw)
    }
}
