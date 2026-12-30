package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionTranslationPreview
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.SentenceQuestionKind
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.premium.PremiumTerms
import com.rubleuskia.foreignlanguagelearner.reader.ReaderSentenceTranslation
import com.rubleuskia.foreignlanguagelearner.ui.premium.LocalPremiumTerms
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOffer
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

    private fun show(state: SentenceQuestionActions.State, onSale: Boolean = true) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                CompositionLocalProvider(LocalPremiumTerms provides PremiumTerms(onSale = onSale)) {
                    Answer(state, onRetry = { events.add("retry") }, onOpenTranslationHelp = { events.add("help") })
                }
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

    /** Another attempt cannot help: only Premium gives more requests. */
    @Test
    fun aUsedUpTrialOffersPremium() {
        PremiumOffer.shown = true
        val error = ContextAnalysisError.TRIAL_EXHAUSTED
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.premium").assertExists()
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
    }

    /** While Premium is not sold to the account there is nothing to offer, and a retry still cannot help. */
    @Test
    fun aUsedUpTrialOffersNothingWhilePremiumIsNotOnSale() {
        PremiumOffer.shown = false
        val error = ContextAnalysisError.TRIAL_EXHAUSTED
        show(failed.copy(failureMessage = error.userMessage, failureCode = error), onSale = false)
        compose.onNodeWithTag("ask.error").assertExists()
        compose.onNodeWithTag("ask.premium").assertDoesNotExist()
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
        compose.onNodeWithTag("premium.screen").assertDoesNotExist()
        assertEquals("The page did not open by itself", false, PremiumOffer.shown)
    }

    @Test
    fun theAttemptsOfTheDayAreALimitWithoutRetry() {
        val error = ContextAnalysisError.DAILY_ATTEMPTS_REACHED
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.error").assertExists()
        compose.onNodeWithTag("ask.retry").assertDoesNotExist()
        compose.onNodeWithTag("ask.premium").assertDoesNotExist()
    }

    /** "Answered by the app server" stood under an empty sheet and under a failure too. */
    @Test
    fun onlyAnAnswerSaysWhoGaveIt() {
        val state = mutableStateOf(failed.copy(status = SentenceQuestionActions.Status.IDLE))
        compose.setContent {
            ForeignLanguageLearnerTheme { Answer(state.value, onRetry = {}, onOpenTranslationHelp = {}) }
        }
        for (status in SentenceQuestionActions.Status.entries) {
            state.value = failed.copy(status = status, answer = "Так".takeIf { status == SentenceQuestionActions.Status.READY })
            compose.waitForIdle()
            val footer = compose.onNodeWithTag("ask.footer")
            if (status == SentenceQuestionActions.Status.READY) footer.assertExists() else footer.assertDoesNotExist()
        }
    }

    @Test
    fun anyOtherFailureOffersRetry() {
        val error = ContextAnalysisError.NETWORK_UNAVAILABLE
        show(failed.copy(failureMessage = error.userMessage, failureCode = error))
        compose.onNodeWithTag("ask.retry").performClick()
        assertEquals(listOf("retry"), events)
    }
}
