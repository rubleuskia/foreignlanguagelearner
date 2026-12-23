package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReaderUiState
import com.rubleuskia.foreignlanguagelearner.ui.reader.ReadingMode
import com.rubleuskia.foreignlanguagelearner.ui.tour.LocalGuidedTour

/**
 * The reader's tip above the text (the top inset of `BookReaderView`): "Your first phrase" until playback has
 * started on a timed chapter, "Read along with audio" after that. Hidden while a selection is open, while the
 * tour runs and on the tutorial book, which the tour covers.
 */
@Composable
fun ReaderOnboardingTip(
    state: ReaderUiState,
    selecting: Boolean,
    isTutorialBook: Boolean,
    modifier: Modifier = Modifier,
) {
    var showAudioTip by remember { mutableStateOf(false) }
    LaunchedEffect(state.playback.activeTrackID) { showAudioTip = false }
    LaunchedEffect(state.playback.wantsToPlay, state.mode) {
        if (state.playback.wantsToPlay && state.mode == ReadingMode.TRACK) showAudioTip = true
    }
    val tourRunning = LocalGuidedTour.current?.isRunning == true
    val step = if (showAudioTip) OnboardingStep.SYNCHRONIZATION else OnboardingStep.READING
    OnboardingTip(
        step = step,
        modifier = modifier,
        allowed = state.hasText && !selecting && !tourRunning && !isTutorialBook,
    )
}
