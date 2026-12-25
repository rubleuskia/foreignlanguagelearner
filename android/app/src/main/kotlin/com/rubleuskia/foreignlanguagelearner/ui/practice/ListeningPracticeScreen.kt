package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningCard
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.common.BookProgressBar
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage

/** Listening practice (`ListeningPracticeView.swift`): `Route.Listening`. */
@Composable
fun ListeningPracticeScreen(navController: NavController, viewModel: ListeningPracticeViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    ListeningPracticeContent(
        state,
        ListeningActions(
            play = viewModel::play,
            choose = viewModel::choose,
            retry = viewModel::retry,
            advance = viewModel::advance,
            close = { navController.closePage() },
        ),
    )
}

@Composable
fun ListeningPracticeContent(state: ListeningUiState, actions: ListeningActions) {
    Box(Modifier.fillMaxSize().testTag("listening.screen")) {
        when {
            !state.prepared -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            state.isEmpty -> NothingToListen(actions)
            state.isFinished -> Finished(state, actions)
            else -> Question(state, actions)
        }
    }
}

@Composable
private fun NothingToListen(actions: ListeningActions) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(stringResource(R.string.nothing_to_listen_to), style = MaterialTheme.typography.headlineSmall)
        Text(
            stringResource(R.string.no_dictionary_phrases_with_available_audio_and_a_saved),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )
        Button(onClick = actions.close) { Text(stringResource(R.string.close)) }
    }
}

@Composable
private fun Question(state: ListeningUiState, actions: ListeningActions) {
    val card = state.card ?: return
    Column(Modifier.fillMaxSize()) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                stringResource(R.string.d_of_d, state.index + 1, state.cards.size),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.align(Alignment.CenterHorizontally).testTag("listening.progress"),
            )
            BookProgressBar(state.index.toDouble() / state.cards.size)
        }
        Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp)) {
            Text(
                stringResource(R.string.by_ear).uppercase(),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
            PlayRow(state, card, actions)
            Text(
                stringResource(R.string.what_does_the_phrase_mean),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 24.dp),
            )
            Options(state, actions)
        }
        if (state.selected != null) {
            Button(
                onClick = actions.advance,
                modifier = Modifier.fillMaxWidth().padding(
                    horizontal = 24.dp,
                    vertical = 12.dp,
                ).testTag("listening.next"),
            ) { Text(stringResource(if (state.isLast) R.string.finish else R.string.next)) }
        }
    }
}

/** The big play button; the phrase itself stays hidden until an answer is chosen. */
@Composable
private fun PlayRow(state: ListeningUiState, card: ListeningCard, actions: ListeningActions) {
    Row(
        Modifier.padding(top = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        val playing = state.playback.opened == card.audio.identity && state.playback.isPlaying
        IconButton(
            onClick = actions.play,
            modifier = Modifier.size(
                72.dp,
            ).background(MaterialTheme.colorScheme.primary, CircleShape).testTag("listening.play"),
        ) {
            Icon(
                if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
                tint = MaterialTheme.colorScheme.onPrimary,
            )
        }
        if (state.selected != null) {
            Text(
                card.phrase,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.testTag("listening.phrase"),
            )
        } else {
            Text(stringResource(R.string.listen_and_choose_the_meaning), style = MaterialTheme.typography.bodyLarge)
        }
    }
    state.playback.errorMessage?.let {
        Text(
            localizedMessage(it).orEmpty(),
            style = MaterialTheme.typography.bodyMedium,
            color = AnswerColors.negative,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

/** The choices, or the progress and the offline note while there are none; then the verdict. */
@Composable
private fun Options(state: ListeningUiState, actions: ListeningActions) {
    if (state.loading) CircularProgressIndicator(Modifier.padding(top = 16.dp))
    if (state.unavailable) {
        Column(Modifier.padding(top = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                stringResource(R.string.save_a_few_more_translated_phrases_to_listen_offline_or_set),
                color = AnswerColors.negative,
            )
            Row {
                TextButton(onClick = actions.retry) { Text(stringResource(R.string.retry)) }
                TextButton(onClick = actions.advance, modifier = Modifier.testTag("listening.skip")) {
                    Text(stringResource(R.string.skip))
                }
            }
        }
    }
    Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        state.options.forEach { option -> OptionButton(option, state, actions) }
    }
    state.answeredRight?.let { right ->
        Text(
            stringResource(
                if (right) R.string.right else R.string.the_phrase_comes_back_at_the_start_of_your_next_repeat,
            ),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(top = 14.dp).testTag("listening.result"),
        )
    }
}

/** Warm answer colours with a word and a mark, never colour alone. */
@Composable
private fun OptionButton(option: String, state: ListeningUiState, actions: ListeningActions) {
    val isCorrect = state.selected != null && option == state.correct
    val isWrongChoice = state.selected == option && option != state.correct
    val tint = when {
        isCorrect -> AnswerColors.positive
        isWrongChoice -> AnswerColors.negative
        else -> MaterialTheme.colorScheme.onSurface
    }
    val fill = when {
        isCorrect -> AnswerColors.positive.copy(alpha = OPTION_FILL_ALPHA)
        isWrongChoice -> AnswerColors.negative.copy(alpha = OPTION_FILL_ALPHA)
        else -> Color.Transparent
    }
    Row(
        Modifier
            .fillMaxWidth()
            .background(fill, RoundedCornerShape(16.dp))
            .border(
                1.dp,
                if (isCorrect || isWrongChoice) tint else MaterialTheme.colorScheme.outlineVariant,
                RoundedCornerShape(16.dp),
            )
            .clickable(enabled = state.selected == null) { actions.choose(option) }
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("listening.option"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(option, color = tint, modifier = Modifier.weight(1f))
        if (isCorrect) {
            Icon(Icons.Filled.Check, contentDescription = stringResource(R.string.correct_answer), tint = tint)
        } else if (isWrongChoice) {
            Text(stringResource(R.string.your_answer), style = MaterialTheme.typography.labelSmall, color = tint)
        }
    }
}

@Composable
private fun Finished(state: ListeningUiState, actions: ListeningActions) {
    Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(
            stringResource(R.string.listening_practice_complete).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            stringResource(R.string.d_of_d_understood_by_ear, state.rightCount, state.cards.size),
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.testTag("listening.summary"),
        )
        Text(
            stringResource(
                if (state.rightCount == state.cards.size) {
                    R.string.phrase_levels_are_unchanged
                } else {
                    R.string.phrases_you_missed_open_your_next_repeat_phrase_levels_are
                },
            ),
        )
        Box(Modifier.weight(1f))
        Button(onClick = actions.close, modifier = Modifier.fillMaxWidth().testTag("listening.finish")) {
            Text(stringResource(R.string.finish))
        }
    }
}

internal const val OPTION_FILL_ALPHA = 0.12f
