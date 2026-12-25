package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/**
 * Warm answer tints: a word and a mark, never colour alone. Each reads as text (4.5:1) on the page, on a card and on
 * its own translucent fill, so the dark theme has lighter ones.
 */
object AnswerColors {
    val positive: Color
        @Composable @ReadOnlyComposable
        get() = if (onDark()) Color(0xFF81C784) else Color(0xFF1B5E20)

    val negative: Color
        @Composable @ReadOnlyComposable
        get() = if (onDark()) Color(0xFFF2B8B5) else Color(0xFF9C1F18)

    @Composable
    @ReadOnlyComposable
    private fun onDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < MIDDLE

    private const val MIDDLE = 0.5f
}
