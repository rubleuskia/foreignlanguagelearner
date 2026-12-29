package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** The account screen's view model: the process-wide [AccountModel] behind a screen-scoped owner. */
@HiltViewModel
class AccountViewModel @Inject constructor(val account: AccountModel) : ViewModel()

/** What the account rows can do; built from the model with the activity context the browser needs. */
data class AccountActions(
    val signIn: (SignInProvider) -> Unit,
    /** After a failed sign-in of the guest: the same provider again. */
    val retrySignIn: () -> Unit,
    val switchAccount: () -> Unit,
    val signOut: () -> Unit,
    val deleteLocalData: () -> Unit,
    val deleteAccount: () -> Unit,
    val resolveTransfer: (target: AccountProfile, move: Boolean) -> Unit,
    val cancelTransfer: () -> Unit,
    val cancelSignIn: () -> Unit,
) {
    companion object {
        val none = AccountActions({}, {}, {}, {}, {}, {}, { _, _ -> }, {}, {})
    }
}

@Composable
fun rememberAccountActions(model: AccountModel): AccountActions {
    val context = LocalContext.current
    return remember(model, context) {
        AccountActions(
            signIn = { model.signIn(context, it) },
            retrySignIn = { model.retrySignIn(context) },
            switchAccount = { model.switchAccount(context) },
            signOut = model::signOut,
            deleteLocalData = model::deleteLocalData,
            deleteAccount = model::deleteAccount,
            resolveTransfer = model::resolveTransfer,
            cancelTransfer = model::cancelTransfer,
            cancelSignIn = model::cancelSignIn,
        )
    }
}

/** A sign-in whose browser tab was closed is cancelled when the activity resumes. */
@Composable
fun AccountHost(model: AccountModel) {
    val context = LocalContext.current
    LifecycleResumeEffect(model) {
        model.onResumed(context)
        onPauseOrDispose { }
    }
}
