package com.rubleuskia.foreignlanguagelearner.ui.common

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.core.audio.SelectionContext
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisError
import com.rubleuskia.foreignlanguagelearner.core.context.ContextAnalysisException
import com.rubleuskia.foreignlanguagelearner.core.context.ContextWordRows
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanation
import com.rubleuskia.foreignlanguagelearner.core.context.WordExplanationInput
import com.rubleuskia.foreignlanguagelearner.core.text.Utf16Range
import com.rubleuskia.foreignlanguagelearner.data.translation.WordExplanationGateway
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.net.UnknownHostException

/** LIVE-07: a word opens its explanation wherever a breakdown is shown, and asks for it once. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class WordBreakdownTest {
    @get:Rule val compose = createComposeRule()

    private val scope = CoroutineScope(Dispatchers.Unconfined)
    private val asked = ArrayList<String>()
    private var helped = 0
    private var reply: suspend (WordExplanationInput) -> WordExplanation = { input -> explanation(input.sourceWord) }
    private val gateway = WordExplanationGateway { input ->
        asked.add(input.sourceWord)
        reply(input)
    }
    private val words = WordExplainer(scope) { gateway }
    private val text = "dzień — dzień — день\ndobry — dobry — добрый"
    private val rows = checkNotNull(
        ContextWordRows.build(
            text,
            "dzień dobry",
            SelectionContext("Dzień: dzień dobry.", Utf16Range(7, 11)),
            "pl",
            "ru",
        ),
    )

    @After
    fun tearDown() = scope.cancel()

    private fun explanation(word: String) = WordExplanation(
        definition = "Что такое $word",
        meaningInContext = "Здесь $word",
        examples = listOf(WordExplanation.Example("To jest $word.", "Это $word.")),
    )

    private fun show(breakdown: String = text) = compose.setContent {
        val explanations by words.state.collectAsState()
        ForeignLanguageLearnerTheme {
            Column {
                WordBreakdown(
                    breakdown,
                    if (breakdown == text) rows else emptyList(),
                    explanations,
                    WordBreakdownActions(words::toggle, words::retry) { helped += 1 },
                )
            }
        }
    }

    private fun tap(tag: String) {
        compose.onNodeWithTag(tag).performClick()
        compose.waitForIdle()
    }

    @Test
    fun aWordOpensItsExplanationAndClosesTheOther() {
        show()
        compose.onNodeWithText("Tap a word to explore its meaning.").assertIsDisplayed()
        compose.onNodeWithTag("word-explanation.toggle.0")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Expand))
        tap("word-explanation.toggle.0")
        compose.onNodeWithText("Что такое dzień").assertIsDisplayed()
        compose.onNodeWithText("To jest dzień.").assertIsDisplayed()
        compose.onNodeWithTag("word-explanation.toggle.0")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsActions.Collapse))
        tap("word-explanation.toggle.1")
        compose.onNodeWithTag("word-explanation.details.0").assertDoesNotExist()
        compose.onNodeWithText("Здесь dobry").assertIsDisplayed()
    }

    @Test
    fun aWordOpenedAgainIsNotAskedForAgain() {
        val slow = CompletableDeferred<WordExplanation>()
        reply = { slow.await() }
        show()
        repeat(3) { tap("word-explanation.toggle.0") }
        slow.complete(explanation("dzień"))
        compose.onNodeWithText("Что такое dzień").assertIsDisplayed()
        repeat(2) { tap("word-explanation.toggle.0") }
        compose.onNodeWithText("Что такое dzień").assertIsDisplayed()
        assertEquals(listOf("dzień"), asked)
    }

    @Test
    fun withoutAnAccountOrTheSettingTheWordLeadsToTheHelp() {
        for ((index, error) in listOf(
            ContextAnalysisError.UNAUTHORIZED,
            ContextAnalysisError.MISSING_CONFIGURATION,
        ).withIndex()) {
            reply = { throw ContextAnalysisException(error) }
            if (index == 0) show()
            tap("word-explanation.toggle.$index")
            compose.onNodeWithText(error.userMessage).assertIsDisplayed()
            compose.onNodeWithTag("word-explanation.retry").assertDoesNotExist()
            tap("word-explanation.help")
            assertEquals(index + 1, helped)
        }
    }

    @Test
    fun withoutANetworkTheWordIsAskedForAgain() {
        reply = { throw UnknownHostException("Unable to resolve host") }
        show()
        tap("word-explanation.toggle.0")
        compose.onNodeWithText("No network connection. Check the connection and try again.").assertIsDisplayed()
        reply = { input -> explanation(input.sourceWord) }
        tap("word-explanation.retry")
        compose.onNodeWithText("Что такое dzień").assertIsDisplayed()
        assertEquals(listOf("dzień", "dzień"), asked)
    }

    @Test
    fun aBreakdownThatDoesNotDivideIntoWordsIsShownAsItIs() {
        show("Приветствие днём")
        compose.onNodeWithText("Приветствие днём").assertIsDisplayed()
        compose.onNodeWithText("Tap a word to explore its meaning.").assertDoesNotExist()
    }
}
