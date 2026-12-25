package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextDecoration
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRow
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningPreviewAction
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningRoundSelection
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.openPage

/** What the session screen can ask for; the view model answers, the tests record. */
@Suppress("LongParameterList")
class LearningSessionActions(
    val setSelection: (LearningRoundSelection) -> Unit = {},
    val setIncludeResting: (Boolean) -> Unit = {},
    val start: () -> Unit = {},
    val resume: () -> Unit = {},
    val openSettings: () -> Unit = {},
    val openTranslationHelp: () -> Unit = {},
    val reveal: () -> Unit = {},
    val toggleRevealed: () -> Unit = {},
    val answer: (Boolean) -> Unit = {},
    /** A swipe decides the answer as the finger lifts, and records it when the card has left. */
    val commitAnswer: (Boolean) -> Boolean = { false },
    val recordAnswer: () -> Unit = {},
    val undo: () -> Unit = {},
    val previewAction: (LearningPreviewAction) -> Unit = {},
    val startMore: () -> Unit = {},
    val close: () -> Unit = {},
    val openEntry: (DictionaryEntryEntity) -> Unit = {},
    val editTranslation: () -> Unit = {},
    val setTranslationDraft: (String) -> Unit = {},
    val cancelTranslationEdit: () -> Unit = {},
    val saveTranslation: () -> Unit = {},
    val translateContext: () -> Unit = {},
    val useContextTranslation: () -> Unit = {},
    val expandContext: () -> Unit = {},
    val toggleWord: (ContextWordRow) -> Unit = {},
    val retryWord: (ContextWordRow) -> Unit = {},
    val toggleAudio: () -> Unit = {},
    val setAudioMode: (PhraseAudioMode) -> Unit = {},
    /** "Edit audio" on the card: the boundary editor of the clip that plays (`learn.edit-audio`). */
    val editAudio: () -> Unit = {},
    val requestLeave: () -> Unit = {},
    val cancelLeave: () -> Unit = {},
    val clearError: () -> Unit = {},
)

@Composable
fun rememberLearningSessionActions(
    viewModel: LearningSessionViewModel,
    navController: NavController,
): LearningSessionActions =
    remember(viewModel, navController) {
        LearningSessionActions(
            setSelection = viewModel::setSelection,
            setIncludeResting = viewModel::setIncludeResting,
            start = viewModel::start,
            resume = viewModel::resume,
            openSettings = { navController.openPage(Route.Settings) },
            openTranslationHelp = { navController.openPage(Route.TranslationHelp) },
            reveal = viewModel::reveal,
            toggleRevealed = viewModel::toggleRevealed,
            answer = viewModel::answer,
            commitAnswer = viewModel::commitAnswer,
            recordAnswer = viewModel::recordAnswer,
            undo = viewModel::undo,
            previewAction = viewModel::previewAction,
            startMore = viewModel::startMore,
            close = { navController.closePage() },
            openEntry = { navController.openPage(Route.DictionaryEntry(it.id.toString())) },
            editTranslation = viewModel::editTranslation,
            setTranslationDraft = viewModel::setTranslationDraft,
            cancelTranslationEdit = viewModel::cancelTranslationEdit,
            saveTranslation = viewModel::saveTranslation,
            translateContext = viewModel::translateContext,
            useContextTranslation = viewModel::useContextTranslation,
            expandContext = viewModel::expandContext,
            toggleWord = viewModel.words::toggle,
            retryWord = viewModel.words::retry,
            toggleAudio = viewModel::toggleAudio,
            setAudioMode = viewModel::setAudioMode,
            editAudio = {
                val state = viewModel.state.value
                state.current?.let { entry ->
                    viewModel.stopAudio()
                    navController.openPage(Route.PhraseAudioEditor(entry.id.toString(), state.audio.editingMode.name))
                }
            },
            requestLeave = viewModel::requestLeave,
            cancelLeave = viewModel::cancelLeave,
            clearError = viewModel::clearError,
        )
    }

/** The saved passage with the selection underlined (`highlightedContext`). */
fun highlightedContext(text: String, selection: Utf16Range): AnnotatedString = buildAnnotatedString {
    append(text)
    if (selection.isValidIn(text)) {
        addStyle(SpanStyle(textDecoration = TextDecoration.Underline), selection.location, selection.end)
    }
}
