package com.rubleuskia.foreignlanguagelearner.ui.account

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize

/** The account page: who is signed in, the Google sign-in, the busy state while the browser is open, errors with retry. */
@Composable
fun AccountScreen(viewModel: AccountViewModel = hiltViewModel()) {
    val state by viewModel.account.state.collectAsStateWithLifecycle()
    val actions = rememberAccountActions(viewModel.account)
    AccountContent(state, actions)
}

@Composable
fun AccountContent(state: AccountUiState, actions: AccountActions, modifier: Modifier = Modifier) {
    val profile = state.profile
    val context = LocalContext.current
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 16.dp)
            .testTag("account.screen"),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        AccountAvatar(profile, size = 72.dp)
        Spacer(Modifier.height(12.dp))
        if (profile.isGuest) {
            Text(
                stringResource(R.string.guest),
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.testTag("account.guest"),
            )
        } else {
            Text(
                profile.displayName,
                style = MaterialTheme.typography.headlineSmall,
                textAlign = TextAlign.Center,
                modifier = Modifier.testTag("account.signed-in"),
            )
            profile.email?.takeIf { it != profile.displayName }?.let { email ->
                Text(
                    email,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (state.isOperator) OperatorBadge(Modifier.padding(top = 8.dp))
        }
        Spacer(Modifier.height(24.dp))
        when (val status = state.status) {
            is AccountStatus.Error -> {
                Text(
                    Localize.message(context, status.message),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(bottom = 8.dp).testTag("account.message"),
                )
                OutlinedButton(
                    onClick = if (profile.isGuest) actions.retrySignIn else actions.switchAccount,
                    modifier = Modifier.padding(bottom = 16.dp).testTag("account.retry"),
                ) { Text(stringResource(R.string.retry)) }
            }
            else -> Unit
        }
        state.notice?.let {
            Text(
                stringResource(it),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(bottom = 16.dp).testTag("account.notice"),
            )
        }
        AccountControls(state, actions, compact = false)
        Spacer(Modifier.height(16.dp))
        Text(
            stringResource(R.string.each_account_keeps_its_own_books_dictionary_progress_and),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.selected_text_and_bounded_context_are_sent_through_our_37da02e1),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    AccountDialogs(state, actions)
}
