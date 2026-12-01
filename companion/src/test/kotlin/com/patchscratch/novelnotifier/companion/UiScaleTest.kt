package com.patchscratch.novelnotifier.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class UiScaleTest {

    private fun dpiOf(value: Any?) = UiScale.desktopFontDpi { if (it == "gnome.Xft/DPI") value else null }

    @Test
    fun `the desktop's font DPI is read in 1024ths, as Java exposes it`() {
        // What Wayne's Mint reports at 150% text scaling.
        assertEquals(144.0, dpiOf(147456)!!, 0.0)
        assertEquals(96.0, dpiOf(98304L)!!, 0.0)
        assertEquals(120.0, dpiOf("122880")!!, 0.0)
    }

    @Test
    fun `nothing usable means no DPI`() {
        // A desktop without XSETTINGS (Windows, macOS), a value that is not a number,
        // and numbers too small or too large to be a font DPI.
        assertNull(dpiOf(null))
        assertNull(dpiOf("nonsense"))
        assertNull(dpiOf(5))
        assertNull(dpiOf(2_000_000))
    }

    @Test
    fun `following the desktop takes its font scale over Java's own`() {
        assertEquals(1.5, UiScale.factor(UiScale.AUTO, 144.0, 1.0), 1e-9)
        assertEquals(2.0, UiScale.factor(UiScale.AUTO, 192.0, 1.0), 1e-9)
        assertEquals(1.0, UiScale.factor(UiScale.AUTO, 96.0, 1.0), 1e-9)
        assertEquals(1.0, UiScale.factor(UiScale.AUTO, null, 1.0), 1e-9)
        // Java already at 2: a font DPI of 288 is the same 1.5 again, not 1.5 on top of 2.
        assertEquals(1.5, UiScale.factor(UiScale.AUTO, 288.0, 2.0), 1e-9)
    }

    @Test
    fun `following never shrinks below what Java applies`() {
        // A whole-step GTK scale with the font DPI left at 96, and a desktop at 72 DPI.
        assertEquals(1.0, UiScale.factor(UiScale.AUTO, 96.0, 2.0), 1e-9)
        assertEquals(1.0, UiScale.factor(UiScale.AUTO, 72.0, 1.0), 1e-9)
    }

    @Test
    fun `a fixed factor wins over the desktop and stays in bounds`() {
        assertEquals(1.25, UiScale.factor(1.25, 144.0, 1.0), 1e-9)
        assertEquals(1.0, UiScale.factor(1.0, 144.0, 1.0), 1e-9)
        assertEquals(UiScale.MIN, UiScale.factor(0.1, 144.0, 1.0), 1e-9)
        assertEquals(UiScale.MAX, UiScale.factor(9.0, null, 1.0), 1e-9)
    }

    @Test
    fun `a factor is shown as a percentage`() {
        assertEquals("150%", UiScale.percent(1.5))
        assertEquals("125%", UiScale.percent(1.25))
        assertEquals("100%", UiScale.percent(1.0))
    }

    @Test
    fun `the size setting is kept in the config file`() {
        val originalHome = System.getProperty("user.home")
        try {
            System.setProperty("user.home", temporaryFolder.root.absolutePath)

            assertEquals(UiScale.AUTO, CompanionConfig.load().uiScale, 0.0)
            CompanionConfig.save(CompanionConfig(
                devices = listOf(PairedDevice("d1", "Phone", "h", 8790, "t", "l")), activeId = "d1", uiScale = 1.75
            ))
            assertEquals(1.75, CompanionConfig.load().uiScale, 0.0)
            assertEquals("h", CompanionConfig.load().active?.host)

            // A file written before the setting existed.
            File(temporaryFolder.root, ".novelnotifier-companion.json")
                .writeText("""{"host":"h","token":"t","libraryId":"l"}""")
            assertEquals(UiScale.AUTO, CompanionConfig.load().uiScale, 0.0)
        } finally {
            System.setProperty("user.home", originalHome)
        }
    }

    @get:Rule
    val temporaryFolder = TemporaryFolder()
}
