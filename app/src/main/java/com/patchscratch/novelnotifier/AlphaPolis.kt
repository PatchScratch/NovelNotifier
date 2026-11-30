package com.patchscratch.novelnotifier

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * AlphaPolis (アルファポリス) provider — the JP webnovel big three's third
 * pillar. Logic ported from Wayne's novel_downloader-personal branch
 * (alp_*.py, 2026-10 recon) and re-verified live against the 2026 site
 * renewal:
 *
 * - FULLY HEADLESS after login: every fetch is plain HttpURLConnection
 *   sharing the app WebView cookie jar (CookieManager) — the same trick
 *   Syosetu uses. Only the login itself needs the visible in-app WebView.
 * - Work page (server-rendered): h1.p-content-info__title,
 *   a.p-content-info__author, JSON-LD Article.genre, the detail block
 *   (初回公開日時/更新日時/初回完結日時/文字数), and the ToC embedded as
 *   script[type="application/json"] → chapterEpisodes (chapters with
 *   headings; episodes with url/mainTitle/subTitle/isPublic).
 * - Episode text: the page carries a CSRF token (X-CSRF-TOKEN in page JS)
 *   plus a per-episode id+token; POST /novel/episode_body with the SAME
 *   cookie jar returns the body HTML (br-separated paragraphs). Premium
 *   chapters the logged-in account has paid for flow through the same
 *   POST (the personal branch's core capability). The token is
 *   session-bound: an anonymous 419 taught us the GET that yields the
 *   token must share the jar with the POST.
 *
 * Pacing: site guideline politeness — 1.5s default gap in the personal
 * branch; the app's reader fetches one chapter at a time on user action,
 * so no bulk pacing is wired here yet (bulk download reuses it later).
 */

private const val ALP_BASE = "https://www.alphapolis.co.jp"
private const val ALP_UA = "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0"

/** One work row (rankings / search / library). */
data class AlpWork(
    val id: String,             // "243223524/173169133" (novel path pair)
    val title: String,
    val author: String,
    val genre: String = "",     // site label e.g. ファンタジー
    val isCompleted: Boolean = false,
    val episodeCount: Int = 0,
    val charCount: Long = 0L,
    val publishedAt: String = "",  // ISO date
    val lastUpdate: String = "",
    val coverUrl: String = "",
    val introduction: String = "",
    val tags: String = ""
) {
    val url: String get() = "$ALP_BASE/novel/$id"
}

/** One ToC row (chapter heading optional). */
data class AlpEpisode(
    val id: String,             // trailing /episode/<id>
    val title: String,
    val chapterTitle: String = "",
    val isPublic: Boolean = true,
    // The ToC's own (work-scoped) path: /novel/<workId>/episode/<id> —
    // episodes are NOT addressable without the work segment (the 404 the
    // first live read caught).
    val path: String = ""
) {
    val url: String get() = ALP_BASE + path.ifBlank { "/novel/episode/$id" }
}

/** Work detail + ordered ToC (one GET of the work page). */
data class AlpWorkDetail(val work: AlpWork, val episodes: List<AlpEpisode>)
/**
 * Storage label for an AlphaPolis episode (Wayne's rule 2026-10-18: the
 * title "1-1" IS Volume 1 Chapter 1, "2-1" Volume 2 Chapter 1). Volume-
 * labeled episodes get "vNcM" so EpubStore sorts by (volume, chapter) and
 * SPLITS one book per volume — the standing bucket rule; anything else
 * (書籍化記念, extras) falls back to the ToC ordinal "cN" (bare chapter keys
 * sort before all volumes, which suits front-matter).
 */
/** RELEASES-row display label: the episode's own number form ("8-16",
 * "第29話"); extras fall back to the ToC ordinal as 第N話. */
fun alpRowLabel(title: String, tocOrdinal: Int): String {
    val t = title.trim()
    Regex("^([0-9]+-[0-9]+)").find(t)?.let { return it.groupValues[1] }
    Regex("^(第[0-9]+話)").find(t)?.let { return it.groupValues[1] }
    return "第" + tocOrdinal + "話"
}

/** RELEASES-row subtitle: the episode title minus its leading number. */
fun alpRowSubtitle(title: String): String =
    title.trim().replaceFirst(Regex("^([0-9]+-[0-9]+|第[0-9]+話)[\\s　]*"), "")

fun alpEpisodeLabel(title: String, tocOrdinal: Int): String {
    val t = title.trim()
    // Volume-chapter series ("1-1" = Vol 1 Ch 1 — Wayne, 2026-10-18)
    Regex("^([0-9]+)-([0-9]+)$").find(t)?.let {
        return "v" + it.groupValues[1] + "c" + it.groupValues[2]
    }
    // Flat 第N話 series: the 話 number IS the site's own chapter key —
    // prefer it over the ToC ordinal (front-matter extras can shift the
    // ordinal). Bare chapter keys sort before any volume labels.
    Regex("^第([0-9]+)話").find(t)?.let {
        return "c" + it.groupValues[1]
    }
    return "c" + tocOrdinal
}


// --- HTTP core ------------------------------------------------------------------

/**
 * CookieJar-fed GET: pulls alphapolis.co.jp cookies from the shared
 * WebView CookieManager so a login done in the visible WebView authorizes
 * these headless requests (premium chapters included).
 */
/**
 * CookieManager must be read on a thread with a Looper (Main) — a plain IO
 * thread can block indefinitely once WebView's cookie provider is busy
 * (observed live: the bookshelf fetch hung forever after the login WebView
 * ran; the fix hoists the read to Main).
 */
internal suspend fun alpCookies(): String =
    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        android.webkit.CookieManager.getInstance().getCookie(ALP_BASE).orEmpty()
    }

internal suspend fun alpFetch(
    url: String,
    referer: String? = null,
    // false = anonymous GET. The LOGGED-IN shape of public long chapters
    // ships the empty paginated viewer with no body loader; the ANONYMOUS
    // page carries the .load(episode_body) loader that works headless
    // (verified live 2026-10-18: episode 1832313 "1-1" quiet-nulled with the
    // session, extracted anonymously). Paywalled chapters serve the paywall
    // either way.
    withCookies: Boolean = true
): String =
    withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", ALP_UA)
        conn.setRequestProperty("Accept-Language", "ja,en-US;q=0.9,en;q=0.8")
        if (withCookies) {
            alpCookies().takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("Cookie", it) }
        }
        referer?.let { conn.setRequestProperty("Referer", it) }
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        if (conn.responseCode !in 200..299) {
            throw java.io.IOException("alphapolis HTTP ${conn.responseCode} at $url")
        }
        raw
    }

/**
 * Anonymous GET that also captures the page's Set-Cookie jar: the anonymous
 * episode page issues its own session + XSRF cookies, and its body-POST
 * token only validates when that exact jar rides along.
 */
internal suspend fun alpFetchAnonWithJar(url: String): Pair<String, String> =
    withContext(Dispatchers.IO) {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", ALP_UA)
        conn.setRequestProperty("Accept-Language", "ja,en-US;q=0.9,en;q=0.8")
        val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""
        val jar = (conn.headerFields?.get("Set-Cookie") ?: emptyList())
            .map { it.substringBefore(";").trim() }
            .filter { it.contains("=") && !it.startsWith("=") }
            .distinct()
            .joinToString("; ")
        val code = conn.responseCode
        conn.disconnect()
        if (code !in 200..299) {
            throw java.io.IOException("alphapolis HTTP $code at $url")
        }
        raw to jar
    }

/**
 * The episode-body AJAX: POST /novel/episode_body with the page-issued
 * CSRF + per-episode token. Returns body HTML. [anonCookie] pairs with an
 * anonymously-fetched page: the anonymous page's tokens were issued under
 * ITS OWN session (Set-Cookie), so the POST must present exactly that jar
 * — neither cookie-less (419, verified live) nor the login session (also
 * mismatch).
 */
internal suspend fun alpPostEpisodeBody(
    episodeId: String,
    episodeToken: String,
    csrfToken: String,
    referer: String,
    withCookies: Boolean = true,
    anonCookie: String? = null
): String = withContext(Dispatchers.IO) {
    val conn = URL("$ALP_BASE/novel/episode_body").openConnection() as HttpURLConnection
    conn.requestMethod = "POST"
    conn.doOutput = true
    conn.connectTimeout = 15_000
    conn.readTimeout = 20_000
    conn.setRequestProperty("User-Agent", ALP_UA)
    conn.setRequestProperty("Accept-Language", "ja,en-US;q=0.9,en;q=0.8")
    conn.setRequestProperty("X-CSRF-TOKEN", csrfToken)
    conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
    conn.setRequestProperty("Referer", referer)
    conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
    when {
        anonCookie != null ->
            if (anonCookie.isNotBlank()) conn.setRequestProperty("Cookie", anonCookie)
        withCookies ->
            alpCookies().takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("Cookie", it) }
    }
    val body = "episode=" + URLEncoder.encode(episodeId, "UTF-8") +
        "&token=" + URLEncoder.encode(episodeToken, "UTF-8")
    conn.setFixedLengthStreamingMode(body.toByteArray().size)
    val out: OutputStream = conn.outputStream
    out.use { it.write(body.toByteArray()) }
    val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
    val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""
    val code = conn.responseCode
    conn.disconnect()
    if (code !in 200..299) {
        // 419 = CSRF mismatch: the token's issuing GET and this POST must
        // share one cookie jar (verified live — anonymous jars 419).
        throw java.io.IOException("episode_body HTTP $code: ${raw.take(120)}")
    }
    raw
}

// --- work page → detail + ToC ------------------------------------------------------

/**
 * Work page HTML → detail + ordered ToC. Pure function: unit-tested
 * against the 2026-renewal fixture.
 */
fun parseAlpWorkPage(html: String): AlpWorkDetail? {
    val title = Regex("""<h1[^>]*class="[^"]*p-content-info__title[^"]*"[^>]*>([^<]+)</h1>""")
        .find(html)?.groupValues?.get(1)?.trim().orEmpty()
    // Author anchor text sits on its own line inside the link (fixture:
    // <a ... class="p-content-info__author c-link ..."> カムイイムカ（…） )
    val author = Regex(
        """<a[^>]*class="[^"]*p-content-info__author[^"]*"[^>]*>\s*([^<]{2,60})""",
        RegexOption.DOT_MATCHES_ALL
    ).find(html)?.groupValues?.get(1)?.trim().orEmpty()
        .ifBlank {
            Regex("""<div class="author"[^>]*>\s*<a[^>]*>([^<]{2,60})</a>""", RegexOption.DOT_MATCHES_ALL)
                .find(html)?.groupValues?.get(1)?.trim().orEmpty()
        }
    // The canonical id comes from og:url — plain /novel/ scans hit
    // recommendation cards first.
    val id = (Regex("""<meta property="og:url" content="[^"]*/novel/(\d+/\d+)"""")
        .find(html)?.groupValues?.get(1)
        ?: Regex("""/novel/(\d+/\d+)""").find(html)?.groupValues?.get(1)).orEmpty()
    if (title.isBlank() || id.isBlank()) return null

    // JSON-LD genre
    val genre = Regex("""<script type="application/ld\+json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
        .findAll(html).mapNotNull { m ->
            runCatching {
                val o = JSONObject(m.groupValues[1])
                if (o.optString("@type") == "Article") o.optString("genre") else null
            }.getOrNull()
        }.firstOrNull().orEmpty()

    // synopsis: the abstract block keeps paragraph breaks (meta collapses them)
    val intro = Regex("""<div[^>]*class="[^"]*p-content-info__abstract[^"]*"[^>]*>(.*?)</div>""", RegexOption.DOT_MATCHES_ALL)
        .find(html)?.groupValues?.get(1)
        ?.let { alpStripTags(it) }
        .orEmpty()
        .ifBlank {
            Regex("""<meta name="description" content="([^"]*)"""")
                .find(html)?.groupValues?.get(1)?.trim().orEmpty()
        }

    // detail block (sidebar list shape, 2026 renewal):
    // <span class="p-sidebar-content-info__detail-label">ラベル</span> <span> 値 </span>
    fun detailValue(label: String): String =
        Regex("""detail-label">\s*$label\s*</span>\s*<span>\s*([^<]*)</span>""")
            .find(html)?.groupValues?.get(1)?.trim().orEmpty()
    val published = detailValue("初回公開日時").replace(".", "-")
    val updated = detailValue("更新日時").replace(".", "-")
    val completed = detailValue("初回完結日時").isNotBlank()
    val chars = detailValue("文字数").replace(",", "").toLongOrNull() ?: 0L

    val cover = Regex("""<meta property="og:image" content="([^"]*)"""")
        .find(html)?.groupValues?.get(1).orEmpty()

    val tags = Regex("""<a[^>]*href="[^"]*tag_ids=\d+[^"]*"[^>]*>([^<]{1,30})</a>""")
        .findAll(html).map { it.groupValues[1].trim() }.distinct().joinToString(" ")

    // ToC: script[type="application/json"] carrying chapterEpisodes
    val episodes = mutableListOf<AlpEpisode>()
    for (m in Regex("""<script type="application/json"[^>]*>(.*?)</script>""", RegexOption.DOT_MATCHES_ALL).findAll(html)) {
        val t = m.groupValues[1].trim()
        if ("chapterEpisodes" !in t) continue
        runCatching {
            val arr = JSONObject(t).optJSONArray("chapterEpisodes") ?: return@runCatching
            for (i in 0 until arr.length()) {
                val chapter = arr.optJSONObject(i) ?: continue
                val heading = chapter.optString("title").trim()
                val eps = chapter.optJSONArray("episodes") ?: continue
                for (j in 0 until eps.length()) {
                    val ep = eps.optJSONObject(j) ?: continue
                    val href = ep.optString("url")
                    val epId = href.substringAfterLast("/").trim()
                    if (epId.toLongOrNull() == null) continue
                    val main = ep.optString("mainTitle").trim()
                    val sub = ep.optString("subTitle").trim()
                    val epTitle = (main + if (sub.isNotBlank()) "　$sub" else "").trim()
                    episodes += AlpEpisode(
                        id = epId,
                        title = epTitle,
                        chapterTitle = heading,
                        isPublic = ep.optBoolean("isPublic", true),
                        path = href
                    )
                }
            }
        }
    }

    return AlpWorkDetail(
        work = AlpWork(
            id = id, title = title, author = author, genre = genre,
            isCompleted = completed,
            episodeCount = episodes.count { it.isPublic },
            charCount = chars,
            publishedAt = published, lastUpdate = updated,
            coverUrl = cover, introduction = intro, tags = tags
        ),
        episodes = episodes
    )
}

/** Small HTML → text for the abstract block (keeps paragraph breaks). */
private fun alpStripTags(html: String): String = html
    .replace(Regex("<br\\s*/?>"), "\n")
    .replace(Regex("</p>"), "\n")
    .replace(Regex("<[^>]+>"), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
    .replace("&nbsp;", " ")
    .trim()

// --- favorites (bookshelf) + write-back -------------------------------------------

/**
 * Work page HTML → whether the logged-in account has favorited it. The
 * server renders the Vue button's props as JSON at
 * #app-content-cover-favorite-button; anonymous pages carry isFavorite=false.
 */
fun parseAlpFavoriteState(html: String): Boolean = try {
    val i = html.indexOf("app-content-cover-favorite-button")
    if (i < 0) false else {
        val m = Regex("""<script type="application/json">\s*(\{.*?\})\s*</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html.substring(i))
        m?.let { org.json.JSONObject(it.groupValues[1])
            .optJSONObject("favoriteButton")?.optBoolean("isFavorite", false) } ?: false
    }
} catch (e: Exception) { false }

/**
 * ⚑ write-back (the site's own button semantics): POST add/delete with
 * {citi_cont_id} + the XHR header, from the shared session jar.
 */
suspend fun alpSetFavorite(contentId: String, add: Boolean, workId: String? = null): Boolean =
    withContext(Dispatchers.IO) {
        try {
            // 419 without it: the site's $.ajaxSetup sets X-CSRF-TOKEN from a
            // per-page token (session-bound). Only WORK pages carry the
            // ajaxSetup script (the /novel landing has none, verified), so
            // pull the token from the work page itself — the episode-body
            // lesson applied.
            val page = alpFetch(
                workId?.let { "$ALP_BASE/novel/$it" } ?: "$ALP_BASE/novel"
            )
            // Exact site bytes: {'X-CSRF-TOKEN': "token"}
            val csrf = Regex("""'X-CSRF-TOKEN':\s*"([A-Za-z0-9]+)""")
                .find(page)?.groupValues?.get(1)
            if (csrf.isNullOrBlank()) {
                DebugLog.log("ALP", "favorite: no CSRF token on page")
                return@withContext false
            }
            val conn = URL("$ALP_BASE/mypage/favorite/" + if (add) "add" else "delete")
                .openConnection() as HttpURLConnection
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", ALP_UA)
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            conn.setRequestProperty("X-CSRF-TOKEN", csrf)
            alpCookies().takeIf { it.isNotBlank() }?.let { conn.setRequestProperty("Cookie", it) }
            val payload = "citi_cont_id=" + URLEncoder.encode(contentId, "UTF-8")
            conn.setFixedLengthStreamingMode(payload.toByteArray().size)
            conn.outputStream.use { it.write(payload.toByteArray()) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val respBody = stream?.bufferedReader()?.use { it.readText() }?.take(200) ?: ""
            conn.disconnect()
            if (code !in 200..299) DebugLog.log("ALP", "favorite POST $code: $respBody")
            code in 200..299
        } catch (e: Exception) {
            DebugLog.log("ALP", "favorite add/remove failed", e)
            false
        }
    }

/**
 * Bookshelf page HTML → works. Rows reuse the ranking card shape minus the
 * rank span; each card links /novel/<author>/<content>.
 */
fun parseAlpBookshelf(html: String): List<AlpWork> {
    val out = mutableListOf<AlpWork>()
    // The shelf page nests the works inside a paginator object deep in an
    // embedded JSON blob: …"paginator":{"total":3,…,"items":[{"content":
    // {"citi_cont_id","title","url":"/novel/<a>/<c>","updated","is_rental"}…
    // — find the items array by brace-walking from its first occurrence.
    var idx = html.indexOf(""":""items":[{"content":""")
    if (idx < 0) idx = html.indexOf("""items":[{"content":""")
    if (idx >= 0) {
        var depth = 0
        var start = -1
        var end = -1
        for (i in idx until html.length) {
            when (html[i]) {
                '[' -> { if (depth == 0 && start < 0) start = i; depth++ }
                ']' -> { depth--; if (depth == 0 && start >= 0) { end = i + 1; break } }
            }
        }
        if (start >= 0 && end > start) {
            runCatching {
                val items = org.json.JSONArray(html.substring(start, end))
                for (i in 0 until items.length()) {
                    val content = items.optJSONObject(i)?.optJSONObject("content") ?: continue
                    val title = content.optString("title").trim()
                    val id = content.optString("url").removePrefix("/novel/")
                    if (title.isNotBlank() && id.contains("/") && out.none { it.id == id }) {
                        out += AlpWork(
                            id = id, title = title, author = "",
                            lastUpdate = content.optString("updated").replace(".", "-")
                        )
                    }
                }
            }.onFailure { DebugLog.log("ALP", "shelf items parse: " + it.message) }
        }
    }
    if (out.isNotEmpty()) return out
    // The shelf page uses ABSOLUTE hrefs (https://…/novel/<a>/<c>) — the
    // live log taught this; the ranking/search pages use relative ones.
    for (m in Regex("""href="(?:https://www\.alphapolis\.co\.jp)?(/novel/\d+/\d+)""").findAll(html)) {
        val id = m.groupValues[1].removePrefix("/novel/")
        if (out.any { it.id == id }) continue
        // Card context follows the link; the title anchor re-appears inside it.
        val ctx = html.substring(m.range.last, minOf(m.range.last + 6000, html.length))
        val cover = Regex("""<img src="(https://cdn-image[^"]+)"""").find(ctx)?.groupValues?.get(1) ?: ""
        val title = Regex("""<a href="/novel/$id"[^>]*>\s*([^<]{4,120})""")
            .find(ctx)?.groupValues?.get(1)?.trim()
            ?: ctx.substringAfter("alt=\"", "").substringBefore("\"").take(80).ifBlank { null }
            ?: ctx.substringAfter("title=\"", "").substringBefore("\"").take(80).ifBlank { null }
            ?: continue
        out += AlpWork(id = id, title = title, author = "", coverUrl = cover)
    }
    return out
}

/** What the bookshelf fetch came back as. */
sealed class AlpShelf {
    /** The shelf as the site lists it — possibly empty (the member favorites nothing). */
    data class Works(val works: List<AlpWork>) : AlpShelf()
    /** /mypage/… answered with a redirect to /login: the saved session is dead. */
    object LoginRequired : AlpShelf()
    /** The site answered, but not with a bookshelf this build can read. */
    data class Unreadable(val why: String) : AlpShelf()
}

/** One page fetch: the body, and where the request ended after redirects. */
private data class AlpPage(val html: String, val url: String, val code: Int)

private fun isAlpHost(url: String): Boolean {
    val host = Regex("""^[a-z][a-z0-9+.-]*://([^/?#]+)""", RegexOption.IGNORE_CASE)
        .find(url)?.groupValues?.get(1)?.lowercase() ?: return false
    return host == "alphapolis.co.jp" || host.endsWith(".alphapolis.co.jp")
}

/**
 * The bookshelf GET, following redirects by hand so the sync learns where
 * the request ENDS. A dead session is a 302 to /login (verified logged out,
 * 2026-11-29); the automatic follower turned that into a 200 login page,
 * which parsed to zero works — and "zero works" was indistinguishable from
 * an empty shelf. Cookies are re-attached on every hop and never sent off
 * alphapolis.co.jp. Cookie NAMES are logged, never values.
 */
private suspend fun alpFetchShelf(url: String): AlpPage = withContext(Dispatchers.IO) {
    val cookies = alpCookies()
    if (cookies.isBlank()) {
        DebugLog.log("ALP", "bookshelf: NO session cookies for alphapolis — login first")
    } else {
        val names = cookies.split(";").map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }
        DebugLog.log("ALP", "bookshelf: cookie names: $names")
    }
    var current = url
    for (hop in 0 until 5) {
        val conn = URL(current).openConnection() as HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", ALP_UA)
        conn.setRequestProperty("Accept-Language", "ja,en-US;q=0.9,en;q=0.8")
        if (cookies.isNotBlank()) conn.setRequestProperty("Cookie", cookies)
        val code = conn.responseCode
        if (code in 300..399) {
            val location = conn.getHeaderField("Location")
            conn.disconnect()
            if (location == null) return@withContext AlpPage("", current, code)
            current = URL(URL(current), location).toString()
            DebugLog.log("ALP", "bookshelf redirect $code → " + current.substringBefore('?'))
            if (!isAlpHost(current)) return@withContext AlpPage("", current, code)
            continue
        }
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val raw = stream?.bufferedReader()?.use { it.readText() } ?: ""
        conn.disconnect()
        return@withContext AlpPage(raw, current, code)
    }
    AlpPage("", current, 0)
}

/**
 * What an unreadable shelf page looks like — key NAMES and counts, never
 * values: the page carries CSRF tokens and the member's name. Enough to
 * repair the parser from one logged attempt on a device that holds the
 * session (the pages are login-walled, so nothing else can be inspected).
 */
internal fun alpShelfShape(html: String): String {
    val novelLinks = Regex("""href="(?:https://www\.alphapolis\.co\.jp)?/novel/\d+/\d+"""").findAll(html).count()
    val objectKeys = Regex("\"([A-Za-z_][A-Za-z0-9_]*)\"\\s*:\\s*\\{").findAll(html)
        .map { it.groupValues[1] }.distinct().take(60).joinToString(",")
    return "len=${html.length} paginator=${html.contains("paginator")} " +
        "items=${Regex("\"items\"\\s*:").containsMatchIn(html)} " +
        "novelUrls=${Regex("\"url\"\\s*:\\s*\"/novel/\\d+/\\d+\"").containsMatchIn(html)} " +
        "novelLinks=$novelLinks objectKeys=[$objectKeys]"
}

/** The logged-in bookshelf (site-native follows; the sync doctrine). */
suspend fun fetchAlpShelf(): AlpShelf = try {
    val page = alpFetchShelf("$ALP_BASE/mypage/favorite/index/novel")
    if (SiteSession.alphapolisLoginBounce(page.url)) {
        DebugLog.log("ALP", "bookshelf: session expired — the site asked for a login")
        return AlpShelf.LoginRequired
    }
    if (page.code !in 200..299) {
        DebugLog.log("ALP", "bookshelf: HTTP ${page.code} at ${page.url}")
        return AlpShelf.Unreadable("HTTP ${page.code}")
    }
    val works = parseAlpBookshelf(page.html)
    if (works.isNotEmpty()) {
        DebugLog.log("ALP", "bookshelf: ${works.size} works (${page.html.length} chars)")
        return AlpShelf.Works(works)
    }
    // No rows: the favorites page itself (its heading is there with or
    // without favorites, paginator or not) means the shelf is empty;
    // anything else is a page this build cannot read.
    if (page.html.contains("お気に入り小説") || page.html.contains("paginator")) {
        DebugLog.log("ALP", "bookshelf: empty (${page.html.length} chars)")
        return AlpShelf.Works(emptyList())
    }
    DebugLog.log("ALP", "bookshelf unreadable: " + alpShelfShape(page.html))
    AlpShelf.Unreadable("no bookshelf in the page")
} catch (e: Exception) {
    DebugLog.log("ALP", "bookshelf fetch failed", e)
    AlpShelf.Unreadable(e.message ?: e.javaClass.simpleName)
}

// --- rankings + search -------------------------------------------------------------

/**
 * Ranking page HTML → ordered rows. The ranking tabs are
 * /novel/ranking/{hot,annual,completed} (probed live: daily/weekly/monthly
 * don't exist). Rows share the c-content card shape: rank span → cover →
 * title anchor → author.
 */
fun parseAlpRanking(html: String): List<AlpWork> {
    val out = mutableListOf<Pair<Int, AlpWork>>()
    for (chunk in Regex("""<span class="c-content__rank""").split(html).drop(1)) {
        val rank = Regex("""^[^>]*>\s*(\d+)""").find(chunk)?.groupValues?.get(1)?.toIntOrNull() ?: continue
        val url = Regex("""href="(/novel/\d+/\d+)"""").find(chunk)?.groupValues?.get(1) ?: continue
        val cover = Regex("""<img src="(https://cdn-image[^"]+)"""").find(chunk)?.groupValues?.get(1) ?: ""
        val title = Regex("""c-content__title">\s*<a[^>]*>\s*([^<]+)""").find(chunk)?.groupValues?.get(1)?.trim() ?: continue
        val author = Regex("""c-content__author-publink">\s*<a[^>]*>\s*([^<]+)""").find(chunk)?.groupValues?.get(1)?.trim() ?: ""
        val abstract = Regex("""c-content__abstract">([^<]+)""").find(chunk)?.groupValues?.get(1)?.trim() ?: ""
        out += rank to AlpWork(
            id = url.removePrefix("/novel/"), title = title, author = author,
            coverUrl = cover, introduction = abstract
        )
    }
    return out.sortedBy { it.first }.map { it.second }
}

/**
 * Search page HTML → rows (GET /search?category=novel&query=…&page=N).
 * Search rows use the older .content-title/.author shape (no rank spans);
 * paging via &page= (server total is huge — cap by caller).
 */
fun parseAlpSearch(html: String): List<AlpWork> {
    val out = mutableListOf<AlpWork>()
    for (chunk in Regex("""<div class="content-title">""").split(html).drop(1)) {
        val m = Regex("""<a href="(/novel/\d+/\d+)"[^>]*>\s*([^<]+)""").find(chunk) ?: continue
        val author = Regex("""class="author">\s*<a[^>]*>\s*([^<]+)""").find(chunk)?.groupValues?.get(1)?.trim() ?: ""
        out += AlpWork(id = m.groupValues[1].removePrefix("/novel/"), title = m.groupValues[2].trim(), author = author)
    }
    return out
}

/** Ranking tab ids in the site's own order (labels for the Discover chips). */
val ALP_RANKING_TABS = listOf("hot" to "急上昇", "annual" to "年間", "completed" to "完結")

/** One ranking page (100 rows). */
suspend fun fetchAlpRanking(tab: String): List<AlpWork> =
    parseAlpRanking(alpFetch("$ALP_BASE/novel/ranking/$tab"))

/** One search page (20 rows). */
suspend fun fetchAlpSearch(query: String, page: Int = 1): List<AlpWork> =
    parseAlpSearch(
        alpFetch("$ALP_BASE/search?category=novel&query=" + URLEncoder.encode(query, "UTF-8") + "&page=$page")
    )

// --- episode page → title + body ----------------------------------------------------

/**
 * Episode page HTML → (title, paragraphs, images). Two server shapes:
 * (A) body embedded in div#novelBody — the LOGGED-IN page serves this
 * (premium included: the session owns the rental, so the server just
 * renders the text; no AJAX loader, no tokens — the live premium test
 * taught this) and (B) the anonymous page's .load(episode_body) AJAX
 * with id+token. Images: <img> tags inside the body harvest to absolute
 * URLs with their paragraph anchors.
 */
fun parseAlpEpisodePage(html: String): Pair<String, AlpEpisodeTokens?> {
    alpLastTitle = alpEpisodeTitle(html)
    alpLastBodyHtml = alpEmbeddedBody(html)
    val title = alpLastTitle

    val csrf = Regex("""X-CSRF-TOKEN['"]?\s*:\s*['"]([^'"]+)['"]""")
        .find(html)?.groupValues?.get(1)
    // .load('…episode_body…', {episode: N, token: '…'}) — either key order
    val idTok = Regex(
        """episode_body['"][^}]*['"]?episode['"]?\s*:\s*(\d+)[^}]*['"]?token['"]?\s*:\s*['"]([^'"]+)['"]"""
    ).find(html)?.groupValues?.let { it[1] to it[2] }
        ?: Regex(
            """episode_body['"][^}]*['"]?token['"]?\s*:\s*['"]([^'"]+)['"][^}]*['"]?episode['"]?\s*:\s*(\d+)"""
        ).find(html)?.groupValues?.let { it[2] to it[1] }

    return if (csrf != null && idTok != null) {
        title to AlpEpisodeTokens(episodeId = idTok.first, episodeToken = idTok.second, csrfToken = csrf)
    } else {
        title to null
    }
}

/** Values scraped from an episode page that authorize the body POST. */
data class AlpEpisodeTokens(val episodeId: String, val episodeToken: String, val csrfToken: String)

/**
 * The viewer's own ToC block (script#app-cover-data — Wayne's pointer
 * 2026-10-18: "use the ToC page in a chapter"): currentEpisode identifies
 * WHICH episode the server actually rendered on this page — the logged-in
 * viewer renders at the account's last-read position, so the page body can
 * belong to a different episode than the URL; currentEpisode is the truth
 * token. entries[] carry the site's own ToC row data (dispOrder, rental
 * state) for future ordering/lock work; the block is PARTIAL (the window
 * around the current episode).
 */
data class AlpViewerData(
    val currentEpisodeNo: Long,
    /** episodeNo → (dispOrder, isAvailable-ish rental free flag) */
    val entries: Map<Long, Pair<Int, Boolean>> = emptyMap()
)

/**
 * Per-series accumulation of the viewer ToC windows (script#app-cover-data
 * harvested on every episode fetch). Windows are PARTIAL (the episodes
 * around the current one), so entries merge across reads; Wayne 2026-10-18:
 * "drive the release ordering and padlock now" — dispOrder is the site's
 * own display sequence and rental.isFree/isOnRental the per-account
 * padlock state (logged-in fetches reflect the USER's entitlement).
 */
object AlpTocStore {
    // series key ("/novel/<a>/<c>") → episodeNo → (dispOrder, available)
    private val bySeries = HashMap<String, HashMap<Long, Pair<Int, Boolean>>>()
    @Volatile private var prefs: android.content.SharedPreferences? = null

    fun seriesKeyOf(url: String): String? =
        Regex("""/novel/\d+/\d+""").find(url)?.value

    fun install(context: android.content.Context) {
        if (prefs != null) return
        prefs = context.applicationContext
            .getSharedPreferences("alp_viewer_toc", android.content.Context.MODE_PRIVATE)
        synchronized(this) {
            prefs!!.all.forEach { (key, v) ->
                val map = HashMap<Long, Pair<Int, Boolean>>()
                runCatching {
                    val arr = JSONObject(v.toString())
                    arr.keys().forEach { no ->
                        val pair = arr.optJSONArray(no) ?: return@forEach
                        map[no.toLong()] = pair.optInt(0) to pair.optBoolean(1)
                    }
                }
                bySeries[key] = map
            }
        }
    }

    @Synchronized
    fun note(episodeUrl: String, data: AlpViewerData) {
        val key = seriesKeyOf(episodeUrl) ?: return
        val map = bySeries.getOrPut(key) { HashMap() }
        var changed = false
        data.entries.forEach { (no, pair) ->
            if (map[no] != pair) { map[no] = pair; changed = true }
        }
        if (changed) {
            prefs?.edit()?.putString(key, JSONObject().apply {
                map.forEach { (no, pr) -> put(no.toString(), JSONArray().put(pr.first).put(pr.second)) }
            }.toString())?.apply()
        }
    }

    @Synchronized
    fun forSeries(seriesUrl: String): Map<Long, Pair<Int, Boolean>> =
        (bySeries[seriesKeyOf(seriesUrl)] ?: bySeries[seriesUrl])?.toMap() ?: emptyMap()
}

/**
 * Order episodes by the site's own display sequence. dispOrder direction is
 * INFERRED from the covered subset (compare the first vs last covered entry
 * in ToC order — the site may list ascending or descending); unknown
 * episodes chain to their previous known neighbor's value so partial
 * windows never scramble the list. Below [minCoverage] the ToC order stays
 * (not enough viewer data yet). Pure — unit-tested.
 */
fun applyAlpDispOrder(
    episodes: List<AlpEpisode>,
    viewer: Map<Long, Pair<Int, Boolean>>,
    minCoverage: Double = 0.5
): List<AlpEpisode> {
    if (episodes.size < 2 || viewer.isEmpty()) return episodes
    val covered = episodes.count { viewer[it.id.toLongOrNull()] != null }
    if (covered < episodes.size * minCoverage) return episodes
    val first = viewer[episodes.first { viewer[it.id.toLongOrNull()] != null }.id.toLong()]!!.first
    val last = viewer[episodes.last { viewer[it.id.toLongOrNull()] != null }.id.toLong()]!!.first
    val ascending = last >= first
    // chain: unknown takes its previous known neighbor's dispOrder
    val keys = IntArray(episodes.size)
    var prev = if (ascending) Int.MIN_VALUE / 2 else Int.MAX_VALUE / 2
    episodes.forEachIndexed { i, ep ->
        val d = viewer[ep.id.toLongOrNull()]?.first
        keys[i] = d ?: prev
        if (d != null) prev = d
    }
    return episodes.mapIndexed { i, ep -> i to ep }
        .sortedWith { (i1, e1), (i2, e2) ->
            val k1 = keys[i1].toLong() * 2 + (if (ascending) i1 else -i1)
            val k2 = keys[i2].toLong() * 2 + (if (ascending) i2 else -i2)
            k1.compareTo(k2)
        }
        .map { it.second }
}

/** Episode id from an /episode/<id> URL (0 when unparseable). */
internal fun alpEpisodeIdFromUrl(url: String): Long =
    Regex("""/episode/(\d+)""").find(url)?.groupValues?.get(1)?.toLongOrNull() ?: 0L

/** Parse script#app-cover-data; null when the page carries no viewer block. */
fun parseAlpViewerData(html: String): AlpViewerData? {
    return try {
        val m = Regex(
            """<script type="application/json"[^>]*id="app-cover-data"[^>]*>(.*?)</script>""",
            RegexOption.DOT_MATCHES_ALL
        ).find(html) ?: return null
        val root = JSONObject(m.groupValues[1])
        val current = root.optJSONObject("currentEpisode")?.optLong("episodeNo") ?: return null
        val entries = HashMap<Long, Pair<Int, Boolean>>()
        val chapters = root.optJSONArray("chapterEpisodes") ?: return AlpViewerData(current)
        for (i in 0 until chapters.length()) {
            val ch = chapters.optJSONObject(i) ?: continue
            val eps = ch.optJSONArray("episodes") ?: continue
            for (j in 0 until eps.length()) {
                val ep = eps.optJSONObject(j) ?: continue
                val no = ep.optLong("episodeNo")
                if (no <= 0) continue
                val rent = ep.optJSONObject("rental")
                // availability = free OR currently rented — the padlock the
                // site's own ToC panel shows (per-account on logged-in pages)
                val available = rent?.let { it.optBoolean("isFree", false) || it.optBoolean("isOnRental", false) } ?: false
                entries[no] = ep.optInt("dispOrder", 0) to available
            }
        }
        AlpViewerData(current, entries)
    } catch (e: Exception) {
        null
    }
}

// Side-channel from parseAlpEpisodePage for the embedded-body path (A):
// the title + raw body HTML the server rendered inline.
@Volatile internal var alpLastTitle: String = ""
@Volatile internal var alpLastBodyHtml: String = ""

/** Episode title (both layouts). */
internal fun alpEpisodeTitle(html: String): String =
    Regex("""<h2[^>]*class="[^"]*p-novel-episode__episode-title[^"]*"[^>]*>([^<]+)</h2>""")
        .find(html)?.groupValues?.get(1)?.trim()
        .orEmpty()
        .ifBlank {
            Regex("""<h2[^>]*class="[^"]*episode-title[^"]*"[^>]*>([^<]+)</h2>""")
                .find(html)?.groupValues?.get(1)?.trim().orEmpty()
        }

/**
 * Path (A): div#novelBody's inner HTML when the server embedded the body
 * (anonymous/logged-out pages; the LoadingEpisode spinner div is stripped).
 * Balanced-close aware: the body NESTS divs (each illustration ships as
 * <div class="story-image">), so the capture cuts at the markers that
 * FOLLOW novelBody's own closing tag and strips only that final </div> —
 * a lazy (.*?)</div> would truncate the chapter at the first illustration
 * (live-caught via Wayne's saved 1-1 page). Blank when the page uses the
 * AJAX loader instead.
 */
internal fun alpEmbeddedBody(html: String): String {
    val open = Regex("""<div[^>]*id="novelBody"[^>]*>""").find(html) ?: return ""
    var body = html.substring(open.range.last + 1)
    // everything after novelBody's close starts here
    body = body.substringBefore("""<div class="c-like""")
    body = body.substringBefore("""<div class="p-novel-episode__wrap-bookmark""")
    body = body.trimEnd()
    if (body.endsWith("</div>")) body = body.removeSuffix("</div>").trimEnd()
    body = body.replace(Regex("""<div[^>]*id="LoadingEpisode"[^>]*>.*?</div>""", RegexOption.DOT_MATCHES_ALL), "")
    return body.trim()
}

/**
 * One chapter, fully headless (no WebView). THE ANONYMOUS LOADER POST IS
 * THE TRUTH PATH (proven 2026-10-18/19 against Wayne's own references): a
 * logged-in render of an episode URL can park at the account's last-read
 * position — wrong-episode text under the URL (万能 1-1 served a ガルム
 * scene; Wayne's saved logged-out page of the same URL carries the true
 * opening, and this POST reproduces it word-for-word; 1-2 re-verified
 * against his site screenshot) — while the LOGGED-OUT page's
 * .load(episode_body) is URL-bound and returns exactly the URL's chapter.
 * Public chapters only: the anonymous jar holds no entitlements. Entitled
 * premium gets one GUARDED sessioned attempt (the viewer ToC block must
 * confirm the server rendered THIS episode and no purchase UI is present —
 * otherwise the session is parked elsewhere and its tokens/embedded body
 * belong to a different chapter). A purchase CTA in a POST body also
 * rejects it (bulk must never store paywall chrome as chapter text).
 * Null → the reader's visible-WebView hop (paywall, in-app unlock) or a
 * bulk skip. Shared by the reader ladder and EpubBulkService.
 */
suspend fun fetchAlpChapterHeadless(chapterUrl: String): ChapterExtract? {
    fun paywall(text: String) =
        text.contains("このエピソードを購入") || text.contains("エピソードをレンタル") ||
            text.contains("購入して読む") || text.contains("レンタルして読む")

    fun build(paras: List<String>, imgs: List<Pair<Int, String>>, title: String): ChapterExtract? =
        if (paras.isEmpty()) null
        else ChapterExtract(title = title, paragraphs = paras, images = imgs)

    // 1. Anonymous page + its own Set-Cookie jar (the loader POST is
    //    token-bound to exactly that jar). The anon page's viewer block
    //    still notes display order + free/rental padlocks.
    try {
        val (page, jar) = alpFetchAnonWithJar(chapterUrl)
        parseAlpViewerData(page)?.let { AlpTocStore.note(chapterUrl, it) }
        val (title, tokens) = parseAlpEpisodePage(page)
        if (tokens != null) {
            val body = alpPostEpisodeBody(
                tokens.episodeId, tokens.episodeToken, tokens.csrfToken,
                chapterUrl, anonCookie = jar
            )
            val (paras, imgs) = parseAlpBodyWithImages(body)
            if (paras.isNotEmpty() && !paywall(body)) {
                DebugLog.log("ALP", "headless (anon-loader): ${paras.size} paragraphs, ${imgs.size} images")
                return build(paras, imgs, title)
            }
        }
    } catch (e: Exception) {
        DebugLog.log("ALP", "anon-loader miss: ${e.message}")
    }

    // 2. Entitled premium, guarded: the sessioned page's loader context is
    //    trustworthy ONLY when its viewer block confirms the server
    //    rendered THIS episode; otherwise the account's reading position
    //    poisoned both the tokens and any embedded body.
    return try {
        val page = alpFetch(chapterUrl)
        val viewer = parseAlpViewerData(page)?.also { AlpTocStore.note(chapterUrl, it) }
        val want = alpEpisodeIdFromUrl(chapterUrl)
        val rendered = viewer?.currentEpisodeNo ?: 0L
        if (rendered == 0L || rendered != want || paywall(page)) {
            if (rendered != 0L && rendered != want) {
                DebugLog.log("ALP", "session parked at $rendered, URL wants $want — no trustworthy body")
            }
            null
        } else {
            val (title, tokens) = parseAlpEpisodePage(page)
            tokens?.let { tk ->
                val body = alpPostEpisodeBody(tk.episodeId, tk.episodeToken, tk.csrfToken, chapterUrl)
                val (paras, imgs) = parseAlpBodyWithImages(body)
                if (paras.isNotEmpty() && !paywall(body)) {
                    DebugLog.log("ALP", "headless (session-loader, guarded): ${paras.size} paragraphs")
                    build(paras, imgs, title)
                } else null
            } ?: run {
                // Server-embedded body (short chapters) — same guard above.
                val (paras, imgs) = parseAlpBodyWithImages(alpLastBodyHtml)
                if (paras.isNotEmpty()) {
                    DebugLog.log("ALP", "headless (session-embedded, guarded): ${paras.size} paragraphs")
                }
                build(paras, imgs, title.ifBlank { alpLastTitle })
            }
        }
    } catch (e: Exception) {
        DebugLog.log("ALP", "headless chapter fetch failed", e)
        null
    }
}

/**
 * On-check offline catch-up (Wayne, 2026-10-19: "on check download
 * anything new offline"): after a bookshelf sync, any series whose episode
 * count grew AND that already has stored chapters (the per-series offline
 * opt-in marker) gets a bulk job covering the FULL episode list — the bulk
 * service skips stored URLs instantly, so only the new chapters fetch.
 */
internal suspend fun alpOfflineCatchUp(
    context: android.content.Context,
    before: List<AlpWork>,
    after: List<AlpWork>
) {
    val jobs = mutableListOf<EpubBulkService.BulkJob>()
    for (fresh in after) {
        val old = before.firstOrNull { it.id == fresh.id } ?: continue
        if (fresh.episodeCount <= old.episodeCount) continue
        if (EpubStore.storedChapters(context, fresh.url).isEmpty()) continue
        val detail = runCatching { parseAlpWorkPage(alpFetch(fresh.url)) }.getOrNull() ?: continue
        val ordered = applyAlpDispOrder(detail.episodes, AlpTocStore.forSeries(fresh.url))
        if (ordered.isEmpty()) continue
        DebugLog.log(
            "ALP",
            "offline catch-up: ${fresh.title} ${old.episodeCount}→${fresh.episodeCount}, enqueue ${ordered.size} episodes"
        )
        jobs.add(
            EpubBulkService.BulkJob(
                seriesTitle = fresh.title,
                seriesUrl = fresh.url,
                chapters = ordered.mapIndexed { i, ep ->
                    EpubBulkService.BulkChapter(ep.url, alpEpisodeLabel(ep.title, i + 1))
                },
                meta = null
            )
        )
    }
    if (jobs.isNotEmpty()) EpubBulkService.startMany(context, jobs)
}

/**
 * Body HTML → paragraphs + images (document order, paragraph-anchored).
 * Relative image URLs absolutize against the CDN/site base.
 */
fun parseAlpBodyWithImages(html: String): Pair<List<String>, List<Pair<Int, String>>> {
    val paragraphs = mutableListOf<String>()
    val images = mutableListOf<Pair<Int, String>>()

    /**
     * Illustration URL choice (live-caught 2026-10-18 via Wayne's saved
     * 1-1 page): each illustration ships as <a href="…/story_image/<id>/
     * <uuid>.jpeg"><img src="…/story_images/<id>/pc/<uuid>.jpeg">. The
     * ANCHOR href is the original and serves openly (200); the img src's
     * /pc/ variant sits behind a CloudFront block (403 — it starved epub
     * media downloads and Coil). Prefer the anchor, src as fallback.
     */
    fun bestImgUrl(anchorHref: String, imgSrc: String): String {
        val candidates = listOf(anchorHref, imgSrc)
        return candidates.firstOrNull { it.startsWith("http") && it.contains("story_image") }
            ?: candidates.firstOrNull { it.startsWith("http") }
            ?: imgSrc
    }

    // walk <p>…</p> and illustrations (anchor-wrapped or bare <img>) in order
    val token = Regex(
        """<a[^>]+href="(https?://[^"]+)"[^>]*>\s*<img[^>]+src="([^"]+)"|<p[^>]*>(.*?)</p>|<img[^>]+src="([^"]+)"""",
        RegexOption.DOT_MATCHES_ALL
    )
    for (m in token.findAll(html)) {
        val anchorImg = m.groupValues[2].isNotBlank()
        val bareImg = m.groupValues[4].isNotBlank()
        if (anchorImg || bareImg) {
            val anchor = m.groupValues[1]
            val src = if (anchorImg) m.groupValues[2] else m.groupValues[4]
            var u = bestImgUrl(anchor, src)
            if (u.startsWith("//")) u = "https:" + u
            else if (u.startsWith("/")) u = ALP_BASE + u
            images += paragraphs.size to u   // anchor: before the NEXT paragraph
        } else {
            val text = m.groupValues[3]
                .replace(Regex("""<br\s*/?>"""), "\n")
                .replace(Regex("<[^>]+>"), "")
                .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&nbsp;", " ").replace("&ldquo;", "\u201c").replace("&rdquo;", "\u201d")
                .trim()
            if (text.isNotBlank()) paragraphs += text
        }
    }
    if (paragraphs.isEmpty()) {
        // no <p> structure — fall back to the plain <br> body
        return parseAlpBodyHtml(html) to images
    }
    return paragraphs to images
}

/**
 * Episode page → paragraph list, end to end (embedded shape only — for
 * pages that carry no AJAX loader). Body HTML uses <br> separators rather
 * than <p> (verified live); paragraph = blank-line-delimited text run.
 */
fun parseAlpBodyHtml(html: String): List<String> {
    val text = html
        .replace(Regex("<br\\s*/?>"), "\n")
        .replace(Regex("</p>"), "\n\n")
        .replace(Regex("<[^>]+>"), "")
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&nbsp;", " ").replace("&ldquo;", "“").replace("&rdquo;", "”")
    return text.split(Regex("\n\\s*\n"))
        .map { it.replace(Regex("[ \\t]*\\n[ \\t]*"), "\n").trim() }
        .filter { it.isNotBlank() }
}
