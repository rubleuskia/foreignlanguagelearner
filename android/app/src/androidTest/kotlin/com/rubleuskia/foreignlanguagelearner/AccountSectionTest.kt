package com.rubleuskia.foreignlanguagelearner

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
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

    /** The rows merge their children's semantics (clickable), so tags are looked up in the unmerged tree. */
    private fun tag(value: String) = compose.onNodeWithTag(value, useUnmergedTree = true)

    @Test
    fun guestSeesTheGoogleSignInAndAnEnabledCloudSwitch() {
        val clicks = mutableListOf<String>()
        compose.setContent {
            ForeignLanguageLearnerTheme {
                androidx.compose.foundation.layout.Column {
                    AccountSection(
                        state = AccountUiState(),
                        actions = AccountActions.none.copy(signIn = { clicks += "signIn ${it.key}" }),
                        onOpenAccount = { clicks += "open" },
                    )
                    ContextualTranslationSection(enabled = false, signedIn = false, onToggle = {})
                }
            }
        }
        tag("account.guest").assertIsDisplayed()
        tag("account.google").assertIsDisplayed().assertIsEnabled().performClick()
        tag("account.apple").assertIsDisplayed().assertIsEnabled().performClick()
        tag("account.sign-out").assertDoesNotExist()
        tag("account.switch").assertDoesNotExist()
        tag("account.operator").assertDoesNotExist()
        tag("settings.cloud-analysis").assertIsEnabled().assertIsOff()
        tag("settings.provider-description").assertIsDisplayed()
        tag("account.open").performClick()
        assertEquals(listOf("signIn google", "signIn apple", "open"), clicks)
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
                    ContextualTranslationSection(
                        enabled = false,
                        signedIn = false,
                        onToggle = { clicks += "toggle:$it" },
                    )
                }
            }
        }
        tag("account.signed-in").assertTextEquals("Anna Bright")
        compose.onNodeWithText("anna@example.com").assertIsDisplayed()
        tag("account.operator").assertIsDisplayed()
        tag("account.google").assertDoesNotExist()
        tag("account.session-ended").assertDoesNotExist()
        tag("account.switch").assertIsEnabled().performClick()
        tag("settings.cloud-analysis").assertIsEnabled().performClick()

        tag("account.sign-out").performClick()
        compose.onNodeWithText("Sign out?").assertIsDisplayed()
        tag("account.sign-out.confirm").performClick()
        compose.onNodeWithText("Sign out?").assertDoesNotExist()
        assertEquals(listOf("switch", "toggle:true", "signOut"), clicks)
    }

    @Test
    fun deletingTheAccountIsConfirmedAndNotOfferedToOperators() {
        val clicks = mutableListOf<String>()
        val state = mutableStateOf(AccountUiState(profile = account, cloudSession = true))
        compose.setContent {
            ForeignLanguageLearnerTheme {
                AccountSection(
                    state = state.value,
                    actions = AccountActions.none.copy(deleteAccount = { clicks += "delete" }),
                    onOpenAccount = {},
                )
            }
        }
        tag("account.delete").performClick()
        compose.onNodeWithText("Delete account?").assertIsDisplayed()
        assertEquals(emptyList<String>(), clicks)
        tag("account.delete.confirm").performClick()
        assertEquals(listOf("delete"), clicks)
        state.value = state.value.copy(isOperator = true)
        compose.waitForIdle()
        tag("account.delete").assertDoesNotExist()
    }

    @Test
    fun endedCloudSessionAsksToSignInAgain() {
        compose.setContent {
            ForeignLanguageLearnerTheme {
                AccountSection(
                    state = AccountUiState(profile = account, cloudSession = false),
                    actions = AccountActions.none,
                    onOpenAccount = {},
                )
            }
        }
        tag("account.session-ended").assertIsDisplayed()
        tag("account.switch").assertIsDisplayed()
        compose.onNodeWithText("Sign in again").assertIsDisplayed()
        compose.onNodeWithText("Switch Google account").assertDoesNotExist()
    }

    @Test
    fun theTransferOfferShowsThreeChoicesAndReportsTheDecision() {
        val decisions = mutableListOf<String>()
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
        tag("account.transfer.keep").assertIsDisplayed()
        tag("account.transfer.cancel").assertIsDisplayed()
        tag("account.transfer.move").performClick()
        assertEquals(listOf("new@example.com:true"), decisions)
    }
}
