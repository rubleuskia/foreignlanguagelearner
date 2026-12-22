package com.rubleuskia.foreignlanguagelearner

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

/** `Tests/UI/BuiltinLibraryFlowTests.swift`: authors from the bundled metadata, "Open book" without a download. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class BuiltinLibraryFlowTest {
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
    fun catalogShowsAuthorsAndOpensExistingBookWithoutAnotherDownload() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PROGRESSIVE_BOOKS, UiTestFixtures.BUILTIN_LIBRARY)
        compose.awaitTag("library.builtin").performClick()
        compose.awaitText("Bolesław Prus")
        compose.onNodeWithText("Lewis Carroll").assertExists()
        compose.onNodeWithText("Already in library").assertExists()
        compose.assertNoTag("builtin.download.lalka")
        compose.awaitTag("builtin.download.carroll-alicja-w-krainie-czarow").assertExists()
        compose.awaitText("About the author").performClick()
        compose.awaitText("Polish writer and journalist", substring = true)
        compose.onNodeWithText("Source").assertExists()
        compose.awaitTag("builtin.open.lalka").performClick()
        compose.awaitTag("book.detail")
    }
}
