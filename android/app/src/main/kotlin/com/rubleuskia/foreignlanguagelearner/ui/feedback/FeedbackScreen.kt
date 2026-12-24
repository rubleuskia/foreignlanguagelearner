package com.rubleuskia.foreignlanguagelearner.ui.feedback

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackDraft
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackLimitException
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackMessage
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackStatus
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountControls
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountCopy
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountDialogs
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountViewModel
import com.rubleuskia.foreignlanguagelearner.ui.account.rememberAccountActions
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val FORM_LINES = 4
private const val FORM_MAXIMUM_LINES = 12

/** "Send feedback" (`FeedbackView`): the message form and the account's earlier messages with their answers. */
@Composable
fun FeedbackScreen(viewModel: FeedbackViewModel = hiltViewModel(), accounts: AccountViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val account by accounts.account.state.collectAsStateWithLifecycle()
    LaunchedEffect(account.profile.id) { if (!account.profile.isGuest) viewModel.load() }
    FeedbackContent(
        state = state,
        signedIn = !account.profile.isGuest,
        onText = viewModel::setText,
        onSend = viewModel::send,
        onRefresh = viewModel::reload,
        signIn = {
            val actions = rememberAccountActions(accounts.account)
            AccountControls(account, actions, compact = true)
            AccountCopy(account)
            AccountDialogs(account, actions)
        },
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedbackContent(
    state: FeedbackUiState,
    signedIn: Boolean,
    onText: (String) -> Unit,
    onSend: () -> Unit,
    onRefresh: () -> Unit,
    signIn: @Composable () -> Unit = {},
) {
    if (!signedIn) {
        FeedbackColumn {
            Text(
                stringResource(R.string.sign_in_to_send_feedback_the_answer_comes_to_your_account),
                Modifier.testTag("feedback.sign-in"),
            )
            signIn()
        }
        return
    }
    val refreshing = state.loading && state.list != null
    PullToRefreshBox(isRefreshing = refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
        FeedbackColumn {
            if (state.sending || state.loading && !refreshing) LinearProgressIndicator(Modifier.fillMaxWidth())
            FeedbackForm(state, onText, onSend)
            FeedbackMessages(state, onRefresh)
        }
    }
}

@Composable
private fun FeedbackColumn(content: @Composable ColumnScope.() -> Unit) = Column(
    Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("feedback.screen"),
    verticalArrangement = Arrangement.spacedBy(16.dp),
    content = content,
)

/** The earlier messages; after a failed request, why it failed and "Retry". */
@Composable
private fun FeedbackMessages(state: FeedbackUiState, onRefresh: () -> Unit) {
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        localizedMessage(state.loadError)?.let { error ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    error,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).testTag("feedback.load-error"),
                )
                TextButton(onClick = onRefresh, modifier = Modifier.testTag("feedback.retry")) {
                    Text(stringResource(R.string.retry))
                }
            }
        }
        val items = state.list?.items.orEmpty()
        if (items.isNotEmpty()) {
            Text(stringResource(R.string.your_messages), style = MaterialTheme.typography.titleMedium)
            items.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider()
                FeedbackRow(item)
            }
        }
    }
}

@Composable
private fun FeedbackForm(state: FeedbackUiState, onText: (String) -> Unit, onSend: () -> Unit) {
    if (state.limitReached) {
        Text(
            stringResource(R.string.too_many_messages_are_waiting_for_an_answer_you_can_write),
            Modifier.testTag("feedback.limit"),
        )
    } else {
        val tooLong = state.length > FeedbackDraft.MAXIMUM_LENGTH
        val field = rememberFieldText(state.text, onText)
        OutlinedTextField(
            value = field.text,
            onValueChange = field::edit,
            enabled = !state.sending,
            placeholder = { Text(stringResource(R.string.what_does_not_work_or_what_is_missing)) },
            isError = tooLong,
            supportingText = if (tooLong) {
                {
                    Text(
                        stringResource(
                            R.string.the_message_is_too_long_d_of_d_characters,
                            state.length,
                            FeedbackDraft.MAXIMUM_LENGTH,
                        ),
                    )
                }
            } else {
                null
            },
            minLines = FORM_LINES,
            maxLines = FORM_MAXIMUM_LINES,
            modifier = Modifier.fillMaxWidth().testTag("feedback.text"),
        )
        Text(
            stringResource(R.string.the_app_version_device_model_system_version_and_language),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onSend, enabled = state.canSend, modifier = Modifier.testTag("feedback.send")) {
            Text(stringResource(R.string.send))
        }
    }
    if (state.error != null && !(state.limitReached && state.error.key == FeedbackLimitException.MESSAGE)) {
        Text(
            localizedMessage(state.error).orEmpty(),
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag("feedback.error"),
        )
    }
}

@Composable
private fun FeedbackRow(item: FeedbackMessage) {
    val pending = item.status == FeedbackStatus.PENDING
    val secondary = MaterialTheme.colorScheme.onSurfaceVariant
    SelectionContainer {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(if (pending) R.string.waiting_for_an_answer else R.string.answered),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (pending) secondary else MaterialTheme.colorScheme.primary,
                )
                Text(date(item.createdAt), style = MaterialTheme.typography.labelMedium, color = secondary)
            }
            Text(item.text)
            item.answer?.let { answer ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.medium,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(stringResource(R.string.answer), style = MaterialTheme.typography.labelMedium)
                        Text(answer, Modifier.testTag("feedback.answer"))
                    }
                }
            }
        }
    }
}

@Composable
private fun date(epochSeconds: Long): String = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
    .withLocale(LocalConfiguration.current.locales[0])
    .format(Instant.ofEpochSecond(epochSeconds).atZone(ZoneId.systemDefault()))
