package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration

/**
 * The second tap of a double tap belongs to what it began on, not to what has just taken its place: after [shown]
 * changes, touches are dropped for as long as the system waits for a second tap, and so is a touch that was already
 * down when it changed. Counted in frames the user could see, whatever the animation scale.
 */
@Composable
internal fun Modifier.ignoringTheSecondTap(shown: Any): Modifier {
    val window = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var settled by remember(shown) { mutableStateOf(false) }
    LaunchedEffect(shown) {
        val start = withFrameMillis { it }
        while (withFrameMillis { it } - start < window) Unit
        settled = true
    }
    val accepting by rememberUpdatedState(settled)
    return pointerInput(Unit) {
        awaitEachGesture {
            var dropped = false
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                dropped = dropped || !accepting
                if (dropped) event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}
