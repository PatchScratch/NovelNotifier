package com.patchscratch.novelnotifier.companion

import com.patchscratch.novelnotifier.TranslationEdits
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom
import java.util.Base64

/**
 * One phone this computer is paired with (Wayne, 2026-12-01: "Allow for
 * options of multiple android devices and desktops"). [id] is this
 * computer's own name for the phone — the cover cache and the translation
 * sync keep a state per id — and never travels.
 */
data class PairedDevice(
    val id: String,
    val name: String,
    val host: String,
    val port: Int,
    val token: String,
    val libraryId: String = "",
    val addedAt: Long = 0L,
    val lastSeen: Long = 0L
) {
    /** "host:port", as the device list shows it. */
    val address: String get() = "$host:$port"
    /** Where every API call to this phone begins. */
    val baseUrl: String get() = "http://$host:$port"
}

/**
 * Local pairing config: the phones this computer knows and which one is
 * active, the last-open library of each, and how large the UI is drawn. One
 * JSON file under the user's home — machine-local by design (the phone is
 * the source of truth; nothing here ever syncs).
 *
 * The file's shape is v2: `{v:2, devices:[…], activeId, uiScale, libraryFolder}`.
 * A file from before several devices (a single `host`, `token` and
 * `libraryId`) is read as one device and takes the v2 shape at the next
 * save. A file that will not parse is copied to a backup before anything is
 * written, and [recovered] says so.
 */
data class CompanionConfig(
    /** The phones paired with this computer, in the order they were added. */
    val devices: List<PairedDevice> = emptyList(),
    /** The phone in use: the one whose library the screens show. */
    val activeId: String = "",
    /** The Size setting: [UiScale.AUTO] follows the desktop, anything else is a factor. */
    val uiScale: Double = UiScale.AUTO,
    /** The folder of the desktop's own library (Batch 7); blank until one is chosen. */
    val libraryFolder: String = "",
    /** The theme choice: system (default), light, dark, or black (AMOLED). */
    val themeMode: String = CompanionThemes.SYSTEM,
    /** True when the file on disk could not be read: its text sits in a backup beside it. */
    val recovered: Boolean = false
) {
    /** The active phone: the one chosen, else the first there is. */
    val active: PairedDevice? get() = devices.firstOrNull { it.id == activeId } ?: devices.firstOrNull()
    /** True when there is a phone to connect to. */
    val valid: Boolean get() = active != null

    /** A phone's place in the list is its own: an update keeps it where it was. */
    fun withDevice(device: PairedDevice): CompanionConfig {
        val index = devices.indexOfFirst { it.id == device.id }
        return if (index < 0) {
            // A new phone joins the end and becomes the one in use.
            copy(devices = devices + device, activeId = device.id)
        } else {
            copy(devices = devices.toMutableList().also { it[index] = device })
        }
    }

    /** The config file's text — the pairing tokens in plain text, in a file that is the user's own. */
    fun toJson(): String {
        val arr = JSONArray()
        devices.forEach { d ->
            arr.put(
                JSONObject().put("id", d.id).put("name", d.name).put("host", d.host).put("port", d.port)
                    .put("token", d.token).put("libraryId", d.libraryId).put("addedAt", d.addedAt).put("lastSeen", d.lastSeen)
            )
        }
        return JSONObject()
            .put("v", 2)
            .put("devices", arr)
            .put("activeId", activeId)
            .put("uiScale", uiScale)
            .put("libraryFolder", libraryFolder)
            .put("themeMode", themeMode)
            .toString()
    }

    companion object {
        /** The port the phone's LAN server listens on (LanApi.PORT). */
        const val DEFAULT_PORT = 8790

        /** The id given to the one phone a config from before several devices names: fixed, so the translation sync keeps its old state. */
        const val LEGACY_DEVICE_ID = "d-legacy-phone"

        private fun file(): File =
            File(System.getProperty("user.home"), ".novelnotifier-companion.json")

        /** A new id for a phone: "d" and nine random bytes, base64url. */
        fun newDeviceId(random: SecureRandom = SecureRandom()): String {
            val bytes = ByteArray(9)
            random.nextBytes(bytes)
            return "d" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        }

        /** "192.168.0.217:8790" → host and port; a bare address takes the phone's usual port. */
        fun splitAddress(address: String, defaultPort: Int = DEFAULT_PORT): Pair<String, Int> {
            val trimmed = address.trim().trimEnd('/')
            val colon = trimmed.lastIndexOf(':')
            val port = if (colon > 0) trimmed.substring(colon + 1).toIntOrNull() else null
            return if (port != null && port in 1..65535) trimmed.substring(0, colon).trim() to port
            else trimmed to defaultPort
        }

        /**
         * Read the config; the empty one when there is no file. A file that
         * will not parse is never a crash at start: its text is copied to a
         * backup and the empty config comes back with [recovered] set.
         */
        fun load(): CompanionConfig {
            val f = file()
            if (!f.isFile) return CompanionConfig()
            val raw = try {
                f.readText()
            } catch (_: Exception) {
                return CompanionConfig(recovered = true)
            }
            val config = parse(raw)
            if (config != null) return config
            runCatching { f.copyTo(File(f.parentFile, "${f.name}.bak-${System.currentTimeMillis()}"), overwrite = true) }
            return CompanionConfig(recovered = true)
        }

        /**
         * A pairing file's text as the config — either shape, one phone's or
         * several — or null when it is not JSON. What [load] reads with, and
         * what a check reads a given file with.
         */
        fun parse(raw: String): CompanionConfig? {
            val o = try {
                JSONObject(raw)
            } catch (_: Exception) {
                return null
            }
            val uiScale = o.optDouble("uiScale", UiScale.AUTO)
            val libraryFolder = o.optString("libraryFolder")
            val themeMode = o.optString("themeMode").ifBlank { CompanionThemes.SYSTEM }
            val devices = o.optJSONArray("devices")
            return if (devices != null) {
                CompanionConfig(
                    devices = (0 until devices.length()).mapNotNull { i ->
                        val d = devices.optJSONObject(i) ?: return@mapNotNull null
                        val host = d.optString("host").trim()
                        val token = d.optString("token").trim()
                        if (host.isBlank() || token.isBlank()) return@mapNotNull null
                        PairedDevice(
                            id = d.optString("id").ifBlank { newDeviceId() },
                            name = d.optString("name"),
                            host = host,
                            port = d.optInt("port", DEFAULT_PORT).takeIf { it in 1..65535 } ?: DEFAULT_PORT,
                            token = token,
                            libraryId = d.optString("libraryId"),
                            addedAt = d.optLong("addedAt"),
                            lastSeen = d.optLong("lastSeen")
                        )
                    }.distinctBy { it.id },
                    activeId = o.optString("activeId"),
                    uiScale = uiScale,
                    libraryFolder = libraryFolder,
                    themeMode = themeMode
                )
            } else {
                // Before several devices: one host, one token.
                val (host, port) = splitAddress(o.optString("host"))
                val token = o.optString("token").trim()
                val id = LEGACY_DEVICE_ID
                CompanionConfig(
                    devices = if (host.isBlank() || token.isBlank()) emptyList()
                    else listOf(PairedDevice(id, "", host, port, token, o.optString("libraryId"))),
                    activeId = id,
                    uiScale = uiScale,
                    libraryFolder = libraryFolder,
                    themeMode = themeMode
                )
            }
        }

        /** Write it whole-or-nothing; a failure is swallowed — what is lost is a convenience, never work. */
        fun save(config: CompanionConfig) {
            runCatching { TranslationEdits.writeTextAtomic(file(), config.toJson()) }
        }
    }
}
