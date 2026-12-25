package com.rubleuskia.foreignlanguagelearner.ui.translation

import androidx.compose.material3.Text
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountUiState
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** `TranslationHelpView` on iOS: the three ways, the cloud switch for an account, "Enter my own" from a phrase. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class TranslationHelpContentTest {
    @get:Rule val compose = createComposeRule()

    private val toggled = ArrayList<Boolean>()
    private var entered = 0

    private fun show(account: AccountUiState, onEnterManually: (() -> Unit)? = null) {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                TranslationHelpContent(
                    account = account,
                    cloudAnalysisEnabled = false,
                    onToggleCloudAnalysis = { toggled.add(it) },
                    accountSection = { Text("Account section") },
                    onEnterManually = onEnterManually,
                )
            }
        }
    }

    @Test
    fun aGuestSeesTheThreeWaysWithoutTheCloudSwitch() {
        show(AccountUiState(profile = AccountProfile.guest))
        compose.onNodeWithTag("translation-help").assertExists()
        compose.onNodeWithText("1. Your account").assertIsDisplayed()
        compose.onNodeWithText("2. Language pack").assertExists()
        compose.onNodeWithText("3. Your own translation").assertExists()
        compose.onNodeWithText("Account section").assertExists()
        compose.onNodeWithTag("translation-help.cloud-analysis").assertDoesNotExist()
        compose.onNodeWithTag("translation-help.enter-own").assertDoesNotExist()
    }

    @Test
    fun anAccountGetsTheCloudSwitchAndAPhraseGetsEnterMyOwn() {
        show(AccountUiState(profile = AccountProfile.google("subject", "a@example.com", "A"))) { entered += 1 }
        compose.onNodeWithTag("translation-help.cloud-analysis").assertIsOff().performClick()
        assertEquals(listOf(true), toggled)
        compose.onNodeWithTag("translation-help.enter-own").performScrollTo().performClick()
        assertTrue(entered == 1)
    }

    /** LIVE-11: the name toggles the switch, and TalkBack reads them as one element. */
    @Test
    fun theNameOfTheCloudSwitchTogglesIt() {
        show(AccountUiState(profile = AccountProfile.google("subject", "a@example.com", "A")))
        val row = compose.onNodeWithTag("translation-help.cloud-analysis").assertTextEquals("Enable cloud analysis")
        assertEquals(Role.Switch, row.fetchSemanticsNode().config[SemanticsProperties.Role])
        compose.onNodeWithText("Enable cloud analysis", useUnmergedTree = true).performClick()
        assertEquals(listOf(true), toggled)
    }
}
