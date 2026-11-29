package com.patchscratch.novelnotifier.companion

import java.awt.GraphicsEnvironment
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * How large the UI is drawn, on top of whatever Java itself applies.
 *
 * Java scales its windows only in whole steps, and on this desktop it applies none: Wayne's
 * Mint has text scaling at 150%, and Java reports the screen at 96 DPI with a scale of 1.0
 * (2026-11-29). GTK desktops publish their font DPI where Java can read it, so the companion
 * reads it too and scales Compose itself, which takes a fractional factor.
 */
object UiScale {
    /** The Size setting that follows the desktop. Any other value is a factor (1.0 = 100%). */
    const val AUTO = 0.0

    /** What the Size menu offers besides following the desktop. */
    val PRESETS = listOf(1.0, 1.25, 1.5, 1.75, 2.0, 2.5)

    /** Whatever a config file says is held between these. */
    const val MIN = 0.5
    const val MAX = 4.0

    /** The XSETTINGS font DPI, as AWT exposes it: in 1024ths of a DPI, so 147456 is 144. */
    private const val PROPERTY = "gnome.Xft/DPI"

    /**
     * The desktop's font DPI as Java reports it, or null when the desktop says nothing.
     *
     * AWT turns the XSETTINGS `Xft/DPI` into a desktop property. Windows and macOS publish
     * none there; their scaling is already in Java's own.
     */
    fun desktopFontDpi(desktopProperty: (String) -> Any?): Double? {
        val value = desktopProperty(PROPERTY)
        val dpi = when (value) {
            is Number -> value.toDouble()
            is String -> value.toDoubleOrNull()
            else -> null
        } ?: return null
        // Anything outside this is not a font DPI, whatever the property says.
        return (dpi / 1024.0).takeIf { it in 48.0..768.0 }
    }

    /**
     * The factor to multiply Compose's density with.
     *
     * @param setting [AUTO] to follow the desktop, otherwise a factor.
     * @param desktopFontDpi From [desktopFontDpi].
     * @param javaScale The scale Java already applies to this screen: 1.0 on a plain 96-DPI one.
     *
     * Following the desktop can only enlarge. When Java already scales by more than the font
     * DPI suggests, which is what a whole-step GTK scale does, that is kept as it is.
     */
    fun factor(setting: Double, desktopFontDpi: Double?, javaScale: Double): Double {
        val factor = if (setting > 0.0) {
            setting
        } else {
            desktopFontDpi?.let { max(1.0, it / 96.0 / javaScale) } ?: 1.0
        }
        return factor.coerceIn(MIN, MAX)
    }

    /** The scale Java applies to this screen. 1.0 if it cannot be read. */
    fun javaScale(): Double = runCatching {
        GraphicsEnvironment.getLocalGraphicsEnvironment()
            .defaultScreenDevice.defaultConfiguration.defaultTransform.scaleX
    }.getOrNull()?.takeIf { it.isFinite() && it > 0.0 } ?: 1.0

    /** A factor as a percentage: 1.5 is "150%". */
    fun percent(factor: Double): String = "${(factor * 100).roundToInt()}%"
}
