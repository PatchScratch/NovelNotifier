package com.patchscratch.novelnotifier.companion

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.patchscratch.novelnotifier.THEME_BLACK
import com.patchscratch.novelnotifier.THEME_DARK
import com.patchscratch.novelnotifier.THEME_LIGHT

/**
 * Companion themes — the mobile app's Novel Updates green palettes
 * (Light, Dark, AMOLED black) plus "system" to follow the desktop's own
 * light/dark preference.
 */
object CompanionThemes {
    /** Follow the desktop's light/dark setting (the default). */
    const val SYSTEM = "system"

    /** Every theme choice in the picker, in the same order as the mobile app's Settings. */
    val OPTIONS: List<Pair<String, String>> = listOf(
        SYSTEM to "System",
        THEME_LIGHT to "Light",
        THEME_DARK to "Dark",
        THEME_BLACK to "AMOLED black"
    )

    /** Display label for a stored theme mode. */
    fun label(mode: String): String = OPTIONS.firstOrNull { it.first == mode }?.second ?: "System"

    private val LightScheme = lightColorScheme(
        primary = Color(0xFF386A20),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFB7F397),
        onPrimaryContainer = Color(0xFF072100),
        secondary = Color(0xFF55624C),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFD8E7CB),
        onSecondaryContainer = Color(0xFF131F0D),
        tertiary = Color(0xFF19686A),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFB0ECEC),
        onTertiaryContainer = Color(0xFF002021),
        background = Color(0xFFF7FAF0),
        onBackground = Color(0xFF191D16),
        surface = Color(0xFFF7FAF0),
        onSurface = Color(0xFF191D16),
        surfaceVariant = Color(0xFFDEE5D9),
        onSurfaceVariant = Color(0xFF43483F),
        outline = Color(0xFF73796E)
    )

    private val DarkScheme = darkColorScheme(
        primary = Color(0xFF9CCC78),
        onPrimary = Color(0xFF163800),
        primaryContainer = Color(0xFF24500D),
        onPrimaryContainer = Color(0xFFB7F397),
        secondary = Color(0xFFBCCBB0),
        onSecondary = Color(0xFF283422),
        secondaryContainer = Color(0xFF3E4B37),
        onSecondaryContainer = Color(0xFFD8E7CB),
        tertiary = Color(0xFF95D0D0),
        onTertiary = Color(0xFF003738),
        tertiaryContainer = Color(0xFF004F51),
        onTertiaryContainer = Color(0xFFB0ECEC),
        background = Color(0xFF10140E),
        onBackground = Color(0xFFE1E4D8),
        surface = Color(0xFF10140E),
        onSurface = Color(0xFFE1E4D8),
        surfaceVariant = Color(0xFF43483F),
        onSurfaceVariant = Color(0xFFC2C9BC),
        outline = Color(0xFF8C9287)
    )

    /** Dark greens on true black — matches the mobile app's AMOLED black theme. */
    private val BlackScheme = DarkScheme.copy(
        background = Color(0xFF000000),
        onBackground = Color(0xFFE1E4D8),
        surface = Color(0xFF000000),
        onSurface = Color(0xFFE1E4D8),
        surfaceVariant = Color(0xFF1B1F18),
        onSurfaceVariant = Color(0xFFB6BDAF),
        outline = Color(0xFF60665B)
    )

    /** Pick the [ColorScheme] for [mode] given whether the desktop is in dark mode. */
    fun schemeFor(mode: String, systemDark: Boolean): ColorScheme = when (mode) {
        THEME_LIGHT -> LightScheme
        THEME_DARK -> DarkScheme
        THEME_BLACK -> BlackScheme
        else -> if (systemDark) DarkScheme else LightScheme
    }
}

/** Apply the companion's selected theme (matching the mobile app's palettes). */
@Composable
fun CompanionTheme(mode: String, content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = CompanionThemes.schemeFor(mode, isSystemInDarkTheme()),
        content = content
    )
}
