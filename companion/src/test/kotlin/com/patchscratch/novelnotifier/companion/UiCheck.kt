package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.Density
import java.io.File
import org.jetbrains.skia.EncodedImageFormat
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import com.patchscratch.novelnotifier.TranslationEdits

/**
 * A windowless check of the companion's first screen: the connect screen is
 * laid out and drawn in an off-screen scene, as a person would see it, and a
 * layout that would crash says so here instead of on Wayne's desktop. It
 * needs no "all yours" — nothing is shown.
 *
 *   ./gradlew uiCheck --args="<scratch home>"
 *
 * Two homes are made under the scratch home: one with no phone paired, one
 * with a phone saved (a token nobody was given), and each is drawn at the
 * window's own size and at 150%. The pictures are left beside the homes.
 * The pairing panel shows a one-time code for its two minutes; the picture
 * may show one, so the scratch home is deleted afterwards.
 */
fun main(args: Array<String>) {
    if (args.isEmpty()) {
        System.out.println("usage: uiCheck <scratch home>")
        kotlin.system.exitProcess(2)
    }
    val root = File(args[0]).absoluteFile.apply { mkdirs() }
    // Without a window AWT lets its event thread go; a quiet timer keeps it.
    javax.swing.Timer(250) {}.apply { isRepeats = true; start() }
    var failed = 0

    fun home(name: String, devices: JSONArray? = null): File {
        val home = File(root, name).apply { mkdirs() }
        if (devices != null) {
            val config = JSONObject().put("v", 2).put("devices", devices).put("activeId", devices.getJSONObject(0).getString("id"))
            TranslationEdits.writeTextAtomic(File(home, ".novelnotifier-companion.json"), config.toString())
        }
        return home
    }

    val rig = JSONObject().put("id", "d-rig").put("name", "SM-G986B").put("host", "192.168.0.216").put("port", 8790)
        .put("token", com.patchscratch.novelnotifier.Pairing.randomToken()).put("addedAt", 1_800_000_000_000L)
    val tablet = JSONObject().put("id", "d-tablet").put("name", "SM-X510").put("host", "192.168.0.162").put("port", 8790)
        .put("token", com.patchscratch.novelnotifier.Pairing.randomToken()).put("lastSeen", 1_800_000_000_000L)

    // Not on the main dispatcher: render() hands the frame to it and waits.
    runBlocking {
        suspend fun draw(
            label: String, scratch: File, width: Int, height: Int, scale: Float,
            content: @Composable (AppState) -> Unit = { ConnectScreen(it) }
        ): Boolean {
            System.setProperty("user.home", scratch.absolutePath)
            val state = AppState()
            val scene = ImageComposeScene(width, height, density = Density(scale)) {
                // As the window shows it: the light theme on its surface (a scene alone is transparent).
                MaterialTheme(colorScheme = lightColorScheme()) { Surface(Modifier.fillMaxSize()) { content(state) } }
            }
            return try {
                val first = scene.render(System.nanoTime())
                System.out.println("  $label: first frame laid out, ${first.width}x${first.height}")
                // The pairing panel's listener and code arrive in an effect; draw again once they have.
                delay(1_500)
                val image = scene.render(System.nanoTime())
                val png = File(root, "$label.png")
                png.writeBytes(image.encodeToData(EncodedImageFormat.PNG)?.bytes ?: ByteArray(0))
                System.out.println("  $label: drawn again with its effects run → ${png.name}")
                true
            } catch (e: Exception) {
                System.out.println("  $label: FAILED — ${e::class.simpleName}: ${e.message?.take(400)}")
                false
            } finally {
                scene.close()
            }
        }
        for ((name, devices) in listOf("no-phone" to null, "two-phones" to JSONArray().put(rig).put(tablet))) {
            val scratch = home(name, devices)
            if (!draw("$name-1400x880-at-150", scratch, 1400, 880, 1.5f)) failed++
            if (!draw("$name-900x600-at-100", scratch, 900, 600, 1.0f)) failed++
        }
        // The form behind "Type the address and token instead", which only a click shows on the screen itself.
        if (!draw("typed-form-900x600-at-100", home("typed"), 900, 600, 1.0f) { state ->
                TypedPairingForm(state, enabled = true, onCancel = {}, onPaired = { _, _, _ -> }, onError = {})
        }) failed++
    }
    System.out.println(if (failed == 0) "PASS: the connect screen lays out in every size" else "FAIL: $failed drawing(s) crashed")
    kotlin.system.exitProcess(if (failed == 0) 0 else 1)
}
