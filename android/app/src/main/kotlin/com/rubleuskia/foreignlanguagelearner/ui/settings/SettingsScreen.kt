package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountSection
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountUiState
import com.rubleuskia.foreignlanguagelearner.ui.account.rememberAccountActions
import com.rubleuskia.foreignlanguagelearner.ui.practice.PracticeSettingsSection

/** Language names are endonyms and stay untranslated, as in the iOS Settings screen. */
private val languageNames = mapOf("ru" to "Русский", "en" to "English", "pl" to "Polski")

/** `ContextualTranslationSettingsView`: account, interface language, contextual translation, practice cooldowns. */
@Composable
fun SettingsScreen(navController: NavController, viewModel: SettingsViewModel = hiltViewModel()) {
    val selected by viewModel.interfaceLanguage.collectAsStateWithLifecycle()
    val cloudAnalysis by viewModel.cloudAnalysisEnabled.collectAsStateWithLifecycle()
    val account by viewModel.account.state.collectAsStateWithLifecycle()
    val actions = rememberAccountActions(viewModel.account)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("settings.screen"),
    ) {
        AccountSection(
            state = account,
            actions = actions,
            onOpenAccount = { navController.navigate(Route.Account) { launchSingleTop = true } },
        )
        SectionDivider()
        InterfaceLanguageSection(selected, onSelect = viewModel::selectInterfaceLanguage)
        SectionDivider()
        ContextualTranslationSection(account, cloudAnalysis, onToggle = viewModel::setCloudAnalysisEnabled)
        SectionDivider()
        PracticeSettingsSection()
    }
}

@Composable
private fun SectionDivider() {
    Spacer(Modifier.height(8.dp))
    HorizontalDivider()
    Spacer(Modifier.height(8.dp))
}

@Composable
private fun InterfaceLanguageSection(selected: String, onSelect: (String) -> Unit) {
    Column(Modifier.fillMaxWidth().selectableGroup().testTag("settings.interface-language")) {
        Text(
            text = stringResource(R.string.interface_language),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        InterfaceLanguage.supported.forEach { tag ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = tag == selected, role = Role.RadioButton) { onSelect(tag) }
                    .padding(vertical = 12.dp)
                    .testTag("settings.language.$tag"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = tag == selected, onClick = null)
                Text(
                    text = languageNames.getValue(tag),
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(start = 12.dp),
                )
            }
        }
    }
}

/**
 * "Enable cloud analysis" with the consent sentence of iOS. The switch needs a signed-in account: requests go
 * through the account's cloud session, so the guest sees it disabled with the explanation.
 */
@Composable
fun ContextualTranslationSection(
    account: AccountUiState,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val available = !account.profile.isGuest && !account.busy
    Column(modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.contextual_translation),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .toggleable(value = enabled, enabled = available, role = Role.Switch, onValueChange = onToggle)
                .padding(vertical = 8.dp)
                .testTag("settings.cloud-analysis"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.enable_cloud_analysis),
                style = MaterialTheme.typography.bodyLarge,
                color = if (available) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            Switch(checked = enabled, onCheckedChange = null, enabled = available)
        }
        Text(
            stringResource(R.string.selected_text_and_bounded_context_are_sent_through_our_286ca01e),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp).testTag("settings.provider-description"),
        )
    }
}
