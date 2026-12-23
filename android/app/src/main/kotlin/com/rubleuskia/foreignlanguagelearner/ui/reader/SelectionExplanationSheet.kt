package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/**
 * `SelectionTranslationView` on iOS, as a bottom sheet: the original, the contextual translation with the word
 * breakdown (or the saved sentence translation the "Sentence" button opened), the source sentence, the book, and
 * "Add to Dictionary". The sheet exists while [ReaderSelectionActions.explanation] holds a request.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectionExplanationSheet(selection: ReaderSelectionActions) {
    val explanation by selection.explanation.collectAsStateWithLifecycle()
    val current = explanation ?: return
    val state by current.state.collectAsStateWithLifecycle()
    ModalBottomSheet(
        onDismissRequest = selection::closeExplanation,
        modifier = Modifier.testTag("reader.explanation"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(
                stringResource(if (state.saved) R.string.added_to_dictionary else R.string.translate_in_context),
                style = MaterialTheme.typography.titleMedium,
            )
            Section(stringResource(R.string.original)) {
                Text(
                    state.original,
                    style = MaterialTheme.typography.titleLarge.copy(fontFamily = FontFamily.Serif),
                    modifier = Modifier.testTag("preview.original"),
                )
            }
            Section(stringResource(if (state.cached) R.string.translation else R.string.context_explanation)) {
                Analysis(state, selection::retryExplanation)
            }
            when {
                !state.cached && state.sourceSentence != null -> Section(stringResource(R.string.source_sentence)) {
                    Text(
                        state.sourceSentence.orEmpty(),
                        style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif),
                        modifier = Modifier.testTag("preview.source-sentence"),
                    )
                }
                state.contextUnavailable -> Section(stringResource(R.string.source_context)) {
                    Text(
                        stringResource(R.string.context_is_unavailable),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            Section(
                stringResource(R.string.source),
            ) { Text(state.sourceTitle, style = MaterialTheme.typography.bodyMedium) }
            localizedMessage(state.errorMessage)?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = selection::saveFromExplanation,
                    enabled = !state.saved,
                    modifier = Modifier.weight(1f).testTag("preview.add"),
                ) {
                    Text(stringResource(if (state.saved) R.string.added_to_dictionary else R.string.add_to_dictionary))
                }
                OutlinedButton(onClick = selection::closeExplanation, modifier = Modifier.testTag("preview.close")) {
                    Text(stringResource(R.string.close))
                }
            }
        }
    }
}

@Composable
private fun Analysis(state: ExplanationState, onRetry: () -> Unit) {
    when (state.status) {
        ExplanationState.Status.IDLE, ExplanationState.Status.TRANSLATING -> if (state.translation != null) {
            Result(state)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.padding(2.dp).testTag("preview.progress"))
                Text(stringResource(R.string.translating_phrase), style = MaterialTheme.typography.bodyMedium)
            }
        }
        ExplanationState.Status.READY -> Result(state)
        ExplanationState.Status.FAILED -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                localizedMessage(state.failureMessage).orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("preview.error"),
            )
            if (state.needsSetup) {
                Text(
                    stringResource(R.string.contextual_translation_is_not_set_up),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                TextButton(onClick = onRetry, modifier = Modifier.testTag("preview.retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

@Composable
private fun Result(state: ExplanationState) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            state.translation.orEmpty(),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("preview.translation"),
        )
        state.explanation?.let { explanation ->
            Text(
                explanation,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("preview.explanation"),
            )
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        content()
    }
}
