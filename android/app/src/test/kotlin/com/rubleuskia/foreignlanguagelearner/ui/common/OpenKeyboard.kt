package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat

/** The height of a Gboard on a phone. */
val KEYBOARD_HEIGHT: Dp = 340.dp

/** Shows [content] in a window whose lower [KEYBOARD_HEIGHT] is under an open keyboard. */
@Composable
fun OpenKeyboard(content: @Composable () -> Unit) {
    val pixels = with(LocalDensity.current) { KEYBOARD_HEIGHT.roundToPx() }
    val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, pixels))
        .setVisible(WindowInsetsCompat.Type.ime(), true)
        .build()
    DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(insets), content)
}
