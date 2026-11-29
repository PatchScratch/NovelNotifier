package com.patchscratch.novelnotifier

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import org.json.JSONObject
import android.webkit.CookieManager
import java.net.URL
import java.net.URLEncoder

/**
 * Syosetu (小説家になろう) provider — the first second-site provider.
 *
 * Discovery and metadata go through the OFFICIAL JSON API
 * (api.syosetu.com/novelapi/api/) — documented, stable, no scraping, no
 * Cloudflare; guideline: max ~1 request/second (we pace 4 s+). Episode text
 * still flows through the existing WebView reader, whose extractor was
 * verified live against Syosetu episodes (works unchanged).
 *
 * Bookmarks/shiori (login features) are NOT in the API — that's the
 * library-sync slice, later. This slice: search, rankings-equivalent
 * ordering, novel detail, read, offline ePubs — all UI in Japanese where the
 * site is Japanese, English labels where it's our chrome.
 */

/** One novel from the Syosetu API. */
data class SyosetuNovel(
    val ncode: String,          // "N9669BK"
    val title: String,
    val writer: String,
    val story: String,          // synopsis
    val genreCode: Int,         // 101/102 異世界, 201/202 ファンタジー…
    val keywords: String,       // space-separated
    val isCompleted: Boolean,   // API "end": 0=連載中 1=完結
    val isShortStory: Boolean,  // API "noveltype": 1=連載 2=短編
    val episodeCount: Int,      // API general_all_no (shorts = 1)
    val lastUpdate: String,     // general_lastup "2015-04-03 23:00:00"
    val points: Int,            // yearly_point for ranking context
    val isR18: Boolean = false, // from the novel18 sister site
    // Which sister (18api nocgenre): 1 ノクターン / 2 ムーンライト /
    // 3 ムーンライトレディース; 0 = main Narou site.
    val nocgenre: Int = 0
) {
    /** Native sister name for display/ePub; main site = Narou. */
    val subsiteName: String get() = when (nocgenre) {
        1 -> t("Nocturne", "ノクターンノベルズ")
        2 -> t("Moonlight", "ムーンライトノベルズ")
        3 -> t("Moonlight Ladies", "ムーンライトレディース")
        else -> t("Narou", "小説家になろう")
    }
    val subsiteNameNative: String get() = when (nocgenre) {
        1 -> "ノクターンノベルズ"; 2 -> "ムーンライトノベルズ"
        3 -> "ムーンライトレディース"; else -> "小説家になろう"
    }
    // R18 novels are served by the novel18 sister host; the main ncode host
    // redirects there through Syosetu's own age-auth anyway.
    val url: String get() =
        if (isR18) "https://novel18.syosetu.com/${ncode.lowercase()}/"
        else "https://ncode.syosetu.com/${ncode.lowercase()}/"
}

/** One episode row from a novel's ToC page. */
data class SyosetuEpisode(val number: Int, val title: String) {
    val url: String get() = number.toString()
}

/** Parsed ToC page (one page of up to 100 episodes + novel header). */
data class SyosetuToc(
    val title: String,
    val author: String,
    val episodes: List<SyosetuEpisode>,
    val hasMorePages: Boolean   // "エピソード 1～100 を表示中" with more to come
)

// --- API client -------------------------------------------------------------

/** Sort orders we expose in Discover; API has many more. */
val SYOSETU_ORDERS = listOf(
    "dailypoint" to ("Daily points" to "日別ポイント"),
    "weeklypoint" to ("Weekly points" to "週別ポイント"),
    "monthlypoint" to ("Monthly points" to "月別ポイント"),
    "yearlypoint" to ("Yearly points" to "年間ポイント"),
    // Ranking by sitewide bookmark COUNT — "Most bookmarked" so it can't be
    // mistaken for the reader's own bookmark library (drawer ▦).
    "favnovelcnt" to ("Most bookmarked" to "ブックマーク数")
)

suspend fun syosetuApiQuery(params: Map<String, String>, r18: Boolean = false): List<SyosetuNovel> =
    withContext(Dispatchers.IO) {
        val query = params.entries.joinToString("&") { (k, v) ->
            "$k=" + URLEncoder.encode(v, "UTF-8")
        } + "&out=json&gzip=0" +
            // field tokens: t/n/w/s/g/k/e + nt=noveltype, ga=general_all_no,
            // gl=general_lastup, p=yearly_point (verified against the API —
            // wrong tokens silently return missing keys, which made every
            // novel look like a 1-episode serial)
            "&of=t-n-w-s-g-k-e-nt-ga-gl-p"
        // R18 lives on a parallel endpoint (novel18api) serving the same shape
        val base = if (r18) "https://api.syosetu.com/novel18api/api/?" else "https://api.syosetu.com/novelapi/api/?"
        val connection = URL("$base$query").openConnection()
        connection.connectTimeout = 15_000
        connection.readTimeout = 20_000
        // Syosetu asks API consumers for an identifiable User-Agent.
        connection.setRequestProperty("User-Agent", "NovelNotifier/1.0 (github.com/PatchScratch/NovelNotifier)")
        val raw = connection.getInputStream().bufferedReader().use { it.readText() }
        parseSyosetuApi(raw)
    }

/**
 * The bookmark list — the page every logged-in request is judged by: a
 * member's session gets it, anything else is shown the login form.
 */
const val SYOSETU_BOOKMARK_LIST_URL = "https://syosetu.com/favnovelmain/list/"

/** What a page of the sign-in flow is asking for. */
enum class SyosetuLoginPage { FORM, VERIFICATION, OTHER }

/**
 * Which page of the sign-in flow [url] is. Pure, so the one page that must
 * never be mistaken for success is pinned by a test: Syosetu's
 * verification-code step (2026-11-29) lives at
 * https://syosetu.com/user2stepauth/input/authtoken/<token>/ — on the
 * site's own domain and NOT under /login, so "any page off /login means
 * signed in" closed the login screen while the site was still waiting for
 * the code (three attempts on the S20+ before anyone could type it).
 */
internal fun syosetuLoginPage(url: String): SyosetuLoginPage = when {
    url.contains("/user2stepauth") -> SyosetuLoginPage.VERIFICATION
    url.contains("/login") -> SyosetuLoginPage.FORM
    else -> SyosetuLoginPage.OTHER
}

/** A sign-in URL for the log: no query, and a verification token shown only as a stub. */
internal fun syosetuLoginUrlForLog(url: String): String =
    url.substringBefore('?').replace(Regex("""(/authtoken/)[^/]+"""), "$1…")

/**
 * A logged-in syosetu.com page, with the verdict the sync needs.
 *
 * [loginRequired] is the difference between "this member has no bookmarks"
 * and "the site does not know who is asking" — the two used to read the
 * same (an empty parse), which is how an expired session showed up as an
 * empty library under a "Logged in" label (tablet, 2026-11-29).
 */
data class SyosetuPage(
    val html: String = "",
    /** Where the request ended, after redirects. */
    val url: String = "",
    /** The site sent us to its login page: the saved session is dead. */
    val loginRequired: Boolean = false
)

/**
 * Fetch a logged-in syosetu.com page with the WebView session's cookies.
 * Follows redirects MANUALLY, re-attaching cookies on every hop — the
 * automatic redirect follower does not reliably re-send custom headers.
 * A redirect to the site's own login page is the session-expiry verdict
 * (nothing more is fetched); a redirect OFF syosetu.com is not followed,
 * so the session cookies are never sent to another host. Cookie NAMES are
 * logged, never values.
 */
suspend fun fetchSyosetuSessionPage(url: String): SyosetuPage = withContext(Dispatchers.IO) {
    var current = url
    for (hop in 0 until 5) {
        val conn = java.net.URL(current).openConnection() as java.net.HttpURLConnection
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
        val cookies = CookieManager.getInstance().getCookie("https://syosetu.com/").orEmpty()
        if (cookies.isNotBlank()) {
            conn.setRequestProperty("Cookie", cookies)
            if (hop == 0) {
                val names = cookies.split(";").map { it.substringBefore('=').trim() }.filter { it.isNotEmpty() }
                DebugLog.log("SYOSETU", "session cookie names: $names")
            }
        } else if (hop == 0) {
            DebugLog.log("SYOSETU", "NO session cookies for syosetu.com — login first")
        }
        val status = conn.responseCode
        if (status in 300..399) {
            val location = conn.getHeaderField("Location") ?: break
            current = java.net.URL(java.net.URL(current), location).toString()
            // The query carries the site's redirect hash — the path says
            // all a log needs to.
            DebugLog.log("SYOSETU", "sync redirect $status → " + current.substringBefore('?'))
            conn.disconnect()
            if (SiteSession.syosetuLoginBounce(current)) {
                DebugLog.log("SYOSETU", "session expired — the site asked for a login")
                return@withContext SyosetuPage(url = current, loginRequired = true)
            }
            if (!isSyosetuHost(current)) {
                DebugLog.log("SYOSETU", "redirect leaves syosetu.com — not followed")
                return@withContext SyosetuPage(url = current)
            }
            continue
        }
        if (status != 200) {
            DebugLog.log("SYOSETU", "sync HTTP $status at $current")
            conn.disconnect()
            return@withContext SyosetuPage(url = current)
        }
        val body = conn.inputStream.bufferedReader().use { it.readText() }
        DebugLog.log("SYOSETU", "sync got ${body.length} bytes from $current")
        conn.disconnect()
        return@withContext SyosetuPage(
            html = body, url = current,
            loginRequired = SiteSession.syosetuLoginBounce(current)
        )
    }
    SyosetuPage(url = current)
}

/** The page body alone — for callers that only parse (settings pages, tokens). */
suspend fun fetchSyosetuWithSession(url: String): String = fetchSyosetuSessionPage(url).html

private fun isSyosetuHost(url: String): Boolean {
    val host = Regex("""^[a-z][a-z0-9+.-]*://([^/?#]+)""", RegexOption.IGNORE_CASE)
        .find(url)?.groupValues?.get(1)?.lowercase() ?: return false
    return host == "syosetu.com" || host.endsWith(".syosetu.com")
}

suspend fun fetchSyosetuHtml(url: String): String = withContext(Dispatchers.IO) {
    val connection = URL(url).openConnection()
    connection.connectTimeout = 15_000
    connection.readTimeout = 20_000
    connection.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
    connection.getInputStream().bufferedReader().use { it.readText() }
}

/** API JSON → novels; row 0 is the allcount header. Tolerant of field gaps. */
fun parseSyosetuApi(json: String, r18: Boolean = false): List<SyosetuNovel> = try {
    val arr = JSONArray(json)
    (1 until arr.length()).mapNotNull { i ->
        val row = arr.optJSONObject(i) ?: return@mapNotNull null
        val ncode = row.optString("ncode")
        if (ncode.isBlank()) return@mapNotNull null
        SyosetuNovel(
            ncode = ncode,
            title = row.optString("title"),
            writer = row.optString("writer"),
            story = row.optString("story"),
            // the 18api speaks a slightly different dialect: novel_type
            // (underscore) and nocgenre for the sister; main API uses
            // noveltype and genre
            genreCode = row.optInt("genre", row.optInt("nocgenre")),
            keywords = row.optString("keyword"),
            isCompleted = row.optInt("end") == 1,
            isShortStory = row.optInt("noveltype", row.optInt("novel_type")) == 2,
            episodeCount = row.optInt("general_all_no", 1).coerceAtLeast(1),
            lastUpdate = row.optString("general_lastup"),
            points = row.optInt("yearly_point",
                row.optInt("global_point", row.optInt("daily_point"))),
            isR18 = r18,
            nocgenre = row.optInt("nocgenre")
        )
    }
} catch (e: Exception) {
    DebugLog.log("SYOSETU", "api parse failed", e)
    emptyList()
}

// --- ToC parser (pure regex on the novel page HTML) -------------------------

fun parseSyosetuToc(html: String): SyosetuToc {
    val title = Regex("""class="p-novel__title[^"]*"[^>]*>([^<]+)<""").find(html)
        ?.groupValues?.get(1)?.trim()
        ?: Regex("<title>([^<]+)</title>").find(html)?.groupValues?.get(1)?.trim().orEmpty()
    val author = Regex("""作者：\s*<a[^>]*>([^<]+)</a>""").find(html)
        ?.groupValues?.get(1)?.trim().orEmpty()
    // Episode rows: <a href="https://ncode.syosetu.com/n2267be/12/"> title </a>
    // inside the p-eplist; hrefs are also relative (/n2267be/12/).
    val episodes = Regex("""<a href="(?:https://ncode\.syosetu\.com)?/[a-z0-9]+/(\d+)/?"[^>]*>([^<]+)</a>""")
        .findAll(html)
        .mapNotNull { m ->
            val n = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            SyosetuEpisode(n, m.groupValues[2].trim())
        }
        .distinctBy { it.number }
        .sortedBy { it.number }
        .toList()
    val hasMore = html.contains("p-eplist") && episodes.size >= 100
    return SyosetuToc(title = title, author = author, episodes = episodes, hasMorePages = hasMore)
}

/**
 * Genre names. NATIVE is the site's own label — used for anything that leaves
 * the UI layer (ePub metadata records what the SITE says, never the reader's
 * language toggle; API traffic carries only numeric codes). syosetuGenreName
 * is the user-facing bilingual display form.
 */
fun syosetuGenreNameNative(code: Int): String = when (code) {
    101 -> "異世界〔恋愛〕"; 102 -> "現実世界〔恋愛〕"
    201 -> "ハイファンタジー"; 202 -> "ローファンタジー"
    301 -> "純文学"; 302 -> "ヒューマンドラマ"; 303 -> "歴史"; 304 -> "推理"
    305 -> "ホラー"; 306 -> "アクション"; 307 -> "コメディー"
    401 -> "VRゲーム〔SF〕"; 402 -> "宇宙〔SF〕"; 403 -> "空想科学〔SF〕"; 404 -> "パニック"
    9801 -> "ノンジャンル"; 9999 -> "その他"
    else -> "ジャンル $code"
}

/** Genre code → display name, bilingual (EN toggle shows English). UI only.
 *  R18 rows carry nocgenre (1-3) in genreCode from the dialect parser — map
 *  those to the sister name so rows don't show a bare "Genre 1". */
fun syosetuGenreName(code: Int): String = when (code) {
    1, 2, 3 -> t(listOf("Nocturne", "Moonlight", "Moonlight Ladies")[code - 1],
                  listOf("ノクターン", "ムーンライト", "ムーンライトレディース")[code - 1])
    101 -> t("Isekai Romance", "異世界〔恋愛〕")
    102 -> t("Modern Romance", "現実世界〔恋愛〕")
    201 -> t("High Fantasy", "ハイファンタジー")
    202 -> t("Low Fantasy", "ローファンタジー")
    301 -> t("Literature", "純文学")
    302 -> t("Human Drama", "ヒューマンドラマ")
    303 -> t("History", "歴史")
    304 -> t("Mystery", "推理")
    305 -> t("Horror", "ホラー")
    306 -> t("Action", "アクション")
    307 -> t("Comedy", "コメディー")
    401 -> t("VR Games", "VRゲーム〔SF〕")
    402 -> t("Space", "宇宙〔SF〕")
    403 -> t("Science Fantasy", "空想科学〔SF〕")
    404 -> t("Panic", "パニック")
    9801 -> t("No Genre", "ノンジャンル")
    9999 -> t("Other", "その他")
    else -> t("Genre", "ジャンル") + " $code"
}

/** Type + status fragment for rows/subtitles, following the language toggle. */
fun syosetuTypeLabel(isShortStory: Boolean): String =
    if (isShortStory) t("Short story", "短編") else t("Serial", "連載")

fun syosetuStatusLabel(isCompleted: Boolean): String =
    if (isCompleted) t("Completed", "完結") else t("Ongoing", "連載中")

/** "N episodes" following the toggle. */
fun syosetuEpisodeLabel(count: Int): String =
    t("$count episodes", "${count}話")

/** Map a Syosetu novel to the offline-ePub title-page metadata. */
fun SyosetuNovel.toBookMeta(): EpubStore.BookMeta = EpubStore.BookMeta(
    title = title,
    description = story,
    type = "Web Novel (JP)・${if (isShortStory) "短編" else "連載"}",
    genres = syosetuGenreNameNative(genreCode),
    tags = keywords,
    author = writer,
    year = lastUpdate.take(4),
    completelyTranslated = if (isCompleted) "完結" else "連載中",
    originalPublisher = subsiteNameNative
)

// --- bookmark library (slice 2) ---------------------------------------------

/** One bookmarked novel row from the favorites page. */
data class SyosetuBookmark(
    val ncode: String,
    val title: String,
    val category: String,
    val updated: String,
    val userfavId: String = "",
    // Local mirror of the site しおり (reading position, episode number).
    // 0 = unknown/unset; the auto-advance rule compares against this so a
    // recomposition never re-fires the same move.
    val shioriPos: Int = 0,
    // Total episodes (B2 unread parity). The bookmark list page doesn't
    // carry it — hydrated from the series cache/API when the detail opens;
    // 0 = unknown, badges suppressed until known.
    val episodeCount: Int = 0
) {
    val url: String get() = "https://ncode.syosetu.com/${ncode.lowercase()}/"
}

/**
 * Scrape the favorites list (favnovelmain) from the CURRENT page of a logged-
 * in WebView. Structure map is defensive: Narou lists novels as links to
 * ncode pages; category context comes from the 分類 selector/tabs. First run
 * on a real account may need tuning — [raw] echoes a snippet for the log.
 */
/** One renamed (or default) bookmark category from the selector. */
data class SyosetuCategory(val id: Int, val name: String, val count: Int)

/**
 * Bookmark categories from the favnovelmain selector (verified live
 * 2026-10-13 against an account with renamed 分類):
 *   <option value="/favnovelmain/list/?nowcategory=1&order=updated_at"
 *           selected data-categoryid="1">Ongoing Fav(5)</option>
 * The label carries the site-rendered count; strip it for storage.
 */
fun parseSyosetuCategories(html: String): List<SyosetuCategory> =
    Regex("""<option[^>]*nowcategory=(\d+)[^>]*>([^<]+)</option>""")
        .findAll(html).mapNotNull { m ->
            val label = m.groupValues[2].trim()
            val count = Regex("""\((\d+)\)\s*$""").find(label)?.groupValues?.get(1)?.toIntOrNull() ?: 0
            val name = Regex("""\s*\(\d+\)\s*$""").replace(label, "").trim()
            if (name.isBlank()) null else SyosetuCategory(m.groupValues[1].toIntOrNull() ?: return@mapNotNull null, name, count)
        }.toList()

/** Settings-form state parsed from a bookmark's 設定変更 page. */
data class SyosetuBookmarkSettings(
    val actionUrl: String,   // POST target incl. ?token=…
    val token: String,
    val jyokyo: String,      // current 公開設定 (2 public / 1 private)
    val isnotice: Boolean,   // current 更新通知 checkbox
    // every 分類 name on the account (the settings page's categoryid
    // select lists ALL of them, renamed included — richer than the list
    // page's selector which only shows categories with bookmarks).
    val categoryNames: List<Pair<Int, String>> = emptyList()
)

/**
 * One bookmark's settings form (verified live 2026-10-13):
 *   <form action="/favnovelmain/update/useridfavncode/<id>/?token=<hex>" method="post">
 *     … name="isnotice" value="1" (checked only when on)
 *     … name="jyokyo" value="2" checked="checked"
 *     … <select name="categoryid">…
 * Delete = the same POST with an extra del field (the remodal's submit
 * button belongs to this form).
 */
fun parseSyosetuBookmarkSettings(html: String): SyosetuBookmarkSettings? {
    val action = Regex("""<form[^>]*action="(/favnovelmain/update/useridfavncode/[^"]+)"""")
        .find(html)?.groupValues?.get(1) ?: return null
    val token = Regex("""[?&]token=([0-9a-f]{16,})""").find(html)?.groupValues?.get(1) ?: return null
    val jyokyo = Regex("""name="jyokyo"[^>]*value="(\d)"[^>]*checked""").find(html)?.groupValues?.get(1)
        ?: "2"
    val isnotice = Regex("""name="isnotice"[^>]*checked""").containsMatchIn(html)
    val selStart = html.indexOf("""name="categoryid"""")
    val selEnd = if (selStart >= 0) html.indexOf("</select>", selStart) else -1
    val names = if (selStart in 0 until selEnd) {
        Regex("""<option value="(\d+)"[^>]*>([^<]+)</option>""")
            .findAll(html.substring(selStart, selEnd))
            .mapNotNull { o ->
                val n = o.groupValues[2].trim()
                if (n.isBlank()) null else o.groupValues[1].toInt() to n
            }.toList()
    } else emptyList()
    return SyosetuBookmarkSettings(action, token, jyokyo, isnotice, names)
}

/** AJAX variant that returns the response body (shiori JSON verdict). */
private suspend fun postSyosetuFormBody(url: String, form: String): String? =
    withContext(Dispatchers.IO) {
        try {
            val conn = URL(url).openConnection() as java.net.HttpURLConnection
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
            conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            conn.setRequestProperty("Origin", "https://ncode.syosetu.com")
            conn.setRequestProperty("Referer", "https://ncode.syosetu.com/")
            CookieManager.getInstance().getCookie("https://syosetu.com/")?.let {
                conn.setRequestProperty("Cookie", it)
            }
            conn.outputStream.use { it.write(form.toByteArray()) }
            val body = if (conn.responseCode in 200..299) conn.inputStream.bufferedReader().use { it.readText() } else null
            conn.disconnect()
            body
        } catch (e: Exception) {
            DebugLog.log("SYOSETU", "shiori POST failed", e)
            null
        }
    }

/**
 * POST a form to syosetu.com with the WebView session's cookies. Classic
 * same-origin form posts (settings changes) need nothing extra; the AJAX
 * endpoints (shioriupdateapi) reject without jQuery's X-Requested-With and
 * a matching Origin — the site's own cheap CSRF layer (403 otherwise,
 * verified live).
 */
private suspend fun postSyosetuForm(
    url: String,
    form: String,
    ajax: Boolean = false
): Boolean = withContext(Dispatchers.IO) {
    try {
        val conn = URL(url).openConnection() as java.net.HttpURLConnection
        conn.requestMethod = "POST"
        conn.instanceFollowRedirects = false
        conn.doOutput = true
        conn.connectTimeout = 15_000
        conn.readTimeout = 20_000
        conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
        conn.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
        if (ajax) {
            conn.setRequestProperty("X-Requested-With", "XMLHttpRequest")
            conn.setRequestProperty("Origin", "https://ncode.syosetu.com")
            conn.setRequestProperty("Referer", "https://ncode.syosetu.com/")
        }
        CookieManager.getInstance().getCookie("https://syosetu.com/")?.let {
            conn.setRequestProperty("Cookie", it)
        }
        conn.outputStream.use { it.write(form.toByteArray()) }
        val ok = conn.responseCode in 200..399
        DebugLog.log("SYOSETU", "bookmark POST " + conn.responseCode + " ok=" + ok)
        conn.disconnect()
        ok
    } catch (e: Exception) {
        DebugLog.log("SYOSETU", "bookmark POST failed", e)
        false
    }
}

/** Move one bookmark to another 分類 (the site's 設定変更 submission).
 *  Other settings on the form (公開設定, 更新通知) are re-posted unchanged. */
suspend fun syosetuMoveBookmarkCategory(userfavId: String, newCategoryId: Int): Boolean {
    val page = fetchSyosetuWithSession(
        "https://syosetu.com/favnovelmain/updateinput/useridfavncode/" + userfavId + "/"
    )
    val st = parseSyosetuBookmarkSettings(page) ?: return false
    val notice = if (st.isnotice) "&isnotice=1" else ""
    return postSyosetuForm(
        "https://syosetu.com" + st.actionUrl,
        "jyokyo=" + st.jyokyo + notice + "&categoryid=" + newCategoryId
    )
}

/**
 * The ★ modal's endpoints, parsed from a novel page (2026-10-15, from the
 * site's own novel_bookmarkmenu.js):
 * 1. js-bookmark_url → GET (JSONP) returns the modal payload: the account's
 *    分類, a FRESH CSRF token, and useridfavncode/xidfavncode.
 * 2. js-bookmark_setting_url → GET (JSONP) with token + ids + jyokyo +
 *    isnotice + categoryid performs the add (data.result == true).
 */
data class SyosetuAddBookmarkForm(
    val addUrl: String,          // favnovelmain/addajax/… incl ?token=
    val settingUrl: String,      // favnovelmain/updateajax/
    val categories: List<Pair<Int, String>> = emptyList(),
    val freshToken: String = "",
    val userIdfavncode: String? = null,   // narou novels
    val xidfavncode: String? = null,      // R18 novels
    val isnotice: Boolean = false,
    val jyokyo: String = "2"
)

fun parseSyosetuAddBookmarkForm(html: String): SyosetuAddBookmarkForm? {
    // Attribute order/whitespace varies across site revisions — match
    // either direction with anything (but ">") between.
    val url = Regex("""class="js-bookmark_url"[^>]*value="([^"]+)"""").find(html)?.groupValues?.get(1)
        ?: Regex("""value="([^"]+)"[^>]*class="js-bookmark_url"""").find(html)?.groupValues?.get(1)
        ?: return null
    val setting = Regex("""class="js-bookmark_setting_url"[^>]*value="([^"]+)"""").find(html)?.groupValues?.get(1)
        ?: Regex("""value="([^"]+)"[^>]*class="js-bookmark_setting_url"""").find(html)?.groupValues?.get(1)
        ?: "https://syosetu.com/favnovelmain/updateajax/"
    val isnotice = Regex("""name="isnotice"[^>]*checked""").containsMatchIn(html)
    val jyokyo = Regex("""name="jyokyo"[^>]*value="(\d)"[^>]*checked""").find(html)?.groupValues?.get(1)
        ?: "2"
    return SyosetuAddBookmarkForm(
        addUrl = url,
        settingUrl = setting,
        isnotice = isnotice,
        jyokyo = jyokyo
    )
}

/**
 * JSONP GET helper for the favnovelmain ajax endpoints: strips the
 * callback wrapper and returns the inner JSON (null on failure).
 */
private suspend fun getSyosetuJsonp(url: String): org.json.JSONObject? =
    withContext(Dispatchers.IO) {
        try {
            val conn = URL(url + (if ('?' in url) "&" else "?") + "callback=nn")
                .openConnection() as java.net.HttpURLConnection
            conn.connectTimeout = 15_000
            conn.readTimeout = 20_000
            conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) NovelNotifier/1.0")
            conn.setRequestProperty("Referer", "https://ncode.syosetu.com/")
            CookieManager.getInstance().getCookie("https://syosetu.com/")?.let {
                conn.setRequestProperty("Cookie", it)
            }
            val raw = if (conn.responseCode in 200..299)
                conn.inputStream.bufferedReader().use { it.readText() } else null
            conn.disconnect()
            raw?.let { body ->
                val start = body.indexOf('{')
                val end = body.lastIndexOf('}')
                if (start in 0 until end) JSONObject(body.substring(start, end + 1)) else null
            }
        } catch (e: Exception) {
            DebugLog.log("SYOSETU", "jsonp GET failed", e)
            null
        }
    }

/**
 * Step 2 of the site's own flow: GET the addajax URL, which returns the
 * modal payload — the account's 分類, the FRESH add token, and the novel's
 * useridfavncode (narou) or xidfavncode (R18). Returns the enriched form
 * (categories from the payload, not the page's JS-filled select).
 */
suspend fun fetchSyosetuBookmarkPayload(form: SyosetuAddBookmarkForm): SyosetuAddBookmarkForm {
    val json = getSyosetuJsonp(form.addUrl) ?: return form
    if (!json.optBoolean("result", false)) {
        DebugLog.log("SYOSETU", "addajax payload result=false: " + json.optString("res_mes"))
        return form
    }
    val cats = buildList {
        json.optJSONObject("favnovelcategory")?.let { obj ->
            obj.keys().forEach { key ->
                val entry = obj.optJSONObject(key) ?: return@forEach
                val id = entry.optInt("categoryid", -1)
                val name = entry.optString("categoryname").trim()
                if (id >= 0 && name.isNotBlank()) add(id to name)
            }
        }
    }
    return form.copy(
        categories = cats,
        freshToken = json.optString("favnovelmain_addend_token"),
        userIdfavncode = json.optString("useridfavncode").ifBlank { null },
        xidfavncode = json.optString("xidfavncode").ifBlank { null },
        isnotice = json.optBoolean("isnotice", form.isnotice)
    )
}

/**
 * Step 3: the actual add — a JSONP GET to updateajax with the fresh
 * token, the novel's ids, and the chosen 分類. data.result == true = added.
 */
suspend fun syosetuAddBookmark(form: SyosetuAddBookmarkForm, categoryId: Int): Boolean {
    if (form.freshToken.isBlank()) return false
    val sb = StringBuilder("?token=").append(form.freshToken)
    form.userIdfavncode?.let { sb.append("&useridfavncode=").append(it) }
    form.xidfavncode?.let { sb.append("&xidfavncode=").append(it) }
    sb.append("&jyokyo=").append(form.jyokyo)
    if (form.isnotice) sb.append("&isnotice=1")
    sb.append("&categoryid=").append(categoryId)
    val json = getSyosetuJsonp(form.settingUrl + sb) ?: return false
    val ok = json.optBoolean("result", false)
    if (!ok) DebugLog.log("SYOSETU", "add result=false: " + json.optString("res_mes"))
    return ok
}

/**
 * Reading position (しおり), verified from the site's own novel_bookmarkmenu.js:
 * opening episode N where N > the saved position silently POSTs
 *   no=<N>&primary=<userid_favncode>&token=<csrf>
 * to /favnovelmain/shioriupdateapi/ (JSON reply; error.code set = failure).
 * The position only ever moves forward automatically — NU's never-untick
 * rule in Syosetu form. A manual set may also move it backward.
 */
fun syosetuShioriForm(episodeNo: Int, primary: String, token: String): String =
    "no=" + episodeNo + "&primary=" + primary + "&token=" + token

suspend fun syosetuUpdateShiori(userfavId: String, episodeNo: Int): Boolean {
    val page = fetchSyosetuWithSession(
        "https://syosetu.com/favnovelmain/updateinput/useridfavncode/" + userfavId + "/"
    )
    val st = parseSyosetuBookmarkSettings(page) ?: return false
    val body = postSyosetuFormBody(
        "https://syosetu.com/favnovelmain/shioriupdateapi/",
        syosetuShioriForm(episodeNo, userfavId, st.token)
    )
    // The API answers 200 even on logical errors — the JSON error.code is
    // the real verdict (the site's own JS checks exactly this).
    val errCode = body?.let { runCatching { JSONObject(it).optJSONObject("error")?.optInt("code") ?: 0 }.getOrDefault(1) } ?: 1
    val ok = errCode == 0
    DebugLog.log("SYOSETU", "shiori -> ep $episodeNo ok=" + ok + " body=" + (body?.take(120) ?: "null"))
    return ok
}

/** Remove one bookmark (same form, plus the delete button's del field). */
suspend fun syosetuDeleteBookmark(userfavId: String): Boolean {
    val page = fetchSyosetuWithSession(
        "https://syosetu.com/favnovelmain/updateinput/useridfavncode/" + userfavId + "/"
    )
    val st = parseSyosetuBookmarkSettings(page) ?: return false
    val notice = if (st.isnotice) "&isnotice=1" else ""
    val del = java.net.URLEncoder.encode("実行する", "UTF-8")
    return postSyosetuForm(
        "https://syosetu.com" + st.actionUrl,
        "jyokyo=" + st.jyokyo + notice + "&del=" + del
    )
}

/** Category cache: filesDir/syosetu/categories.json. */
fun saveSyosetuCategories(context: Context, cats: List<SyosetuCategory>) {
    syosetuBookmarksFile(context).parentFile!!.resolve("categories.json").writeText(
        JSONArray(cats.map { JSONObject().put("i", it.id).put("n", it.name).put("c", it.count) }).toString()
    )
}

fun loadSyosetuCategories(context: Context): List<SyosetuCategory> = try {
    val arr = JSONArray(syosetuBookmarksFile(context).parentFile!!.resolve("categories.json").readText())
    (0 until arr.length()).mapNotNull { i ->
        val o = arr.optJSONObject(i) ?: return@mapNotNull null
        SyosetuCategory(o.optInt("i"), o.optString("n"), o.optInt("c"))
    }
} catch (e: Exception) { emptyList() }

fun parseSyosetuBookmarks(html: String, categoryOverride: String? = null): List<SyosetuBookmark> {
    // Verified live (2026-10-12): bookmark rows are
    //   <a href="https://ncode.syosetu.com/nXXXX/"><span class="c-up-label
    //   c-up-label--novel-long">連載</span>&nbsp;Title</a>
    // — the anchor content STARTS with the serial/short label span. Matching
    // that signature EXACTLY is what keeps sidebar ranking links, "recent"
    // carousels and other page furniture out of the bookmark list (a user
    // report of a long junk list, 2026-10-12: only ncode-anchor matching
    // over-captured). The broad anchor match survives ONLY as a fallback
    // for a page redesign, so a changed layout degrades instead of losing
    // bookmarks.
    val strict = Regex(
        """<a [^>]*href="https://ncode\.syosetu\.com/(n[0-9a-z]+)/?"[^>]*>\s*<span class="c-up-label[^"]*"[^>]*>[^<]*</span>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    val broad = Regex(
        """<a [^>]*href="https://ncode\.syosetu\.com/(n[0-9a-z]+)/?"[^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    val matches = strict.findAll(html).toList().ifEmpty { broad.findAll(html).toList() }
    val out = mutableListOf<SyosetuBookmark>()
    // current category label if the page shows one (分類 links or selected tab)
    val cat = categoryOverride
        ?: Regex("""分類[：:]?\s*</[^>]+>\s*<a[^>]*>([^<]+)</a>""").find(html)?.groupValues?.get(1)
        ?: Regex("""class="[^"]*current[^"]*"[^>]*>([^<]{2,20})<""").find(html)?.groupValues?.get(1)
        ?: ""
    matches.forEach { m ->
        val ncode = m.groupValues[1].uppercase()
        if (out.any { it.ncode == ncode }) return@forEach
        var title = m.groupValues[2]
            .replace(Regex("<[^>]*>"), " ")          // label span etc.
            .replace("&nbsp;", " ").replace("&amp;", "&")
            // \s (raw string) — NOT [[:space:]]: java.util.regex lacks POSIX
            // classes and parsed that as a char-class over {e,s,p,a,c,:...},
            // silently eating ASCII runs from titles ("Re:" → "R ")
            .replace(Regex("""\s+"""), " ").trim()
        // drop the leading 連載/短編 label the span contributes
        title = title.removePrefix("連載 ").removePrefix("短編 ").trim()
        if (title.isBlank()) return@forEach
        val idx = m.range.first
        val window = html.substring(idx, minOf(idx + 1600, html.length))
        val upd = Regex("""(\d{4}/\d{2}/\d{2} \d{2}:\d{2})""").find(window)?.groupValues?.get(1) ?: ""
        // Per-row edit key from the 設定変更 link: the settings page for ONE
        // bookmark (category change lives there).
        val uf = Regex("""updateinput/useridfavncode/(\d+_\d+)/""").find(window)?.groupValues?.get(1) ?: ""
        out.add(SyosetuBookmark(ncode, title, cat, upd, uf))
    }
    return out
}

/**
 * Per-series detail cache: filesDir/syosetu/series/<NCODE>.json holds the
 * hydrated novel metadata + full episode ToC. Re-entering a series renders
 * instantly from this; the network refetch only happens when stale
 * (>12h old, or the incoming row's lastUpdate moved — a new episode
 * published). Keeps repeated visits off syosetu.com's ToC pages.
 */
data class SyosetuSeriesCache(
    val novel: SyosetuNovel,
    val toc: SyosetuToc,
    val fetchedAt: Long
)

fun syosetuSeriesCacheFile(context: Context, ncode: String): File =
    context.filesDir.resolve("syosetu/series").apply { mkdirs() }.resolve(ncode.uppercase() + ".json")

private fun SyosetuNovel.toJson(): JSONObject = JSONObject()
    .put("ncode", ncode).put("title", title).put("writer", writer)
    .put("story", story).put("genre", genreCode).put("kw", keywords)
    .put("end", isCompleted).put("short", isShortStory)
    .put("eps", episodeCount).put("upd", lastUpdate).put("pts", points)
    .put("r18", isR18).put("noc", nocgenre)

private fun novelFromJson(o: JSONObject): SyosetuNovel = SyosetuNovel(
    ncode = o.optString("ncode"), title = o.optString("title"),
    writer = o.optString("writer"), story = o.optString("story"),
    genreCode = o.optInt("genre"), keywords = o.optString("kw"),
    isCompleted = o.optBoolean("end"), isShortStory = o.optBoolean("short"),
    episodeCount = o.optInt("eps"), lastUpdate = o.optString("upd"),
    points = o.optInt("pts"), isR18 = o.optBoolean("r18"), nocgenre = o.optInt("noc")
)

fun saveSyosetuSeries(context: Context, novel: SyosetuNovel, toc: SyosetuToc) =
    saveSyosetuSeriesTo(context.filesDir.resolve("syosetu"), novel, toc)

fun saveSyosetuSeriesTo(dir: File, novel: SyosetuNovel, toc: SyosetuToc) {
    try {
        val f = dir.resolve("series").apply { mkdirs() }.resolve(novel.ncode.uppercase() + ".json")
        val eps = JSONArray()
        toc.episodes.forEach { eps.put(JSONObject().put("n", it.number).put("t", it.title)) }
        f.writeText(
            JSONObject()
                .put("novel", novel.toJson())
                .put("episodes", eps)
                .put("at", System.currentTimeMillis())
                .toString()
        )
    } catch (e: Exception) {
        DebugLog.log("SYOSETU", "series cache write failed", e)
    }
}

/** Cache for [ncode] when it exists and is fresh relative to the incoming
 *  row's lastUpdate ([incomingUpdate]; blank skips the check). */
fun loadSyosetuSeries(
    context: Context,
    ncode: String,
    incomingUpdate: String,
    // Offline fallback: serve a stale cache when the live fetch failed —
    // a possibly-outdated ToC beats a dead-end detail screen.
    allowStale: Boolean = false
): SyosetuSeriesCache? =
    loadSyosetuSeriesFrom(context.filesDir.resolve("syosetu"), ncode, incomingUpdate, allowStale)

fun loadSyosetuSeriesFrom(dir: File, ncode: String, incomingUpdate: String, allowStale: Boolean = false): SyosetuSeriesCache? = try {
    val f = dir.resolve("series").apply { mkdirs() }.resolve(ncode.uppercase() + ".json")
    if (!f.isFile) null
    else {
        val o = JSONObject(f.readText())
        val cached = novelFromJson(o.optJSONObject("novel") ?: return null)
        val fresh = o.optLong("at") > System.currentTimeMillis() - 12 * 3600_000L
        val sameUpdate = incomingUpdate.isBlank() || incomingUpdate == cached.lastUpdate
        if ((fresh && sameUpdate) || allowStale) {
            val eps = (0 until o.optJSONArray("episodes").length()).map {
                val e = o.optJSONArray("episodes").optJSONObject(it)!!
                SyosetuEpisode(e.optInt("n"), e.optString("t"))
            }
            SyosetuSeriesCache(cached, SyosetuToc(cached.title, cached.writer, eps, false), o.optLong("at"))
        } else null
    }
} catch (e: Exception) { null }

/** Bookmarks cache: filesDir/syosetu/bookmarks.json (URL-hash keyed store stays per-site by construction). */
fun syosetuBookmarksFile(context: Context) =
    context.filesDir.resolve("syosetu").apply { mkdirs() }.resolve("bookmarks.json")

fun saveSyosetuBookmarks(context: Context, bookmarks: List<SyosetuBookmark>) {
    val arr = JSONArray()
    bookmarks.forEach {
        arr.put(JSONObject().put("n", it.ncode).put("t", it.title).put("c", it.category).put("u", it.updated).put("f", it.userfavId).put("s", it.shioriPos).put("e", it.episodeCount))
    }
    syosetuBookmarksFile(context).writeText(arr.toString())
}

fun loadSyosetuBookmarks(context: Context): List<SyosetuBookmark> = try {
    val arr = JSONArray(syosetuBookmarksFile(context).readText())
    (0 until arr.length()).mapNotNull { i ->
        val row = arr.optJSONObject(i) ?: return@mapNotNull null
        SyosetuBookmark(row.optString("n"), row.optString("t"), row.optString("c"), row.optString("u"), row.optString("f"), row.optInt("s"), row.optInt("e"))
    }
} catch (e: Exception) { emptyList() }

/** JS payload: structure dump of the favorites page for scrape tuning. */
fun syosetuBookmarksJs(): String = """
(function() {
  try {
    var out = { cats: [], rows: [] };
    document.querySelectorAll('a[href]').forEach(function(a) {
      var h = a.href || '';
      var t = (a.textContent || '').replace(/\s+/g, ' ').trim();
      if (h.indexOf('favnovelmain') !== -1 && t && t.length < 30 && out.cats.length < 20) {
        out.cats.push(t + '|' + h.slice(-40));
      }
      if (h.indexOf('ncode.syosetu.com') !== -1 && t.length > 1 && out.rows.length < 500) {
        out.rows.push({ u: h.slice(-24), t: t.slice(0, 50) });
      }
    });
    var classes = {};
    document.querySelectorAll('[class]').forEach(function(el) {
      var c = String(el.className).split(' ')[0];
      if (c) classes[c] = (classes[c] || 0) + 1;
    });
    var top = Object.entries(classes).sort(function(a,b){ return b[1]-a[1]; }).slice(0, 15)
      .map(function(x){ return x[0] + ':' + x[1]; });
    return JSON.stringify({ cats: out.cats, rowCount: out.rows.length, rows: out.rows.slice(0, 5), classes: top });
  } catch (e) { return 'ERR ' + e; }
})();
""".trimIndent()

// --- advanced search (search.php parity, via the official API) -------------

/** Genre codes from yomou's search form (verified 2026-10-12). */
val SYOSETU_GENRES = listOf(
    101 to "異世界", 102 to "現実世界",
    201 to "ハイファンタジー", 202 to "ローファンタジー",
    301 to "純文学", 302 to "ヒューマンドラマ", 303 to "歴史", 304 to "推理",
    305 to "ホラー", 306 to "アクション", 307 to "コメディー",
    401 to "VRゲーム", 402 to "宇宙", 403 to "空想科学", 404 to "パニック",
    9801 to "ノンジャンル", 9999 to "その他"
)

/** Sort orders (API-verified tokens; labels from search.php). */
val SYOSETU_SEARCH_ORDERS = listOf(
    "hyoka" to ("Total points" to "総合ポイント"),
    "dailypoint" to ("Daily points" to "日間ポイント"),
    "weeklypoint" to ("Weekly points" to "週間ポイント"),
    "monthlypoint" to ("Monthly points" to "月間ポイント"),
    "quarterpoint" to ("Quarterly points" to "四半期ポイント"),
    "yearlypoint" to ("Yearly points" to "年間ポイント"),
    "favnovelcnt" to ("Most bookmarked" to "ブックマーク数"),
    "reviewcnt" to ("Reviews" to "レビュー数"),
    "hyokacnt" to ("Raters" to "評価者数"),
    "lengthdesc" to ("Longest" to "文字数"),
    "new" to ("Newest" to "最新掲載順"),
    "old" to ("Oldest updated" to "更新が古い順"),
    "generalfirstup" to ("First posted" to "初回掲載順")
)

/** Three-state element filter: don't care / require / exclude. */
enum class ElementFilter { ANY, REQUIRE, EXCLUDE }

/** Everything the advanced search can express; [toApiParams] maps to the API. */
data class SyosetuSearchParams(
    val word: String = "",
    val notword: String = "",
    val genres: Set<Int> = emptySet(),
    val serial: Boolean? = null,     // null=both, true=連載, false=短編
    val completed: Boolean? = null,  // null=both, true=完結, false=連載中
    val minMinutes: Int = 0,         // reading time (5/10/30/60/…分以上)
    val minLength: Int = 0,          // 文字数以上
    val minPoints: Int = 0,          // 総合ポイント以上
    val r15: ElementFilter = ElementFilter.ANY,
    val zankoku: ElementFilter = ElementFilter.ANY,   // 残酷な描写
    val bl: ElementFilter = ElementFilter.ANY,
    val gl: ElementFilter = ElementFilter.ANY,
    val tensei: ElementFilter = ElementFilter.ANY,    // 異世界転生
    val tenni: ElementFilter = ElementFilter.ANY,     // 異世界転移
    val inTitle: Boolean = true,
    val inSynopsis: Boolean = false,
    val inKeywords: Boolean = true,
    val inAuthor: Boolean = false,
    val order: String = "hyoka",
    val page: Int = 1,
    val ga: String = ""  // "none" pins all-ages results
) {
    fun toApiParams(): Map<String, String> = buildMap {
        if (word.isNotBlank()) put("word", word)
        if (notword.isNotBlank()) put("notword", notword)
        genres.sorted().forEach { put("genre", it.toString()) }  // repeats = OR
        serial?.let { put("nt", if (it) "1" else "2") }
        completed?.let { put("e", if (it) "1" else "0") }
        if (minMinutes > 0) put("mintime", minMinutes.toString())
        if (minLength > 0) put("minlen", minLength.toString())
        if (minPoints > 0) put("min_globalpoint", minPoints.toString())
        fun flag(name: String, f: ElementFilter) {
            when (f) {
                ElementFilter.REQUIRE -> put("is$name", "1")
                ElementFilter.EXCLUDE -> put("not$name", "1")
                ElementFilter.ANY -> {}
            }
        }
        flag("r15", r15); flag("zankoku", zankoku)
        flag("bl", bl); flag("gl", gl)
        flag("tensei", tensei); flag("tenni", tenni)
        // scope flags: API omits a field = search everywhere; setting only
        // chosen ones narrows the word search to those fields
        if (!(inTitle && inSynopsis && inKeywords && inAuthor)) {
            if (inTitle) put("title", "1")
            if (inSynopsis) put("ex", "1")
            if (inKeywords) put("keyword", "1")
            if (inAuthor) put("wname", "1")
        }
        put("order", order)
        put("lim", "20")
        put("st", ((page - 1) * 20).toString())
        if (ga.isNotBlank()) put("ga", ga)
    }
}
