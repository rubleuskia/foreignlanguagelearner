package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

/** The shelf, backup menu, book detail and delete scenarios of `Tests/UI/LibraryFlowTests.swift`. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class LibraryFlowTest {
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
    fun backupMenuLivesOnLibraryAndOffersExportAndImport() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS)
        compose.awaitText("Text example")
        val backup = compose.awaitTag("library.backup")
        compose.waitUntil(15_000) {
            runCatching { backup.assertIsEnabled() }.isSuccess
        }
        backup.performClick()
        compose.awaitTag("library.backup.import").assertExists()
        compose.awaitTag("library.backup.export").assertExists()
    }

    @Test
    fun progressiveBooksOpenDetailAndResourceMenuLeadsToTheWizard() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS)
        compose.awaitText("Text example")
        compose.onNodeWithText("Audio example").assertExists()
        compose.onNodeWithText("Combined example").assertExists()
        compose.awaitText("Text example").performClick()
        compose.awaitTag("book.detail")
        compose.awaitTag("book.continue").assertExists()
        compose.onAllNodes(hasTestTag("book.resources"))[0].performClick()
        compose.awaitText("Add audio").performClick()
        compose.awaitText("Choose audio")
        compose.awaitTag("import.check").assertIsNotEnabled()
    }

    @Test
    fun audioOnlyBookOffersAddText() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS)
        compose.awaitText("Audio example").performClick()
        compose.awaitTag("book.detail")
        compose.onAllNodes(hasTestTag("book.resources"))[0].performClick()
        compose.awaitText("Add text").performClick()
        compose.awaitText("Choose TXT")
    }

    @Test
    fun deletingABookWarnsAboutItsDictionaryPhrases() {
        scenario = UiTestLaunch.launch(UiTestFixtures.LEARNING_UX)
        compose.awaitText("UI test story")
        compose.awaitText("Phrases: 2")
        compose.awaitText("UI test story").performTouchInput { swipeLeft() }
        compose.awaitText("Dictionary phrases from this book will also be deleted: 2.")
        compose.awaitTag("library.delete.confirm").performClick()
        compose.waitUntil(15_000) {
            compose.onAllNodes(androidx.compose.ui.test.hasText("UI test story")).fetchSemanticsNodes().isEmpty()
        }
        compose.awaitText("Your library is empty")
    }

    @Test
    fun addMenuOffersAudioAndTextAddBookAndYouTubeAndTheWizardLeadsToTheLegacyImport() {
        scenario = UiTestLaunch.launch()
        compose.awaitText("Your library is empty")
        compose.awaitTag("library.add-menu").performClick()
        compose.awaitTag("library.cloud-alignment").assertExists()
        compose.awaitTag("library.youtube").assertExists()
        compose.assertNoTag("library.add-material")
        compose.awaitTag("library.add-book").performClick()
        compose.awaitTag("import.source.aligned").assertExists()
        compose.awaitText("Only one of them")
        compose.awaitTag("import.legacy").performScrollTo().performClick()
        compose.awaitTag("import.media").assertExists()
    }

    @Test
    fun backOnTheReviewStepReturnsToTheChosenFiles() {
        scenario = UiTestLaunch.launch(UiTestFixtures.COVER_IMPORT)
        compose.awaitText("Your library is empty")
        compose.awaitTag("library.add-menu").performClick()
        compose.awaitTag("library.add-book").performClick()
        compose.awaitTag("import.commit")
        compose.awaitTag("import.back").performClick()
        compose.awaitTag("import.check").assertIsEnabled()
        compose.awaitText(UiTestFixtures.COVER_IMPORT_FILE)
        compose.awaitTag("import.check").performScrollTo().performClick()
        compose.awaitTag("import.commit")
        scenario?.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        compose.awaitTag("import.check").assertIsEnabled()
        compose.awaitText(UiTestFixtures.COVER_IMPORT_FILE)
    }

    @Test
    fun replacingTheTextAsksForConfirmationFirst() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS, UiTestFixtures.COVER_IMPORT)
        compose.awaitText("Text example").performClick()
        compose.awaitTag("book.detail")
        compose.onAllNodes(hasTestTag("book.resources"))[0].performClick()
        compose.awaitText("Replace text").performClick()
        val commit = compose.awaitTag("import.commit")
        compose.waitUntil(15_000) { runCatching { commit.assertIsEnabled() }.isSuccess }
        commit.performScrollTo().performClick()
        compose.awaitTag("import.replace")
        compose.awaitText("Replace existing files?")
        compose.awaitTag("import.replace.cancel").performClick()
        compose.assertNoTag("import.replace")
        compose.awaitTag("import.commit").performScrollTo().performClick()
        compose.awaitTag("import.replace.confirm").performClick()
        compose.awaitText("Book updated")
    }
}
