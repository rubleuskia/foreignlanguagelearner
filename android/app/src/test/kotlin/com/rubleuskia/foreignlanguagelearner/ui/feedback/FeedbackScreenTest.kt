package com.rubleuskia.foreignlanguagelearner.ui.feedback

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackList
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackMessage
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackStatus
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class FeedbackScreenTest {
    @get:Rule val compose = createComposeRule()

    private fun show(
        state: FeedbackUiState,
        signedIn: Boolean = true,
        onRefresh: () -> Unit = {},
        onSend: () -> Unit = {},
    ) {
        var current by mutableStateOf(state)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                FeedbackContent(
                    current,
                    signedIn,
                    onText = { current = current.copy(text = it) },
                    onSend = onSend,
                    onRefresh = onRefresh,
                )
            }
        }
    }

    @Test fun aWrittenMessageCanBeSentAndTheAnswerIsShown() {
        var sends = 0
        val answered = FeedbackMessage("a", "Question", FeedbackStatus.ANSWERED, 1_797_000_000, "Reply", 1_797_000_100)
        show(FeedbackUiState(list = FeedbackList(3, listOf(answered)))) { sends += 1 }
        compose.onNodeWithTag("feedback.send").assertIsNotEnabled()
        compose.onNodeWithTag("feedback.text").performTextInput("Hello")
        compose.onNodeWithTag("feedback.send").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, sends)
        compose.onNodeWithText("Reply").assertExists()
        compose.onNodeWithText("Answered").assertExists()
    }

    @Test fun theFormIsReplacedByTheLimitNotice() {
        show(
            FeedbackUiState(list = FeedbackList(3, List(3) { FeedbackMessage("$it", "t", FeedbackStatus.PENDING, 1) })),
        )
        compose.onNodeWithTag("feedback.limit").assertExists()
        compose.onNodeWithTag("feedback.send").assertDoesNotExist()
    }

    @Test fun aGuestIsAskedToSignIn() {
        show(FeedbackUiState(), signedIn = false)
        compose.onNodeWithTag("feedback.sign-in").assertExists()
        compose.onNodeWithTag("feedback.send").assertDoesNotExist()
    }

    /** R3-PAR-04: the view model answers later than the next letter comes. */
    @Test fun lettersTypedBeforeTheAnswerStayInOrder() {
        val edits = ArrayList<String>()
        compose.setContent {
            FeedbackContent(FeedbackUiState(), signedIn = true, onText = { edits += it }, onSend = {}, onRefresh = {})
        }
        "wie".forEach { compose.onNodeWithTag("feedback.text").performTextInput(it.toString()) }
        assertEquals(listOf("w", "wi", "wie"), edits)
    }

    /** R3-PAR-07 */
    @Test fun theMessagesAreRequestedAgainByAPullAndAfterAFailure() {
        var refreshes = 0
        show(
            FeedbackUiState(loadError = LocalizableMessage("The Internet connection appears to be offline.")),
            onRefresh = { refreshes += 1 },
        )
        compose.onNodeWithTag("feedback.load-error").assertExists()
        compose.onNodeWithTag("feedback.retry").performScrollTo().performClick()
        assertEquals(1, refreshes)
        compose.onNodeWithTag("feedback.screen").performTouchInput { swipeDown() }
        compose.waitForIdle()
        assertEquals(2, refreshes)
    }
}
