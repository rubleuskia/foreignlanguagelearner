package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R

/** The message stands below the step's button, so it scrolls into view: otherwise the button would look dead. */
@Composable
internal fun WizardError(message: String, onCheckAgain: (() -> Unit)?) {
    val position = remember { BringIntoViewRequester() }
    LaunchedEffect(message) { position.bringIntoView() }
    Column(Modifier.bringIntoViewRequester(position)) {
        Text(message, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("import.error"))
        if (onCheckAgain != null) {
            TextButton(onClick = onCheckAgain, modifier = Modifier.testTag("import.check-again")) {
                Text(stringResource(R.string.check_files_again))
            }
        }
    }
}
