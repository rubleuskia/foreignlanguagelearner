package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The palette is the one of `Theme.swift`, shade for shade. */
class EditorialColorsTest {
    @Test fun thePaletteMatchesTheIosTheme() {
        val expected = mapOf(
            "background light" to (EditorialColors.LightBackground to 0xF7F2E8),
            "background dark" to (EditorialColors.DarkBackground to 0x15130F),
            "surface light" to (EditorialColors.LightSurface to 0xFFFCF5),
            "surface dark" to (EditorialColors.DarkSurface to 0x221F19),
            "textPrimary light" to (EditorialColors.LightText to 0x1F1B16),
            "textPrimary dark" to (EditorialColors.DarkText to 0xEFE8DC),
            "textSecondary light" to (EditorialColors.LightSecondaryText to 0x6B6255),
            "textSecondary dark" to (EditorialColors.DarkSecondaryText to 0x9C9283),
            "textSecondary highLight" to (EditorialColors.DarkOutline to 0x4A4238),
            "readingText light" to (EditorialColors.DarkSurfaceRaised to 0x2B2620),
            "accent light" to (EditorialColors.LightAccent to 0x8A5A14),
            "accent dark" to (EditorialColors.DarkAccent to 0xE8B36A),
        )
        for ((name, pair) in expected) {
            val (color, rgb) = pair
            assertEquals(name, Color(0xFF000000L or rgb.toLong()), color)
        }
    }

    /** R2-AND2-08: the message and "Undo" of a snackbar are readable (WCAG AA, 4.5:1) in both themes. */
    @Test fun snackbarTextIsReadableInBothThemes() {
        for ((name, colors) in mapOf<String, ColorScheme>("light" to LightColors, "dark" to DarkColors)) {
            val action = contrast(colors.inversePrimary, colors.inverseSurface)
            val message = contrast(colors.inverseOnSurface, colors.inverseSurface)
            assertTrue("$name: Undo has $action", action >= WCAG_AA)
            assertTrue("$name: the message has $message", message >= WCAG_AA)
        }
    }

    private fun contrast(first: Color, second: Color): Float {
        val (dark, light) = listOf(first.luminance(), second.luminance()).sorted()
        return (light + LUMINANCE_OFFSET) / (dark + LUMINANCE_OFFSET)
    }

    private companion object {
        const val WCAG_AA = 4.5f
        const val LUMINANCE_OFFSET = 0.05f
    }
}
