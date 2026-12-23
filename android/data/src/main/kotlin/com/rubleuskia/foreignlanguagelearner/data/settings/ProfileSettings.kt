package com.rubleuskia.foreignlanguagelearner.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.rubleuskia.foreignlanguagelearner.core.reader.ParallelTextMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * How the reader shows a chapter, the values behind the "Aa" menu. The `reader.font-scale`, `reader.text-layout`,
 * `reader.highlight-new-words` and `reader.parallel-text.*` keys are the iOS `@AppStorage` names (captured into
 * `ProfileDefaults.plist` with the profile); the rest exist only on Android: iOS reads "differentiate without
 * colour" from the system accessibility settings and always starts a chapter following the audio. The parallel
 * text mode itself is per book: [ProfileSettings.parallelTextMode].
 */
data class ReaderSettings(
    val fontScale: Double = DEFAULT_FONT_SCALE,
    /** `pages` or `vertical`; the reader module maps the raw value. */
    val textLayout: String = LAYOUT_PAGES,
    val showsNewWords: Boolean = true,
    val differentiateWithoutColor: Boolean = false,
    val followAudio: Boolean = true,
    /** "Only sentences with new words" (`reader.parallel-text.only-new-words`, `docs/PARALLEL_TEXT.md` §1). */
    val parallelTextOnlyNewWords: Boolean = true,
    /** "Audio first" (`reader.parallel-text.audio-first`). */
    val parallelTextAudioFirst: Boolean = true,
    /** "Translate ahead" (`reader.parallel-text.prefetch`). */
    val parallelTextPrefetch: Boolean = false,
) {
    companion object {
        const val DEFAULT_FONT_SCALE = 1.0
        const val LAYOUT_PAGES = "pages"
        const val LAYOUT_VERTICAL = "vertical"
    }
}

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
 * Settings that belong to one profile (`source-language.*`, `learning.*`, `onboarding.*`, `reader.*` on iOS),
 * stored in `ProfileDefaults.preferences_pb` inside the profile's own root so they move with the guest's data.
 * The typed accessors arrive with the features that need them.
 */
class ProfileSettings(val store: DataStore<Preferences>) {
    val reader: Flow<ReaderSettings> = store.data.map { preferences ->
        ReaderSettings(
            fontScale = preferences[READER_FONT_SCALE] ?: ReaderSettings.DEFAULT_FONT_SCALE,
            textLayout = preferences[READER_TEXT_LAYOUT] ?: ReaderSettings.LAYOUT_PAGES,
            showsNewWords = preferences[READER_HIGHLIGHT_NEW_WORDS] ?: true,
            differentiateWithoutColor = preferences[READER_DIFFERENTIATE_WITHOUT_COLOR] ?: false,
            followAudio = preferences[READER_FOLLOW_AUDIO] ?: true,
            parallelTextOnlyNewWords = preferences[READER_PARALLEL_TEXT_ONLY_NEW_WORDS] ?: true,
            parallelTextAudioFirst = preferences[READER_PARALLEL_TEXT_AUDIO_FIRST] ?: true,
            parallelTextPrefetch = preferences[READER_PARALLEL_TEXT_PREFETCH] ?: false,
        )
    }.distinctUntilChanged()

    /** The parallel text mode of one book (`reader.parallel-text.<item UUID>`), `off` until the reader chooses. */
    fun parallelTextMode(itemID: UUID): Flow<ParallelTextMode> =
        store.data.map { ParallelTextMode.from(it[parallelTextModeKey(itemID)]) }.distinctUntilChanged()

    suspend fun setParallelTextMode(itemID: UUID, mode: ParallelTextMode) =
        store.edit { it[parallelTextModeKey(itemID)] = mode.rawValue }

    suspend fun setParallelTextOnlyNewWords(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_ONLY_NEW_WORDS] = value }

    suspend fun setParallelTextAudioFirst(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_AUDIO_FIRST] = value }

    suspend fun setParallelTextPrefetch(value: Boolean) = store.edit { it[READER_PARALLEL_TEXT_PREFETCH] = value }

    suspend fun setReaderFontScale(value: Double) = store.edit { it[READER_FONT_SCALE] = value }

    suspend fun setReaderTextLayout(value: String) = store.edit { it[READER_TEXT_LAYOUT] = value }

    suspend fun setReaderShowsNewWords(value: Boolean) = store.edit { it[READER_HIGHLIGHT_NEW_WORDS] = value }

    suspend fun setReaderDifferentiateWithoutColor(value: Boolean) =
        store.edit { it[READER_DIFFERENTIATE_WITHOUT_COLOR] = value }

    suspend fun setReaderFollowAudio(value: Boolean) = store.edit { it[READER_FOLLOW_AUDIO] = value }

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
        val ONBOARDING_ENABLED = booleanPreferencesKey("onboarding.enabled")
        val ONBOARDING_SKIPPED = booleanPreferencesKey("onboarding.skipped")
        val ONBOARDING_GENERATION = intPreferencesKey("onboarding.generation")

        /** `OnboardingStep.key` on iOS: `onboarding.v1.<step>`. */
        const val ONBOARDING_STEP_PREFIX = "onboarding.v1."

        /** `GuidedTour.Stage.key` on iOS: `onboarding.tour.<stage>.v1`. */
        const val ONBOARDING_TOUR_PREFIX = "onboarding.tour."

        fun isOnboardingProgressKey(name: String): Boolean =
            name.startsWith(ONBOARDING_STEP_PREFIX) || name.startsWith(ONBOARDING_TOUR_PREFIX)

        val READER_FONT_SCALE = doublePreferencesKey("reader.font-scale")
        val READER_TEXT_LAYOUT = stringPreferencesKey("reader.text-layout")
        val READER_HIGHLIGHT_NEW_WORDS = booleanPreferencesKey("reader.highlight-new-words")
        val READER_DIFFERENTIATE_WITHOUT_COLOR = booleanPreferencesKey("reader.differentiate-without-color")
        val READER_FOLLOW_AUDIO = booleanPreferencesKey("reader.follow-audio")
        val READER_PARALLEL_TEXT_ONLY_NEW_WORDS = booleanPreferencesKey("reader.parallel-text.only-new-words")
        val READER_PARALLEL_TEXT_AUDIO_FIRST = booleanPreferencesKey("reader.parallel-text.audio-first")
        val READER_PARALLEL_TEXT_PREFETCH = booleanPreferencesKey("reader.parallel-text.prefetch")

        /** `reader.parallel-text.<item UUID>`: the mode of one book. */
        fun parallelTextModeKey(itemID: UUID) = stringPreferencesKey("reader.parallel-text.$itemID")
    }
}
