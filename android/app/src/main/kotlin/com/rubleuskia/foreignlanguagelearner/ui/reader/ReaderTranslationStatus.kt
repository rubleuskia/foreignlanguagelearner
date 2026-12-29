package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton

/**
 * `ReaderTranslationStatus`: how many sentences of the page are still translating, or the first failure with
 * "Retry". While the reading vocabulary is not ready the mode cannot queue a sentence; the strip says so instead
 * of staying silent, with the vocabulary's own error when loading it failed.
 *
 * When the account has no requests left, one line says so in place of the translations that are missing: with
 * "Get Premium" for the used-up free requests (while Premium is on sale), as plain text for the month and the day of
 * Premium. There is no "Retry": the next request would be refused the same way.
 */
@Composable
internal fun AutoTranslationStatus(state: AutoTranslationUiState, onRetry: () -> Unit) {
    if (!state.enabled) return
    val limit = state.limit
    if (limit != null) {
        StatusRow {
            Text(
                localizedMessage(limit.userMessage).orEmpty(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f).testTag("reader.auto-translation.limit"),
            )
            // The page is not opened by itself: the learner asked for nothing, the book did.
            if (limit.needsPremium) {
                PremiumOfferButton(
                    "reader.auto-translation.premium",
                    opensByItself = false,
                    onRetry = onRetry,
                )
            }
        }
        return
    }
    if (state.pendingCount == 0 && state.errorMessage == null && !state.waitingForVocabulary) return
    StatusRow {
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

@Composable
private fun StatusRow(content: @Composable RowScope.() -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).testTag("reader.auto-translation"),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}
