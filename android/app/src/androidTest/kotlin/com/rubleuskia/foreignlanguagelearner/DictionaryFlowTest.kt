package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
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
        compose.awaitTag("dictionary.entry.dzień dobry")
    }

    @Test
    fun listShowsCountersFiltersAndSearch() {
        openDictionary()
        compose.awaitTag("dictionary.stats.level.1").assertIsDisplayed()
        compose.awaitTag("dictionary.stats.level.4").assertIsDisplayed()
        compose.awaitTag("dictionary.repeat").assertIsDisplayed()
        compose.awaitTag("dictionary.listen").assertIsDisplayed()
        compose.awaitTag("dictionary.filter.learnt").performClick()
        compose.awaitTag("dictionary.entry.do widzenia")
        compose.assertNoTag("dictionary.entry.dzień dobry")
        compose.awaitTag("dictionary.filter.all").performClick()
        compose.awaitTag("dictionary.search").performTextInput("добрый")
        compose.awaitTag("dictionary.entry.dzień dobry")
        compose.assertNoTag("dictionary.entry.do widzenia")
        compose.awaitTag("dictionary.search").performTextClearance()
        compose.awaitTag("dictionary.group").performClick()
        compose.awaitText("UI test story")
    }

    @Test
    fun swipeDeletesWithUndo() {
        openDictionary()
        compose.awaitTag("dictionary.entry.do widzenia").performTouchInput { swipeLeft() }
        compose.awaitTag("dictionary.undo-delete")
        compose.assertNoTag("dictionary.entry.do widzenia")
        compose.awaitTag("dictionary.undo-delete").performClick()
        compose.awaitTag("dictionary.entry.do widzenia")
        compose.waitUntil(
            15_000,
        ) { compose.onAllNodes(hasTestTag("dictionary.undo-delete")).fetchSemanticsNodes().isEmpty() }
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
        compose.awaitTag("dictionary.mark-learnt").performClick()
        compose.awaitTag("dictionary.start-again")
        compose.awaitTag("dictionary.note-editor").performTextInput("greeting")
        compose.awaitTag("dictionary.save-interpretation").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasTestTag("dictionary.save-interpretation")).fetchSemanticsNodes().isEmpty()
        }
        compose.awaitTag("dictionary.more").performClick()
        compose.awaitTag("dictionary.delete").performClick()
        compose.awaitTag("dictionary.confirm-delete").performClick()
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("здравствуйте")).fetchSemanticsNodes().isEmpty() }
        compose.assertNoTag("dictionary.entry.dzień dobry")
    }
}
