package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed

/**
 * Scrolls the element into view whenever [reason] changes to a value. It is for the answer to what the user just did,
 * such as an error of a chosen file: below the visible part of the page the control would look dead. A background
 * refresh passes null, because a page does not move by itself.
 */
fun Modifier.revealed(reason: Any?): Modifier = composed {
    val position = remember { BringIntoViewRequester() }
    LaunchedEffect(reason) { if (reason != null) position.bringIntoView() }
    bringIntoViewRequester(position)
}
