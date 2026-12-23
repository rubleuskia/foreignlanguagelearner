package com.rubleuskia.foreignlanguagelearner

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountActions
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountSection
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountUiState
import com.rubleuskia.foreignlanguagelearner.ui.settings.ContextualTranslationSection
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The account section of Settings in both states, the counterpart of the `account.guest` / `account.signed-in`
 * checks of `AccountFlowTests.swift` and `CloudSettingsFlowTests.swift`, rendered from a state value.
 */
@RunWith(AndroidJUnit4::class)
class AccountSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private val account = AccountProfile.google(subject = "107", email = "anna@example.com", name = "Anna Bright")

    @Test
    fun guestSeesTheGoogleSignInAndADisabledCloudSwitch() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            ForeignLanguageLearnerTheme {
                androidx.compose.foundation.layout.Column {
                    AccountSection(
                        state = AccountUiState(),
                        actions = AccountActions.none.copy(signIn = { clicks += "signIn" }),
                        onOpenAccount = { clicks += "open" },
                    )
                    ContextualTranslationSection(AccountUiState(), enabled = false, onToggle = {})
                }
            }
        }
        compose.onNodeWithTag("account.guest").assertIsDisplayed()
        compose.onNodeWithTag("account.google").assertIsDisplayed().assertIsEnabled().performClick()
        compose.onNodeWithTag("account.sign-out").assertDoesNotExist()
        compose.onNodeWithTag("account.switch").assertDoesNotExist()
        compose.onNodeWithTag("account.operator").assertDoesNotExist()
        compose.onNodeWithTag("settings.cloud-analysis").assertIsNotEnabled().assertIsOff()
        compose.onNodeWithTag("settings.provider-description").assertIsDisplayed()
        compose.onNodeWithTag("account.open").performClick()
        assertEquals(listOf("signIn", "open"), clicks)
    }

    @Test
    fun signedInOperatorSeesNameBadgeSwitchAndSignOutWithConfirmation() {
        val clicks = mutableListOf<String>()
        val state = AccountUiState(profile = account, cloudSession = true, isOperator = true)
        compose.setContent {
            ForeignLanguageLearnerTheme {
                androidx.compose.foundation.layout.Column {
                    AccountSection(
                        state = state,
                        actions = AccountActions.none.copy(
                            switchAccount = { clicks += "switch" },
                            signOut = { clicks += "signOut" },
                        ),
                        onOpenAccount = {},
                    )
                    ContextualTranslationSection(state, enabled = false, onToggle = { clicks += "toggle:$it" })
                }
            }
        }
        compose.onNodeWithTag("account.signed-in").assertTextEquals("Anna Bright")
        compose.onNodeWithText("anna@example.com").assertIsDisplayed()
        compose.onNodeWithTag("account.operator").assertIsDisplayed()
        compose.onNodeWithTag("account.google").assertDoesNotExist()
        compose.onNodeWithTag("account.session-ended").assertDoesNotExist()
        compose.onNodeWithTag("account.switch").assertIsEnabled().performClick()
        compose.onNodeWithTag("settings.cloud-analysis").assertIsEnabled().performClick()

        compose.onNodeWithTag("account.sign-out").performClick()
        compose.onNodeWithText("Sign out?").assertIsDisplayed()
        compose.onNodeWithTag("account.sign-out.confirm").performClick()
        compose.onNodeWithText("Sign out?").assertDoesNotExist()
        assertEquals(listOf("switch", "toggle:true", "signOut"), clicks)
    }

    @Test
    fun endedCloudSessionAsksToSignInAgainAndTheTransferOfferShowsThreeChoices() {
        val decisions = mutableListOf<String>()
        compose.setContent {
            ForeignLanguageLearnerTheme {
                AccountSection(
                    state = AccountUiState(profile = account, cloudSession = false, transferOffer = null),
                    actions = AccountActions.none,
                    onOpenAccount = {},
                )
            }
        }
        compose.onNodeWithTag("account.session-ended").assertIsDisplayed()
        compose.onNodeWithTag("account.switch").assertTextEquals("Sign in again")

        val offer = AccountProfile.google(subject = "108", email = "new@example.com", name = null)
        compose.setContent {
            ForeignLanguageLearnerTheme {
                AccountSection(
                    state = AccountUiState(transferOffer = offer),
                    actions = AccountActions.none.copy(
                        resolveTransfer = { target, move -> decisions += "${target.email}:$move" },
                    ),
                    onOpenAccount = {},
                )
            }
        }
        compose.onNodeWithText("Move guest data to this account?").assertIsDisplayed()
        compose.onNodeWithText("new@example.com", substring = true).assertIsDisplayed()
        compose.onNodeWithTag("account.transfer.keep").assertIsDisplayed()
        compose.onNodeWithTag("account.transfer.cancel").assertIsDisplayed()
        compose.onNodeWithTag("account.transfer.move").performClick()
        assertEquals(listOf("new@example.com:true"), decisions)
    }
}
