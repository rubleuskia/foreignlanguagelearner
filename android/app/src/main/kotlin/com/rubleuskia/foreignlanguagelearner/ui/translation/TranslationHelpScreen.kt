package com.rubleuskia.foreignlanguagelearner.ui.translation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountSection
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountUiState
import com.rubleuskia.foreignlanguagelearner.ui.account.rememberAccountActions
import com.rubleuskia.foreignlanguagelearner.ui.settings.SettingsViewModel

/**
 * `TranslationHelpView` on iOS: one place that says where translations come from and offers the next step for
 * each source. Opened from the toast after saving a phrase, from the Explain and Ask sheets, and open to a phrase
 * without a translation, so a learner who has no language pack and no account never has to find the answer in
 * Settings. Signing in from here is done to translate: the cloud switch follows without another trip to Settings.
 */
@Composable
fun TranslationHelpScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel(),
    onEnterManually: (() -> Unit)? = null,
) {
    val cloudAnalysis by viewModel.cloudAnalysisEnabled.collectAsStateWithLifecycle()
    val account by viewModel.account.state.collectAsStateWithLifecycle()
    val actions = rememberAccountActions(viewModel.account)
    var knownProfile by rememberSaveable { mutableStateOf(account.profile.id) }
    LaunchedEffect(account.profile.id) {
        if (account.profile.id != knownProfile) {
            knownProfile = account.profile.id
            if (!account.profile.isGuest) viewModel.setCloudAnalysisEnabled(true)
        }
    }
    TranslationHelpContent(
        account = account,
        cloudAnalysisEnabled = cloudAnalysis,
        onToggleCloudAnalysis = viewModel::setCloudAnalysisEnabled,
        accountSection = {
            AccountSection(
                state = account,
                actions = actions,
                onOpenAccount = { navController.navigate(Route.Account) { launchSingleTop = true } },
            )
        },
        onEnterManually = onEnterManually,
    )
}

/** "How to get translations" where a phrase has no translation or the contextual one needs an account. */
@Composable
fun TranslationHelpButton(tag: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClick, modifier = modifier.testTag(tag)) {
        Icon(Icons.AutoMirrored.Outlined.HelpOutline, contentDescription = null)
        Spacer(Modifier.width(6.dp))
        Text(stringResource(R.string.how_to_get_translations))
    }
}

/**
 * The three ways to a translation. [onEnterManually] opens the phrase's own translation editor when the help is
 * shown from a phrase; without it the third way is a text only.
 */
@Composable
fun TranslationHelpContent(
    account: AccountUiState,
    cloudAnalysisEnabled: Boolean,
    onToggleCloudAnalysis: (Boolean) -> Unit,
    accountSection: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onEnterManually: (() -> Unit)? = null,
) {
    Column(
        modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("translation-help"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Secondary(stringResource(R.string.phrases_need_a_russian_translation_before_practice_there))
        SectionTitle(stringResource(R.string.n_1_sign_in_with_google))
        Text(
            stringResource(R.string.contextual_translation_with_notes_on_grammar_and_word_use),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (!account.profile.isGuest) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stringResource(R.string.enable_cloud_analysis),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = cloudAnalysisEnabled,
                    onCheckedChange = onToggleCloudAnalysis,
                    enabled = !account.busy,
                    modifier = Modifier.testTag("translation-help.cloud-analysis"),
                )
            }
        }
        Secondary(stringResource(R.string.selected_text_and_bounded_context_are_sent_through_our_37da02e1))
        accountSection()
        SectionTitle(stringResource(R.string.android_language_pack))
        Text(stringResource(R.string.android_language_pack_hint), style = MaterialTheme.typography.bodyMedium)
        SectionTitle(stringResource(R.string.n_3_your_own_translation))
        Text(
            stringResource(R.string.type_the_translation_yourself_on_the_phrase_page_the_phrase),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (onEnterManually != null) {
            TextButton(onClick = onEnterManually, modifier = Modifier.testTag("translation-help.enter-own")) {
                Text(stringResource(R.string.enter_my_own))
            }
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(top = 12.dp))
}

@Composable
private fun Secondary(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
