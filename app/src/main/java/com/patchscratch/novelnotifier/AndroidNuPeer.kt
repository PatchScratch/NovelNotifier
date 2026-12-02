package com.patchscratch.novelnotifier

import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONArray
import org.json.JSONObject

/**
 * Android LAN client implementing [NuPhone] over [HttpURLConnection], talking
 * to another NovelNotifier device's `/api/v1/nu/` endpoints so two Android
 * devices can share their Novel Updates library cache over Wi-Fi without
 * re-scraping the site.
 *
 * Plain HTTP on the home network is permitted by `network_security_config.xml`.
 */
class AndroidNuPeer(
    baseUrl: String,
    private val token: String
) : NuPhone {

    private val base = normalizeBase(baseUrl)

    /** Lightweight status probe; returns `(deviceName, nuCapability)` or throws on failure. */
    fun status(timeoutMs: Int = 8_000): Pair<String, Int> {
        val json = requestJson("GET", "$base/api/v1/status", null, timeoutMs)
        return json.optString("device") to json.optInt("nu", 0)
    }

    override fun nuManifest(): JSONObject =
        requestJson("GET", "$base/api/v1/nu/manifest", null, 30_000).getJSONObject("manifest")

    override fun nuSnapshot(): JSONObject =
        requestJson("GET", "$base/api/v1/nu/snapshot", null, 30_000).getJSONObject("snapshot")

    override fun nuPull(keys: List<String>, maxBytes: Int): JSONObject =
        requestJson(
            "POST",
            "$base/api/v1/nu/pull",
            JSONObject().put("keys", JSONArray(keys)).put("maxBytes", maxBytes),
            60_000
        ).getJSONObject("bundle")

    override fun nuPush(bundle: JSONObject): JSONObject =
        requestJson("POST", "$base/api/v1/nu/push", bundle, 60_000).getJSONObject("result")

    override fun nuCover(key: String): ByteArray? {
        val conn = open("$base/api/v1/nu/cover/$key", 10_000)
        return try {
            conn.requestMethod = "GET"
            if (conn.responseCode == 200) conn.inputStream.use { it.readBytes() } else null
        } catch (_: Exception) {
            null
        } finally {
            conn.disconnect()
        }
    }

    private fun open(url: String, readTimeoutMs: Int): HttpURLConnection =
        (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 5_000
            readTimeout = readTimeoutMs
            setRequestProperty("Authorization", "Bearer ${token.trim()}")
        }

    private fun requestJson(method: String, url: String, body: JSONObject?, readTimeoutMs: Int): JSONObject {
        val conn = open(url, readTimeoutMs)
        return try {
            conn.requestMethod = method
            if (body != null) {
                conn.doOutput = true
                conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (code == 401) error("Pairing token rejected (HTTP 401)")
            if (code !in 200..299 || json == null || !json.optBoolean("ok", false)) {
                error(json?.optString("error")?.ifBlank { null } ?: "HTTP $code")
            }
            json
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        /** Normalize user-entered `192.168.0.217` or `http://192.168.0.217:8790/` into `http://host:port`. */
        fun normalizeBase(input: String): String {
            val trimmed = input.trim().trimEnd('/')
            val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
                trimmed.startsWith("https://", ignoreCase = true)
            ) trimmed else "http://$trimmed"
            val afterScheme = withScheme.substringAfter("://")
            return if (afterScheme.contains(':')) withScheme else "$withScheme:${LanApi.PORT}"
        }
    }
}
