package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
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

}
