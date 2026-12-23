package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import com.rubleuskia.foreignlanguagelearner.data.settings.OnboardingSettings
import com.rubleuskia.foreignlanguagelearner.ui.tour.TourStore
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

/** An in-memory [OnboardingController] and [TourStore]: what the profile DataStore does in the app. */
class FakeOnboardingController(initial: OnboardingSettings? = OnboardingSettings()) : OnboardingController, TourStore {
    val settings = MutableStateFlow(initial)
    override val state: StateFlow<OnboardingSettings?> get() = settings
    override val onboarding: OnboardingSettings? get() = settings.value
    val completed: Set<String> get() = settings.value?.completed.orEmpty()

    override fun markCompleted(key: String) {
        settings.update { it?.copy(completed = it.completed + key) }
    }

    override fun skip() {
        settings.update { it?.copy(skipped = true) }
    }

    fun reset() {
        settings.update { it?.copy(completed = emptySet(), skipped = false, generation = it.generation + 1) }
    }
}
