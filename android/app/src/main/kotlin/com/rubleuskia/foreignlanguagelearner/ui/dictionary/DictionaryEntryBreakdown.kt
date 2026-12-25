package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdown
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdownActions

@Composable
internal fun localized(
    message: String,
): String = Localize.text(androidx.compose.ui.platform.LocalContext.current, message)

@Composable
internal fun BreakdownSection(
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
    onOpenTranslationHelp: () -> Unit,
) {
    val entry = state.entry ?: return
    val overall = entry.contextSelectedTranslationText
    val breakdown = entry.contextTranslationText?.takeIf { it.isNotBlank() }
    if (overall == null && breakdown == null) return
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
        if (breakdown != null) {
            SectionTitle(stringResource(R.string.context_breakdown))
            WordBreakdown(
                breakdown,
                state.wordRows,
                state.explanations,
                WordBreakdownActions(viewModel.words::toggle, viewModel.words::retry, onOpenTranslationHelp),
            )
        }
    }
}
