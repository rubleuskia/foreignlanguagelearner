package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Wherever the app offers a sign-in it offers both providers, as iOS does: Premium belongs to the account, and an account
 * made with Apple on an iPhone is reached only through Apple.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class AccountSignInButtonsTest {
    @get:Rule val compose = createComposeRule()

    private val asked = ArrayList<String>()
    private val actions = AccountActions.none.copy(
        signIn = { asked += "sign in ${it.key}" },
        retrySignIn = { asked += "retry" },
        switchAccount = { asked += "switch" },
    )

    private fun show(state: AccountUiState, compact: Boolean = false) = compose.setContent {
        ForeignLanguageLearnerTheme { AccountControls(state, actions, compact) }
    }

    @Test
    fun aGuestIsOfferedGoogleAndApple() {
        show(AccountUiState())
        compose.onNodeWithTag("account.google").assertTextEquals("Sign in with Google").assertIsEnabled().performClick()
        compose.onNodeWithTag("account.apple").assertTextEquals("Sign in with Apple").assertIsEnabled().performClick()
        assertEquals(listOf("sign in google", "sign in apple"), asked)
        compose.onNodeWithTag("account.switch").assertDoesNotExist()
    }

    /** The short form of Settings, "How to get translations", feedback and the Premium page. */
    @Test
    fun theCompactFormOffersBothToo() {
        show(AccountUiState(), compact = true)
        compose.onNodeWithTag("account.apple").assertTextEquals("Sign in with Apple").performClick()
        compose.onNodeWithTag("account.google").performClick()
        assertEquals(listOf("sign in apple", "sign in google"), asked)
    }

    @Test
    fun bothWaitWhileASignInIsOpen() {
        show(AccountUiState(busy = true))
        compose.onNodeWithTag("account.google").assertIsNotEnabled()
        compose.onNodeWithTag("account.apple").assertIsNotEnabled()
    }

    @Test
    fun anAppleAccountSwitchesWithoutTheNameOfGoogle() {
        val apple = AccountProfile.account(SignInProvider.APPLE, "001", email = null, name = null)
        show(AccountUiState(profile = apple))
        compose.onNodeWithTag("account.apple").assertDoesNotExist()
        compose.onNodeWithTag("account.google").assertDoesNotExist()
        compose.onNodeWithTag("account.switch").assertTextEquals("Switch account").performClick()
        assertEquals(listOf("switch"), asked)
        assertEquals("Apple", apple.displayName)
    }

    @Test
    fun aGoogleAccountKeepsItsSwitch() {
        show(AccountUiState(profile = AccountProfile.google("107", "a@example.com", "Anna")))
        compose.onNodeWithTag("account.switch").assertTextEquals("Switch Google account")
    }

    @Test
    fun anEndedSessionOfEitherAccountIsSignedInAgain() {
        val apple = AccountProfile.account(SignInProvider.APPLE, "001", email = null, name = null)
        show(AccountUiState(profile = apple, cloudSession = false))
        compose.onNodeWithTag("account.switch").assertTextEquals("Sign in again")
    }
}
