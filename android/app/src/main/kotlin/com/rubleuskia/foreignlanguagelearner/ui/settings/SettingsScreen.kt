package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage
import com.rubleuskia.foreignlanguagelearner.premium.PremiumState
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.account.AccountSection
import com.rubleuskia.foreignlanguagelearner.ui.account.rememberAccountActions
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.SwitchRow
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.practice.PracticeSettingsSection
import com.rubleuskia.foreignlanguagelearner.ui.premium.PremiumViewModel

/** Language names are endonyms and stay untranslated, as in the iOS Settings screen. */
private val languageNames = mapOf("ru" to "Русский", "en" to "English", "pl" to "Polski")

/** `ContextualTranslationSettingsView`: account, interface language, contextual translation, practice cooldowns. */
/** `ContextualTranslationSettingsView`: account, interface language, help and tutorial, contextual translation. */
@Composable
fun SettingsScreen(
    navController: NavController,
    viewModel: SettingsViewModel = hiltViewModel(),
    premiumViewModel: PremiumViewModel = hiltViewModel(),
) {
    val selected by viewModel.interfaceLanguage.collectAsStateWithLifecycle()
    val cloudAnalysis by viewModel.cloudAnalysisEnabled.collectAsStateWithLifecycle()
    val account by viewModel.account.state.collectAsStateWithLifecycle()
    val onboarding by viewModel.onboarding.collectAsStateWithLifecycle()
    val tipsReset by viewModel.tipsReset.collectAsStateWithLifecycle()
    val reader by viewModel.reader.collectAsStateWithLifecycle()
    val actions = rememberAccountActions(viewModel.account)
    val premium by premiumViewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(account.profile.id) { premiumViewModel.refresh() }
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
            onOpenAccount = { navController.openPage(Route.Account) },
        )
        SectionDivider()
        PremiumRow(premium, onOpen = { navController.openPage(Route.Premium) })
        SectionDivider()
        InterfaceLanguageSection(selected, onSelect = viewModel::selectInterfaceLanguage)
        SectionDivider()
        HelpSection(
            tipsEnabled = onboarding?.enabled ?: true,
            tipsReset = tipsReset,
            onOpenGuide = { navController.openPage(Route.QuickGuide) },
            onToggleTips = viewModel::setTipsEnabled,
            onResetTips = viewModel::resetTips,
        )
        SectionDivider()
        AccessibilitySection(reader.differentiateWithoutColor, onToggle = viewModel::setDifferentiateWithoutColor)
        SectionDivider()
        ContextualTranslationSection(
            enabled = cloudAnalysis,
            signedIn = !account.profile.isGuest,
            onToggle = viewModel::setCloudAnalysisEnabled,
        )
        SectionDivider()
        PracticeSettingsSection()
        SectionDivider()
        LinkRow(
            label = stringResource(R.string.send_feedback),
            icon = Icons.AutoMirrored.Filled.Send,
            tag = "settings.feedback",
            onOpen = { navController.openPage(Route.Feedback) },
        )
        SectionDivider()
        val context = LocalContext.current
        val exportLogs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(LOGS_MIME)) { uri ->
            if (uri != null) viewModel.exportLogs(context.contentResolver, uri)
        }
        DiagnosticsSection(onExport = { exportLogs.launch(LOGS_FILE_NAME) })
    }
    val exportError by viewModel.exportError.collectAsStateWithLifecycle()
    MessageAlert(
        stringResource(R.string.could_not_export_logs),
        localizedMessage(exportError),
        onDismiss = viewModel::clearExportError,
    )
}

/** `ExportLogsButton`: the name the save sheet proposes and the type of the document. */
private const val LOGS_FILE_NAME = "language-learner-logs.json"
private const val LOGS_MIME = "application/json"

/** "Diagnostics" with `ExportLogsButton`: the contextual-translation log as a JSON document the user saves anywhere. */
@Composable
fun DiagnosticsSection(onExport: () -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.diagnostics),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        TextButton(onClick = onExport, modifier = Modifier.testTag("diagnostics.export-logs")) {
            Icon(Icons.Filled.Share, contentDescription = null)
            Text(stringResource(R.string.export_logs), Modifier.padding(start = 8.dp))
        }
    }
}

/** What Premium gives, or that it is active, before its page is opened. */
@Composable
internal fun PremiumRow(state: PremiumState, onOpen: () -> Unit) {
    LinkRow(
        label = stringResource(
            if (state.onSale && !state.premium) R.string.get_premium else R.string.premium_and_free_books,
        ),
        icon = Icons.Filled.Star,
        tag = "settings.premium",
        caption = stringResource(
            if (state.premium) R.string.premium_is_active else R.string.the_whole_catalog_and_your_own_books,
        ),
        onOpen = onOpen,
    )
}

/** A row that opens a page of its own: "Premium and free books", "Send feedback". */
@Composable
private fun LinkRow(label: String, icon: ImageVector, tag: String, caption: String? = null, onOpen: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onOpen).padding(vertical = 12.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 12.dp)) {
            Text(label, style = MaterialTheme.typography.bodyLarge)
            if (caption != null) {
                Text(
                    caption,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("$tag-status"),
                )
            }
        }
    }
}

/** "Help and tutorial" (`OnboardingHelpSection`): the quick guide, "Show tips" and "Reset tips". */
@Composable
fun HelpSection(
    tipsEnabled: Boolean,
    tipsReset: Boolean,
    onOpenGuide: () -> Unit,
    onToggleTips: (Boolean) -> Unit,
    onResetTips: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("settings.help")) {
        Text(
            text = stringResource(R.string.help_and_tutorial),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        Text(
            stringResource(R.string.quick_guide),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenGuide)
                .padding(vertical = 12.dp)
                .testTag("settings.quick-guide"),
        )
        SwitchRow(
            label = stringResource(R.string.show_tips),
            checked = tipsEnabled,
            onToggle = onToggleTips,
            tag = "settings.show-tips",
        )
        TextButton(onClick = onResetTips, modifier = Modifier.testTag("settings.reset-tips")) {
            Text(stringResource(R.string.reset_tips))
        }
        if (tipsReset) {
            Text(
                stringResource(
                    if (tipsEnabled) {
                        R.string.tips_will_appear_next_time_you_open_the_relevant_screens
                    } else {
                        R.string.tips_reset_enable_show_tips_to_see_them_again
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 4.dp).testTag("settings.tips-reset"),
            )
        }
    }
}

/** Android only: the reader's "differentiate without colour", which iOS takes from the system (see DECISIONS.md). */
@Composable
fun AccessibilitySection(
    differentiateWithoutColor: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.android_accessibility),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        SwitchRow(
            label = stringResource(R.string.android_differentiate_without_colour),
            checked = differentiateWithoutColor,
            onToggle = onToggle,
            tag = "settings.differentiate-without-colour",
        )
        Text(
            stringResource(R.string.android_differentiate_without_colour_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp),
        )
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
 * "Enable cloud analysis" with the consent sentence of iOS, which asks the guest to sign in. The switch itself is
 * always enabled, as the iOS toggle: the choice is a device setting, kept for when an account is signed in.
 */
@Composable
fun ContextualTranslationSection(
    enabled: Boolean,
    signedIn: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth()) {
        Text(
            text = stringResource(R.string.contextual_translation),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        SwitchRow(
            label = stringResource(R.string.enable_cloud_analysis),
            checked = enabled,
            onToggle = onToggle,
            tag = "settings.cloud-analysis",
        )
        Text(
            stringResource(
                if (signedIn) {
                    R.string.selected_text_and_bounded_context_are_sent_through_our_37da02e1
                } else {
                    R.string.selected_text_and_bounded_context_are_sent_through_our_7d923a64
                },
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 4.dp).testTag("settings.provider-description"),
        )
    }
}
