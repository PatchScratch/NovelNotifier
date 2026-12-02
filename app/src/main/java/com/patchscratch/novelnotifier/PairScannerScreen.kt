package com.patchscratch.novelnotifier

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.NotFoundException
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Pairing a desktop by code (Wayne, 2026-12-01: "desktop shows QR Code,
 * android devices have cameras, not all desktops do"). The desktop's
 * companion shows a code — its address, a temporary port and a one-time
 * code — and listens there for two minutes. This screen scans it with the
 * camera (or takes it typed, where there is no camera), asks the desktop
 * who it is, and, once the user agrees, hands it a token of its own for
 * this phone's API ([Pairing]; PairedClients keeps it, Settings lists it
 * with a Revoke). A pairing that fails leaves no token behind.
 */
@Composable
fun PairScannerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clients = remember { LanApi.clients(context) }
    var cameraGranted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val askCamera = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { cameraGranted = it }
    var typing by remember { mutableStateOf(false) }
    var typed by remember { mutableStateOf("") }
    /** The code that stopped the scan, and who said they are asking. */
    var code by remember { mutableStateOf<Pairing.Code?>(null) }
    var desktop by remember { mutableStateOf<Pairing.Desktop?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    val busyNow by rememberUpdatedState(busy)

    LaunchedEffect(Unit) { if (!cameraGranted) askCamera.launch(Manifest.permission.CAMERA) }
    AppBackHandler { onBack() }

    /**
     * A code, scanned or typed: ask the desktop who it is. A text that is not
     * this app's code is refused without a request; a desktop that does not
     * answer says so. Nothing is asked but `GET /info` until the user agrees.
     */
    fun lookUp(text: String) {
        val parsed = Pairing.parse(text)
        if (parsed == null) {
            message = t("That is not a pairing code. Check the text under the code on the desktop.", "それはペアリングコードではありません。デスクトップのコードの下に表示される文字列を確認してください。")
            return
        }
        code = parsed
        busy = true
        scope.launch(Dispatchers.IO) {
            val who = runCatching { Pairing.readInfo(httpGet("http://${parsed.address}:${parsed.port}/info")) }
                .onFailure { DebugLog.log("LANAPI", "no desktop answered at ${parsed.address}:${parsed.port}", it) }
                .getOrNull()
            withContext(Dispatchers.Main) {
                busy = false
                if (who == null) {
                    message = t(
                        "No desktop answered at ${parsed.address}:${parsed.port}. Is the companion's pairing window still open?",
                        "${parsed.address}:${parsed.port} のデスクトップから応答がありません。コンパニオンのペアリング画面が開いたままか確認してください。"
                    )
                } else {
                    desktop = who
                }
            }
        }
    }

    /**
     * The user agreed. The desktop is given a token of its own — made here,
     * kept at once — and this phone's address to reach it on; should the
     * desktop not take the pairing, the token is removed again, so a pairing
     * that fails leaves nothing behind.
     */
    fun pair() {
        val parsed = code ?: return
        val who = desktop ?: return
        desktop = null
        busy = true
        // The desktop's token of its own — thrown away if the pairing fails.
        val client = clients.issue(who.name)
        scope.launch(Dispatchers.IO) {
            val ok = runCatching {
                httpPost(
                    "http://${parsed.address}:${parsed.port}/pair",
                    Pairing.pairRequest(
                        parsed.code,
                        Pairing.Phone(LanApi.installId(context), Build.MODEL ?: "Android", LanApi.PORT),
                        client.token
                    )
                ).optBoolean("ok", false)
            }.onFailure { DebugLog.log("LANAPI", "the desktop did not take the pairing", it) }.getOrNull() == true
            if (!ok) clients.remove(client.id)
            withContext(Dispatchers.Main) {
                busy = false
                message = if (ok) {
                    t("Paired with ${who.name}.", "${who.name} とペアリングしました。")
                } else {
                    t("${who.name} did not take the pairing. Show a new code on the desktop and try again.", "${who.name} はペアリングを受け付けませんでした。デスクトップで新しいコードを表示してもう一度試してください。")
                }
            }
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            TextButton(onClick = onBack) { Text("←") }
            Text(t("Pair a desktop", "デスクトップをペアリング"), style = MaterialTheme.typography.titleMedium)
        }
        Text(
            t(
                "On the computer, the companion shows a code under “Add a device”. Point the camera at it.",
                "コンピュータのコンパニオンで「Add a device」を開くとコードが表示されます。カメラを向けてください。"
            ),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)
        )
        when {
            message != null -> Column(Modifier.fillMaxWidth().padding(24.dp)) {
                Text(message!!, style = MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.padding(8.dp))
                Row {
                    TextButton(onClick = { message = null; code = null; typed = "" }) {
                        Text(t("Scan another", "別のコードを読み取る"))
                    }
                    TextButton(onClick = onBack) { Text(t("Done", "完了")) }
                }
            }
            typing -> Column(Modifier.fillMaxWidth().padding(16.dp)) {
                OutlinedTextField(
                    value = typed,
                    onValueChange = { typed = it },
                    label = { Text(t("The code under the desktop's QR code", "デスクトップのQRコードの下のコード")) },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row {
                    TextButton(onClick = { typing = false }, enabled = !busy) { Text(t("Scan instead", "カメラで読み取る")) }
                    TextButton(onClick = { lookUp(typed) }, enabled = !busy && typed.isNotBlank()) { Text(t("Pair", "ペアリング")) }
                }
            }
            else -> Column(Modifier.fillMaxWidth()) {
                if (cameraGranted) {
                    CameraPreview(active = !busy && desktop == null, onText = { text ->
                        if (!busyNow) lookUp(text)
                    })
                } else {
                    Text(
                        t(
                            "Camera permission is needed to scan a code — or type it instead.",
                            "コードを読み取るにはカメラの許可が必要です。代わりに入力してもペアリングできます。"
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(16.dp)
                    )
                }
                TextButton(onClick = { typing = true }, enabled = !busy, modifier = Modifier.padding(horizontal = 16.dp)) {
                    Text(t("Type it instead", "コードを入力する"))
                }
            }
        }
        if (busy) {
            Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.padding(end = 12.dp))
                Text(t("Asking the desktop…", "デスクトップに問い合わせ中…"), style = MaterialTheme.typography.bodySmall)
            }
        }
    }

    desktop?.let { who ->
        AlertDialog(
            onDismissRequest = { desktop = null },
            title = { Text(t("Pair with ${who.name}?", "${who.name} とペアリングしますか？")) },
            text = {
                Text(
                    t(
                        "The desktop will manage this phone's library over your home network, with a token of its " +
                            "own that you can revoke in Settings.",
                        "デスクトップは家庭内ネットワーク経由でこの端末のライブラリを操作できるようになります。専用のトークンは設定でいつでも取り消せます。"
                    )
                )
            },
            confirmButton = { TextButton(onClick = { pair() }) { Text(t("Pair", "ペアリング")) } },
            dismissButton = { TextButton(onClick = { desktop = null }) { Text(t("Not now", "やめておく")) } }
        )
    }
}

/** The camera's view with a QR reader on it; [onText] hears each code it sees, on the main thread. */
@Composable
private fun CameraPreview(active: Boolean, onText: (String) -> Unit) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val previewView = remember { PreviewView(context) }
    val currentOnText by rememberUpdatedState(onText)
    var provider by remember { mutableStateOf<ProcessCameraProvider?>(null) }
    // ZXing reads the code from the camera's own grey plane; a QR code on a
    // screen is what it was made for. (ML Kit's scanner was tried first and
    // brings a 5 MB native library for each processor family.)
    val reader = remember { newQrReader() }
    val executor: ExecutorService = remember { Executors.newSingleThreadExecutor() }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { provider?.unbindAll() }
            executor.shutdown()
        }
    }

    LaunchedEffect(active) {
        val cameraProvider = provider ?: awaitProvider(context).also { provider = it }
        if (!active) {
            cameraProvider.unbindAll()
            return@LaunchedEffect
        }
        val preview = Preview.Builder().build().also { it.setSurfaceProvider(previewView.surfaceProvider) }
        val analysis = ImageAnalysis.Builder()
            .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
            .build()
        analysis.setAnalyzer(executor) { image ->
            try {
                val media = image.image
                if (media == null) return@setAnalyzer
                // The grey plane as the camera gives it, row stride and all.
                val plane = media.planes[0]
                val buffer = plane.buffer
                val bytes = ByteArray(buffer.remaining())
                buffer.get(bytes)
                readQr(reader, bytes, plane.rowStride, media.width, media.height)?.let { text ->
                    ContextCompat.getMainExecutor(context).execute { currentOnText(text) }
                }
            } catch (e: Exception) {
                DebugLog.log("LANAPI", "a frame could not be read", e)
            } finally {
                image.close()
            }
        }
        runCatching {
            cameraProvider.unbindAll()
            cameraProvider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
        }.onFailure { DebugLog.log("LANAPI", "could not start the camera", it) }
    }

    AndroidView(factory = { previewView }, modifier = Modifier.fillMaxWidth().aspectRatio(1f))
}

/** A reader for QR codes and nothing else, trying as hard as it can: a code on a screen is the whole job. */
internal fun newQrReader(): MultiFormatReader = MultiFormatReader().apply {
    setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true))
}

/**
 * The QR code in a camera frame's grey plane — [plane] as the camera gives
 * it, rows of [rowStride] bytes, the picture [width] by [height] at its
 * top-left corner — or null when the frame holds none. A reader is told it
 * is done before it is used again.
 */
internal fun readQr(reader: MultiFormatReader, plane: ByteArray, rowStride: Int, width: Int, height: Int): String? = try {
    val source = PlanarYUVLuminanceSource(plane, rowStride, height, 0, 0, width, height, false)
    reader.decodeWithState(BinaryBitmap(HybridBinarizer(source))).text
} catch (_: NotFoundException) {
    // No code in this frame.
    null
} finally {
    reader.reset()
}

/** The camera provider as a suspend call, resumed on the main thread as CameraX requires. */
private suspend fun awaitProvider(context: android.content.Context): ProcessCameraProvider =
    suspendCancellableCoroutine { cont ->
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener(
            {
                try {
                    cont.resume(future.get())
                } catch (e: Exception) {
                    cont.resumeWithException(e)
                }
            },
            ContextCompat.getMainExecutor(context)
        )
    }

/**
 * Plain HTTP to the desktop's temporary listener — short timeouts, since the
 * window is open for two minutes only. Replies are read as UTF-8 JSON, and a
 * request says its charset: a name in Japanese arrives whole (the phone's own
 * LAN server reads a body as US-ASCII otherwise). The app's network security
 * config permits plain HTTP for the whole app; a code names a private
 * address alone (Pairing.kt), so a pairing request goes nowhere else.
 */
private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
    connectTimeout = 5_000
    readTimeout = 10_000
}

/** The reply's JSON — read from the error stream too, so a refusal's reason is read as well. */
private fun read(conn: HttpURLConnection): JSONObject {
    val stream = if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream
    val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
    return JSONObject(text)
}

/** GET [url] and read the reply; the connection is closed either way. */
private fun httpGet(url: String): JSONObject {
    val conn = open(url)
    return try {
        read(conn)
    } finally {
        conn.disconnect()
    }
}

/** POST [body] to [url] as UTF-8 JSON and read the reply; the connection is closed either way. */
private fun httpPost(url: String, body: JSONObject): JSONObject {
    val conn = open(url)
    return try {
        conn.requestMethod = "POST"
        conn.doOutput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
        read(conn)
    } finally {
        conn.disconnect()
    }
}
