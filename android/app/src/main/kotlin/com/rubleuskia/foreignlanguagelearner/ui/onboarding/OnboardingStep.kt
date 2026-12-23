package com.rubleuskia.foreignlanguagelearner.ui.onboarding

import androidx.annotation.StringRes
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings

/**
 * The four first-run tips (`OnboardingStep` on iOS), in the order the learner meets them: the reader, the audio,
 * the dictionary and the practice round. Each is completed only by its own "Got it"; the key is the iOS name.
 */
enum class OnboardingStep(val rawValue: String, @StringRes val title: Int, @StringRes val message: Int) {
    READING("reading", R.string.your_first_phrase, R.string.tap_a_word_tap_neighbouring_words_to_build_a_phrase_then),
    SYNCHRONIZATION(
        "synchronization",
        R.string.read_along_with_audio,
        R.string.text_follows_the_recording_scrolling_or_selecting_pauses,
    ),
    DICTIONARY(
        "dictionary",
        R.string.your_personal_dictionary,
        R.string.phrases_you_save_while_reading_appear_here_add_or_check_a,
    ),
    PRACTICE(
        "practice",
        R.string.practise_your_phrases,
        R.string.preview_your_phrases_then_recall_their_original_text_from,
    ),
    ;

    /** `onboarding.v1.<step>`, the profile key that records the tip as seen. */
    val key: String get() = ProfileSettings.ONBOARDING_STEP_PREFIX + rawValue
}
