package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.platform.LocalView

/**
 * Whenever [message] changes to a value, scrolls the element into view and lets TalkBack read the message. It is for the
 * error of what the user just did: below the visible part of the page the control would look dead. A background refresh
 * passes null, because a page does not move by itself.
 */
fun Modifier.presentsError(message: String?): Modifier = composed {
    val position = remember { BringIntoViewRequester() }
    val view = LocalView.current
    LaunchedEffect(message) {
        if (message == null) return@LaunchedEffect
        view.announceForAccessibility(message)
        position.bringIntoView()
    }
    bringIntoViewRequester(position)
}
