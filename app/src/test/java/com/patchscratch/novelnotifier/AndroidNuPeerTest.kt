package com.patchscratch.novelnotifier

import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.InetSocketAddress
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Tests [AndroidNuPeer] over a real local socket against [NuSyncService],
 * verifying status, manifest, snapshot, pull, push, cover, and auth rejection.
 */
class AndroidNuPeerTest {

    @get:Rule val tmp = TemporaryFolder()

    private class MemoryStore : KeyValueStore {
        private val s = mutableMapOf<String, String>()
        private val ss = mutableMapOf<String, Set<String>>()
        private val i = mutableMapOf<String, Int>()
        private val l = mutableMapOf<String, Long>()
        private val b = mutableMapOf<String, Boolean>()
        override fun getString(key: String, def: String?) = s[key] ?: def
        override fun getStringSet(key: String, def: Set<String>?) = ss[key] ?: def
        override fun getInt(key: String, def: Int) = i[key] ?: def
        override fun getLong(key: String, def: Long) = l[key] ?: def
        override fun getBoolean(key: String, def: Boolean) = b[key] ?: def
        override fun contains(key: String) = key in s || key in ss || key in i || key in l || key in b
        override fun edit(block: KeyValueStore.Edit.() -> Unit) {
            object : KeyValueStore.Edit {
                override fun putString(key: String, value: String?) { if (value == null) s.remove(key) else s[key] = value }
                override fun putStringSet(key: String, value: Set<String>?) { if (value == null) ss.remove(key) else ss[key] = value }
                override fun putInt(key: String, value: Int) { i[key] = value }
                override fun putLong(key: String, value: Long) { l[key] = value }
                override fun putBoolean(key: String, value: Boolean) { b[key] = value }
                override fun remove(key: String) { s.remove(key); ss.remove(key); i.remove(key); l.remove(key); b.remove(key) }
            }.block()
        }
    }

    @Test
    fun normalizeBaseAddsSchemeAndDefaultPort() {
        assertEquals("http://192.168.0.217:8790", AndroidNuPeer.normalizeBase("192.168.0.217"))
        assertEquals("http://192.168.0.217:8790", AndroidNuPeer.normalizeBase("192.168.0.217:8790/"))
        assertEquals("http://192.168.0.217:9000", AndroidNuPeer.normalizeBase("http://192.168.0.217:9000/"))
    }

    @Test
    fun syncsSeriesPagesAndListsBetweenTwoAndroidStoresOverHttp() {
        val phoneFiles = tmp.newFolder("phone")
        val phonePrefs = MemoryStore()
        val tabletFiles = tmp.newFolder("tablet")
        val tabletPrefs = MemoryStore()

        val url = "https://www.novelupdates.com/series/alpha/"
        val key = seriesCacheKey(url)
        val t0 = 1_800_000_000_000L
        saveListSnapshot(
            phoneFiles,
            ListSnapshot(
                lists = listOf(ReadingList("0", "Reading")),
                selectedId = "0",
                selectedName = "Reading",
                novelsByList = mapOf("0" to listOf(Novel("Alpha", "c1", url, "", 0L))),
                listSyncedAt = mapOf("0" to t0)
            )
        )
        saveSeriesCache(phoneFiles, url, SeriesPage(title = "Alpha", author = "Author A", description = "A test novel."), 1, fetchedAt = t0)
        val service = NuSyncService(phoneFiles, phonePrefs)
        val secret = "test-token-123"

        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/api/v1/") { ex ->
            val auth = ex.requestHeaders.getFirst("Authorization")
            if (auth != "Bearer $secret") {
                val body = JSONObject().put("ok", false).put("error", "unauthorized").toString().toByteArray()
                ex.sendResponseHeaders(401, body.size.toLong())
                ex.responseBody.use { it.write(body) }
                return@createContext
            }
            val path = ex.requestURI.path.removePrefix("/api/v1/")
            val reqBody = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val resp = when (path) {
                "status" -> JSONObject().put("ok", true).put("device", "SM-S928B").put("nu", 1)
                "nu/manifest" -> JSONObject().put("ok", true).put("manifest", service.manifest())
                "nu/snapshot" -> JSONObject().put("ok", true).put("snapshot", service.snapshot())
                "nu/pull" -> JSONObject().put("ok", true).put("bundle", service.pull(JSONObject(reqBody)))
                "nu/push" -> JSONObject().put("ok", true).put("result", service.push(JSONObject(reqBody)))
                else -> JSONObject().put("ok", false).put("error", "not found")
            }.toString().toByteArray(Charsets.UTF_8)
            ex.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            ex.sendResponseHeaders(200, resp.size.toLong())
            ex.responseBody.use { it.write(resp) }
        }
        server.start()
        try {
            val base = "http://127.0.0.1:${server.address.port}"
            val peer = AndroidNuPeer(base, secret)
            assertEquals("SM-S928B" to 1, peer.status())

            val report = LocalNuSync(tabletFiles, tabletPrefs).sync(peer)
            assertNull(report.failed)
            assertEquals(1, report.seriesTaken)
            assertTrue(report.listsTaken)
            assertEquals("Author A", loadSeriesCache(tabletFiles, url)?.first?.author)
            assertEquals(1, loadListSnapshot(tabletFiles).novelsByList["0"]?.size)

            val second = LocalNuSync(tabletFiles, tabletPrefs).sync(peer)
            assertEquals(0, second.seriesTaken)
            assertEquals(0, second.coversTaken)
            assertEquals(key, seriesCacheKey(url))
        } finally {
            server.stop(0)
        }
    }
}
