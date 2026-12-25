package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.ui.common.BookProgressBar
import com.rubleuskia.foreignlanguagelearner.ui.common.ignoringTheSecondTap

/** The recall card of a round or the preview card of a new phrase (`questionView`). */
@Composable
fun LearningQuestionCard(state: LearningSessionUiState, entry: DictionaryEntryEntity, actions: LearningSessionActions) {
    val preview = state.preview
    val round = state.round
    var swipe by remember(state.presentationID) { mutableStateOf(SwipeProgress()) }
    Column(Modifier.fillMaxSize()) {
        ProgressHeader(state)
        Box(
            Modifier
                .weight(1f)
                .fillMaxWidth()
                // Revealing moves the card's rows, so a second tap could land on another one and hide the answer again.
                .ignoringTheSecondTap(state.shownHalf)
                // A tap gesture rather than `clickable`: the latter merges the card's semantics and hides its tags.
                .pointerInput(round != null && !state.revealed) {
                    if (round != null && !state.revealed) detectTapGestures { actions.reveal() }
                }
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
        ) {
            Column(
                Modifier
                    .fillMaxWidth()
                    .learningSwipe(
                        enabled = preview == null && state.revealed && round != null,
                        onProgress = { swipe = it },
                        onCommit = actions.commitAnswer,
                        onLeft = actions.recordAnswer,
                    )
                    .background(
                        if (swipe.isDragging) {
                            (if (swipe.isRight) AnswerColors.positive else AnswerColors.negative).copy(
                                alpha = SWIPE_TINT_ALPHA,
                            )
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        RoundedCornerShape(20.dp),
                    )
                    .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(20.dp))
                    .padding(24.dp)
                    .testTag("learn.card"),
                verticalArrangement = Arrangement.spacedBy(24.dp),
            ) {
                CardHeading(state, actions)
                if (swipe.isDragging) SwipeBadge(swipe.isRight)
                TranslationRow(entry, actions)
                if (state.revealed || preview != null) {
                    HorizontalDivider()
                    OriginalRow(entry)
                    AudioPanel(state, actions)
                    entry.contextText?.let { ContextQuote(entry, it, state.contextExpanded, actions) }
                    ContextTranslation(entry, state.contextStatus, actions)
                }
                if (preview == null && !state.revealed) HiddenHalf()
            }
        }
    }
}

@Composable
private fun ProgressHeader(state: LearningSessionUiState) {
    val preview = state.preview
    val round = state.round
    val (value, label) = when {
        preview != null -> preview.reviewedCount.toDouble() / maxOf(1, preview.selectedIDs.size) to
            stringResource(R.string.new_d_of_d, preview.reviewedCount + 1, preview.selectedIDs.size)
        round != null -> round.rightAttemptCount.toDouble() / maxOf(1, round.totalSelectedCount) to
            stringResource(R.string.d_of_d, round.rightAttemptCount, round.totalSelectedCount)
        else -> return
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.align(
                Alignment.CenterHorizontally,
            ).testTag(if (preview != null) "learn.preview-progress" else "learn.completed"),
        )
        BookProgressBar(value)
    }
}

@Composable
private fun CardHeading(state: LearningSessionUiState, actions: LearningSessionActions) {
    val preview = state.preview
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            when {
                preview != null -> Eyebrow(stringResource(R.string.new_phrase_remember_it), "learn.preview-label")
                !state.revealed -> {
                    Eyebrow(stringResource(R.string.recall_the_original), "learn.recall-prompt")
                    Text(
                        stringResource(R.string.how_is_this_said_in_the_book_say_it_to_yourself_then_press),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                else -> Eyebrow(stringResource(R.string.did_you_remember_it), "learn.prompt")
            }
            if (state.showsSwipeHint && preview == null && state.revealed) {
                Text(
                    "${stringResource(R.string.swipe_left_wrong)} · ${stringResource(R.string.swipe_right_right)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("learn.swipe-hint"),
                )
            }
        }
        if (preview != null) PreviewMenu(actions)
    }
}

@Composable
private fun Eyebrow(text: String, tag: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.testTag(tag),
    )
}

/** Moving a new phrase up a level and skipping it live in the "•••" menu. */
@Composable
private fun PreviewMenu(actions: LearningSessionActions) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("learn.preview-more")) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.move_to_next_level)) },
                onClick = {
                    expanded = false
                    actions.previewAction(LearningPreviewAction.MOVE_TO_NEXT_LEVEL)
                },
                modifier = Modifier.testTag("learn.preview-next-level"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.skip)) },
                onClick = {
                    expanded = false
                    actions.previewAction(LearningPreviewAction.SKIP)
                },
                modifier = Modifier.testTag("learn.preview-skip"),
            )
        }
    }
}

@Composable
private fun SwipeBadge(right: Boolean) {
    val tint = if (right) AnswerColors.positive else AnswerColors.negative
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(if (right) Icons.Filled.Check else Icons.Filled.Close, contentDescription = null, tint = tint)
        Text(
            stringResource(if (right) R.string.right else R.string.wrong),
            style = MaterialTheme.typography.titleMedium,
            color = tint,
            modifier = Modifier.padding(start = 6.dp),
        )
    }
}

@Composable
private fun TranslationRow(entry: DictionaryEntryEntity, actions: LearningSessionActions) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            entry.translationText.orEmpty(),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.weight(1f).clickable(onClick = actions.toggleRevealed).testTag("learn.translation"),
        )
        IconButton(onClick = actions.editTranslation, modifier = Modifier.testTag("learn.edit")) {
            Icon(Icons.Filled.Edit, contentDescription = stringResource(R.string.edit_translation))
        }
    }
}

@Composable
private fun OriginalRow(entry: DictionaryEntryEntity) {
    val clipboard = LocalClipboardManager.current
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(
            entry.text,
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.weight(1f).testTag("learn.original"),
        )
        IconButton(
            onClick = { clipboard.setText(AnnotatedString(entry.text)) },
            modifier = Modifier.testTag("learn.copy-original"),
        ) {
            Icon(Icons.Filled.ContentCopy, contentDescription = stringResource(R.string.copy_original))
        }
    }
}

/** The hidden half of the card: where the original will appear, and what to do meanwhile. */
@Composable
private fun HiddenHalf() {
    Box(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 110.dp)
            .background(MaterialTheme.colorScheme.primaryContainer, RoundedCornerShape(16.dp))
            .padding(16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            "?  " + stringResource(R.string.the_original_is_hidden_until_you_check),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}

internal const val SWIPE_TINT_ALPHA = 0.22f
