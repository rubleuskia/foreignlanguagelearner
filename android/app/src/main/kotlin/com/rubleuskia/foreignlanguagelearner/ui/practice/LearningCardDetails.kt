package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.learning.ContextSentenceExtractor
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdown
import com.rubleuskia.foreignlanguagelearner.ui.common.WordBreakdownActions
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpButton

/** The play button, the fragment choice when the entry has a whole-phrase clip, or the "unavailable" note. */
@Composable
internal fun AudioPanel(state: LearningSessionUiState, actions: LearningSessionActions) {
    val source = state.audio.source
    Column(
        Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(18.dp))
            .padding(12.dp)
            .testTag("learn.audio-panel"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // With a large font the button goes under the heading instead of squeezing it.
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.audio_acdac205),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            // `PhraseAudioEditButton`: the boundary editor of the clip that plays, from the card itself.
            if (source != null) {
                TextButton(onClick = actions.editAudio, modifier = Modifier.testTag("learn.edit-audio")) {
                    Text(stringResource(R.string.edit_audio))
                }
            }
        }
        if (source == null) {
            Text(
                stringResource(R.string.audio_unavailable_on_this_device),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            val playing = state.playback.opened == source.identity && state.playback.isPlaying
            IconButton(onClick = actions.toggleAudio, modifier = Modifier.testTag("learn.play-audio")) {
                Icon(
                    if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                    contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            if (state.audio.hasSentence) {
                AudioModeMenu(state.audio.mode, actions)
            } else {
                Text(stringResource(R.string.phrase_audio), style = MaterialTheme.typography.bodyMedium)
            }
        }
        state.playback.errorMessage?.let {
            Text(
                localizedMessage(it).orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = AnswerColors.negative,
            )
        }
    }
}

@Composable
private fun AudioModeMenu(mode: PhraseAudioMode, actions: LearningSessionActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("learn.audio-mode")) {
            Text(
                stringResource(
                    if (mode == PhraseAudioMode.SELECTION) R.string.selected_word else R.string.whole_phrase,
                ),
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            PhraseAudioMode.entries.forEach { option ->
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (option == PhraseAudioMode.SELECTION) R.string.selected_word else R.string.whole_phrase,
                            ),
                        )
                    },
                    onClick = {
                        expanded = false
                        actions.setAudioMode(option)
                    },
                )
            }
        }
    }
}

/** A long saved passage must not push the answer off the screen, and what is shown has the phrase in it. */
@Composable
internal fun ContextQuote(
    entry: DictionaryEntryEntity,
    text: String,
    expanded: Boolean,
    actions: LearningSessionActions,
) {
    val selection = Utf16Range(entry.contextSelectionLocation ?: 0, entry.contextSelectionLength ?: 0)
    val folded = if (expanded) null else ContextSentenceExtractor.folded(text, selection)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            highlightedContext(folded?.text ?: text, folded?.selection ?: selection),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.testTag("learn.source-context"),
        )
        if (folded != null) {
            TextButton(onClick = actions.expandContext, modifier = Modifier.testTag("learn.context-more")) {
                Text(stringResource(R.string.show_the_whole_passage))
            }
        }
    }
}

/** Why the translation failed, and what helps: signing in, Premium or the button for another attempt below. */
@Composable
private fun ContextFailure(status: ContextualTranslationStatus.Failed, actions: LearningSessionActions) {
    if (status.needsSetup) {
        Text(
            stringResource(R.string.contextual_translation_needs_a_signed_in_account),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyMedium,
        )
        TranslationHelpButton("learn.translation-help", actions.openTranslationHelp)
        return
    }
    Text(
        localizedMessage(status.message) ?: status.message,
        color = AnswerColors.negative,
        style = MaterialTheme.typography.bodySmall,
    )
    if (status.needsPremium) PremiumOfferButton("learn.premium", onRetry = actions.translateContext)
}

@Composable
internal fun ContextTranslation(
    entry: DictionaryEntryEntity,
    state: LearningSessionUiState,
    actions: LearningSessionActions,
) {
    val status = state.contextStatus
    Column(
        Modifier.fillMaxWidth().background(
            MaterialTheme.colorScheme.surfaceVariant,
            RoundedCornerShape(16.dp),
        ).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(stringResource(R.string.meaning_in_context), style = MaterialTheme.typography.titleMedium)
        entry.contextTranslationText?.takeIf { it.isNotEmpty() }?.let {
            Text(
                stringResource(R.string.word_explanations),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            WordBreakdown(
                it,
                state.wordRows,
                state.words,
                WordBreakdownActions(actions.toggleWord, actions.retryWord, actions.openTranslationHelp),
                Modifier.testTag("learn.context-words"),
            )
        }
        entry.contextSelectedTranslationText?.takeIf { it.isNotEmpty() }?.let { candidate ->
            HorizontalDivider()
            Text(
                stringResource(R.string.overall_translation),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(candidate, modifier = Modifier.testTag("learn.context-translation"))
            if (candidate != entry.translationText) {
                OutlinedButton(
                    onClick = actions.useContextTranslation,
                    modifier = Modifier.testTag("learn.use-context-translation"),
                ) {
                    Text(stringResource(R.string.use_this_as_translation))
                }
            }
        }
        when (status) {
            ContextualTranslationStatus.TranslatingContext -> InlineProgress(
                stringResource(R.string.generating_context_translation),
            )
            is ContextualTranslationStatus.Failed -> ContextFailure(status, actions)
            ContextualTranslationStatus.Idle -> Unit
        }
        val incomplete = entry.contextTranslationText == null || entry.contextSelectedTranslationText == null
        val failure = status as? ContextualTranslationStatus.Failed
        val canGenerate = status != ContextualTranslationStatus.TranslatingContext &&
            failure?.needsSetup != true && failure?.needsPremium != true
        if (canGenerate && (incomplete || failure != null)) {
            OutlinedButton(onClick = actions.translateContext, modifier = Modifier.testTag("learn.generate-context")) {
                Text(stringResource(R.string.generate_context_translation))
            }
        }
    }
}
