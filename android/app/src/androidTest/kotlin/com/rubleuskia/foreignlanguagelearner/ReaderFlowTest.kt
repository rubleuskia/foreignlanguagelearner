package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** `BookRedesignFlowTests` reader assertions: the transcript and player open, a tap selects a word, play toggles. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class ReaderFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() = hilt.inject()

    @After
    fun close() {
        scenario?.close()
    }

    @Test
    fun combinedBookOpensTheReaderWithPlayerSelectionDockAndOptions() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS)
        compose.awaitText("Combined example").performClick()
        compose.awaitTag("book.detail")
        compose.awaitTag("book.continue").performClick()

        compose.awaitTag("reader.transcript")
        compose.awaitTag("reader.player").assertExists()
        compose.awaitTag("reader.options").assertExists()
        compose.awaitTag("reader.actions").assertExists()

        // A tap on the text selects the word under the finger and shows the dock.
        compose.awaitTag("reader.transcript").performTouchInput { click(center) }
        compose.awaitTag("reader.selection.dock")
        compose.awaitTag("reader.selection.text").assertExists()
        compose.awaitTag("reader.selection.close").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) {
            compose.onAllNodes(hasTestTag("reader.selection.dock")).fetchSemanticsNodes().isEmpty()
        }

        // Play/pause toggles the transport button.
        compose.awaitTag("reader.player.toggle").assertContentDescriptionEquals("Play")
        compose.awaitTag("reader.player.toggle").performClick()
        compose.waitUntil(TIMEOUT_MILLIS) {
            runCatching {
                compose.onNodeWithTag("reader.player.toggle").assertContentDescriptionEquals("Pause")
            }.isSuccess
        }
        compose.awaitTag("reader.player.toggle").performClick()
        compose.awaitTag("reader.player.toggle").assertContentDescriptionEquals("Play")
    }

    @Test
    fun textOnlyBookOpensWithoutAPlayer() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS)
        compose.awaitText("Text example").performClick()
        compose.awaitTag("book.detail")
        compose.awaitTag("book.continue").performClick()
        compose.awaitTag("reader.transcript")
        compose.assertNoTag("reader.player")
        compose.onNodeWithText("Text example").assertExists()
    }
}

private const val TIMEOUT_MILLIS = 15_000L
