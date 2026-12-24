package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.vocabulary.SourceLanguage
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * The onboarding tips and the first-run tour (`OnboardingPreferences` and `GuidedTour.Stage.key` on iOS). The
 * `onboarding.*` keys are profile-scoped on iOS too (`ProfileStorage.prefixes`), so they live in the profile store.
 */
data class OnboardingSettings(
    /** "Show tips" in Settings (`onboarding.enabled`). */
    val enabled: Boolean = true,
    /** "Skip tutorial" on any tip or tour step (`onboarding.skipped`). */
    val skipped: Boolean = false,
    /** Bumped by "Reset tips" so the screens already open show their tips again (`onboarding.generation`). */
    val generation: Int = 0,
    /** The completed tips and tour stages: the `onboarding.v1.*` and `onboarding.tour.*` keys that are true. */
    val completed: Set<String> = emptySet(),
) {
    /** Whether tips and the tour may appear at all. */
    val allowsTips: Boolean get() = enabled && !skipped

    fun isCompleted(key: String): Boolean = key in completed
}

/**
 * Settings that belong to one profile (`source-language.*`, `learning.*`, `onboarding.*` on iOS),
 * stored in `ProfileDefaults.preferences_pb` inside the profile's own root so they move with the guest's data.
 * The typed accessors arrive with the features that need them.
 */
class ProfileSettings(val store: DataStore<Preferences>) {
    val onboarding: Flow<OnboardingSettings> = store.data.map { preferences ->
        OnboardingSettings(
            enabled = preferences[ONBOARDING_ENABLED] ?: true,
            skipped = preferences[ONBOARDING_SKIPPED] ?: false,
            generation = preferences[ONBOARDING_GENERATION] ?: 0,
            completed = preferences.asMap().entries
                .filter { isOnboardingProgressKey(it.key.name) && it.value == true }
                .map { it.key.name }
                .toSet(),
        )
    }.distinctUntilChanged()

    /** The language of the last book the user added, offered for the next one (`SourceLanguage.importKey` on iOS). */
    val newBookLanguage: Flow<String> = store.data
        .map { SourceLanguage.canonical(it[NEW_BOOK_LANGUAGE] ?: DEFAULT_NEW_BOOK_LANGUAGE) }
        .distinctUntilChanged()

    suspend fun setNewBookLanguage(code: String) = store.edit { it[NEW_BOOK_LANGUAGE] = SourceLanguage.canonical(code) }

    suspend fun setOnboardingEnabled(value: Boolean) = store.edit { it[ONBOARDING_ENABLED] = value }

    suspend fun setOnboardingSkipped(value: Boolean) = store.edit { it[ONBOARDING_SKIPPED] = value }

    /** Records a tip or a tour stage as completed; [key] is an `onboarding.v1.*` or `onboarding.tour.*` name. */
    suspend fun markOnboardingCompleted(key: String) {
        require(isOnboardingProgressKey(key)) { "Not an onboarding progress key: $key" }
        store.edit { it[booleanPreferencesKey(key)] = true }
    }

    /** "Reset tips" (`OnboardingPreferences.reset`): forgets every tip and stage, un-skips, bumps the generation. */
    suspend fun resetOnboarding() = store.edit { preferences ->
        preferences.asMap().keys.filter { isOnboardingProgressKey(it.name) }.forEach { preferences.remove(it) }
        preferences.remove(ONBOARDING_SKIPPED)
        preferences[ONBOARDING_GENERATION] = (preferences[ONBOARDING_GENERATION] ?: 0) + 1
    }

    companion object {
        const val DEFAULT_NEW_BOOK_LANGUAGE = "pl"
        private val NEW_BOOK_LANGUAGE = stringPreferencesKey(SourceLanguage.IMPORT_KEY)

        val ONBOARDING_ENABLED = booleanPreferencesKey("onboarding.enabled")
        val ONBOARDING_SKIPPED = booleanPreferencesKey("onboarding.skipped")
        val ONBOARDING_GENERATION = intPreferencesKey("onboarding.generation")

        /** `OnboardingStep.key` on iOS: `onboarding.v1.<step>`. */
        const val ONBOARDING_STEP_PREFIX = "onboarding.v1."

        /** `GuidedTour.Stage.key` on iOS: `onboarding.tour.<stage>.v1`. */
        const val ONBOARDING_TOUR_PREFIX = "onboarding.tour."

        fun isOnboardingProgressKey(name: String): Boolean =
            name.startsWith(ONBOARDING_STEP_PREFIX) || name.startsWith(ONBOARDING_TOUR_PREFIX)
    }
}
