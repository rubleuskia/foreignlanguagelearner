package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/**
 * `ReaderTranslationStatus`: how many sentences of the page are still translating, or the first failure with
 * "Retry". While the reading vocabulary is not ready the mode cannot queue a sentence; the strip says so instead
 * of staying silent, with the vocabulary's own error when loading it failed.
 */
@Composable
internal fun AutoTranslationStatus(state: AutoTranslationUiState, onRetry: () -> Unit) {
    val idle = state.pendingCount == 0 && state.errorMessage == null && !state.waitingForVocabulary
    if (!state.enabled || idle) return
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("reader.auto-translation"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val error = localizedMessage(state.errorMessage)
        Text(
            error ?: stringResource(
                if (state.waitingForVocabulary) R.string.preparing_translation else R.string.translating_page,
            ),
            style = MaterialTheme.typography.labelMedium,
            color = if (error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (error != null) {
            TextButton(onClick = onRetry, modifier = Modifier.testTag("reader.retry-auto-translation")) {
                Text(stringResource(R.string.retry))
            }
        }
    }
}
