package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.learning.NextReview
import com.rubleuskia.foreignlanguagelearner.reader.WholeWordsText
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.shortDuration

/** The result in one sentence, when to come back, then what to return to and what moved up (`completionView`). */
@Composable
fun LearningCompletionView(summary: CompletionSummary, actions: LearningSessionActions) {
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp).testTag("learn.completion"),
        ) {
            Text(
                stringResource(
                    when {
                        summary.isPreviewOnly -> R.string.preview_complete
                        summary.hadSkips -> R.string.round_finished
                        else -> R.string.round_complete
                    },
                ),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                if (summary.isPreviewOnly) {
                    stringResource(R.string.no_phrases_selected_for_learning_your_level_changes_have)
                } else {
                    stringResource(R.string.d_of_d_remembered_on_the_first_try, summary.firstTry, summary.total)
                },
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.padding(top = 8.dp).testTag("learn.completion.summary"),
            )
            Text(
                nextReviewText(summary),
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 10.dp).testTag("learn.completion.next"),
            )
            if (summary.again.isNotEmpty()) {
                CompletionSection(stringResource(R.string.back_to_these_d, summary.again.size), summary.again, actions)
            }
            if (summary.progressed.isNotEmpty()) {
                CompletionSection(
                    stringResource(R.string.moved_on_d, summary.progressed.size),
                    summary.progressed,
                    actions,
                )
            }
        }
    }
}

/** "5 more phrases" and Done, in the bottom bar of the screen. */
@Composable
internal fun LearningCompletionActions(summary: CompletionSummary, actions: LearningSessionActions, beside: Boolean) {
    ActionsBar(
        beside,
        listOf(
            {
                OutlinedButton(
                    onClick = actions.startMore,
                    enabled = summary.canStartMore,
                    modifier = it.testTag("learn.more"),
                ) { WholeWordsText(stringResource(R.string.n_5_more_phrases)) }
            },
            {
                Button(onClick = actions.close, modifier = it.testTag("learn.finish")) {
                    WholeWordsText(stringResource(R.string.done))
                }
            },
        ),
    )
}

@Composable
private fun nextReviewText(summary: CompletionSummary): String {
    val duration = if (summary.isPreviewOnly) "" else stringResource(R.string.d_min_22085be8, summary.minutes)
    return duration + when (val next = summary.nextReview) {
        is NextReview.ReadyNow -> stringResource(R.string.d_more_phrases_are_ready_now, next.count)
        is NextReview.In -> stringResource(R.string.next_repeat_in, shortDuration(next.seconds))
        NextReview.SaveMore -> stringResource(R.string.save_new_phrases_while_reading_to_keep_practising)
    }
}

@Composable
private fun CompletionSection(title: String, rows: List<CompletionRow>, actions: LearningSessionActions) {
    Column(Modifier.padding(top = 26.dp)) {
        Text(
            title.uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(bottom = 6.dp),
        )
        rows.forEach { row ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .clickable { actions.openEntry(row.entry) }
                    .heightIn(min = 56.dp)
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(
                        row.entry.text,
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.testTag("learn.completion.original"),
                    )
                    Text(
                        row.entry.translationText.orEmpty(),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("learn.completion.translation"),
                    )
                }
                row.previousLevel?.let { previous ->
                    val level = row.entry.learningLevel
                    Text(
                        "$previous → $level",
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            previous == level -> MaterialTheme.colorScheme.onSurfaceVariant
                            level > previous -> AnswerColors.positive
                            else -> AnswerColors.negative
                        },
                        modifier = Modifier.testTag("learn.completion.level-transition"),
                    )
                }
            }
            HorizontalDivider()
        }
    }
}
