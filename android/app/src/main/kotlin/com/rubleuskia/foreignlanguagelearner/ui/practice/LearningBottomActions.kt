package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.reader.WholeWordsText

/**
 * Equal-weight answers whose sides match the swipe directions: left is Wrong, right is Right. The screen keeps
 * this bar below the undo snackbar, so the bar never hides behind it.
 */
@Composable
fun LearningBottomActions(state: LearningSessionUiState, actions: LearningSessionActions) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when {
            state.preview != null -> {
                OutlinedButton(
                    onClick = { actions.previewAction(LearningPreviewAction.MARK_AS_KNOWN) },
                    modifier = Modifier.weight(1f).testTag("learn.preview-known"),
                ) { WholeWordsText(stringResource(R.string.i_know_it)) }
                Button(
                    onClick = { actions.previewAction(LearningPreviewAction.START_LEARNING) },
                    modifier = Modifier.weight(1f).testTag("learn.preview-learn"),
                ) { WholeWordsText(stringResource(R.string.learn)) }
            }
            !state.revealed -> Button(
                onClick = actions.reveal,
                modifier = Modifier.weight(1f).heightIn(min = 56.dp).testTag("learn.check"),
            ) {
                WholeWordsText(stringResource(R.string.check), style = semiBold())
            }
            else -> {
                AnswerButton(
                    stringResource(R.string.wrong),
                    positive = false,
                    "learn.wrong",
                    Modifier.weight(1f),
                ) { actions.answer(false) }
                AnswerButton(
                    stringResource(R.string.right),
                    positive = true,
                    "learn.right",
                    Modifier.weight(1f),
                ) { actions.answer(true) }
            }
        }
    }
}

@Composable
private fun AnswerButton(title: String, positive: Boolean, tag: String, modifier: Modifier, onClick: () -> Unit) {
    val tint = if (positive) AnswerColors.positive else AnswerColors.negative
    OutlinedButton(onClick = onClick, modifier = modifier.heightIn(min = 56.dp).testTag(tag)) {
        Icon(if (positive) Icons.Filled.Check else Icons.Filled.Close, contentDescription = null, tint = tint)
        WholeWordsText(title, Modifier.padding(start = 6.dp), style = semiBold(), color = tint)
    }
}

@Composable
private fun semiBold(): TextStyle = LocalTextStyle.current.copy(fontWeight = FontWeight.SemiBold)
