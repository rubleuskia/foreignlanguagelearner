package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpButton

/**
 * `ContextWordExplanationView`: each word of the phrase opens its explanation and examples. [text] is the breakdown as
 * it was saved; it is shown as is when it does not divide into words.
 */
@Composable
fun WordBreakdown(
    text: String,
    rows: List<ContextWordRow>,
    explanations: WordExplanations,
    actions: WordBreakdownActions,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rows.isEmpty()) {
            Text(text, style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        rows.forEach { row ->
            WordRow(row, explanations[row].takeIf { explanations.isOpen(row) }, actions)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Text(
            stringResource(R.string.tap_a_word_to_explore_its_meaning),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** The word, its lemma and meaning, and the explanation when it is open. */
@Composable
private fun WordRow(row: ContextWordRow, explanation: WordExplanationState?, actions: WordBreakdownActions) {
    val toggle = { actions.toggle(row) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton(
            onClick = toggle,
            modifier = Modifier.fillMaxWidth().testTag("word-explanation.toggle.${row.id}").semantics {
                if (explanation == null) expand { toggle().let { true } } else collapse { toggle().let { true } }
            },
        ) {
            Text(
                buildAnnotatedString {
                    withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(row.sourceWord) }
                    if (row.lemma.isNotEmpty() && row.lemma != row.sourceWord) append(" (${row.lemma})")
                    append(" — ${row.meaning}")
                },
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Icon(
                if (explanation == null) Icons.Filled.ExpandMore else Icons.Filled.ExpandLess,
                contentDescription = null,
            )
        }
        if (explanation != null) {
            Column(
                Modifier.padding(start = 12.dp).testTag("word-explanation.details.${row.id}"),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                when (explanation) {
                    WordExplanationState.Loading -> InlineProgress(stringResource(R.string.explaining_word))
                    is WordExplanationState.Failed -> Failure(row, explanation, actions)
                    is WordExplanationState.Ready -> Details(explanation.explanation)
                }
            }
        }
    }
}

@Composable
private fun Failure(row: ContextWordRow, failure: WordExplanationState.Failed, actions: WordBreakdownActions) {
    Text(
        localizedMessage(failure.message).orEmpty(),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
    )
    if (failure.code?.needsSetup == true) {
        TranslationHelpButton("word-explanation.help", actions.openTranslationHelp)
    } else if (failure.code?.needsPremium == true) {
        PremiumOfferButton("word-explanation.premium") { actions.retry(row) }
    } else if (failure.code?.allowsRetry != false) {
        TextButton(onClick = { actions.retry(row) }, modifier = Modifier.testTag("word-explanation.retry")) {
            Text(stringResource(R.string.retry))
        }
    }
}

@Composable
private fun Details(explanation: WordExplanation) {
    DetailTitle(stringResource(R.string.in_simple_words))
    Text(explanation.definition, style = MaterialTheme.typography.bodyMedium)
    DetailTitle(stringResource(R.string.here))
    Text(explanation.meaningInContext, style = MaterialTheme.typography.bodyMedium)
    DetailTitle(stringResource(R.string.example_sentences))
    explanation.examples.forEach { example ->
        Text(example.phrase, style = MaterialTheme.typography.bodyMedium)
        Text(
            example.translation,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun DetailTitle(text: String) = Text(text, style = MaterialTheme.typography.titleSmall)
