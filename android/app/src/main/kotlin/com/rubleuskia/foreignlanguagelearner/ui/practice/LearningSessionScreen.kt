package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.UndoSnackbar
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import com.rubleuskia.foreignlanguagelearner.ui.dictionary.shortDuration
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingViewModel

/** The practice round (`LearningSessionView.swift`): `Route.Practice(resume)`. */
@Composable
fun LearningSessionScreen(navController: NavController, viewModel: LearningSessionViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LearningSessionContent(
        state,
        rememberLearningSessionActions(viewModel, navController),
        onboarding = hiltViewModel<OnboardingViewModel>(),
    )
}

/** The stateless screen: the tests drive it with a recorded set of actions and an in-memory [onboarding]. */
@Composable
fun LearningSessionContent(
    state: LearningSessionUiState,
    actions: LearningSessionActions,
    onboarding: OnboardingController,
) {
    // Progress is saved after every answer; the system Back still asks, because it is easy to hit by accident.
    BackHandler(enabled = state.interceptsBack) { actions.requestLeave() }
    // The scaffold keeps the undo snackbar above the answer bar instead of over it.
    Scaffold(
        modifier = Modifier.fillMaxSize().testTag("practice.screen"),
        bottomBar = { SessionBottomBar(state, actions) },
        snackbarHost = {
            state.pendingUndo?.let { pending ->
                UndoSnackbar("learn.undo", actions.undo) {
                    Text(answerStatus(pending), modifier = Modifier.testTag("learn.answer-status"))
                }
            }
        },
    ) { padding -> PhaseContent(state, actions, onboarding, Modifier.fillMaxSize().padding(padding)) }
    if (state.confirmLeave) LeaveDialog(actions)
    state.translationDraft?.let { draft -> TranslationEditor(draft, state, actions) }
    MessageAlert(stringResource(R.string.could_not_save_progress), state.error, actions.clearError)
}

@Composable
private fun PhaseContent(
    state: LearningSessionUiState,
    actions: LearningSessionActions,
    onboarding: OnboardingController,
    modifier: Modifier,
) {
    Box(modifier) {
        when (val phase = state.phase) {
            LearningPhase.Loading -> CircularProgressIndicator(Modifier.align(Alignment.Center))
            is LearningPhase.Start -> RoundStartSheet(
                phase,
                onSelection = actions.setSelection,
                onIncludeResting = actions.setIncludeResting,
                onStart = actions.start,
                onResume = actions.resume,
                onSettings = actions.openSettings,
                onboarding = onboarding,
            )
            is LearningPhase.Preview, is LearningPhase.Round -> state.current?.let { LearningQuestionCard(state, it, actions) }
                ?: CircularProgressIndicator(Modifier.align(Alignment.Center))
            is LearningPhase.Complete -> state.completion?.let { LearningCompletionView(it, actions) }
            is LearningPhase.Empty -> EmptyRound(phase.recoveryMessage, actions)
        }
    }
}

@Composable
private fun SessionBottomBar(state: LearningSessionUiState, actions: LearningSessionActions) {
    // One bar for each card and one for the summary: "Done" takes the place of "Right" of the last card.
    Box(Modifier.ignoringTheSecondTap(state.presentationID ?: state.phase::class)) {
        when (state.phase) {
            is LearningPhase.Preview, is LearningPhase.Round -> if (state.current != null) {
                LearningBottomActions(state, actions)
            }
            is LearningPhase.Complete -> state.completion?.let { LearningCompletionActions(it, actions) }
            else -> Unit
        }
    }
}

/**
 * The second tap of a double tap belongs to the button it began on, not to the one that has just taken its place:
 * after [shown] changes, touches are dropped for as long as the system waits for a second tap. Counted in frames the
 * user could see, whatever the animation scale.
 */
@Composable
private fun Modifier.ignoringTheSecondTap(shown: Any): Modifier {
    val window = LocalViewConfiguration.current.doubleTapTimeoutMillis
    var settled by remember(shown) { mutableStateOf(false) }
    LaunchedEffect(shown) {
        val start = withFrameMillis { it }
        while (withFrameMillis { it } - start < window) Unit
        settled = true
    }
    return pointerInput(shown) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            if (settled) return@awaitEachGesture
            down.consume()
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
                event.changes.forEach { it.consume() }
            } while (event.changes.any { it.pressed })
        }
    }
}

/** What the answer did to the phrase: the level it moved to and when it comes back. */
@Composable
private fun answerStatus(pending: PendingUndo): String {
    val parts = ArrayList<String>()
    parts.add(stringResource(if (pending.right) R.string.right else R.string.wrong))
    parts.add(
        if (pending.savedLevel == pending.previousLevel) {
            stringResource(R.string.level_d_71b635ba, pending.savedLevel)
        } else {
            stringResource(R.string.level_d_d, pending.previousLevel, pending.savedLevel)
        },
    )
    pending.waitSeconds?.let { parts.add(stringResource(R.string.repeat_in_7851a22f, shortDuration(it))) }
    return parts.joinToString(" · ")
}

@Composable
private fun EmptyRound(recoveryMessage: String?, actions: LearningSessionActions) {
    Column(
        Modifier.fillMaxSize().padding(24.dp).testTag("learn.empty"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.nothing_to_repeat_now), style = MaterialTheme.typography.headlineSmall)
        Text(
            recoveryMessage?.let { localizedMessage(it) }
                ?: stringResource(R.string.every_phrase_is_resting_come_back_later_or_add_resting),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp, bottom = 16.dp),
        )
        Button(
            onClick = actions.close,
            modifier = Modifier.testTag("learn.close"),
        ) { Text(stringResource(R.string.close)) }
    }
}

@Composable
private fun LeaveDialog(actions: LearningSessionActions) {
    AlertDialog(
        onDismissRequest = actions.cancelLeave,
        title = { Text(stringResource(R.string.android_leave_the_round)) },
        text = { Text(stringResource(R.string.android_leave_the_round_message)) },
        confirmButton = {
            TextButton(
                onClick = {
                    actions.cancelLeave()
                    actions.close()
                },
                modifier = Modifier.testTag("learn.leave"),
            ) { Text(stringResource(R.string.android_leave)) }
        },
        dismissButton = {
            TextButton(onClick = actions.cancelLeave, modifier = Modifier.testTag("learn.stay")) {
                Text(stringResource(R.string.android_stay))
            }
        },
    )
}

/** Keep keystrokes local: the card resolves audio when its state updates (`LearningTranslationEditor`). */
@Composable
private fun TranslationEditor(draft: String, state: LearningSessionUiState, actions: LearningSessionActions) {
    AlertDialog(
        onDismissRequest = actions.cancelTranslationEdit,
        title = { Text(stringResource(R.string.edit_translation)) },
        text = {
            Column {
                Text(stringResource(R.string.original), style = MaterialTheme.typography.labelMedium)
                Text(state.current?.text.orEmpty(), modifier = Modifier.padding(bottom = 12.dp))
                val translation = rememberFieldText(draft, actions.setTranslationDraft)
                OutlinedTextField(
                    value = translation.text,
                    onValueChange = translation::edit,
                    label = { Text(stringResource(R.string.russian_translation)) },
                    modifier = Modifier.fillMaxWidth().testTag("learn.translation-editor"),
                )
            }
        },
        confirmButton = {
            TextButton(
                onClick = actions.saveTranslation,
                enabled = draft.isNotBlank(),
                modifier = Modifier.testTag("learn.save-translation"),
            ) {
                Text(stringResource(R.string.save))
            }
        },
        dismissButton = {
            TextButton(
                onClick = actions.cancelTranslationEdit,
            ) { Text(stringResource(R.string.cancel)) }
        },
    )
}
