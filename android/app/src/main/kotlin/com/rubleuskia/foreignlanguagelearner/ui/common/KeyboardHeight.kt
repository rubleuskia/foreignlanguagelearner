package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.ime
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp

/** The height of the open keyboard: a list with a search field ends above it, so its last rows can be scrolled out. */
@Composable
fun keyboardHeight(): Dp = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
