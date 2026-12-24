package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.test.junit4.createComposeRule
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R4-AND2-02: "Right" and "Wrong" are text, so on everything they are written on they need 4.5:1 (WCAG AA). */
@RunWith(RobolectricTestRunner::class)
class AnswerColorsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    @Config(qualifiers = "night")
    fun theAnswersAreReadableInTheDarkTheme() = assertReadable()

    @Test
    @Config(qualifiers = "notnight")
    fun theAnswersAreReadableInTheLightTheme() = assertReadable()

    private fun assertReadable() {
        val checked = mutableListOf<String>()
        compose.setContent {
            ForeignLanguageLearnerTheme {
                val scheme = MaterialTheme.colorScheme
                for ((name, color) in listOf("right" to AnswerColors.positive, "wrong" to AnswerColors.negative)) {
                    val grounds = mapOf(
                        "the page" to scheme.background,
                        "a card" to scheme.surface,
                        "a swiped card" to color.copy(alpha = SWIPE_TINT_ALPHA).compositeOver(scheme.background),
                        "a chosen option" to color.copy(alpha = OPTION_FILL_ALPHA).compositeOver(scheme.background),
                    )
                    grounds.mapTo(checked) { (ground, behind) -> "$name on $ground: ${contrast(color, behind)}" }
                }
            }
        }
        compose.waitForIdle()
        val poor = checked.filter { it.substringAfterLast(' ').toFloat() < READABLE }
        assertTrue("$poor", checked.isNotEmpty() && poor.isEmpty())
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
