package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue

/**
 * The text of a field whose value lives in a view model. A `StateFlow` brings an edit back a frame or more later, and
 * a field drawn from it would meanwhile put the older text back under the cursor, so fast typing swaps letters. The
 * field therefore shows its own text at once, skips the echoes of its own edits, and takes over any other value.
 */
@Composable
fun rememberFieldText(value: String, onValueChange: (String) -> Unit): FieldText {
    val currentChange by rememberUpdatedState(onValueChange)
    val field = remember { FieldText(value) { currentChange(it) } }
    field.receive(value)
    return field
}

class FieldText internal constructor(initial: String, private val onValueChange: (String) -> Unit) {
    var text by mutableStateOf(initial)
        private set
    private var received = initial

    /** The edits that have not come back yet, oldest first; a flow may skip some of them. */
    private val sent = ArrayDeque<String>()

    fun edit(value: String) {
        if (value == text) return
        text = value
        sent.addLast(value)
        onValueChange(value)
    }

    internal fun receive(value: String) {
        if (value == received) return
        received = value
        val echo = sent.indexOf(value)
        if (echo >= 0) {
            repeat(echo + 1) { sent.removeFirst() }
        } else {
            sent.clear()
            text = value
        }
    }
}
