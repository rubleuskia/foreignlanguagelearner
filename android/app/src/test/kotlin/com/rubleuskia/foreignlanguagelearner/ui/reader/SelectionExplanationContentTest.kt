package com.rubleuskia.foreignlanguagelearner.ui.reader

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRows
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackRate
import com.rubleuskia.foreignlanguagelearner.premium.PremiumTerms
import com.rubleuskia.foreignlanguagelearner.reader.DockAudioState
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanationState
import com.rubleuskia.foreignlanguagelearner.ui.common.WordExplanations
import com.rubleuskia.foreignlanguagelearner.ui.premium.LocalPremiumTerms
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumOffer
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * `SelectionTranslationView` on iOS: the phrase audio with its speed, a copy button for every text, and the
 * "How to get translations" link in place of "Retry" when the failure is a missing setup.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class SelectionExplanationContentTest {
    @get:Rule val compose = createComposeRule()

    private val events = ArrayList<String>()
    private val callbacks = ExplanationCallbacks(
        onSave = { events.add("save") },
        onClose = { events.add("close") },
        onRetry = { events.add("retry") },
        onListen = { events.add("listen") },
        onRate = { events.add("rate ${it.title}") },
        onOpenTranslationHelp = { events.add("help") },
        onSignIn = { events.add("sign-in") },
        onToggleWord = { events.add("word ${it.sourceWord}") },
    )
    private val ready = ExplanationState(
        original = "dzień dobry",
        sourceTitle = "Book",
        status = ExplanationState.Status.READY,
        translation = "добрый день",
        explanation = "dzień — день; dobry — добрый",
        sourceSentence = "Dzień dobry, panie.",
    )

    private fun failed(error: ContextAnalysisError) = ready.copy(
        status = ExplanationState.Status.FAILED,
        failureMessage = error.userMessage,
        failureCode = error,
    )

    private fun show(
        state: ExplanationState,
        audio: DockAudioState? = DockAudioState(isPlaying = false),
        onSale: Boolean = true,
    ) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                CompositionLocalProvider(LocalPremiumTerms provides PremiumTerms(onSale = onSale)) {
                    SelectionExplanationContent(state, audio, PlaybackRate.NORMAL, callbacks)
                }
            }
        }
    }

    private fun clipboard(): String? {
        val manager = ApplicationProvider.getApplicationContext<Context>()
            .getSystemService(ClipboardManager::class.java)
        return manager.primaryClip?.getItemAt(0)?.text?.toString()
    }

    @Test
    fun theAudioRowPlaysThePhraseAndOffersTheSpeed() {
        show(ready)
        compose.onNodeWithTag("preview.play-audio").performClick()
        assertEquals(listOf("listen"), events)
        compose.onNodeWithTag("preview.rate").performClick()
        compose.onNodeWithTag("preview.rate.150").performClick()
        assertEquals(listOf("listen", "rate 1.5×"), events)
        compose.onNodeWithTag("preview.audio-unavailable").assertDoesNotExist()
    }

    /** LIVE-03: the translation is what the sheet is opened for: right under the phrase, without a scroll. */
    @Test
    @Config(qualifiers = "en-w360dp-h640dp")
    fun theTranslationIsRightUnderThePhrase() {
        show(ready.copy(explanation = List(12) { "słowo $it — слово $it, существительное" }.joinToString("\n")))
        fun top(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top
        assertTrue(top("preview.original") < top("preview.translation"))
        assertTrue(top("preview.translation") < top("preview.play-audio"))
        assertTrue(top("preview.play-audio") < top("preview.explanation"))
        compose.onNodeWithTag("preview.translation").assertIsDisplayed()
        assertTrue(compose.onNodeWithTag("preview.translation").getUnclippedBoundsInRoot().bottom < 320.dp)
    }

    /** LIVE-07 */
    @Test
    fun aWordOfTheBreakdownOpens() {
        val rows = checkNotNull(
            ContextWordRows.build("dzień — dzień — день\ndobry — dobry — добрый", "dzień dobry", null, "pl", "ru"),
        )
        val explanation = WordExplanation("Часть суток", "Приветствие", emptyList())
        val words = WordExplanations(rows[0].input, mapOf(rows[0].input to WordExplanationState.Ready(explanation)))
        compose.setContent {
            ForeignLanguageLearnerTheme {
                SelectionExplanationContent(ready.copy(wordRows = rows), null, PlaybackRate.NORMAL, callbacks, words)
            }
        }
        compose.onNodeWithTag("word-explanation.toggle.1").performScrollTo().performClick()
        assertEquals(listOf("word dobry"), events)
        compose.onNodeWithText("Часть суток").assertExists()
    }

    @Test
    fun withoutAudioTheRowSaysSo() {
        show(ready, audio = null)
        compose.onNodeWithTag("preview.play-audio").assertDoesNotExist()
        compose.onNodeWithTag("preview.audio-unavailable").assertTextEquals("Audio unavailable on this device")
    }

    @Test
    fun everyTextHasItsCopyButton() {
        show(ready)
        compose.onNodeWithTag("preview.copy-original").assertContentDescriptionEquals("Copy original").performClick()
        assertEquals("dzień dobry", clipboard())
        compose.onNodeWithTag("preview.copy-translation").performClick()
        assertEquals("добрый день", clipboard())
        compose.onNodeWithTag("preview.copy-word-explanations").performClick()
        assertEquals("dzień — день; dobry — добрый", clipboard())
        compose.onNodeWithTag("preview.copy-source-sentence").performClick()
        assertEquals("Dzień dobry, panie.", clipboard())
    }

    @Test
    fun aMissingSetupLinksToTheHelpInsteadOfRetry() {
        show(
            ready.copy(
                status = ExplanationState.Status.FAILED,
                translation = null,
                explanation = null,
                failureMessage = "Contextual translation is not configured.",
                failureCode = ContextAnalysisError.MISSING_CONFIGURATION,
                saved = true,
            ),
        )
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
        compose.onNodeWithTag("preview.sign-in").assertDoesNotExist()
        compose.onNodeWithTag("preview.translation-settings").performClick()
        assertEquals(listOf("help"), events)
    }

    /** A guest can sign in right there; without the setting alone an account would not help. */
    @Test
    fun aGuestIsOfferedToSignIn() {
        show(failed(ContextAnalysisError.UNAUTHORIZED))
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
        compose.onNodeWithTag("preview.translation-settings").assertExists()
        compose.onNodeWithTag("preview.sign-in").performClick()
        assertEquals(listOf("sign-in"), events)
    }

    /** Another attempt cannot help: only Premium gives more requests. */
    @Test
    fun aUsedUpTrialOffersPremiumInsteadOfRetry() {
        PremiumOffer.shown = true
        val error = ContextAnalysisError.TRIAL_EXHAUSTED
        show(failed(error))
        compose.onNodeWithTag("preview.premium").assertExists()
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
        compose.onNodeWithTag("preview.translation-settings").assertDoesNotExist()
    }

    /** Premium is offered only while the backend sells it to the account (`library.google_purchases`). */
    @Test
    fun aUsedUpTrialOffersNothingWhilePremiumIsNotOnSale() {
        show(failed(ContextAnalysisError.TRIAL_EXHAUSTED), onSale = false)
        compose.onNodeWithTag("preview.premium").assertDoesNotExist()
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
    }

    @Test
    fun theAttemptsOfTheDayAreALimitWithoutRetry() {
        show(failed(ContextAnalysisError.DAILY_ATTEMPTS_REACHED))
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
        compose.onNodeWithTag("preview.premium").assertDoesNotExist()
    }

    /** The limit of the month starts anew on the 1st; Premium is already active. */
    @Test
    fun aUsedUpMonthOffersNothing() {
        val error = ContextAnalysisError.MONTHLY_LIMIT_REACHED
        show(failed(error))
        compose.onNodeWithTag("preview.error").assertExists()
        compose.onNodeWithTag("preview.premium").assertDoesNotExist()
        compose.onNodeWithTag("preview.retry").assertDoesNotExist()
    }

    @Test
    fun anyOtherFailureOffersRetry() {
        show(ready.copy(status = ExplanationState.Status.FAILED, failureMessage = "Network unavailable."))
        compose.onNodeWithTag("preview.translation-settings").assertDoesNotExist()
        compose.onNodeWithTag("preview.retry").performClick()
        assertEquals(listOf("retry"), events)
    }
}
