package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.NuPhone
import org.json.JSONObject
import java.io.File
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

/** A non-2xx answer from the phone, with its status; 0 when it never answered at all. */
class ApiException(message: String, val status: Int = 0) : Exception(message)

/**
 * Thin synchronous client for the phone's `/api/v1` LAN API. Every method
 * blocks — call from Dispatchers.IO. JSON is org.json, the same library the
 * phone builds responses with, so the contract has one implementation
 * language end to end.
 */
class CompanionApi(baseUrl: String, private val token: String, val deviceId: String = baseUrl.trim().trimEnd('/')) : NuPhone {

    private val base = baseUrl.trimEnd('/')
    private val http: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    private fun request(path: String, method: String = "GET", body: String? = null, timeoutMs: Long = 60_000): String {
        val builder = HttpRequest.newBuilder()
            .uri(URI.create("$base$path"))
            .timeout(Duration.ofMillis(timeoutMs))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
        when (method) {
            "GET" -> builder.GET()
            // The charset is named, or the phone's server (NanoHTTPD) reads the
            // body as US-ASCII and every Japanese character arrives as a
            // replacement sign — found live against the rig, 2026-11-30: a
            // glossary line crossed as "?????? = Yui".
            else -> builder.header("Content-Type", "application/json; charset=utf-8")
                .method(method, HttpRequest.BodyPublishers.ofString(body ?: "{}"))
        }
        val resp = try {
            http.send(builder.build(), HttpResponse.BodyHandlers.ofString())
        } catch (e: java.io.IOException) {
            throw ApiException("Cannot reach the phone (${e.message ?: e.javaClass.simpleName})")
        }
        if (resp.statusCode() == 401) throw ApiException("Pairing token rejected", 401)
        if (resp.statusCode() >= 400) {
            val msg = runCatching { JSONObject(resp.body()).optString("error") }
                .getOrDefault(resp.body().take(120))
            throw ApiException(msg.ifBlank { "HTTP ${resp.statusCode()}" }, resp.statusCode())
        }
        return resp.body()
    }

    private fun post(op: String, body: JSONObject = JSONObject()): JSONObject =
        JSONObject(request("/api/v1/$op", "POST", body.toString()))

    // ---------------------------------------------------------------- reads

    /**
     * The pairing probe. [timeoutMs] is deliberately configurable so the
     * connect screen can bound the whole attempt tightly — an unreachable
     * LAN address must fail in seconds, not the general 60s request cap.
     */
    fun status(timeoutMs: Long = 60_000): DeviceStatus {
        val o = JSONObject(request("/api/v1/status", timeoutMs = timeoutMs))
        return DeviceStatus(
            device = o.optString("device"),
            appVersion = o.optString("appVersion"),
            apiVersion = o.optInt("apiVersion"),
            port = o.optInt("port"),
            libraries = o.optJSONArray("libraries").toObjList().map {
                LibRef(it.optString("id"), it.optString("name"))
            },
            nu = o.optInt("nu", 0),
            pairing = o.optInt("pairing", 0)
        )
    }

    /** GET /api/v1/library/<id>: the shelves, assignments, series and volumes every screen is drawn from. */
    fun library(id: String): LibraryData {
        val o = JSONObject(request("/api/v1/library/$id"))
        val shelves = o.optJSONArray("shelves").toObjList().map {
            Shelf(it.optString("id"), it.optString("name"), it.optBoolean("hidden"))
        }
        val assignments = buildMap {
            val a = o.optJSONObject("assignments") ?: return@buildMap
            a.keys().forEach { k -> put(k, a.optString(k)) }
        }
        val series = o.optJSONArray("series").toObjList().map { s ->
            SeriesRow(
                id = s.optString("id"),
                name = s.optString("name"),
                key = s.optString("key"),
                description = s.optString("description"),
                coverBookId = s.optString("coverBookId"),
                volumes = s.optJSONArray("volumes").toObjList().map { v ->
                    Volume(
                        id = v.optString("id"),
                        title = v.optString("title"),
                        author = v.optString("author"),
                        chapters = v.optInt("chapters"),
                        addedAt = v.optLong("addedAt"),
                        linked = v.optBoolean("linked"),
                        pos = v.optInt("pos")
                    )
                }
            )
        }
        val lib = o.optJSONObject("library")
        return LibraryData(
            library = LibRef(lib?.optString("id") ?: id, lib?.optString("name") ?: id),
            shelves = shelves, assignments = assignments, series = series
        )
    }

    /** Cached cover bytes, or null — the phone never opens an epub for this. */
    fun cover(bookId: String): ByteArray? = try {
        val req = HttpRequest.newBuilder()
            .uri(URI.create("$base/api/v1/cover/$bookId"))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $token")
            .GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (resp.statusCode() == 200) resp.body() else null
    } catch (_: Exception) { null }

    /**
     * POST /api/v1/sync — one round of two-way translation sync. The request
     * and the reply are the wire shape as it is: LocalSync builds the one
     * and reads the other, with the rules the phone's own service uses.
     * A longer timeout — the phone parses and merges what it is handed.
     */
    fun sync(body: JSONObject): JSONObject =
        JSONObject(request("/api/v1/sync", "POST", body.toString(), timeoutMs = 180_000))

    // ------------------------------------------------ Novel Updates data sync (additive)

    /** GET nu/manifest: every series entry with its read time and size, every cover key, the stamps. */
    override fun nuManifest(): JSONObject = JSONObject(request("/api/v1/nu/manifest")).getJSONObject("manifest")

    /** GET nu/snapshot: the phone's list snapshot, its whitelisted NU prefs, the stamps. */
    override fun nuSnapshot(): JSONObject = JSONObject(request("/api/v1/nu/snapshot")).getJSONObject("snapshot")

    /** POST nu/pull — the asked entries, as many as fit in [maxBytes]; the rest come back under "more". */
    override fun nuPull(keys: List<String>, maxBytes: Int): JSONObject = JSONObject(request("/api/v1/nu/pull", "POST",
        JSONObject().put("keys", org.json.JSONArray(keys)).put("maxBytes", maxBytes).toString(), timeoutMs = 120_000)).getJSONObject("bundle")

    /** POST nu/push — this computer's bundle, merged on the phone; answers what it applied. */
    override fun nuPush(bundle: JSONObject): JSONObject =
        JSONObject(request("/api/v1/nu/push", "POST", bundle.toString(), timeoutMs = 120_000)).getJSONObject("result")

    /** One of the phone's NU cover files, or null. */
    override fun nuCover(key: String): ByteArray? = try {
        val req = HttpRequest.newBuilder()
            .uri(URI.create("$base/api/v1/nu/cover/$key"))
            .timeout(Duration.ofSeconds(10))
            .header("Authorization", "Bearer $token")
            .GET().build()
        val resp = http.send(req, HttpResponse.BodyHandlers.ofByteArray())
        if (resp.statusCode() == 200) resp.body() else null
    } catch (_: Exception) { null }

    // ------------------------------------------------------------ mutations

    fun shelfCreate(libraryId: String, name: String) =
        post("shelf/create", JSONObject().put("library", libraryId).put("name", name))

    /** POST /api/v1/shelf/rename — a shelf's name; nothing moves. */
    fun shelfRename(libraryId: String, shelfId: String, name: String) =
        post("shelf/rename", JSONObject().put("library", libraryId)
            .put("shelfId", shelfId).put("name", name))

    /** POST /api/v1/shelf/delete — the shelf goes, its series stay (unshelved). */
    fun shelfDelete(libraryId: String, shelfId: String) =
        post("shelf/delete", JSONObject().put("library", libraryId).put("shelfId", shelfId))

    /** POST /api/v1/shelf/assign — move series onto a shelf, or off all shelves with null. */
    fun shelfAssign(libraryId: String, seriesIds: List<String>, shelfId: String?) =
        post("shelf/assign", JSONObject().put("library", libraryId)
            .put("seriesIds", org.json.JSONArray(seriesIds))
            .put("shelfId", shelfId ?: JSONObject.NULL))

    /** POST /api/v1/series/rename — a series' name. */
    fun seriesRename(seriesId: String, name: String) =
        post("series/rename", JSONObject().put("seriesId", seriesId).put("name", name))

    /** POST /api/v1/series/description — a series' description. */
    fun seriesSetDescription(seriesId: String, description: String) =
        post("series/description", JSONObject().put("seriesId", seriesId)
            .put("description", description))

    /** POST /api/v1/series/merge — fold one series into another, same library only. */
    fun seriesMerge(fromId: String, toId: String) =
        post("series/merge", JSONObject().put("fromId", fromId).put("toId", toId))

    /** Series + all its volumes to another library (index-level on the
     *  phone — files stay in their storage location; lands Unshelved). */
    fun seriesMoveToLibrary(seriesId: String, toLibraryId: String) =
        post("series/moveToLibrary", JSONObject().put("seriesId", seriesId)
            .put("toLibraryId", toLibraryId))

    /** POST /api/v1/series/moveBook — a volume to another series, or out on its own with null. */
    fun moveBook(bookId: String, seriesId: String?) =
        post("series/moveBook", JSONObject().put("bookId", bookId)
            .put("seriesId", seriesId ?: JSONObject.NULL))

    /** POST /api/v1/series/delete — remove a series from the library; trash=true moves its files to the Trash instead of leaving them. */
    fun seriesDelete(seriesId: String, trash: Boolean) =
        post("series/delete", JSONObject().put("seriesId", seriesId)
            .put("mode", if (trash) "trash" else "remove"))

    /** POST /api/v1/book/meta — a volume's title, author or description. */
    fun bookMeta(bookId: String, title: String? = null, author: String? = null) =
        JSONObject().put("bookId", bookId).apply {
            title?.let { put("title", it) }
            author?.let { put("author", it) }
        }.let { post("book/meta", it) }

    /** POST /api/v1/book/delete — remove a volume; trash=true moves its file to the Trash. */
    fun bookDelete(bookId: String, trash: Boolean) =
        post("book/delete", JSONObject().put("bookId", bookId)
            .put("mode", if (trash) "trash" else "remove"))

    /** POST /api/v1/library/rename — a library's name. */
    fun libraryRename(libraryId: String, name: String) =
        post("library/rename", JSONObject().put("libraryId", libraryId).put("name", name))
}

private fun org.json.JSONArray?.toObjList(): List<org.json.JSONObject> =
    if (this == null) emptyList()
    else (0 until length()).mapNotNull { i -> optJSONObject(i) }
