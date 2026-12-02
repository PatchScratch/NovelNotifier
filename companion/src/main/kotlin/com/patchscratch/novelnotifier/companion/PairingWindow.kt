package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.patchscratch.novelnotifier.Pairing
import java.awt.image.BufferedImage
import java.net.InetAddress
import java.util.EnumMap
import kotlinx.coroutines.delay

/** A QR code as an image: ZXing's matrix, drawn to pixels. */
object QrCode {
    /** [text] as a [size]×[size] image with [margin] modules of quiet zone around the code. */
    fun image(text: String, size: Int = 480, margin: Int = 2): BufferedImage {
        val hints = EnumMap<EncodeHintType, Any>(EncodeHintType::class.java)
        hints[EncodeHintType.MARGIN] = margin
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, hints)
        val image = BufferedImage(size, size, BufferedImage.TYPE_INT_RGB)
        for (y in 0 until size) for (x in 0 until size) {
            image.setRGB(x, y, if (matrix.get(x, y)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt())
        }
        return image
    }

    /** [image] as Compose draws it. */
    fun bitmap(text: String, size: Int = 480): ImageBitmap = image(text, size).toComposeImageBitmap()

    /**
     * True when the code as drawn — at the size the window shows it, and once
     * more smaller — reads back to [text]. ZXing's encoder draws, about once
     * in 190 codes, a symbol its own decoder cannot read at any scale; a phone
     * would never scan it. So a code is shown only after it passes this, and
     * both apps read with this same library.
     */
    fun reads(text: String): Boolean =
        read(image(text, size = 480, margin = 2)) == text && read(image(text, size = 240, margin = 4)) == text

    /** What a reader sees in an image — the tests' check of what the window shows. */
    fun read(image: BufferedImage): String? {
        val w = image.width
        val h = image.height
        val pixels = IntArray(w * h)
        image.getRGB(0, 0, w, h, pixels, 0, w)
        val source = RGBLuminanceSource(w, h, pixels)
        return try {
            MultiFormatReader().decode(BinaryBitmap(HybridBinarizer(source))).text
        } catch (_: Exception) {
            null
        }
    }
}

/** This computer's name as a phone will show it: the host's name, where there is one. */
fun computerName(): String = runCatching { InetAddress.getLocalHost().hostName }.getOrNull()?.substringBefore('.')
    ?.ifBlank { null } ?: "This computer"

/**
 * The desktop's side of pairing by code (Wayne, 2026-12-01): the code the
 * phone scans — this computer's address, a temporary port and a one-time
 * code — as a QR image and as the same text for typing, with the name the
 * phone will be asked to agree to. The listener behind it lives as long as
 * the panel: two minutes, one phone.
 *
 * The address in the code is the one this computer reaches the internet
 * through; where a phone cannot reach that one, the others are offered.
 * After twenty seconds without a knock the panel says a firewall may be in
 * the way and points at typing the pairing in by hand.
 */
@Composable
internal fun PairingPanel(version: String, onPaired: (PairedDevice) -> Unit, onTypeInstead: () -> Unit) {
    var name by remember { mutableStateOf(computerName()) }
    val all = remember { PairingListener.otherAddresses(null) }
    var address by remember { mutableStateOf(PairingListener.defaultRouteAddress() ?: all.firstOrNull() ?: "127.0.0.1") }
    val listener = remember { PairingListener(name, version) }
    var offer by remember { mutableStateOf<PairingListener.Offer?>(null) }
    var knocks by remember { mutableIntStateOf(0) }
    var left by remember { mutableIntStateOf((Pairing.CODE_LIFE_MS / 1000L).toInt()) }
    var expired by remember { mutableStateOf(false) }
    /** Counted up for every code shown; the effect that runs the listener keys on it. */
    var round by remember { mutableIntStateOf(0) }

    DisposableEffect(Unit) {
        onDispose { listener.close() }
    }
    // A new code for the address (or the name) in force; the listener answers with the same.
    LaunchedEffect(address, name, round) {
        listener.onPaired = { device -> onPaired(device) }
        listener.onKnock = { knocks++ }
        expired = false
        left = (Pairing.CODE_LIFE_MS / 1000L).toInt()
        offer = listener.start(address, all.filter { it != address })
        while (true) {
            delay(1_000)
            left = listener.secondsLeft()
            if (left <= 0) {
                listener.close()
                expired = true
                break
            }
        }
    }

    // No scrolling of its own: the connect screen that holds it scrolls, and
    // a scrollable inside a scrollable is measured with no bound on its
    // height, which Compose refuses (Wayne's first launch of 0.3.0).
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        OutlinedTextField(
            name, { name = it.take(80) },
            label = { Text("This computer's name, as the phone will show it") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(0.8f)
        )
        if (offer != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                Text("Address in the code: ", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = { address = offer!!.otherAddresses.firstOrNull { it != address } ?: address }, enabled = offer!!.otherAddresses.isNotEmpty()) {
                    Text(address, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (offer!!.otherAddresses.isNotEmpty()) {
                    Text("(tap for another)", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        val code = offer?.text
        if (code != null && !expired) {
            val qrBitmap = remember(code) { QrCode.bitmap(code) }
            Image(
                bitmap = qrBitmap,
                contentDescription = "A QR code pairing this computer with a phone",
                modifier = Modifier.size(260.dp).border(1.dp, Color(0xFFB0B0B0)).background(Color.White).padding(8.dp)
            )
            Text(
                "On the phone: NovelNotifier → Settings → Desktop companion → Pair a desktop, then point the camera at this code.",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp)
            )
            Text(
                "It works once, for $left more seconds.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 2.dp)
            )
            if (knocks == 0 && left < (Pairing.CODE_LIFE_MS / 1000L).toInt() - 20) {
                Text(
                    "Nothing has asked yet. A firewall on this computer may be blocking the port — or pair by typing instead.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            Text(
                "The same code, to type: $code",
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 8.dp)
            )
        } else if (expired) {
            Text(
                "The code has expired — nothing was paired. Show a new one when the phone is ready.",
                style = MaterialTheme.typography.bodyMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 16.dp)
            )
            OutlinedButton(onClick = { knocks = 0; round++ }) { Text("Show a new code") }
        }
        OutlinedButton(onClick = onTypeInstead, modifier = Modifier.padding(top = 12.dp)) {
            Text("Type the address and token instead")
        }
    }
}

