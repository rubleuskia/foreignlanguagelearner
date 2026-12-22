package com.rubleuskia.foreignlanguagelearner.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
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
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.settings.InterfaceLanguage

/** Language names are endonyms and stay untranslated, as in the iOS Settings screen. */
private val languageNames = mapOf("ru" to "Русский", "en" to "English", "pl" to "Polski")

/** Temporary settings: only the interface language until the account screen arrives in phase 8. */
@Composable
fun SettingsScreen(viewModel: SettingsViewModel = hiltViewModel()) {
    val selected by viewModel.interfaceLanguage.collectAsStateWithLifecycle()
    Column(
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).selectableGroup().testTag("settings.screen"),
    ) {
        Text(
            text = stringResource(R.string.interface_language),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        InterfaceLanguage.supported.forEach { tag ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(
                        selected = tag == selected,
                        role = Role.RadioButton,
                    ) { viewModel.selectInterfaceLanguage(tag) }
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
