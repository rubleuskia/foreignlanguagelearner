package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** AND2-09: at font scale 1.8 the short labels stay whole and on one line in the width they have on a phone. */
@RunWith(AndroidJUnit4::class)
class FittingTextTest {
    @get:Rule
    val compose = createComposeRule()

    private var label by mutableStateOf("")
    private var width by mutableStateOf(TAB_WIDTH)

    @Test
    fun theTabsAndTheLevelsAreNotBrokenAtFontScale18() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 1.8f)) {
                MaterialTheme {
                    val type = MaterialTheme.typography
                    val style = if (width == TAB_WIDTH) type.labelMedium else type.labelSmall
                    Box(Modifier.width(width)) { FittingText(label, style = style) }
                }
            }
        }
        for ((text, room) in listOf(
            "Библиотека" to TAB_WIDTH,
            "Активность" to TAB_WIDTH,
            "Изучаются" to LEVEL_WIDTH,
            "Повторяются" to LEVEL_WIDTH,
            "Выучены" to LEVEL_WIDTH,
            "W powtórkach" to LEVEL_WIDTH,
        )) {
            label = text
            width = room
            compose.waitForIdle()
            val layouts = mutableListOf<TextLayoutResult>()
            val node = compose.onNodeWithText(text).fetchSemanticsNode()
            checkNotNull(node.config[SemanticsActions.GetTextLayoutResult].action).invoke(layouts)
            assertEquals("$text is on one line", 1, layouts.single().lineCount)
            assertFalse("$text is whole", layouts.single().isLineEllipsized(0) || layouts.single().didOverflowWidth)
        }
    }

    private companion object {
        /** A quarter of a 411 dp screen, and a level column of the dictionary there. */
        val TAB_WIDTH = 102.dp
        val LEVEL_WIDTH = 88.dp
    }
}
