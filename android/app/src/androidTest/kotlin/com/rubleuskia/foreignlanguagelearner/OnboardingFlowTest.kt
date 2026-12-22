package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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

/** The empty-library and wizard scenarios of `Tests/UI/OnboardingFlowTests.swift`. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class OnboardingFlowTest {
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
    fun emptyLibraryLeadsToTheLittlePrinceWithoutExams() {
        scenario = UiTestLaunch.launch(UiTestFixtures.BUILTIN_LIBRARY)
        compose.awaitText("Your library is empty")
        compose.assertNoTag("tab.exams")
        compose.awaitTag("library.start-tutorial").performClick()
        compose.awaitTag("builtin.featured")
        compose.onNodeWithText("Mały Książę").assertExists()
    }

    @Test
    fun wizardExplainsFourInputsAndKeepsCommitUnavailableWithoutFiles() {
        scenario = UiTestLaunch.launch()
        compose.awaitTag("library.upload").performClick()
        compose.awaitText("What do you have?")
        for (id in listOf("text", "audio", "tracks", "package")) compose.awaitTag("import.source.$id").assertExists()
        compose.onNodeWithText("Choose TXT").assertExists()
        compose.awaitTag("import.check").assertIsNotEnabled()
        compose.assertNoTag("import.commit")
    }

    @Test
    fun emptyLibraryLegacyImportShowsBothPickersAndDisabledImport() {
        scenario = UiTestLaunch.launch()
        compose.awaitText("Your library is empty")
        compose.awaitTag("library.add-menu").performClick()
        compose.awaitTag("library.add-material").performClick()
        compose.awaitTag("import.media").assertExists()
        compose.awaitTag("import.transcript").assertExists()
        compose.awaitTag("import.language").assertExists()
        compose.awaitTag("import.split").assertExists()
        compose.awaitTag("import.commit").assertIsNotEnabled()
    }
}
