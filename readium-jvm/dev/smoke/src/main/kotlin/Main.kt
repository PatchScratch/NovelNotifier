@file:OptIn(InternalReadiumApi::class)

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.CRC32
import javax.imageio.ImageIO
import kotlinx.coroutines.runBlocking
import org.readium.r2.shared.InternalReadiumApi
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.publication.services.cover
import org.readium.r2.shared.publication.services.positions
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.asset.AssetRetriever
import org.readium.r2.shared.util.toUrl
import org.readium.r2.shared.util.http.DefaultHttpClient
import org.readium.r2.streamer.PublicationOpener
import org.readium.r2.streamer.parser.DefaultPublicationParser

/**
 * Opens EPUBs the way the Android app's ReadiumEngine does, through the jars published to
 * ~/.m2, and prints structure only: never any prose.
 */
fun main(args: Array<String>) = runBlocking {
    val httpClient = DefaultHttpClient()
    val retriever = AssetRetriever(httpClient)
    // On Android: DefaultPublicationParser(context, httpClient, retriever, null, emptyList())
    val opener = PublicationOpener(DefaultPublicationParser(httpClient, retriever, null, emptyList()))

    for (path in File(args.single()).readLines().map { it.trim() }.filter { it.isNotEmpty() }) {
        val file = File(path)
        println("=".repeat(110))
        println("FILE  ${file.name}   (${file.length()} bytes)")
        var t = System.nanoTime()
        val asset = runCatching { retriever.retrieve(file).getOrNull() }
            .onFailure { println("  retrieve threw $it") }
            .getOrNull()
        if (asset == null) { println("  retrieve FAILED"); continue }
        println("  asset: ${asset.format.mediaType}   spec=${asset.format.specification.specifications.map { it::class.simpleName }}   (${ms(t)} ms)")
        t = System.nanoTime()
        val pub = runCatching { opener.open(asset, allowUserInteraction = false).getOrNull() }
            .onFailure { println("  open threw $it") }
            .getOrNull()
        if (pub == null) { println("  open FAILED  (${ms(t)} ms)"); continue }
        println("  open OK  (${ms(t)} ms)")
        try { describe(pub) } catch (e: Throwable) { println("  describe threw $e") } finally { pub.close() }
    }
    println("=".repeat(110))
}

suspend fun describe(pub: Publication) {
    val m = pub.metadata
    println("  title: ${m.title}")
    println("  authors: ${m.authors.mapNotNull { it.name }}")
    println("  languages: ${m.languages}   identifier: ${m.identifier}")
    println("  publishers: ${m.publishers.mapNotNull { it.name }}   published: ${m.published}   modified: ${m.modified}")
    println("  description: ${m.description?.length ?: 0} chars   readingProgression: ${m.readingProgression}")
    println("  otherMetadata keys: ${m.otherMetadata.keys}")
    println("  readingOrder: ${pub.readingOrder.size}   resources: ${pub.resources.size}   toc leaves: ${leaves(pub.tableOfContents)}   pageList: ${leaves(sub(pub, "pageList"))}   landmarks: ${leaves(sub(pub, "landmarks"))}")
    pub.tableOfContents.take(4).forEach { println("    toc: «${it.title ?: ""}» → ${it.href}") }
    val positions = pub.positions()
    println("  positions: ${positions.size}")

    // Every listed resource of the book is read whole: the zip container under real files.
    var ok = 0; var failed = 0; var missing = 0; var total = 0L
    val failures = mutableListOf<String>()
    for (link in pub.readingOrder + pub.resources) {
        val res = pub.get(link.url())
        if (res == null) { missing++; failures.add("missing ${link.href}"); continue }
        val bytes = runCatching { res.read() }.getOrNull()?.getOrNull()
        if (bytes != null) { ok++; total += bytes.size } else { failed++; failures.add("failed ${link.href}") }
    }
    println("  listed resources read whole: $ok OK ($total bytes), $failed failed, $missing missing")
    failures.take(3).forEach { println("    $it") }

    // The reader's own path: a reference inside a chapter is resolved against the chapter's
    // URL and read by href, as ReadiumEngine.bytesByHref does on Android.
    var refs = 0; var refsOk = 0; var refBytes = 0L
    var decoded: BufferedImage? = null
    var crc: Pair<String, Long>? = null
    val refsRegex = Regex("""(?:src|href)\s*=\s*["']([^"'#]+)["']""")
    for (link in pub.readingOrder.take(60)) {
        val chapterUrl = link.url()
        val chapter = pub.get(chapterUrl)?.read()?.getOrNull()?.toString(Charsets.UTF_8) ?: continue
        for (match in refsRegex.findAll(chapter)) {
            val ref = match.groupValues[1]
            if (ref.startsWith("http") || ref.startsWith("data:")) continue
            val url = chapterUrl.resolve(Url(ref) ?: continue) ?: continue
            refs++
            val bytes = pub.get(url)?.read()?.getOrNull()
            if (bytes != null) {
                refsOk++; refBytes += bytes.size
                val name = url.filename ?: ""
                if (decoded == null && (name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png"))) {
                    decoded = runCatching { ImageIO.read(ByteArrayInputStream(bytes)) }.getOrNull()
                    crc = url.toString() to CRC32().apply { update(bytes) }.value
                }
            }
        }
    }
    println("  references from chapters: $refs found, $refsOk read OK ($refBytes bytes); first image decoded ${decoded?.let { "${it.width}x${it.height}" } ?: "FAILED"}")
    crc?.let { println("  CRC32 of ${it.first.substringAfterLast('/')} as read through Readium: ${it.second.toString(16)}") }

    // Fallback items live as alternates of their page: a manga's images.
    var alts = 0; var altBytes = 0L
    for (link in pub.readingOrder + pub.resources) for (alt in link.alternates) {
        pub.get(alt.url())?.read()?.getOrNull()?.let { alts++; altBytes += it.size }
    }
    println("  alternates: $alts read OK ($altBytes bytes)")

    // The cover, and the JPEG the app writes from it on Android (ReadiumEngine.coverJpeg).
    val cover: BufferedImage? = pub.cover()
    println("  cover: ${cover?.let { "${it.width}x${it.height} alpha=${it.colorModel.hasAlpha()}" } ?: "none"}")
    if (cover != null) {
        val scale = if (cover.width > 800) 800f / cover.width else 1f
        val w = (cover.width * scale).toInt(); val h = (cover.height * scale).toInt()
        val bmp = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        val g = bmp.createGraphics()
        g.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.color = java.awt.Color.WHITE; g.fillRect(0, 0, w, h)
        g.drawImage(cover, 0, 0, w, h, null); g.dispose()
        val out = ByteArrayOutputStream()
        val written = ImageIO.write(bmp, "jpeg", out)
        println("  coverJpeg twin: written=$written ${out.size()} bytes")
    }
}

fun sub(pub: Publication, name: String): List<Link> = pub.subcollections[name]?.firstOrNull()?.links ?: emptyList()

fun leaves(links: List<Link>): Int = links.sumOf { if (it.children.isEmpty()) 1 else leaves(it.children) }

fun ms(from: Long) = (System.nanoTime() - from) / 1_000_000
