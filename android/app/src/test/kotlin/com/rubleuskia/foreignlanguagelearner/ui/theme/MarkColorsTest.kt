package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** "YouTube" on a book and "3 day streak" are small text: 4.5:1 (WCAG AA) on the page and on a card. */
@RunWith(RobolectricTestRunner::class)
class MarkColorsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theMarksAreReadableInTheDarkTheme() = assertReadable(dark = true)

    @Test
    fun theMarksAreReadableInTheLightTheme() = assertReadable(dark = false)

    private fun assertReadable(dark: Boolean) {
        val contrasts = mutableMapOf<String, Float>()
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = dark) {
                val scheme = MaterialTheme.colorScheme
                for ((name, color) in listOf("YouTube" to MarkColors.youtube, "streak" to MarkColors.streak)) {
                    contrasts["$name on the page"] = contrast(color, scheme.background)
                    contrasts["$name on a card"] = contrast(color, scheme.surface)
                }
            }
        }
        compose.waitForIdle()
        val poor = contrasts.filterValues { it < READABLE }
        assertTrue("$poor", contrasts.isNotEmpty() && poor.isEmpty())
    }

    private fun contrast(a: Color, b: Color): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + FLARE) / (dark + FLARE)
    }

    private companion object {
        const val READABLE = 4.5f
        const val FLARE = 0.05f
    }
}
