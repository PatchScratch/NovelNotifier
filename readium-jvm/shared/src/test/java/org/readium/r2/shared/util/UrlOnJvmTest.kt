/*
 * Written for the JVM port (see PORT.md), not part of Readium's own tests.
 *
 * What Url does differently from Android, and what it keeps. Android's behaviour is in
 * UrlTest next to this file, which now runs on the JVM as it is.
 */

@file:OptIn(InternalReadiumApi::class)

package org.readium.r2.shared.util

import java.io.File
import java.net.URL
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import org.junit.Test
import org.readium.r2.shared.InternalReadiumApi
import org.readium.r2.shared.util.Url.Query
import org.readium.r2.shared.util.Url.QueryParameter

class UrlOnJvmTest {

    @Test
    fun `an opaque URL is refused, as it was on Android`() {
        // `AbsoluteUrl` requires a hierarchical URI, and Android's was too.
        assertNull(Url("mailto:someone@example.com"))
        assertNull(AbsoluteUrl("mailto:someone@example.com"))
        assertNull(Url("urn:isbn:0451450523"))
        // But an absolute URL with an authority-less path is fine.
        assertTrue(Url("http://example.com/foo") is AbsoluteUrl)
    }

    @Test
    fun `dropping the query keeps the fragment, and the other way round`() {
        val url = Url("http://example.com/foo/bar?query=param#fragment")!!
        assertEquals("http://example.com/foo/bar#fragment", url.removeQuery().toString())
        assertEquals("http://example.com/foo/bar?query=param", url.removeFragment().toString())
        // Nothing to drop: the same object comes back.
        val plain = Url("http://example.com/foo/bar")!!
        assertSame(plain, plain.removeQuery())
        assertSame(plain, plain.removeFragment())
        // A lone fragment or query drops to the empty relative URL.
        assertEquals("", Url("#fragment")!!.removeFragment().toString())
        assertEquals("", Url("?query=param")!!.removeQuery().toString())
    }

    @Test
    fun `a fragment is added encoded`() {
        assertEquals(
            "http://example.com/foo/bar?a=1#two%20words",
            Url("http://example.com/foo/bar?a=1")!!.addFragment("two words").toString()
        )
    }

    @Test
    fun `the filename comes from the encoded path`() {
        // An encoded slash is part of its segment.
        assertEquals("b/c.html", Url("a/b%2Fc.html")!!.filename)
        assertEquals("a/b/c.html", Url("a/b%2Fc.html")!!.path)
        // The extension is taken from the decoded filename, as on Android.
        assertEquals("html", Url("a/b%2Fc.html")!!.extension?.value)
        // A path ending with a slash has no filename.
        assertNull(Url("http://example.com/foo/bar/")!!.filename)
    }

    @Test
    fun `query parameters are decoded`() {
        assertEquals(Query(emptyList()), Url("http://domain.com/path")!!.query)
        assertEquals(
            Query(listOf(QueryParameter("query", "param"))),
            Url("http://domain.com/path?query=param#anchor")!!.query
        )
        assertEquals(
            Query(
                listOf(
                    QueryParameter("query", "param"),
                    QueryParameter("fruit", "banana"),
                    QueryParameter("query", "other"),
                    QueryParameter("empty", null)
                )
            ),
            Url("http://domain.com/path?query=param&fruit=banana&query=other&empty")!!.query
        )
    }

    @Test
    fun `query values are returned decoded, where Android's sanitiser replaced characters`() {
        // On Android, UrlQuerySanitizer's default value sanitiser turns a space, a quote, `&`,
        // `%` and any non-ASCII character into `_`, and decodes `%XX` one byte to one character.
        // Here the value is the decoded one, as the KDoc of `query` says.
        assertEquals(
            Query(listOf(QueryParameter("a", "hello world"), QueryParameter("b", "x&y"), QueryParameter("c", "café"))),
            Url("http://example.com/?a=hello+world&b=x%26y&c=caf%C3%A9")!!.query
        )
        assertEquals(Query(listOf(QueryParameter("q", "o'clock"))), Url("http://example.com/?q=o%27clock")!!.query)
    }

    @Test
    fun `normalizing re-encodes the path the way Android's builder did`() {
        // Android's `Builder.path(String)` encodes everything but letters, digits, `_-!.~'()*`
        // and `/`, so a `:` in a decoded path becomes `%3A`.
        assertEquals("http://example.com/a%3Ab", Url("http://example.com/a%3Ab")!!.normalize().toString())
        assertEquals("http://example.com/c'est%20valide", Url("http://example.com/c%27est%20valide")!!.normalize().toString())
        assertEquals("http://example.com/a%20b/", Url("http://example.com/x/../a%20b/")!!.normalize().toString())
        // The scheme is lower-cased; the host is not; query and fragment are left as written.
        assertEquals(
            "http://Example.COM/a?b=b&a=a#fragment",
            Url("HTTP://Example.COM/./a?b=b&a=a#fragment")!!.normalize().toString()
        )
    }

    @Test
    fun `a URL from a URL or URI with an illegal character has it encoded`() {
        // Android kept the space; `java.net.URI` does not allow it.
        val fromUrl = URL("file:/tmp/a b").toUrl()
        assertTrue(fromUrl is AbsoluteUrl)
        assertEquals("file:///tmp/a%20b", fromUrl.toString())
        assertEquals(File("/tmp/a b"), fromUrl.toFile())

        val fromUri = java.net.URI("file:/tmp/a%20b").toUrl()
        assertEquals("file:///tmp/a%20b", fromUri.toString())
        // An already valid escape is not encoded again.
        assertEquals("file:///tmp/a%20b%20c", URL("file:/tmp/a%20b c").toUrl().toString())
    }

    @Test
    fun `a file URL is built from the File's path`() {
        assertEquals("file:///tmp/test.txt", File("/tmp/test.txt").toUrl(isDirectory = false).toString())
        assertEquals("file:///tmp/", File("/tmp").toUrl(isDirectory = true).toString())
        assertEquals("file:///tmp/a%20b/%C3%A9", File("/tmp/a b/é").toUrl(isDirectory = false).toString())
        assertEquals(File("/tmp/a b/é"), File("/tmp/a b/é").toUrl(isDirectory = false).toFile())
        // A percent is a character in a file name, so it is encoded.
        assertEquals("file:///tmp/a%2520b", File("/tmp/a%20b").toUrl(isDirectory = false).toString())
    }

    @Test
    fun `the string form is kept exactly as written`() {
        assertEquals("HTTP://Example.COM/A%20b", Url("HTTP://Example.COM/A%20b").toString())
        assertEquals("HTTP://Example.COM/A%20b", Url("HTTP://Example.COM/A%20b")!!.removeFragment().toString())
    }

    @Test
    fun `a relative URL resolves against a file URL without an authority`() {
        // `URI.resolve` keeps `file:/`; Readium adds the empty authority back.
        assertEquals("file:///root/foo/quz", Url("file:/root/foo/bar")!!.resolve(Url("quz")!!).toString())
    }
}
