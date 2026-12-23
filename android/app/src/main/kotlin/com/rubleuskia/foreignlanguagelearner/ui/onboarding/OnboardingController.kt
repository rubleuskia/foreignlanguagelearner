package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.di.ProfileServices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What a tip or the tour reads and writes: the profile's onboarding settings (null until the store has answered,
 * so nothing flashes before the stored state is known) and the three ways to make progress. The view model is
 * the app's implementation; Compose tests pass a fake.
 */
interface OnboardingController {
    val state: StateFlow<OnboardingSettings?>

    /** "Got it" on a tip, or the end of a tour stage: records [key] (`OnboardingStep.key`, `GuidedTour.Stage.key`). */
    fun markCompleted(key: String)

    /** "Skip tutorial": ends every tip and the tour for this profile. */
    fun skip()
}

/** [OnboardingController] over the active profile's [ProfileSettings]; also the Settings switches behind the tips. */
@HiltViewModel
class OnboardingViewModel @Inject constructor(
    private val services: ProfileServices,
) : ViewModel(), OnboardingController {
    private val settings: ProfileSettings get() = services.entry.settings()

    override val state: StateFlow<OnboardingSettings?> = settings.onboarding
        .map<OnboardingSettings, OnboardingSettings?> { it }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), null)

    override fun markCompleted(key: String) {
        viewModelScope.launch { settings.markOnboardingCompleted(key) }
    }

    override fun skip() {
        viewModelScope.launch { settings.setOnboardingSkipped(true) }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
    }
}
