package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.WindowInsets
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryGroup
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

/** R4-IOS2-02: the round and the levels stayed above what was found and pushed it under the keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "ru-w411dp-h891dp")
class DictionarySearchTest {
    @get:Rule val compose = createComposeRule()

    private val phrase =
        DictionaryEntryEntity(text = "Lis", sourceItemID = UUID.randomUUID(), sourceTitle = "Mały Książę")

    /** The state of the real screen for any search: every phrase matches. */
    private fun found(search: String) = DictionaryUiState(
        loaded = true,
        controls = DictionaryControls(search = search),
        total = 1,
        visible = listOf(phrase),
        groups = listOf(DictionaryGroup(phrase.sourceTitle, listOf(phrase))),
        roundAvailable = 5,
        unfinishedRound = RoundProgress(answered = 2, total = 7),
    )

    @Test
    fun whatIsFoundStandsAboveTheKeyboard() {
        var state by mutableStateOf(found(""))
        compose.setContent {
            ForeignLanguageLearnerTheme {
                DictionaryContent(state, DictionaryActions(setSearch = { state = found(it) })) {}
            }
        }
        val field = compose.onNodeWithTag("dictionary.search")
        field.performClick()
        field.performTextInput("li")
        compose.waitForIdle()
        // The keyboard stays open between two letters: the field keeps its focus.
        field.assertIsFocused()
        val bottom = compose.onNodeWithText("Lis").getUnclippedBoundsInRoot().bottom
        assertTrue("The phrase ends at $bottom, under the keyboard", bottom < KEYBOARD_TOP)

        field.performTextReplacement(" ")
        compose.waitForIdle()
        field.assertIsFocused()
        compose.onNodeWithTag("dictionary.resume").assertExists()
    }

    /** The list knew nothing of the keyboard: its last phrases stayed under it however far one scrolled. */
    @Test
    fun theLastPhraseScrollsAboveTheKeyboard() {
        val phrases = (1..PHRASES).map { phrase.copy(id = UUID.randomUUID(), text = "Lis $it") }
        val state = found("li").copy(visible = phrases, groups = listOf(DictionaryGroup(phrase.sourceTitle, phrases)))
        compose.setContent {
            val pixels = with(LocalDensity.current) { KEYBOARD_HEIGHT.roundToPx() }
            val insets = WindowInsetsCompat.Builder()
                .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, pixels))
                .setVisible(WindowInsetsCompat.Type.ime(), true)
                .build()
            DeviceConfigurationOverride(DeviceConfigurationOverride.WindowInsets(insets)) {
                ForeignLanguageLearnerTheme { DictionaryContent(state, DictionaryActions()) {} }
            }
        }
        compose.onNode(hasScrollToNodeAction() and hasScrollToIndexAction()).performTouchInput {
            repeat(PHRASES) { swipeUp() }
        }
        val bottom = compose.onNodeWithText("Lis $PHRASES").getUnclippedBoundsInRoot().bottom
        val keyboard = compose.onNodeWithTag("dictionary.screen").getUnclippedBoundsInRoot().bottom - KEYBOARD_HEIGHT
        assertTrue("The last phrase ends at $bottom, the keyboard begins at $keyboard", bottom <= keyboard)
    }

    private companion object {
        const val PHRASES = 30
        val KEYBOARD_HEIGHT = 340.dp

        /** The room a Gboard leaves on a phone of this height under the bars of the app. */
        val KEYBOARD_TOP = 400.dp
    }
}
