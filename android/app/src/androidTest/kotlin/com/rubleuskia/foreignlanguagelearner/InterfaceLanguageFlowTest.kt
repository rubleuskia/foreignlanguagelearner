package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
import javax.inject.Inject

/**
 * `Tests/UI/InterfaceLanguageFlowTests.swift`: Russian by default, then English and Polish chosen in Settings
 * re-render every open screen through `AppCompatDelegate.setApplicationLocales`, without a process restart.
 */
@HiltAndroidTest
@RunWith(AndroidJUnit4::class)
class InterfaceLanguageFlowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Inject
    lateinit var bootstrap: AppBootstrap

    private var scenario: ActivityScenario<MainActivity>? = null

    @Before
    fun inject() = hilt.inject()

    @After
    fun close() {
        scenario?.close()
    }

    @Test
    fun russianDefaultAndEnglishSwitchAcrossTabs() {
        scenario = UiTestLaunch.launch(UiTestFixtures.RUSSIAN_UI, UiTestFixtures.LEARNING_UX)
        compose.awaitTag("tab.library")
        compose.onNodeWithTag("tab.library").assert(hasText("Библиотека"))
        compose.awaitTag("library.settings").performClick()
        compose.awaitTag("settings.interface-language")
        compose.awaitTag("account.google")
        compose.onNodeWithTag("account.google").assertTextEquals("Войти через Google")

        compose.awaitTag("settings.language.en").performClick()
        compose.awaitText("Settings")
        compose.onNodeWithTag("account.google").assertTextEquals("Sign in with Google")

        compose.awaitTag("settings.language.pl").performClick()
        compose.awaitText("Ustawienia")
        compose.onNodeWithTag("account.google").assertTextEquals("Zaloguj się przez Google")

        compose.awaitTag("settings.language.en").performClick()
        compose.awaitText("Settings")
        compose.awaitTag("nav.back").performClick()
        compose.awaitTag("tab.library")
        compose.onNodeWithTag("tab.library").assert(hasText("Library"))
        compose.awaitTag("tab.catalog").performClick()
        compose.awaitText("Catalog")
        compose.assertNoTag("tab.practice")
        compose.awaitTag("tab.dictionary").performClick()
        compose.awaitTag("dictionary.repeat")
    }

    /** R3-AND1-06: a restored backup stores its language past Settings, and the open screen kept the old one. */
    @Test
    fun aLanguageStoredOutsideSettingsIsAppliedAtOnce() {
        scenario = UiTestLaunch.launch(UiTestFixtures.RUSSIAN_UI)
        compose.awaitText("Библиотека")
        bootstrap.storeInterfaceLanguage("pl")
        compose.awaitText("Biblioteka")
    }
}
