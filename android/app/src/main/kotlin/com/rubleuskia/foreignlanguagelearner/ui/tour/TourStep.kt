package com.rubleuskia.foreignlanguagelearner.ui.tour

import androidx.annotation.StringRes
import com.rubleuskia.foreignlanguagelearner.R

/**
 * One highlighted control of the first-run tour (`TourStep` on iOS). [anchorKey] is the control's identifier in
 * the `AnchorRegistry` (its test tag); steps of one [group] share a card whose content changes, as the toolbar
 * steps share one popover on iOS. [anchorFraction] limits the highlight to the top of a control that fills the
 * screen, so the card opens below that part instead of being squeezed against the bottom edge.
 */
enum class TourStep(
    val rawValue: String,
    val anchorKey: String,
    @StringRes val title: Int,
    @StringRes val message: Int,
    val group: String = rawValue,
    val anchorFraction: Float = 1f,
) {
    // Reader stage: the player, the toolbar, then the text.
    PLAY(
        "play",
        "reader.player.transport",
        R.string.play_and_follow_the_voice,
        R.string.play_or_pause_the_narration_and_jump_10_seconds_back_or,
    ),
    POSITION(
        "position",
        "reader.player.slider",
        R.string.move_through_the_chapter,
        R.string.drag_the_slider_to_any_moment_of_the_current_chapter,
    ),
    CHAPTERS(
        "chapters",
        "reader.choose-chapter",
        R.string.chapters,
        R.string.open_the_list_of_chapters_to_jump_to_another_one_finished,
    ),
    SPEED(
        "speed",
        "reader.player.rate",
        R.string.playback_speed_6ff42b75,
        R.string.slow_the_narration_down_while_you_learn_or_speed_it_up_later,
    ),
    DISPLAY(
        "display",
        "reader.options",
        R.string.text_size_and_translation,
        R.string.the_aa_button_at_the_top_make_the_text_larger_or_smaller,
        group = TOOLBAR_GROUP,
    ),
    COMPLETE(
        "complete",
        "reader.actions",
        R.string.mark_as_read,
        R.string.the_button_at_the_top_when_you_finish_a_chapter_or_the,
        group = TOOLBAR_GROUP,
    ),
    RESOURCES(
        "resources",
        "reader.actions",
        R.string.book_files,
        R.string.the_button_at_the_top_add_or_replace_the_book_s_text_audio,
        group = TOOLBAR_GROUP,
    ),
    TEXT(
        "text",
        "reader.text",
        R.string.now_tap_a_word,
        R.string.tap_any_word_in_the_text_tap_neighbouring_words_to_build_a,
        anchorFraction = TEXT_ANCHOR_FRACTION,
    ),

    // Selection stage: the dock that appears after tapping a word.
    ADD(
        "add",
        "reader.selection.add",
        R.string.save_to_your_dictionary,
        R.string.save_the_word_or_phrase_with_its_translation_and_context,
    ),
    EXPLAIN(
        "explain",
        "reader.selection.explain",
        R.string.explain_in_context,
        R.string.get_a_translation_that_takes_the_surrounding_text_into,
    ),
    LISTEN(
        "listen",
        "reader.selection.listen",
        R.string.listen_to_the_phrase,
        R.string.hear_exactly_this_phrase_from_the_recording,
    ),
    SENTENCE(
        "sentence",
        "reader.selection.sentence",
        R.string.translate_the_sentence,
        R.string.translate_the_whole_sentence_around_your_selection,
    ),
    COPY("copy", "reader.selection.copy", R.string.copy, R.string.copy_the_selected_text),
    CLOSE(
        "close",
        "reader.selection.close",
        R.string.clear_the_selection,
        R.string.close_the_panel_when_you_are_done_and_keep_reading,
    ),
}

/** The "Aa" and "⋮" buttons at the top share one card. */
private const val TOOLBAR_GROUP = "toolbar"

/** The "Now tap a word" step highlights the top quarter of the text, as the iOS popover points there. */
private const val TEXT_ANCHOR_FRACTION = 0.25f
