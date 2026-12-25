package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** "Help and tutorial" and the Android-only accessibility switch of Settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class SettingsSectionsTest {
    @get:Rule val compose = createComposeRule()

    @Test
    fun helpSectionTogglesTipsResetsThemAndOpensTheGuide() {
        var enabled by mutableStateOf(true)
        var reset by mutableStateOf(false)
        var guideOpened = false
        compose.setContent {
            ForeignLanguageLearnerTheme {
                HelpSection(
                    tipsEnabled = enabled,
                    tipsReset = reset,
                    onOpenGuide = { guideOpened = true },
                    onToggleTips = { enabled = it },
                    onResetTips = { reset = true },
                )
            }
        }
        compose.onNodeWithTag("settings.show-tips").assertIsOn()
        compose.onNodeWithTag("settings.show-tips").performClick()
        compose.onNodeWithTag("settings.show-tips").assertIsOff()
        compose.onNodeWithTag("settings.tips-reset").assertDoesNotExist()
        compose.onNodeWithTag("settings.reset-tips").performClick()
        compose.onNodeWithText("Tips reset. Enable Show tips to see them again.").assertIsDisplayed()
        compose.onNodeWithTag("settings.show-tips").performClick()
        compose.onNodeWithText("Tips will appear next time you open the relevant screens.").assertIsDisplayed()
        compose.onNodeWithTag("settings.quick-guide").performClick()
        assertTrue(guideOpened)
    }

    @Test
    fun accessibilitySectionDrivesTheReaderSwitch() {
        var value by mutableStateOf(false)
        compose.setContent {
            ForeignLanguageLearnerTheme { AccessibilitySection(value, onToggle = { value = it }) }
        }
        compose.onNodeWithText("Differentiate without colour").assertIsDisplayed()
        compose.onNodeWithTag("settings.differentiate-without-colour").assertIsOff()
        compose.onNodeWithTag("settings.differentiate-without-colour").performClick()
        assertEquals(true, value)
        compose.onNodeWithTag("settings.differentiate-without-colour").assertIsOn()
    }

    /** iOS keeps the toggle enabled for the guest; the caption asks to sign in. */
    @Test
    fun cloudAnalysisSwitchIsEnabledForTheGuest() {
        var value by mutableStateOf(false)
        compose.setContent {
            ForeignLanguageLearnerTheme {
                ContextualTranslationSection(enabled = value, signedIn = false, onToggle = { value = it })
            }
        }
        compose.onNodeWithTag("settings.cloud-analysis").assertIsEnabled().assertIsOff().performClick()
        compose.onNodeWithTag("settings.cloud-analysis").assertIsOn()
        compose.onNodeWithTag("settings.provider-description").assertIsDisplayed()
    }

    /** LIVE-04: whoever is signed in is not asked to sign in. */
    @Test
    fun theCaptionOfCloudAnalysisDependsOnTheAccount() {
        var signedIn by mutableStateOf(false)
        compose.setContent {
            ForeignLanguageLearnerTheme {
                ContextualTranslationSection(
                    enabled = true,
                    signedIn = signedIn,
                    onToggle = {},
                )
            }
        }
        val sent = "Selected text and bounded context are sent through our backend to OpenAI."
        val caption = compose.onNodeWithTag("settings.provider-description")
        caption.assertTextEquals("$sent Sign in at the top of Settings to use it.")
        signedIn = true
        caption.assertTextEquals(sent)
    }

    @Test
    fun diagnosticsSectionOffersTheLogExport() {
        var exports = 0
        compose.setContent { ForeignLanguageLearnerTheme { DiagnosticsSection(onExport = { exports += 1 }) } }
        compose.onNodeWithText("Diagnostics").assertIsDisplayed()
        compose.onNodeWithTag("diagnostics.export-logs").assertIsDisplayed().performClick()
        assertEquals(1, exports)
    }
}
