package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** R4-PAR-01: files that stay after a deletion are named on the account page and in the settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class AccountNoticeTest {
    @get:Rule val compose = createComposeRule()

    private val text = "The account is deleted. Its data on this device will be removed the next time the app starts."
    private val state = AccountUiState(notice = R.string.the_account_is_deleted_its_data_on_this_device_will_be)

    /** "Retry" would open the sign-in, which keeps the files. */
    @Test
    fun theAccountPageShowsTheNoticeWithoutARetry() {
        compose.setContent { ForeignLanguageLearnerTheme { AccountContent(state, AccountActions.none) } }
        compose.onNodeWithTag("account.notice").assertIsDisplayed().assertTextEquals(text)
        compose.onNodeWithTag("account.retry").assertDoesNotExist()
    }

    @Test
    fun theSettingsShowTheNotice() {
        compose.setContent { ForeignLanguageLearnerTheme { AccountCopy(state) } }
        compose.onNodeWithTag("account.message").assertIsDisplayed().assertTextEquals(text)
    }
}
