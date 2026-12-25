package com.rubleuskia.foreignlanguagelearner.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance

/** The red of a captured video and the orange of the streak: words as well as icons, so each theme has its own shade. */
object MarkColors {
    val youtube: Color
        @Composable @ReadOnlyComposable
        get() = if (onDark()) Color(0xFFF2726B) else Color(0xFFC62828)

    val streak: Color
        @Composable @ReadOnlyComposable
        get() = if (onDark()) Color(0xFFE38A2E) else Color(0xFF9C5200)

    @Composable
    @ReadOnlyComposable
    private fun onDark(): Boolean = MaterialTheme.colorScheme.background.luminance() < MIDDLE

    private const val MIDDLE = 0.5f
}
