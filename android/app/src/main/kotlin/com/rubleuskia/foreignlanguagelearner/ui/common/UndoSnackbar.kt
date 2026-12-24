package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R

/**
 * What was just done and "Undo". A `TextButton` of its own would take the accent of the page, which is hard to read
 * on the inverse surface of a snackbar; the action takes the accent made for that surface.
 */
@Composable
fun UndoSnackbar(undoTag: String, onUndo: () -> Unit, modifier: Modifier = Modifier, message: @Composable () -> Unit) {
    Snackbar(
        modifier = modifier.padding(16.dp),
        action = {
            TextButton(
                onClick = onUndo,
                colors = ButtonDefaults.textButtonColors(contentColor = SnackbarDefaults.actionColor),
                modifier = Modifier.testTag(undoTag),
            ) { Text(stringResource(R.string.undo)) }
        },
    ) { message() }
}
