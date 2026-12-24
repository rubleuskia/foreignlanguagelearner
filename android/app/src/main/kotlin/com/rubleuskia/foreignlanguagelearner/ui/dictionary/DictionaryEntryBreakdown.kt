package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize

@Composable
internal fun localized(
    message: String,
): String = Localize.text(androidx.compose.ui.platform.LocalContext.current, message)

@Composable
internal fun BreakdownSection(state: DictionaryEntryUiState, viewModel: DictionaryEntryViewModel) {
    val entry = state.entry ?: return
    val overall = entry.contextSelectedTranslationText
    if (overall == null && state.wordRows.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("dictionary.breakdown")) {
        if (overall != null) {
            SectionTitle(stringResource(R.string.overall_translation))
            Text(
                overall,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("dictionary.overall-translation"),
            )
            if (overall != entry.translationText) {
                TextButton(
                    onClick = viewModel::useContextTranslation,
                    modifier = Modifier.testTag("dictionary.use-context"),
                ) {
                    Text(stringResource(R.string.use_as_saved_translation))
                }
            }
        }
        if (state.wordRows.isNotEmpty()) {
            SectionTitle(stringResource(R.string.context_breakdown))
            Text(
                stringResource(R.string.tap_a_word_to_explore_its_meaning),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.wordRows.forEach { row ->
                WordRow(row, state.explanations[row.id], onToggle = { viewModel.toggleExplanation(row) })
            }
        }
    }
}

/** `ContextWordExplanationView`: the word, its lemma and meaning, and the explanation when opened. */
@Composable
private fun WordRow(row: ContextWordRow, explanation: WordExplanationState?, onToggle: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(onClick = onToggle, modifier = Modifier.testTag("word-explanation.toggle.${row.id}")) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(row.sourceWord) }
                    if (row.lemma.isNotEmpty() && row.lemma != row.sourceWord) append(" (${row.lemma})")
                    append(" — ${row.meaning}")
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }
        when (explanation) {
            null -> Unit
            WordExplanationState.Loading -> InlineProgress(stringResource(R.string.explaining_word))
            is WordExplanationState.Failed -> Text(
                localized(explanation.message),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
            is WordExplanationState.Ready -> Column(
                Modifier.padding(start = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SectionTitle(stringResource(R.string.android_in_simple_words))
                Text(explanation.explanation.definition, style = MaterialTheme.typography.bodyMedium)
                SectionTitle(stringResource(R.string.android_here))
                Text(explanation.explanation.meaningInContext, style = MaterialTheme.typography.bodyMedium)
                SectionTitle(stringResource(R.string.example_sentences))
                explanation.explanation.examples.forEach { example ->
                    Text(example.phrase, style = MaterialTheme.typography.bodyMedium)
                    Text(
                        example.translation,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
