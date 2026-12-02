package com.patchscratch.novelnotifier

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The reader the pairing screen holds over the camera: a code as the
 * desktop draws it, laid into a camera's grey frame — levels a camera gives,
 * noise and a padded row stride — scans back to the code; a frame without
 * one reads as nothing.
 */
class PairScannerDecodeTest {

    /** A camera's grey frame: the pixels, the bytes in a row, the picture's size. */
    private class Frame(val plane: ByteArray, val stride: Int, val width: Int, val height: Int)

    /**
     * A code rendered into a grey frame: dark modules near black, the rest
     * near white — levels a camera gives — with [noise] of random grain and
     * rows padded to a stride, as cameras pad them.
     */
    private fun frame(text: String, modules: Int = 8, padding: Int = 4, rowPad: Int = 16, noise: Int, seed: Int): Frame {
        val matrix = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to padding))
        val w = matrix.width * modules
        val h = matrix.height * modules
        val stride = w + rowPad
        val rnd = Random(seed)
        val plane = ByteArray(stride * h) { 0xF0.toByte() }
        for (y in 0 until h) for (x in 0 until w) {
            val level = if (matrix.get(x / modules, y / modules)) 0x18 else 0xE8
            val grain = if (noise > 0) rnd.nextInt(-noise, noise + 1) else 0
            plane[y * stride + x] = (level + grain).coerceIn(0, 255).toByte()
        }
        return Frame(plane, stride, w, h)
    }

    /** What the reader makes of [text] rendered with [noise] of grain: the code again, or null. */
    private fun scan(text: String, noise: Int, seed: Int): String? =
        frame(text, noise = noise, seed = seed).let { readQr(newQrReader(), it.plane, it.stride, it.width, it.height) }

    /**
     * A code the reader reads, chosen as the desktop chooses one: ZXing's
     * encoder draws about once in 190 a symbol its decoder cannot read at any
     * scale, so a code is taken only after it reads back clean.
     */
    private fun aGoodCode(address: String, port: Int, seed: Int): Pairing.Code {
        val random = java.security.SecureRandom().apply { setSeed(seed.toLong()) }
        repeat(50) {
            val code = Pairing.newCode(address, port, random)
            val f = frame(code.uri, noise = 0, seed = 1)
            if (readQr(newQrReader(), f.plane, f.stride, f.width, f.height) == code.uri) return code
        }
        throw IllegalStateException("no code the reader reads in 50 draws")
    }

    @Test
    fun aCodeOnAScreenScansBack() {
        val code = aGoodCode("192.168.0.5", 43112, seed = 11)
        assertEquals(code.uri, scan(code.uri, noise = 0, seed = 1))
        assertEquals(code, Pairing.parse(scan(code.uri, noise = 0, seed = 1)!!))
    }

    @Test
    fun cameraGrainDoesNotLoseIt() {
        val code = aGoodCode("10.0.0.2", 8791, seed = 12)
        repeat(8) { seed ->
            assertEquals("seed $seed", code.uri, scan(code.uri, noise = 36, seed = seed))
        }
    }

    @Test
    fun aSmallerCodeInAFartherFrameStillScans() {
        // A phone further from the screen: two pixels a module.
        val code = aGoodCode("192.168.0.5", 40000, seed = 13)
        frame(code.uri, modules = 2, noise = 20, seed = 3).let {
            assertEquals(code.uri, readQr(newQrReader(), it.plane, it.stride, it.width, it.height))
        }
    }

    @Test
    fun aFrameWithoutACodeReadsAsNothingAndTheReaderIsReadyAgain() {
        val blank = ByteArray(640 * 480) { 0x80.toByte() }
        val reader = newQrReader()
        assertNull(readQr(reader, blank, 640, 640, 480))
        // …and the same reader reads on afterwards.
        val code = aGoodCode("192.168.0.5", 43112, seed = 14)
        frame(code.uri, noise = 0, seed = 1).let {
            assertEquals(code.uri, readQr(reader, it.plane, it.stride, it.width, it.height))
        }
    }
}
