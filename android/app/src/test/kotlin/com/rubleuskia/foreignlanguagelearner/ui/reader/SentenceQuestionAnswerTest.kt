package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.UUID

/** `SentenceQuestionView` on iOS: no "Retry" for a spent quota, the help link for a missing configuration. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class SentenceQuestionAnswerTest {
    @get:Rule val compose = createComposeRule()

    private val events = ArrayList<String>()
    private val sentence = ReaderSentenceTranslation("Kot śpi.", Utf16Range(0, 8), null, null, null)
    private val failed = SentenceQuestionActions.State(
        sentence = sentence,
        selectedText = null,
        preview = SelectionTranslationPreview(
            selectedText = "Kot śpi.",
            sourceLanguageCode = "pl",
            context = null,
            sourceItemID = UUID.randomUUID(),
            sourceTitle = "Book",
            audioRange = null,
        ),
        asked = SentenceQuestionActions.Asked(SentenceQuestionKind.GRAMMAR, null, "Grammar"),
        status = SentenceQuestionActions.Status.FAILED,
    )

    private fun show(state: SentenceQuestionActions.State) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                Answer(state, onRetry = { events.add("retry") }, onOpenTranslationHelp = { events.add("help") })
            }
        }
    }

    @Test
    fun aSpentQuotaHasNoRetry() {
        val error = ContextAnalysisError.QUESTION_LIMIT_REACHED
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.error").assertExists()
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
        compose.onNodeWithTag("ask.translation-settings").assertDoesNotExist()
    }

    @Test
    fun aMissingConfigurationLinksToTheHelp() {
        val error = ContextAnalysisError.MISSING_CONFIGURATION
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
        compose.onNodeWithTag("ask.translation-settings").performClick()
        assertEquals(listOf("help"), events)
    }

    /** A guest with cloud analysis on: signing in helps, another attempt does not. */
    @Test
    fun aGuestIsLedToTheHelp() {
        val error = ContextAnalysisError.UNAUTHORIZED
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
        compose.onNodeWithTag("ask.translation-settings").performClick()
        assertEquals(listOf("help"), events)
    }

    @Test
    fun anyOtherFailureOffersRetry() {
        val error = ContextAnalysisError.NETWORK_UNAVAILABLE
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.retry").performClick()
        assertEquals(listOf("retry"), events)
    }
}
