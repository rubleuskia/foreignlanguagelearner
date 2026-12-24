package com.rubleuskia.foreignlanguagelearner.ui.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject

/** The account screen's view model: the process-wide [AccountModel] behind a screen-scoped owner. */
@HiltViewModel
class AccountViewModel @Inject constructor(val account: AccountModel) : ViewModel()

/** What the account rows can do; built from the model with the activity context the browser needs. */
data class AccountActions(
    val signIn: () -> Unit,
    val switchAccount: () -> Unit,
    val signOut: () -> Unit,
    val deleteLocalData: () -> Unit,
    val deleteAccount: () -> Unit,
    val resolveTransfer: (target: AccountProfile, move: Boolean) -> Unit,
    val cancelTransfer: () -> Unit,
    val cancelSignIn: () -> Unit,
) {
    companion object {
        val none = AccountActions({}, {}, {}, {}, {}, { _, _ -> }, {}, {})
    }
}

@Composable
fun rememberAccountActions(model: AccountModel): AccountActions {
    val context = LocalContext.current
    return remember(model, context) {
        AccountActions(
            signIn = { model.signIn(context) },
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

/**
 * The two effects the account needs from the activity: a sign-in whose browser tab was closed is cancelled when
 * the activity resumes, and a completed profile switch relaunches the activity so every screen and view model is
 * rebuilt on the new profile's services (iOS drops the whole view tree with the `ProfileSession`).
 */
@Composable
fun AccountHost(model: AccountModel, profileGeneration: Int) {
    val context = LocalContext.current
    LifecycleResumeEffect(model) {
        model.onResumed(context)
        onPauseOrDispose { }
    }
    val initialGeneration = remember { profileGeneration }
    LaunchedEffect(profileGeneration) {
        if (profileGeneration != initialGeneration) context.findActivity()?.relaunch()
    }
}

private fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}

/** A fresh task with a fresh activity: the old one and its view models are finished, not recreated. */
private fun Activity.relaunch() {
    startActivity(Intent(this, javaClass).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
    finish()
}
