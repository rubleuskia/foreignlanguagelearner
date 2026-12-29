package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.account.AccountProfile
import com.rubleuskia.foreignlanguagelearner.core.account.SignInProvider
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.PrimaryAction
import com.rubleuskia.foreignlanguagelearner.ui.premium.SUBSCRIPTIONS_URL

/**
 * The account section of Settings (`AccountSection` in `AccountViews.swift`): who is signed in, sign in with
 * Google, switch or sign out, and the dialogs of the sign-out and the one-time guest transfer. Pure: state in,
 * actions out. The test tags repeat the iOS accessibility identifiers (`account.guest`, `account.google`, …).
 */
@Composable
fun AccountSection(
    state: AccountUiState,
    actions: AccountActions,
    onOpenAccount: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.account),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        AccountRow(state, onOpenAccount)
        AccountControls(state, actions, compact = true)
        AccountCopy(state)
    }
    AccountDialogs(state, actions)
}

/** Avatar, name or "Guest", e-mail and the operator badge; opens the account screen. */
@Composable
fun AccountRow(state: AccountUiState, onOpenAccount: () -> Unit, modifier: Modifier = Modifier) {
    val profile = state.profile
    val openLabel = stringResource(R.string.android_open_account)
    Row(
        modifier
            .fillMaxWidth()
            .clickable(enabled = !state.busy, onClickLabel = openLabel, onClick = onOpenAccount)
            .padding(vertical = 8.dp)
            .testTag("account.open"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AccountAvatar(profile, size = 40.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            if (profile.isGuest) {
                Text(
                    stringResource(R.string.guest),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("account.guest"),
                )
            } else {
                Text(
                    profile.displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.testTag("account.signed-in"),
                )
                val secondary = profile.email?.takeIf { it != profile.displayName } ?: stringResource(R.string.google_account)
                Text(
                    secondary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.isOperator) OperatorBadge()
    }
}

@Composable
fun OperatorBadge(modifier: Modifier = Modifier) {
    Text(
        text = stringResource(R.string.android_operator),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onPrimary,
        modifier = modifier
            .background(MaterialTheme.colorScheme.primary, CircleShape)
            .padding(horizontal = 10.dp, vertical = 4.dp)
            .testTag("account.operator"),
    )
}

/** A circle with the account's initials, or a person glyph for the guest. */
@Composable
fun AccountAvatar(profile: AccountProfile, size: Dp, modifier: Modifier = Modifier) {
    Box(
        modifier.size(size).background(MaterialTheme.colorScheme.surfaceVariant, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        val initials = profile.initials
        if (profile.isGuest || initials.isEmpty()) {
            Icon(
                Icons.Filled.Person,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(size / 2),
            )
        } else {
            Text(
                initials,
                style = if (size >= 56.dp) MaterialTheme.typography.titleLarge else MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** "Sign in with Google" (`account.google`) or "Sign in with Apple" (`account.apple`), through the same hosted login. */
@Composable
private fun SignInButton(
    provider: SignInProvider,
    compact: Boolean,
    enabled: Boolean,
    onSignIn: (SignInProvider) -> Unit,
) {
    val label = stringResource(
        if (provider == SignInProvider.APPLE) R.string.sign_in_with_apple else R.string.sign_in_with_google,
    )
    val modifier = Modifier.testTag("account.${provider.key}")
    if (compact) {
        OutlinedButton(onClick = { onSignIn(provider) }, enabled = enabled, modifier = modifier) { Text(label) }
    } else {
        PrimaryAction(label, onClick = { onSignIn(provider) }, enabled = enabled, modifier = modifier)
    }
}

/**
 * Sign in with Google or Apple for the guest; switch, sign out, delete local data and delete the account. [compact] is the
 * Settings form (text buttons); the account screen uses full-width buttons.
 */
@Composable
fun AccountControls(state: AccountUiState, actions: AccountActions, compact: Boolean, modifier: Modifier = Modifier) {
    val profile = state.profile
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    var confirmDelete by rememberSaveable { mutableStateOf(false) }
    var confirmDeleteAccount by rememberSaveable { mutableStateOf(false) }
    val enabled = !state.busy
    Column(modifier.fillMaxWidth()) {
        if (profile.isGuest) {
            // Both providers, as on iOS: an account made with Apple on an iPhone is reached only through Apple.
            for (provider in SignInProvider.entries) SignInButton(provider, compact, enabled, actions.signIn)
        } else {
            if (!state.cloudSession) {
                Text(
                    stringResource(R.string.the_session_has_ended_sign_in_again_to_restore_the_full),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.tertiary,
                    modifier = Modifier.padding(vertical = 4.dp).testTag("account.session-ended"),
                )
            }
            val switchLabel = stringResource(
                when {
                    !state.cloudSession -> R.string.sign_in_again
                    profile.provider == AccountProfile.Provider.APPLE -> R.string.switch_account
                    else -> R.string.switch_google_account
                },
            )
            if (compact) {
                OutlinedButton(
                    onClick = actions.switchAccount,
                    enabled = enabled,
                    modifier = Modifier.testTag("account.switch"),
                ) {
                    Text(switchLabel)
                }
            } else {
                PrimaryAction(
                    switchLabel,
                    onClick = actions.switchAccount,
                    enabled = enabled,
                    modifier = Modifier.testTag("account.switch"),
                )
            }
            TextButton(
                onClick = { confirmSignOut = true },
                enabled = enabled,
                modifier = Modifier.testTag("account.sign-out"),
            ) {
                Text(stringResource(R.string.sign_out_dc1649a1), color = MaterialTheme.colorScheme.error)
            }
            TextButton(
                onClick = { confirmDelete = true },
                enabled = enabled,
                modifier = Modifier.testTag("account.delete-local"),
            ) {
                Text(
                    stringResource(R.string.android_delete_local_account_data),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            // The backend refuses to delete an operator's account.
            if (!state.isOperator) {
                TextButton(
                    onClick = { confirmDeleteAccount = true },
                    enabled = enabled,
                    modifier = Modifier.testTag("account.delete"),
                ) {
                    Text(stringResource(R.string.delete_account_1753c206), color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (state.busy) {
            InlineProgress(
                stringResource(if (profile.isGuest) R.string.android_signing_in else R.string.switching_account),
                modifier = Modifier.testTag("account.busy"),
            )
        }
    }
    if (confirmSignOut) {
        ConfirmDialog(
            title = stringResource(R.string.sign_out_b115557a),
            message = stringResource(R.string.this_account_s_data_stays_on_this_device_and_returns_when),
            confirmLabel = stringResource(R.string.sign_out_dc1649a1),
            confirmTag = "account.sign-out.confirm",
            onConfirm = {
                confirmSignOut = false
                actions.signOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
    if (confirmDelete) {
        ConfirmDialog(
            title = stringResource(R.string.android_delete_local_account_data_question),
            message = stringResource(R.string.android_delete_local_account_data_message),
            confirmLabel = stringResource(R.string.android_delete_local_account_data),
            confirmTag = "account.delete-local.confirm",
            onConfirm = {
                confirmDelete = false
                actions.deleteLocalData()
            },
            onDismiss = { confirmDelete = false },
        )
    }
    if (confirmDeleteAccount) {
        ConfirmDialog(
            title = stringResource(R.string.delete_account_f5842316),
            message = stringResource(R.string.your_account_your_messages_to_us_and_the_files_you_uploaded),
            confirmLabel = stringResource(R.string.delete_account_1753c206),
            confirmTag = "account.delete.confirm",
            extra = {
                val uriHandler = LocalUriHandler.current
                TextButton(
                    onClick = { uriHandler.openUri(SUBSCRIPTIONS_URL) },
                    modifier = Modifier.testTag("account.delete.subscription"),
                ) { Text(stringResource(R.string.manage_subscription)) }
            },
            onConfirm = {
                confirmDeleteAccount = false
                actions.deleteAccount()
            },
            onDismiss = { confirmDeleteAccount = false },
        )
    }
}

/** The explanation of per-account data and the last failure, localized from its English key. */
@Composable
fun AccountCopy(state: AccountUiState, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    Column(modifier.fillMaxWidth()) {
        Text(
            stringResource(R.string.each_account_keeps_its_own_books_dictionary_progress_and),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
        val message = state.message?.let { Localize.message(context, it) }
        val texts = listOfNotNull(message, state.notice?.let { stringResource(it) })
        if (texts.isNotEmpty()) {
            Text(
                texts.joinToString("\n"),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(vertical = 4.dp).testTag("account.message"),
            )
        }
    }
}

/** The guest-transfer question (`confirmationDialog` on iOS): move once, keep with the guest, or cancel the sign-in. */
@Composable
fun AccountDialogs(state: AccountUiState, actions: AccountActions) {
    val offer = state.transferOffer ?: return
    AlertDialog(
        onDismissRequest = actions.cancelTransfer,
        title = { Text(stringResource(R.string.move_guest_data_to_this_account)) },
        text = {
            Text(
                stringResource(
                    R.string.books_dictionary_progress_and_statistics_created_without_an,
                    offer.email ?: "Google",
                ),
            )
        },
        confirmButton = {
            Column(horizontalAlignment = Alignment.End) {
                TextButton(
                    onClick = { actions.resolveTransfer(offer, true) },
                    modifier = Modifier.testTag("account.transfer.move"),
                ) { Text(stringResource(R.string.move_to_account)) }
                TextButton(
                    onClick = { actions.resolveTransfer(offer, false) },
                    modifier = Modifier.testTag("account.transfer.keep"),
                ) { Text(stringResource(R.string.keep_with_guest)) }
                TextButton(onClick = actions.cancelSignIn, modifier = Modifier.testTag("account.transfer.cancel")) {
                    Text(stringResource(R.string.cancel))
                }
            }
        },
        modifier = Modifier.testTag("account.transfer"),
    )
}

@Composable
@Suppress("LongParameterList")
private fun ConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String,
    confirmTag: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    extra: (@Composable () -> Unit)? = null,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(message)
                extra?.invoke()
            }
        },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(confirmTag)) {
                Text(confirmLabel, color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}
