package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** R2-AND2-08: the message and "Undo" are readable (WCAG AA, 4.5:1) on the snackbar of both themes. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "en")
class UndoSnackbarTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun theTextsAreReadableInBothThemes() {
        var dark by mutableStateOf(false)
        var background = Color.Unspecified
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = dark) {
                background = MaterialTheme.colorScheme.inverseSurface
                UndoSnackbar("undo", onUndo = {}) { Text("Deleted") }
            }
        }
        for (theme in listOf(false, true)) {
            dark = theme
            compose.waitForIdle()
            for (text in listOf("Undo", "Deleted")) {
                val contrast = contrast(color(text), background)
                assertTrue("$text, dark $theme: $contrast", contrast >= WCAG_AA)
            }
        }
    }

    private fun color(text: String): Color {
        val layouts = mutableListOf<TextLayoutResult>()
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
        return layouts.single().layoutInput.style.color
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
