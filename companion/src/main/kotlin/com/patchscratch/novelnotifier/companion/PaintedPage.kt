package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asComposeImageBitmap
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.isAltPressed
import androidx.compose.ui.input.key.isCtrlPressed
import androidx.compose.ui.input.key.isMetaPressed
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.nativeKeyCode
import androidx.compose.ui.input.key.nativeKeyLocation
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.key.utf16CodePoint
import androidx.compose.ui.input.pointer.PointerButton
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.patchscratch.novelnotifier.DebugLog
import com.patchscratch.novelnotifier.VisiblePage
import java.awt.BorderLayout
import java.awt.Point
import java.awt.Window
import java.awt.datatransfer.DataFlavor
import java.awt.event.KeyEvent.VK_DELETE
import java.awt.event.KeyEvent.VK_ENTER
import java.awt.event.KeyEvent.VK_V
import java.awt.event.KeyEvent.VK_WINDOWS
import java.awt.event.MouseWheelEvent
import java.awt.Toolkit
import javax.swing.JFrame
import javax.swing.JWindow
import javax.swing.SwingUtilities
import kotlin.math.abs
import kotlin.math.roundToInt
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ImageInfo

/**
 * A page on screen, painted by Compose (Batch 7f): the desktop's answer to
 * Android's visible WebView — the login page, the site-page editors and the
 * Cloudflare pane.
 *
 * JCEF's canvas sits in a popup-type window parked outside the screen: JCEF
 * only creates and resizes an off-screen browser through its own canvas, and
 * a window of that type stays where it is put (an ordinary window was pulled
 * back to the origin on this desktop — the spike's finding). Every frame
 * Chromium paints is copied and drawn here, so Compose's own bars, sheets and
 * menus can sit over the page, where a browser in a SwingPanel would cover
 * them. The price is a copy of each frame.
 *
 * Input goes the other way through DevTools: Compose's pointer and key events
 * are sent to the page in CSS pixels. The box's pixels at the UI's density
 * are the page's own viewport, rendered at that density too — on a 150%
 * desktop the page reads at 150% like the rest of the UI, where the spike's
 * painted page read at 100%. At 100% nothing about the page is emulated:
 * a check like Cloudflare's reads what is, and the spike's page passed it
 * with nothing emulated. DevTools commands are fire-and-forget.
 */
@Composable
internal fun PaintedPage(page: VisiblePage, modifier: Modifier = Modifier) {
    val session = page as? JcefSession
    if (session == null) {
        Box(modifier.background(MaterialTheme.colorScheme.surfaceVariant), contentAlignment = Alignment.Center) {
            Text("The browser is not up yet — a moment.", modifier = Modifier.fillMaxSize())
        }
        return
    }
    val frames by session.frames.collectAsState()
    val density = LocalDensity.current.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    // Known to the session before the first load, which the screen's own effect starts before this runs.
    remember(session, density) { session.plannedScale = density; true }
    // The page's own scale: the UI's density when its viewport is emulated to it, 1 when it is not
    // (an un-emulated page lays out at 100% however large the box — every page, for now) — pointer
    // places are divided by it.
    val pageScale = if (session.emulated) density else 1f
    var onScreen by remember { mutableStateOf(androidx.compose.ui.geometry.Offset.Zero) }
    val focus = remember { FocusRequester() }
    val skia = remember(session) { Bitmap() }
    // The canvas's window belongs to the browser and goes when the browser is released.
    val host = remember(session) { CanvasHost(session.browser).also { session.canvasHost = it } }
    // The canvas gets the box's pixels; the page, the same box in CSS pixels at the UI's density.
    LaunchedEffect(size, density, onScreen) {
        if (size != IntSize.Zero) session.fit(host, size.width, size.height, density, onScreen)
    }

    // The counter moves with every frame; the latest is drawn, never a queue of them.
    val drawn: FrameImage? = remember(frames) { session.frame?.let { session.imageOf(it, skia) } }
    Box(
        modifier
            .background(Color.White)
            .onSizeChanged { size = it }
            .onGloballyPositioned { onScreen = it.positionInWindow() }
            .focusRequester(focus)
            .onPreviewKeyEvent { event -> session.key(event) }
            .pointerInput(session, pageScale) { pointerEvents(session, pageScale, focus) }
            .focusable()
    ) {
        if (drawn != null) {
            Image(
                bitmap = drawn.image,
                contentDescription = null,
                // One bitmap pixel to one pixel while canvas and box agree; otherwise stretched to fit.
                contentScale = ContentScale.FillBounds,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** A frame turned into an image, with the bytes it reads kept beside it: Skia may read them as it draws. */
private class FrameImage(val image: ImageBitmap, val keep: JcefSession.Frame)

private fun JcefSession.imageOf(frame: JcefSession.Frame, skia: Bitmap): FrameImage {
    val info = ImageInfo.makeN32Premul(frame.width, frame.height)
    if (skia.width != frame.width || skia.height != frame.height) skia.allocPixels(info)
    skia.installPixels(info, frame.bytes, frame.width * 4)
    return FrameImage(skia.asComposeImageBitmap(), frame)
}

/**
 * Where the canvas of a painted browser lives: one popup-type window per
 * browser, owned by the app's showing window and parked outside the screen.
 * Its calls are made on the Swing thread, where JCEF's own examples make theirs.
 */
internal class CanvasHost(private val browser: org.cef.browser.CefBrowser) {
    private var window: JWindow? = null

    /**
     * Give the canvas [width] by [height] pixels: the browser is created and
     * resized through it. Parked outside the screen, as a painted page's is —
     * unless a check has to be passed with the real pointer
     * (`-Dnovelnotifier.paintedRealInput=1`, a verification launch only): then
     * the window is put on the screen over the page's box, and the real mouse
     * and keyboard reach JCEF's canvas itself, as they did in the desktop-spike.
     */
    fun fit(width: Int, height: Int, inWindow: Offset = Offset.Zero) {
        val owner = Window.getWindows().firstOrNull { it is JFrame && it.isShowing }
        val host = window ?: JWindow(owner).also { w ->
            w.type = Window.Type.POPUP
            w.setFocusableWindowState(REAL_INPUT)
            w.layout = BorderLayout()
            // The canvas must never hold the keyboard focus: keys belong to the app's window,
            // which hands them to the page through DevTools. A focusable canvas in a showing
            // window takes them for itself, and nothing the user types reaches Compose.
            (browser.uiComponent as? java.awt.Component)?.isFocusable = false
            w.add(browser.uiComponent, BorderLayout.CENTER)
            window = w
        }
        host.setSize(width, height)
        // The page's box, in screen pixels: the app window's content origin plus the box's place in it.
        val box = owner?.let { w ->
            val at = w.locationOnScreen
            val ins = w.insets
            Point(at.x + ins.left + inWindow.x.toInt(), at.y + ins.top + inWindow.y.toInt())
        }
        host.location = if (REAL_INPUT && box != null && (inWindow.x != 0f || inWindow.y != 0f)) box
        else Point(-(width + 200), -(height + 200))
        host.isVisible = true
        if (REAL_INPUT) runCatching { host.requestFocus() }
    }

    /** Take the canvas out and close the window — called once the browser is gone. */
    fun release() {
        val host = window ?: return
        window = null
        runCatching { host.remove(browser.uiComponent) }
        runCatching { host.dispose() }
    }

    /** Whether the canvas takes the real pointer: a verification launch's switch. */
    private val REAL_INPUT = System.getProperty("novelnotifier.paintedRealInput") == "1"
}

/**
 * Size a painted page: the canvas gets the box's pixels, and the page's
 * viewport is the same box in CSS pixels at [density], rendered at that
 * density.
 */
internal fun JcefSession.fit(host: CanvasHost, width: Int, height: Int, density: Float, inWindow: Offset = Offset.Zero) {
    if (width <= 0 || height <= 0) return
    val scale = if (density.isFinite() && density > 0f) density.toDouble() else 1.0
    // At 100% the page is the canvas's own size and nothing is emulated — as the desktop-spike's
    // page was when Cloudflare's check let it through. At another density the viewport is emulated
    // to it; back at 100%, that is cleared.
    // "mobile": true is what makes Chromium take an emulated viewport on this browser at all —
    // without it the call is accepted ({}) and changes nothing (measured: three calls, dpr stayed 1).
    val params = if (scale == 1.0 || !emulated) null else org.json.JSONObject()
        .put("width", (width / scale).roundToInt())
        .put("height", (height / scale).roundToInt())
        .put("deviceScaleFactor", scale)
        .put("mobile", true)
        .toString()
    val had = metrics
    metrics = params
    SwingUtilities.invokeLater {
        host.fit(width, height, inWindow)
        if (params != null) {
                devtools("Emulation.setDeviceMetricsOverride", params)
            // A viewport emulation takes at a load start, and only changes live once one is in
            // place: the first is applied to a page already loading, so that page starts again.
            if (!metricsApplied && isLoading) runCatching { browser.reload() }
        } else if (had != null) {
            devtools("Emulation.clearDeviceMetricsOverride", """{}""")
            metricsApplied = false
        }
        // Keys go to the browser's focused widget, and this is how JCEF is told to focus one.
        // Nothing else pretends a focus the window does not have.
        runCatching { browser.setFocus(true) }
    }
}

// ---- pointer -----------------------------------------------------------------------------

private fun buttons(button: String) = when (button) { "left" -> 1; "right" -> 2; "middle" -> 4; else -> 0 }

/**
 * Compose's pointer events to the page, in CSS pixels: press, release, move
 * (hover, and drag while pressed) and the wheel. A press takes the keyboard
 * focus — the page under it is where typing goes.
 */
@OptIn(ExperimentalComposeUiApi::class)
private suspend fun PointerInputScope.pointerEvents(session: JcefSession, density: Float, focus: FocusRequester) {
    awaitPointerEventScope {
        var held: String? = null
        var lastPressAt = 0L
        var lastPressX = 0f
        var lastPressY = 0f
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull() ?: continue
            val x = change.position.x / density
            val y = change.position.y / density
            val button = when (event.button) {
                PointerButton.Secondary -> "right"
                PointerButton.Tertiary -> "middle"
                else -> "left"
            }
            when (event.type) {
                PointerEventType.Press -> {
                    val now = System.currentTimeMillis()
                    val double = now - lastPressAt < DOUBLE_CLICK_MS && abs(x - lastPressX) < 6 && abs(y - lastPressY) < 6
                    lastPressAt = now; lastPressX = x; lastPressY = y
                    held = button
                    focus.requestFocus()
                    session.mouse("mousePressed", x, y, button, buttons(button), if (double) 2 else 1)
                }
                PointerEventType.Release -> {
                    session.mouse("mouseReleased", x, y, held ?: "left", 0, 1)
                    held = null
                }
                PointerEventType.Move -> session.mouse("mouseMoved", x, y, held ?: "none", held?.let(::buttons) ?: 0, 0)
                // The wheel is AWT's own event: so many lines per notch, as on the desktop; a notch is about a hundred pixels in a browser.
                PointerEventType.Scroll -> (event.nativeEvent as? MouseWheelEvent)?.let { wheel ->
                    val rotation = if (wheel.preciseWheelRotation != 0.0) wheel.preciseWheelRotation else wheel.wheelRotation.toDouble()
                    session.devtools(
                        "Input.dispatchMouseEvent",
                        org.json.JSONObject().put("type", "mouseWheel").put("x", x).put("y", y)
                            .put("deltaX", 0).put("deltaY", rotation * wheel.scrollAmount * PIXELS_PER_LINE / density)
                            .put("pointerType", "mouse").toString()
                    )
                }
                else -> {}
            }
        }
    }
}

private const val DOUBLE_CLICK_MS = 400L

/** A scroll line in CSS pixels: a three-line notch moves a hundred, as a browser's does. */
private const val PIXELS_PER_LINE = 100.0 / 3.0

private fun JcefSession.mouse(type: String, x: Float, y: Float, button: String, buttons: Int, clickCount: Int) {
    devtools(
        "Input.dispatchMouseEvent",
        org.json.JSONObject().put("type", type).put("x", x.toDouble()).put("y", y.toDouble()).put("button", button)
            .put("buttons", buttons).put("clickCount", clickCount).put("pointerType", "mouse").toString()
    )
}

// ---- keys ---------------------------------------------------------------------------------

/**
 * Compose's key events to the page. A character key goes as text with its
 * key down; Enter as a newline; Tab and the other named keys as the key
 * alone, so the page's own handling (focus moves, shortcuts) runs — the
 * modifiers' code point is not text. A paste is done by hand — the app
 * reads the clipboard and inserts it — since the browser may not read it
 * itself. Composition (IME) is not carried: a Japanese input on the
 * desktop does not reach the page yet.
 */
internal fun JcefSession.key(event: KeyEvent): Boolean {
    if (event.type != KeyEventType.KeyDown && event.type != KeyEventType.KeyUp) return false
    // Compose's own view of the event (its native one is internal): a key carries its native
    // code and side, which here are AWT's; the modifiers come from the event's flags.
    val code = event.key.nativeKeyCode
    if (code == 0) return false
    val down = event.type == KeyEventType.KeyDown
    val ctrl = event.isCtrlPressed || event.isMetaPressed
    val shift = event.isShiftPressed
    if (down && event.isCtrlPressed && !shift && !event.isAltPressed && code == VK_V) {
        clipboardText()?.let { devtools("Input.insertText", org.json.JSONObject().put("text", it).toString()) }
        return true
    }
    val named = domKey(code, event.key.nativeKeyLocation)
    // Only a character key types: a modifier's code point is 0xFFFF, which is not text.
    val typed: String? = if (!down || ctrl) null else when {
        code == VK_ENTER -> "\r"
        code == java.awt.event.KeyEvent.VK_SPACE -> " "
        named != null -> null
        else -> typedText(event, code)
    }
    val keyName = when {
        named != null -> named.second
        // A letter under Ctrl is named by the key, not by the control character the event carries
        ctrl && code in java.awt.event.KeyEvent.VK_A..java.awt.event.KeyEvent.VK_Z ->
            ('a' + (code - java.awt.event.KeyEvent.VK_A)).toString().let { if (shift) it.uppercase() else it }
        else -> typed ?: named?.second.orEmpty()
    }
    val params = org.json.JSONObject()
        .put("type", if (!down) "keyUp" else if (typed != null) "keyDown" else "rawKeyDown")
        .put("code", named?.first ?: domCode(code))
        .put("key", keyName)
        .put("windowsVirtualKeyCode", windowsVk(code))
        .put("nativeVirtualKeyCode", code)
        .put(
            "modifiers",
            (if (event.isAltPressed) 1 else 0) or (if (event.isCtrlPressed) 2 else 0) or
                (if (event.isMetaPressed) 4 else 0) or (if (shift) 8 else 0)
        )
    if (typed != null) params.put("text", typed)
    devtools("Input.dispatchKeyEvent", params.toString())
    return true
}

/** The text a character key types: what the event says, for a printable character. */
private fun typedText(event: KeyEvent, code: Int): String? {
    val point = event.utf16CodePoint
    return if (point >= 0x20 && point != 0x7F && point != 0xFFFF) String(Character.toChars(point)) else null
}

/**
 * Windows virtual-key code for an AWT key code.
 *
 * AWT uses ASCII codes for punctuation (e.g. `VK_PERIOD` = 46, `VK_MINUS` = 45,
 * `VK_COMMA` = 44, `VK_OPEN_BRACKET` = 91) which collide with Windows control
 * keys (`46` = Delete, `45` = Insert, `44` = PrintScreen, `91` = MetaLeft) and
 * cause Chromium to swallow or misinterpret punctuation in `<input>` fields.
 */
private fun windowsVk(code: Int): Int = when (code) {
    VK_ENTER -> 13
    VK_DELETE -> 46
    VK_WINDOWS -> 91
    java.awt.event.KeyEvent.VK_SEMICOLON -> 186
    java.awt.event.KeyEvent.VK_EQUALS -> 187
    java.awt.event.KeyEvent.VK_COMMA -> 188
    java.awt.event.KeyEvent.VK_MINUS -> 189
    java.awt.event.KeyEvent.VK_PERIOD -> 190
    java.awt.event.KeyEvent.VK_SLASH -> 191
    java.awt.event.KeyEvent.VK_BACK_QUOTE -> 192
    java.awt.event.KeyEvent.VK_OPEN_BRACKET -> 219
    java.awt.event.KeyEvent.VK_BACK_SLASH -> 220
    java.awt.event.KeyEvent.VK_CLOSE_BRACKET -> 221
    java.awt.event.KeyEvent.VK_QUOTE -> 222
    else -> code
}

/** The DOM `code` of a letter, digit, or punctuation key; named keys come from [domKey]. */
private fun domCode(code: Int): String = when (code) {
    in java.awt.event.KeyEvent.VK_A..java.awt.event.KeyEvent.VK_Z -> "Key${('A' + (code - java.awt.event.KeyEvent.VK_A))}"
    in java.awt.event.KeyEvent.VK_0..java.awt.event.KeyEvent.VK_9 -> "Digit${code - java.awt.event.KeyEvent.VK_0}"
    java.awt.event.KeyEvent.VK_PERIOD -> "Period"
    java.awt.event.KeyEvent.VK_COMMA -> "Comma"
    java.awt.event.KeyEvent.VK_MINUS -> "Minus"
    java.awt.event.KeyEvent.VK_EQUALS -> "Equal"
    java.awt.event.KeyEvent.VK_SLASH -> "Slash"
    java.awt.event.KeyEvent.VK_SEMICOLON -> "Semicolon"
    java.awt.event.KeyEvent.VK_QUOTE -> "Quote"
    java.awt.event.KeyEvent.VK_BACK_QUOTE -> "Backquote"
    java.awt.event.KeyEvent.VK_OPEN_BRACKET -> "BracketLeft"
    java.awt.event.KeyEvent.VK_BACK_SLASH -> "Backslash"
    java.awt.event.KeyEvent.VK_CLOSE_BRACKET -> "BracketRight"
    else -> "Unidentified"
}

/** DOM `code` and `key` of a named key, by AWT code; the side for the modifiers. Null for letters and digits. */
private fun domKey(code: Int, location: Int): Pair<String, String>? {
    fun side(left: String, right: String, name: String) = when (location) {
        java.awt.event.KeyEvent.KEY_LOCATION_RIGHT -> right to name
        java.awt.event.KeyEvent.KEY_LOCATION_LEFT -> left to name
        else -> left to name
    }
    return when (code) {
        VK_ENTER -> (if (location == java.awt.event.KeyEvent.KEY_LOCATION_NUMPAD) "NumpadEnter" else "Enter") to "Enter"
        java.awt.event.KeyEvent.VK_BACK_SPACE -> "Backspace" to "Backspace"
        java.awt.event.KeyEvent.VK_TAB -> "Tab" to "Tab"
        java.awt.event.KeyEvent.VK_SHIFT -> side("ShiftLeft", "ShiftRight", "Shift")
        java.awt.event.KeyEvent.VK_CONTROL -> side("ControlLeft", "ControlRight", "Control")
        java.awt.event.KeyEvent.VK_ALT -> side("AltLeft", "AltRight", "Alt")
        VK_WINDOWS -> side("MetaLeft", "MetaRight", "Meta")
        java.awt.event.KeyEvent.VK_ESCAPE -> "Escape" to "Escape"
        java.awt.event.KeyEvent.VK_SPACE -> "Space" to " "
        java.awt.event.KeyEvent.VK_PAGE_UP -> "PageUp" to "PageUp"
        java.awt.event.KeyEvent.VK_PAGE_DOWN -> "PageDown" to "PageDown"
        java.awt.event.KeyEvent.VK_END -> "End" to "End"
        java.awt.event.KeyEvent.VK_HOME -> "Home" to "Home"
        java.awt.event.KeyEvent.VK_LEFT -> "ArrowLeft" to "ArrowLeft"
        java.awt.event.KeyEvent.VK_UP -> "ArrowUp" to "ArrowUp"
        java.awt.event.KeyEvent.VK_RIGHT -> "ArrowRight" to "ArrowRight"
        java.awt.event.KeyEvent.VK_DOWN -> "ArrowDown" to "ArrowDown"
        VK_DELETE -> "Delete" to "Delete"
        java.awt.event.KeyEvent.VK_INSERT -> "Insert" to "Insert"
        in java.awt.event.KeyEvent.VK_F1..java.awt.event.KeyEvent.VK_F12 ->
            "F${code - java.awt.event.KeyEvent.VK_F1 + 1}" to "F${code - java.awt.event.KeyEvent.VK_F1 + 1}"
        in java.awt.event.KeyEvent.VK_NUMPAD0..java.awt.event.KeyEvent.VK_NUMPAD9 -> {
            val digit = (code - java.awt.event.KeyEvent.VK_NUMPAD0).toString()
            "Numpad$digit" to digit
        }
        java.awt.event.KeyEvent.VK_ADD -> "NumpadAdd" to "+"
        java.awt.event.KeyEvent.VK_SUBTRACT -> "NumpadSubtract" to "-"
        java.awt.event.KeyEvent.VK_MULTIPLY -> "NumpadMultiply" to "*"
        java.awt.event.KeyEvent.VK_DIVIDE -> "NumpadDivide" to "/"
        // punctuation: the typed character is the key; this is the DOM code
        java.awt.event.KeyEvent.VK_BACK_QUOTE -> "Backquote" to "`"
        java.awt.event.KeyEvent.VK_MINUS -> "Minus" to "-"
        java.awt.event.KeyEvent.VK_EQUALS -> "Equals" to "="
        java.awt.event.KeyEvent.VK_OPEN_BRACKET -> "BracketLeft" to "["
        java.awt.event.KeyEvent.VK_BACK_SLASH -> "Backslash" to "\\"
        java.awt.event.KeyEvent.VK_CLOSE_BRACKET -> "BracketRight" to "]"
        java.awt.event.KeyEvent.VK_SEMICOLON -> "Semicolon" to ";"
        java.awt.event.KeyEvent.VK_QUOTE -> "Quote" to "'"
        java.awt.event.KeyEvent.VK_COMMA -> "Comma" to ","
        java.awt.event.KeyEvent.VK_PERIOD -> "Period" to "."
        java.awt.event.KeyEvent.VK_SLASH -> "Slash" to "/"
        else -> null
    }
}

/** The clipboard's text, when it holds text. */
private fun clipboardText(): String? = runCatching {
    Toolkit.getDefaultToolkit().systemClipboard?.getContents(null)
        ?.takeIf { it.isDataFlavorSupported(DataFlavor.stringFlavor) }
        ?.getTransferData(DataFlavor.stringFlavor) as? String
}.getOrNull()?.takeIf { it.isNotEmpty() }
