package com.rubleuskia.foreignlanguagelearner

import android.os.SystemClock
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryStore
import com.rubleuskia.foreignlanguagelearner.fixtures.UiTestFixtures
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The list, filters, undo and phrase page scenarios of `Tests/UI/DictionaryFlowTests.swift`. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class DictionaryFlowTest {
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

    private fun openDictionary() {
        scenario = UiTestLaunch.launch(UiTestFixtures.LEARNING_UX)
        compose.awaitText("UI test story")
        compose.awaitTag("tab.dictionary").performClick()
        awaitInList("dictionary.entry.dzień dobry")
    }

    /** Whether the list has the node, on the screen or not; the list composes only what fits, so it scrolls there. */
    private fun listHas(tag: String): Boolean = try {
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasTestTag(tag))
        true
    } catch (_: AssertionError) {
        false
    }

    private fun awaitInList(tag: String): SemanticsNodeInteraction {
        compose.waitUntil(LIST_TIMEOUT_MILLIS) { listHas(tag) }
        return compose.onNodeWithTag(tag, useUnmergedTree = true)
    }

    private fun assertNotInList(tag: String) = assertFalse("Unexpected node $tag", listHas(tag))

    @Test
    fun listShowsCountersFiltersAndSearch() {
        openDictionary()
        awaitInList("dictionary.stats.level.1").assertIsDisplayed()
        awaitInList("dictionary.stats.level.4").assertIsDisplayed()
        awaitInList("dictionary.repeat").assertIsDisplayed()
        // Listening practice is withdrawn until it is redesigned: the screen has no entry to it (PAR-39).
        assertNotInList("dictionary.listen")
        // Phrases are always listed under their book, as on iOS; there is no toggle (PAR-40).
        assertNotInList("dictionary.group")
        awaitInList("dictionary.group.UI test story").assertTextContains("UI test story · 2")
        awaitInList("dictionary.filter.learnt").performClick()
        awaitInList("dictionary.entry.do widzenia")
        assertNotInList("dictionary.entry.dzień dobry")
        awaitInList("dictionary.filter.all").performClick()
        awaitInList("dictionary.search").performTextInput("добрый")
        awaitInList("dictionary.entry.dzień dobry")
        assertNotInList("dictionary.entry.do widzenia")
        awaitInList("dictionary.search").performTextClearance()
        awaitInList("dictionary.group.UI test story").assertTextContains("UI test story · 2")
    }

    /**
     * Undo brings the row back for good: it must not come back already swiped and schedule its deletion again
     * (AND2-07), so the toast stays away and the row is still there after the undo window would have passed.
     */
    @Test
    fun swipeDeletesWithUndo() {
        openDictionary()
        compose.awaitTag("dictionary.entry.do widzenia").performTouchInput { swipeLeft() }
        compose.awaitTag("dictionary.undo-delete")
        compose.assertNoTag("dictionary.entry.do widzenia")
        compose.awaitTag("dictionary.undo-delete").performTouchInput { click() }
        compose.awaitTag("dictionary.entry.do widzenia")
        compose.waitUntil(
            15_000,
        ) { compose.onAllNodes(hasTestTag("dictionary.undo-delete")).fetchSemanticsNodes().isEmpty() }
        SystemClock.sleep(DictionaryStore.UNDO_WINDOW_MILLIS + 1_000)
        compose.waitForIdle()
        compose.assertNoTag("dictionary.undo-delete")
        compose.awaitTag("dictionary.entry.do widzenia").assertIsDisplayed()
    }

    /** A second swipe commits the first deletion at once and the toast moves on to the new row. */
    @Test
    fun secondSwipeCommitsTheFirstDeletion() {
        openDictionary()
        compose.awaitTag("dictionary.entry.do widzenia").performTouchInput { swipeLeft() }
        compose.awaitText("Deleted “do widzenia”")
        compose.awaitTag("dictionary.entry.dzień dobry").performTouchInput { swipeLeft() }
        compose.awaitText("Deleted “dzień dobry”")
        compose.awaitTag("dictionary.undo-delete").performTouchInput { click() }
        compose.awaitTag("dictionary.entry.dzień dobry")
        compose.assertNoTag("dictionary.entry.do widzenia")
    }

    @Test
    fun phrasePageEditsTranslationLevelAndNote() {
        openDictionary()
        compose.awaitTag("dictionary.entry.dzień dobry").performClick()
        compose.awaitTag("dictionary.original").assertTextContains("dzień dobry")
        compose.awaitTag("dictionary.detail-translation").assertTextContains("добрый день")
        compose.awaitTag("dictionary.source-context").assertTextContains("Powiedział dzień dobry.", substring = true)
        compose.awaitTag("dictionary.open-book").assertIsDisplayed()
        compose.awaitTag("dictionary.edit-translation").performClick()
        compose.awaitTag("dictionary.translation-editor").performTextClearance()
        compose.awaitTag("dictionary.translation-editor").performTextInput("здравствуйте")
        compose.awaitTag("dictionary.save-translation").performClick()
        compose.awaitTag("dictionary.detail-translation").assertTextContains("здравствуйте")
        // "Copy translation" copies and reports "Copied" for a moment (PAR-19).
        compose.awaitTag("dictionary.copy-translation").performClick()
        compose.awaitTag("dictionary.copy-translation").assert(hasStateDescription("Copied"))
        compose.awaitTag("dictionary.mark-learnt").performClick()
        compose.awaitTag("dictionary.start-again")
        compose.awaitTag("dictionary.note-editor").performTextInput("greeting")
        compose.awaitTag("dictionary.save-interpretation").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("dictionary.save-interpretation")).fetchSemanticsNodes().isEmpty()
        }
        compose.awaitTag("dictionary.more").performClick()
        // "Share" sits above "Delete" in the More menu (PAR-19); the chooser itself is the system's.
        compose.awaitTag("dictionary.share").assertIsDisplayed()
        compose.awaitTag("dictionary.delete").performClick()
        compose.awaitTag("dictionary.confirm-delete").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("здравствуйте")).fetchSemanticsNodes().isEmpty() }
        compose.assertNoTag("dictionary.entry.dzień dobry")
    }

    private companion object {
        const val LIST_TIMEOUT_MILLIS = 15_000L
    }
}
