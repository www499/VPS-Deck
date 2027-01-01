package dev.vpsdeck

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.vpsdeck.store.Options
import dev.vpsdeck.ui.DeckThemeId
import dev.vpsdeck.ui.scheme
import org.junit.Assert.*
import org.junit.Test

class ThemeTest {
    @Test
    fun stableIdsAndFallback() {
        val ids = listOf(
            "tokyo_night", "catppuccin_mocha", "nord", "rose_pine", "gruvbox_dark",
            "deck_classic", "catppuccin_latte",
        )
        assertEquals(ids, DeckThemeId.entries.map { it.id })
        ids.forEach { assertEquals(it, DeckThemeId.fromId(it).id) }
        assertEquals("tokyo_night", Options().theme)
        listOf(null, "", "unknown").forEach {
            assertEquals(DeckThemeId.TOKYO_NIGHT, DeckThemeId.fromId(it))
        }
    }

    @Test
    fun oledOnlyDarkensDarkThemes() {
        for (theme in DeckThemeId.entries) {
            val normal = theme.resolve(false)
            val oled = theme.resolve(true)
            assertEquals(theme == DeckThemeId.CATPPUCCIN_LATTE, normal.isLight)
            if (normal.isLight) {
                assertEquals(normal, oled)
            } else {
                assertEquals(Color.Black, oled.background)
                assertEquals(Color.Black, oled.terminalBackground)
                assertEquals(normal.terminal.copy(background = "#000000"), oled.terminal)
                assertTrue(oled.surface.luminance() < normal.surface.luminance())
                assertTrue(oled.surfaceElevated.luminance() < normal.surfaceElevated.luminance())
            }
        }
    }

    @Test
    fun materialRolesFollowPalette() {
        for (theme in DeckThemeId.entries) {
            val palette = theme.resolve(false)
            val scheme = palette.scheme()
            assertEquals(palette.accent, scheme.primary)
            assertEquals(palette.success, scheme.tertiary)
            assertEquals(palette.surfaceElevated, scheme.surfaceContainerHigh)
            assertEquals(palette.danger, scheme.error)
            val a = scheme.primary.luminance()
            val b = scheme.onPrimary.luminance()
            assertTrue(theme.id, (maxOf(a, b) + .05f) / (minOf(a, b) + .05f) >= 4.5f)
        }
    }

    @Test
    fun completeTerminalThemes() {
        val keys = setOf(
            "background", "foreground", "cursor", "cursorAccent", "selectionBackground",
            "black", "red", "green", "yellow", "blue", "magenta", "cyan", "white",
            "brightBlack", "brightRed", "brightGreen", "brightYellow",
            "brightBlue", "brightMagenta", "brightCyan", "brightWhite",
        )
        val hex = Regex("#[0-9a-fA-F]{6}")
        for (theme in DeckThemeId.entries) {
            val json = theme.resolve(false).terminal.toJson()
            assertEquals(keys, json.keys().asSequence().toSet())
            keys.forEach { assertTrue("$theme $it", json.getString(it).matches(hex)) }
            assertNotEquals(json.getString("cursor"), json.getString("cursorAccent"))
            assertNotEquals(json.getString("background"), json.getString("foreground"))
        }
    }
}
