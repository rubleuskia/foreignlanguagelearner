package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.contentColorFor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** LIVE-09: a role the theme leaves out keeps the lilac of Material, on a card or on a switch that is off. */
@RunWith(RobolectricTestRunner::class)
class ThemeRolesTest {
    @get:Rule val compose = createComposeRule()

    private val roles = mapOf<String, (ColorScheme) -> Color>(
        "background" to { it.background },
        "surface" to { it.surface },
        "surfaceVariant" to { it.surfaceVariant },
        "surfaceTint" to { it.surfaceTint },
        "surfaceBright" to { it.surfaceBright },
        "surfaceDim" to { it.surfaceDim },
        "surfaceContainerLowest" to { it.surfaceContainerLowest },
        "surfaceContainerLow" to { it.surfaceContainerLow },
        "surfaceContainer" to { it.surfaceContainer },
        "surfaceContainerHigh" to { it.surfaceContainerHigh },
        "surfaceContainerHighest" to { it.surfaceContainerHighest },
        "inverseSurface" to { it.inverseSurface },
        "primary" to { it.primary },
        "primaryContainer" to { it.primaryContainer },
        "secondary" to { it.secondary },
        "secondaryContainer" to { it.secondaryContainer },
        "tertiary" to { it.tertiary },
        "tertiaryContainer" to { it.tertiaryContainer },
        "outline" to { it.outline },
        "outlineVariant" to { it.outlineVariant },
    )

    @Test
    fun everySurfaceIsFromThePaletteInBothThemes() {
        val light = with(EditorialColors) {
            setOf(LightBackground, LightSurface, LightSurfaceRaised, LightAccent, LightSecondaryText, LightOutline)
        }
        val dark = with(EditorialColors) {
            setOf(DarkBackground, DarkSurface, DarkSurfaceRaised, DarkAccent, DarkSecondaryText, DarkOutline)
        }
        var isDark by mutableStateOf(false)
        lateinit var scheme: ColorScheme
        compose.setContent { ForeignLanguageLearnerTheme(darkTheme = isDark) { scheme = MaterialTheme.colorScheme } }
        for (theme in listOf(false, true)) {
            isDark = theme
            compose.waitForIdle()
            val palette = if (theme) dark else light
            val inverse = if (theme) light else dark
            val foreign = roles.filter { (name, role) -> role(scheme) !in (if (name == "inverseSurface") inverse else palette) }
            assertEquals("dark = $theme", emptySet<String>(), foreign.keys)
            // Several roles are one colour, and Material takes the text of a card from the first of them.
            val text = if (theme) EditorialColors.DarkText else EditorialColors.LightText
            val coloured = roles.filter { (name, role) ->
                name.startsWith("surface") && name != "surfaceTint" && scheme.contentColorFor(role(scheme)) != text
            }
            assertEquals("dark = $theme", emptySet<String>(), coloured.keys)
        }
    }
}
