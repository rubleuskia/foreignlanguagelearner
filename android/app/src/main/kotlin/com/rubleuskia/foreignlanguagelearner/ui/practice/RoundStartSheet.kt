package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.data.learning.RoundStartSummary
import com.rubleuskia.foreignlanguagelearner.ui.common.PrimaryAction
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingTip
import kotlin.math.ceil

/** A short page in place of the old setup form: usually one tap on Start is enough (`RoundStartSheet.swift`). */
@Composable
fun RoundStartSheet(
    start: LearningPhase.Start,
    onSelection: (LearningRoundSelection) -> Unit,
    onIncludeResting: (Boolean) -> Unit,
    onStart: () -> Unit,
    onResume: () -> Unit,
    onSettings: () -> Unit,
    onboarding: OnboardingController,
    modifier: Modifier = Modifier,
) {
    val summary = start.summary
    Column(
        modifier.fillMaxWidth().verticalScroll(
            rememberScrollState(),
        ).padding(horizontal = 24.dp, vertical = 8.dp).testTag("practice.start"),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(stringResource(R.string.repetition), style = MaterialTheme.typography.headlineLarge)
            Text(
                summaryText(summary),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("practice.ready-count"),
            )
        }
        // "Practise your phrases", under the heading as on iOS; only once the language has phrases.
        OnboardingTip(OnboardingStep.PRACTICE, allowed = summary?.hasEntries == true, controller = onboarding)
        summary?.unfinished?.let { unfinished ->
            Row(
                Modifier
                    .fillMaxWidth()
                    .border(1.dp, MaterialTheme.colorScheme.primary, RoundedCornerShape(14.dp))
                    .clickable(onClick = onResume)
                    .padding(horizontal = 14.dp, vertical = 10.dp)
                    .heightIn(min = 56.dp)
                    .testTag("learn.resume"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(stringResource(R.string.unfinished_round))
                    Text(
                        stringResource(
                            R.string.d_of_d_answered,
                            unfinished.rightAttemptCount,
                            unfinished.totalSelectedCount,
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    stringResource(R.string.continue_),
                    fontWeight = FontWeight.SemiBold,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.how_many_phrases),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("learn.size")) {
                LearningRoundSelection.entries.forEachIndexed { index, option ->
                    SegmentedButton(
                        selected = option == start.selection,
                        onClick = { onSelection(option) },
                        shape = SegmentedButtonDefaults.itemShape(index, LearningRoundSelection.entries.size),
                        modifier = Modifier.testTag("learn.size.${option.rawValue}"),
                    ) {
                        Text(
                            if (option == LearningRoundSelection.ALL) {
                                stringResource(R.string.all_d, summary?.availableCount ?: 0)
                            } else {
                                option.title
                            },
                        )
                    }
                }
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .toggleable(value = start.includeResting, role = Role.Switch, onValueChange = onIncludeResting)
                .padding(vertical = 4.dp)
                .testTag("learn.ignore-cooldown"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.add_resting_phrases))
                Text(
                    restingCaption(summary),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = start.includeResting, onCheckedChange = null)
        }
        val roundCount = summary?.roundCount ?: 0
        PrimaryAction(
            if (roundCount > 0) stringResource(R.string.start_d, roundCount) else stringResource(R.string.start_round),
            onStart,
            Modifier.testTag("learn.start"),
            enabled = roundCount > 0 && summary != null,
        )
        if (summary != null && roundCount == 0) {
            Text(
                stringResource(
                    if (summary.hasLearningEligible) {
                        R.string.every_phrase_is_resting_turn_on_add_resting_phrases_to
                    } else {
                        R.string.phrases_join_practice_once_they_have_a_translation
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TextButton(onClick = onSettings, modifier = Modifier.testTag("practice.settings")) {
            Text(stringResource(R.string.repeat_intervals))
        }
    }
}

@Composable
private fun summaryText(summary: RoundStartSummary?): String {
    if (summary == null || summary.readyCount == 0) return stringResource(R.string.no_phrases_are_due_right_now)
    return stringResource(
        R.string.d_ready_d_new,
        summary.readyCount,
        summary.newCount,
        roundEstimate(summary.roundCount),
    )
}

/** About twenty seconds per card, rounded up to whole minutes (`RoundEstimate.text`). */
@Composable
fun roundEstimate(count: Int): String =
    stringResource(R.string.about_d_min, maxOf(1, ceil(count * SECONDS_PER_CARD / SECONDS_PER_MINUTE).toInt()))

@Composable
private fun restingCaption(summary: RoundStartSummary?): String {
    val resting = summary?.restingCount ?: 0
    return if (resting > 0) {
        stringResource(R.string.d_more_whose_repeat_time_has_not_come, resting)
    } else {
        stringResource(R.string.no_resting_phrases)
    }
}

private const val SECONDS_PER_CARD = 20.0
private const val SECONDS_PER_MINUTE = 60.0
