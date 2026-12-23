package com.rubleuskia.foreignlanguagelearner.ui.tour

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import com.rubleuskia.foreignlanguagelearner.reader.LocalReaderAnchors
import com.rubleuskia.foreignlanguagelearner.reader.ReaderAnchorProvider
import com.rubleuskia.foreignlanguagelearner.ui.common.AnchorRegistry
import com.rubleuskia.foreignlanguagelearner.ui.common.LocalAnchorRegistry
import com.rubleuskia.foreignlanguagelearner.ui.common.anchor
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberAnchorRegistry
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingController
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingViewModel

/** The running tour of the enclosing reader, for the tips that must stay hidden while it runs. */
val LocalGuidedTour = staticCompositionLocalOf<GuidedTour?> { null }

/**
 * Owns the reader's tour (`@State tour` and `.environment(tour)` in `BookReaderView`): provides the anchor
 * registry the controls register in, starts the reader stage on the tutorial book, the selection stage after the
 * first tapped word once the reader stage is done, cancels the selection stage when the selection goes, and
 * draws the overlay over [content].
 */
@Composable
fun ReaderTourHost(
    isTutorialBook: Boolean,
    hasSelection: Boolean,
    modifier: Modifier = Modifier,
    controller: OnboardingController = hiltViewModel<OnboardingViewModel>(),
    registry: AnchorRegistry = rememberAnchorRegistry(),
    stepDelayMillis: Long = GuidedTour.STEP_DELAY_MILLIS,
    content: @Composable () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val onboarding by controller.state.collectAsStateWithLifecycle()
    val store = remember(controller) { ControllerTourStore(controller) }
    store.onboarding = onboarding
    val tour = remember(store, scope, stepDelayMillis) {
        GuidedTour(store, scope, stepDelayMillis, testingAllowed = { UiTestFixtures.allowsOnboarding })
    }
    LaunchedEffect(tour, registry) {
        snapshotFlow { registry.keys.toSet() }.collect { keys ->
            TourStep.entries.forEach { tour.register(it, it.anchorKey in keys) }
        }
    }
    val loaded = onboarding != null
    LaunchedEffect(tour, isTutorialBook, loaded) {
        if (isTutorialBook && loaded) tour.start(GuidedTour.Stage.READER)
    }
    LaunchedEffect(tour, hasSelection, isTutorialBook) {
        // The selection stage follows the reader stage: first tap a word, then learn the dock.
        if (hasSelection && isTutorialBook && tour.isCompleted(GuidedTour.Stage.READER)) {
            tour.start(GuidedTour.Stage.SELECTION)
        }
        if (!hasSelection && tour.stage == GuidedTour.Stage.SELECTION) tour.cancel()
    }
    DisposableEffect(tour) {
        onDispose { tour.cancel() }
    }
    val readerAnchors = remember { ReaderAnchorProvider { id -> Modifier.anchor(id) } }
    CompositionLocalProvider(
        LocalAnchorRegistry provides registry,
        LocalGuidedTour provides tour,
        LocalReaderAnchors provides readerAnchors,
    ) {
        Box(modifier.fillMaxSize()) {
            content()
            TourOverlay(tour, registry)
        }
    }
}

/** [TourStore] over an [OnboardingController]; the snapshot is refreshed by the host on every change. */
private class ControllerTourStore(private val controller: OnboardingController) : TourStore {
    override var onboarding: OnboardingSettings? = null

    override fun markCompleted(key: String) = controller.markCompleted(key)

    override fun skip() = controller.skip()
}
