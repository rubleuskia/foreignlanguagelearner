package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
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

/** `testBuyingPremiumLiftsTheOwnBookLimit` and the limit without a store of `Tests/UI/BookRedesignFlowTests.swift`. */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class PremiumFlowTest {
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
    fun buyingPremiumLiftsTheOwnBookLimit() {
        scenario = UiTestLaunch.launch(UiTestFixtures.PREMIUM)
        compose.awaitTag("library.upload").performClick()
        compose.awaitTag("premium.limit").assertExists()
        compose.awaitTag("premium.buy.yearly").performScrollTo().performClick()
        compose.awaitTag("premium.active").assertExists()
        compose.assertNoTag("premium.limit")
        compose.awaitTag("premium.done").performClick()
        compose.awaitTag("import.source.text").assertExists()
        compose.assertNoTag("premium.done")
    }

    @Test
    fun usedUpBooksAreExplainedWhilePremiumIsNotOnSale() {
        scenario = UiTestLaunch.launch(UiTestFixtures.BOOK_LIMIT)
        compose.awaitTag("library.upload").performClick()
        compose.awaitTag("premium.limit").assertExists()
        compose.awaitText("3 of 3")
        compose.assertNoTag("premium.buy.yearly")
    }
}
