package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.OutlinedButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.reader.WholeWordsText

/** The one or two actions of a round: side by side below the card, or one under the other [beside] it. */
@Composable
internal fun ActionsBar(beside: Boolean, actions: List<@Composable (Modifier) -> Unit>) {
    if (beside) {
        Box(Modifier.width(SIDE_WIDTH).fillMaxHeight(), contentAlignment = Alignment.BottomCenter) {
            Column(
                Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) { actions.forEach { it(Modifier.fillMaxWidth()) } }
        }
    } else {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) { actions.forEach { it(Modifier.weight(1f)) } }
    }
}

/**
 * Equal-weight answers whose sides match the swipe directions: left is Wrong, right is Right. The screen keeps
 * this bar below the undo snackbar, so the bar never hides behind it.
 */
@Composable
internal fun LearningBottomActions(state: LearningSessionUiState, actions: LearningSessionActions, beside: Boolean) {
    val buttons: List<@Composable (Modifier) -> Unit> = when {
        state.preview != null -> listOf(
            {
                OutlinedButton(
                    onClick = { actions.previewAction(LearningPreviewAction.MARK_AS_KNOWN) },
                    modifier = it.testTag("learn.preview-known"),
                ) { WholeWordsText(stringResource(R.string.i_know_it)) }
            },
            {
                Button(
                    onClick = { actions.previewAction(LearningPreviewAction.START_LEARNING) },
                    modifier = it.testTag("learn.preview-learn"),
                ) { WholeWordsText(stringResource(R.string.learn)) }
            },
        )
        !state.revealed -> listOf(
            {
                Button(onClick = actions.reveal, modifier = it.heightIn(min = 56.dp).testTag("learn.check")) {
                    WholeWordsText(stringResource(R.string.check), style = semiBold())
                }
            },
        )
        else -> listOf(
            {
                AnswerButton(
                    stringResource(R.string.wrong),
                    positive = false,
                    "learn.wrong",
                    it,
                ) { actions.answer(false) }
            },
            {
                AnswerButton(
                    stringResource(R.string.right),
                    positive = true,
                    "learn.right",
                    it,
                ) { actions.answer(true) }
            },
        )
    }
    ActionsBar(beside, buttons)
}

private val SIDE_WIDTH = 280.dp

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
