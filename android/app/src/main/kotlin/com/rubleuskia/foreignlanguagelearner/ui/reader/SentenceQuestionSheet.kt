package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionLimits
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOfferButton

/**
 * "Ask about the sentence" (`docs/PARALLEL_TEXT.md` §3): the sentence card with Listen/Pause, the selected phrase,
 * the question chips, the free question with "Send", the answer (or "Thinking…", or the error with "Retry"; a
 * spent quota has no retry, a missing setup links to "How to get translations"), the footer with the day's quota,
 * and "Add to Dictionary with audio" and "Save answer".
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SentenceQuestionSheet(questions: SentenceQuestionActions, onOpenTranslationHelp: () -> Unit) {
    val current by questions.state.collectAsStateWithLifecycle()
    val state = current ?: return
    // Without the half-height stop: the sheet would fall back to it when the answer changes its height or the keyboard opens.
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(
        onDismissRequest = questions::close,
        sheetState = sheet,
        modifier = Modifier.testTag("ask.sheet"),
    ) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Text(stringResource(R.string.ask_about_the_sentence), style = MaterialTheme.typography.titleMedium)
            SentenceCard(state, questions::listen)
            state.selectedText?.let { selected ->
                Text(
                    stringResource(R.string.selected_, selected),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.testTag("ask.selected"),
                )
            }
            QuestionChips(state, questions)
            FreeQuestion(state, questions)
            Column(Modifier.keepsAnswerInView(state), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                Answer(state, questions::retry, onOpenTranslationHelp)
            }
            localizedMessage(state.errorMessage)?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }
            Row(Modifier.fillMaxWidth().padding(bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = questions::addToDictionary,
                    enabled = !state.inDictionary && !state.adding,
                    modifier = Modifier.weight(1f).testTag("ask.add"),
                ) {
                    Text(
                        stringResource(
                            if (state.inDictionary) R.string.in_dictionary else R.string.add_to_dictionary_with_audio,
                        ),
                    )
                }
                OutlinedButton(
                    onClick = questions::saveAnswer,
                    enabled = state.answer != null && !state.saving && !state.answerSaved,
                    modifier = Modifier.testTag("ask.save-answer"),
                ) {
                    Text(stringResource(if (state.answerSaved) R.string.answer_saved else R.string.save_answer))
                }
            }
        }
    }
}

/** The answer comes below the field: with the keyboard up it would stay out of sight until the sheet is scrolled. */
@Composable
private fun Modifier.keepsAnswerInView(state: SentenceQuestionActions.State): Modifier {
    val position = remember { BringIntoViewRequester() }
    LaunchedEffect(state.status, state.answer) {
        if (state.status != SentenceQuestionActions.Status.IDLE) position.bringIntoView()
    }
    return bringIntoViewRequester(position)
}

@Composable
private fun SentenceCard(state: SentenceQuestionActions.State, onListen: () -> Unit) {
    Card(Modifier.fillMaxWidth().testTag("ask.sentence")) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(state.sentence.text, style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Serif))
            state.audio?.let { audio ->
                TextButton(onClick = onListen, modifier = Modifier.testTag("ask.listen")) {
                    Icon(if (audio.isPlaying) Icons.Filled.Pause else Icons.Filled.VolumeUp, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(if (audio.isPlaying) R.string.pause else R.string.listen))
                }
            }
        }
    }
}

@Composable
private fun QuestionChips(state: SentenceQuestionActions.State, questions: SentenceQuestionActions) {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val chips = listOf(
            SentenceQuestionKind.WHY_THIS_FORM to R.string.why_this_form,
            SentenceQuestionKind.GRAMMAR to R.string.grammar,
            SentenceQuestionKind.OTHER_MEANINGS to R.string.other_meanings,
            SentenceQuestionKind.SIMPLER to R.string.say_it_simpler,
        )
        for ((kind, resource) in chips) {
            if (kind == SentenceQuestionKind.WHY_THIS_FORM && !state.hasSelection) continue
            val label = stringResource(resource)
            AssistChip(
                onClick = { questions.ask(kind, label) },
                label = { Text(label) },
                enabled = state.canAsk && (!kind.needsSelection || state.hasSelection),
                modifier = Modifier.testTag("ask.chip.${kind.rawValue}"),
            )
        }
    }
}

@Composable
private fun FreeQuestion(state: SentenceQuestionActions.State, questions: SentenceQuestionActions) {
    val send = stringResource(R.string.send)
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        val question = rememberFieldText(state.question, questions::setQuestion)
        OutlinedTextField(
            value = question.text,
            onValueChange = { question.edit(it.take(SentenceQuestionLimits.MAXIMUM_QUESTION_UTF16)) },
            label = { Text(stringResource(R.string.your_question_about_this_sentence)) },
            modifier = Modifier.weight(1f).testTag("ask.question"),
            maxLines = 3,
        )
        Button(
            onClick = { questions.askCustom(state.question) },
            enabled = state.canAsk && state.question.isNotBlank(),
            modifier = Modifier.testTag("ask.send"),
        ) {
            Text(send)
        }
    }
}

/**
 * `SentenceQuestionView` on iOS: no "Retry" once the day's questions are spent; instead the setup link when signing in
 * or the setting helps, and Premium when the free requests are used up. Only an answer says who gave it.
 */
@Composable
internal fun Answer(state: SentenceQuestionActions.State, onRetry: () -> Unit, onOpenTranslationHelp: () -> Unit) {
    when (state.status) {
        SentenceQuestionActions.Status.IDLE -> Unit
        SentenceQuestionActions.Status.THINKING ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.padding(2.dp).testTag("ask.progress"))
                Text(stringResource(R.string.thinking), style = MaterialTheme.typography.bodyMedium)
            }
        SentenceQuestionActions.Status.READY -> Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(
                state.answer.orEmpty(),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.testTag("ask.answer"),
            )
            Footer(state)
        }
        SentenceQuestionActions.Status.FAILED -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                localizedMessage(state.failureMessage).orEmpty(),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("ask.error"),
            )
            when {
                state.failureCode?.needsSetup == true -> TextButton(
                    onClick = onOpenTranslationHelp,
                    modifier = Modifier.testTag("ask.translation-settings"),
                ) {
                    Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.how_to_get_translations))
                }
                state.failureCode?.needsPremium == true -> PremiumOfferButton("ask.premium", onRetry = onRetry)
                state.failureCode?.allowsRetry != false && state.asked != null -> TextButton(
                    onClick = onRetry,
                    modifier = Modifier.testTag("ask.retry"),
                ) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
    }
}

/** One text, so that a screen reader and a narrow screen keep it together. */
@Composable
private fun Footer(state: SentenceQuestionActions.State) {
    val quota = state.quota
    val text = stringResource(R.string.answered_by_the_app_server) +
        if (quota != null) " · " + stringResource(R.string.d_of_d_questions_left_today, quota.remaining, quota.limit) else ""
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag("ask.footer"),
    )
}
