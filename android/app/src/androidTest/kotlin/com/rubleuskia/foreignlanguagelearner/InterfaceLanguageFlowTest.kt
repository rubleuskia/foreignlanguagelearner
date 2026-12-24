package com.rubleuskia.foreignlanguagelearner

import android.os.SystemClock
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
import org.junit.Assert.assertEquals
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

        chooseLanguage("en")
        compose.awaitText("Settings")
        compose.onNodeWithTag("account.google").assertTextEquals("Sign in with Google")

        chooseLanguage("pl")
        compose.awaitText("Ustawienia")
        compose.onNodeWithTag("account.google").assertTextEquals("Zaloguj się przez Google")

        chooseLanguage("en")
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
        awaitActivityLanguage("pl")
        compose.awaitText("Biblioteka")
    }

    private fun chooseLanguage(language: String) {
        compose.awaitTag("settings.language.$language").performClick()
        awaitActivityLanguage(language)
    }

    /** Not through the compose rule: its idle check never ends when it starts while the activity is being recreated. */
    private fun awaitActivityLanguage(language: String) {
        val deadline = SystemClock.uptimeMillis() + RECREATION_MILLIS
        var shown: String? = null
        while (shown != language && SystemClock.uptimeMillis() < deadline) {
            scenario?.onActivity { shown = it.resources.configuration.locales[0].language }
            SystemClock.sleep(POLL_MILLIS)
        }
        assertEquals(language, shown)
    }

    private companion object {
        const val RECREATION_MILLIS = 15_000L
        const val POLL_MILLIS = 100L
    }
}
