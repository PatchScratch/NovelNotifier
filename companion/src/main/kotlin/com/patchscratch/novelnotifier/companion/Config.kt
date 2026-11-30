package com.patchscratch.novelnotifier.companion

import org.json.JSONObject
import java.io.File

/**
 * Local pairing config: host, port, token, last-open library, and how large the UI is
 * drawn. One JSON file under the user's home — machine-local by design (the phone is the
 * source of truth; nothing here ever syncs).
 */
data class CompanionConfig(
    val host: String = "",
    val token: String = "",
    val libraryId: String = "",
    /** The Size setting: [UiScale.AUTO] follows the desktop, anything else is a factor. */
    val uiScale: Double = UiScale.AUTO,
    /** The folder of the desktop's own library (Batch 7); blank until one is chosen. */
    val libraryFolder: String = ""
) {
    val baseUrl: String get() = "http://$host"
    val valid: Boolean get() = host.isNotBlank() && token.isNotBlank()

    /** The config file's text — the pairing token in plain text, in a file that is the user's own. */
    fun toJson(): String = JSONObject()
        .put("host", host)
        .put("token", token)
        .put("libraryId", libraryId)
        .put("uiScale", uiScale)
        .put("libraryFolder", libraryFolder)
        .toString()

    companion object {
        private fun file(): File =
            File(System.getProperty("user.home"), ".novelnotifier-companion.json")

        /** Read the config; the empty one when there is no file or it will not parse, never a crash at start. */
        fun load(): CompanionConfig {
            val f = file()
            if (!f.isFile) return CompanionConfig()
            return runCatching {
                val o = JSONObject(f.readText())
                CompanionConfig(
                    host = o.optString("host"),
                    token = o.optString("token"),
                    libraryId = o.optString("libraryId"),
                    // Absent in files written before the setting existed: follow the desktop.
                    uiScale = o.optDouble("uiScale", UiScale.AUTO),
                    libraryFolder = o.optString("libraryFolder")
                )
            }.getOrDefault(CompanionConfig())
        }

        /** Write it whole; a failure is swallowed — what is lost is a convenience, never work. */
        fun save(config: CompanionConfig) {
            runCatching { file().writeText(config.toJson()) }
        }
    }
}
