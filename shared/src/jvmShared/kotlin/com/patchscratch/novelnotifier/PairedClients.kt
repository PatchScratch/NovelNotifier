package com.patchscratch.novelnotifier

import java.io.File
import java.security.SecureRandom
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * The desktops paired with this phone (Wayne, 2026-12-01: "Allow for options
 * of multiple android devices and desktops"). Each pairing makes a token of
 * its own, so one desktop can be revoked alone; the single token Settings
 * has always shown stays as it is for companions set up by hand. Kept in
 * `lan_clients.json` beside the files root, written whole-or-nothing.
 */
class PairedClients(private val file: File) {

    /**
     * A desktop paired by code. [id] is this phone's own name for it; [token]
     * is the one made at pairing — the only thing that desktop presents, and
     * the only thing Revoke takes away.
     */
    data class Client(
        val id: String,
        val name: String,
        val token: String,
        val pairedAt: Long,
        val lastSeen: Long = 0L
    )

    // One lock and one throttle per FILE, shared by every instance on it. The
    // phone's LAN server makes an instance per request; with a lock per
    // instance, two requests writing at once shared one temp file — the
    // second rename found it gone, an HTTP 500 on the rig (2026-12-02) — and
    // the throttle never held, so every request rewrote the file.
    private val lock = locks.getOrPut(file.absoluteFile.normalize().path) { Any() }
    private val touchedAt = seenAt.getOrPut(file.absoluteFile.normalize().path) { AtomicLong(0L) }

    /** Every paired desktop, as the file holds them. */
    fun all(): List<Client> = synchronized(lock) { read() }

    /** A new desktop, with a token of its own. */
    fun issue(name: String, now: Long = System.currentTimeMillis(), random: SecureRandom = SecureRandom()): Client {
        val idBytes = ByteArray(9)
        random.nextBytes(idBytes)
        val client = Client(
            id = Base64.getUrlEncoder().withoutPadding().encodeToString(idBytes),
            name = name.trim().take(80),
            token = Pairing.randomToken(random),
            pairedAt = now
        )
        synchronized(lock) { write(read() + client) }
        return client
    }

    /** Revoke: [id]'s token is refused from the next request on. */
    fun remove(id: String) = synchronized(lock) { write(read().filterNot { it.id == id }) }

    /**
     * Note that [id] was seen — at most once a [minGapMs] (a busy desktop asks
     * several times a second, and a note writes the file); the first note
     * always writes. A note is a convenience: when it fails, it is logged and
     * the request that asked for it goes on.
     */
    fun touch(id: String, now: Long = System.currentTimeMillis(), minGapMs: Long = 60_000L) {
        val last = touchedAt.get()
        if (last != 0L && now - last < minGapMs) return
        touchedAt.set(now)
        try {
            synchronized(lock) { write(read().map { if (it.id == id) it.copy(lastSeen = now) else it }) }
        } catch (e: Exception) {
            DebugLog.log("LANAPI", "could not note a paired desktop as seen", e)
        }
    }

    /** The desktop whose token this is — each compared in constant time — or null. */
    fun byToken(token: String): Client? {
        if (!Pairing.isToken(token)) return null
        return synchronized(lock) {
            read().firstOrNull { MessageDigest.isEqual(it.token.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8)) }
        }
    }

    /**
     * The file as desktops. One that is missing, blank or will not parse
     * reads as none — the next write replaces it — and an entry without a
     * token is no desktop.
     */
    private fun read(): List<Client> = try {
        val raw = file.takeIf { it.exists() }?.readText().orEmpty()
        if (raw.isBlank()) return emptyList()
        val arr = JSONArray(raw)
        (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val id = o.optString("id")
            val token = o.optString("token")
            if (id.isBlank() || !Pairing.isToken(token)) null
            else Client(id, o.optString("name"), token, o.optLong("pairedAt"), o.optLong("lastSeen"))
        }
    } catch (_: Exception) {
        emptyList()
    }

    /** [clients] as the whole file, atomically. */
    private fun write(clients: List<Client>) {
        val arr = JSONArray()
        clients.forEach { c ->
            arr.put(JSONObject().put("id", c.id).put("name", c.name).put("token", c.token)
                .put("pairedAt", c.pairedAt).put("lastSeen", c.lastSeen))
        }
        file.parentFile?.mkdirs()
        TranslationEdits.writeTextAtomic(file, arr.toString())
    }

    private companion object {
        val locks = ConcurrentHashMap<String, Any>()
        val seenAt = ConcurrentHashMap<String, AtomicLong>()
    }
}
