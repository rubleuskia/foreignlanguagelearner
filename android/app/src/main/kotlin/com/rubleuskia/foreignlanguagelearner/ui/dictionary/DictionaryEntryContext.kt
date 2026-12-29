package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpButton

/** The sentence of the book around the phrase, the way back to it, and its translation in context. */
@Composable
internal fun ContextSection(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
    navController: NavController,
    onOpenTranslationHelp: () -> Unit,
) {
    val context = entry.contextText ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(entry.sourceTitle)
        val location = entry.contextSelectionLocation ?: 0
        val length = entry.contextSelectionLength ?: 0
        val highlighted = buildAnnotatedString {
            if (location in 0..context.length && location + length <= context.length && length > 0) {
                append(context.substring(0, location))
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)) {
                    append(context.substring(location, location + length))
                }
                append(context.substring(location + length))
            } else {
                append(context)
            }
        }
        Text(
            highlighted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("dictionary.source-context"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.canOpenBook) {
                OutlinedButton(
                    onClick = { state.item?.let { navController.openPage(Route.reader(it)) } },
                    modifier = Modifier.testTag("dictionary.open-book"),
                ) { Text(stringResource(R.string.open_the_book)) }
            }
            val translating = state.contextStatus == ContextualTranslationStatus.TranslatingContext
            OutlinedButton(
                onClick = viewModel::translateContext,
                enabled = !translating,
                modifier = Modifier.testTag("dictionary.context-translate"),
            ) {
                Text(
                    stringResource(
                        if (entry.contextTranslationText != null) R.string.refresh_context_translation else R.string.translate_in_context,
                    ),
                )
            }
        }
        when (val status = state.contextStatus) {
            ContextualTranslationStatus.TranslatingContext -> InlineProgress(
                stringResource(R.string.translating_selection_and_sentence),
            )
            is ContextualTranslationStatus.Failed -> ContextFailure(status, viewModel, onOpenTranslationHelp)
            ContextualTranslationStatus.Idle -> Unit
        }
    }
}

/** Why the translation failed, and what helps: signing in or Premium. */
@Composable
private fun ContextFailure(
    status: ContextualTranslationStatus.Failed,
    viewModel: DictionaryEntryViewModel,
    onOpenTranslationHelp: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "${stringResource(R.string.context_translation_failed)}: ${localized(status.message)}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.weight(1f).testTag("dictionary.context-error"),
        )
        TextButton(onClick = viewModel::clearContextError) { Text(stringResource(R.string.ok)) }
    }
    if (status.needsSetup) TranslationHelpButton("dictionary.context-help", onOpenTranslationHelp)
    if (status.needsPremium) PremiumOfferButton("dictionary.premium", onRetry = viewModel::translateContext)
}
