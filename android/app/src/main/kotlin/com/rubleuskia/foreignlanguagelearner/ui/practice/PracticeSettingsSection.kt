package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.learning.PracticeSettings
import com.rubleuskia.foreignlanguagelearner.di.PracticeServices
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** The three drafts, whether they parse, and the confirmation after a save (`PracticeSettingsView`). */
data class PracticeSettingsUiState(
    val drafts: List<String> = emptyList(),
    val saved: Boolean = false,
) {
    val values: List<Double>? get() = PracticeSettings.parseCooldowns(drafts)
    val loaded: Boolean get() = drafts.isNotEmpty()
}

private data class SettingsControls(val drafts: List<String>? = null, val saved: Boolean = false)

@HiltViewModel
class PracticeSettingsViewModel @Inject constructor(private val services: PracticeServices) : ViewModel() {
    private val settings: PracticeSettings get() = services.entry.practiceSettings()
    private val controls = MutableStateFlow(SettingsControls())

    val state: StateFlow<PracticeSettingsUiState> = combine(controls, settings.cooldownHours) { local, stored ->
        PracticeSettingsUiState(drafts = local.drafts ?: stored.map(::draft), saved = local.saved)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), PracticeSettingsUiState())

    fun setDraft(index: Int, value: String) {
        val current = state.value.drafts.toMutableList()
        if (index !in current.indices) return
        current[index] = value
        controls.update { it.copy(drafts = current, saved = false) }
    }

    /** "Save cooldowns": the values apply to the next round. */
    fun save() {
        val values = state.value.values ?: return
        viewModelScope.launch {
            settings.saveCooldownHours(values)
            controls.update { it.copy(drafts = null, saved = true) }
        }
    }

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L

        /** `String(Double)` on iOS prints `24.0`; whole hours read better as `24`. */
        fun draft(
            hours: Double,
        ): String = if (hours == hours.toLong().toDouble()) hours.toLong().toString() else hours.toString()
    }
}

/** The "Phrase cooldown" section of Settings: hours for levels 1–3, saved explicitly. */
@Composable
fun PracticeSettingsSection(modifier: Modifier = Modifier, viewModel: PracticeSettingsViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    PracticeSettingsContent(state, onDraft = viewModel::setDraft, onSave = viewModel::save, modifier = modifier)
}

@Composable
fun PracticeSettingsContent(
    state: PracticeSettingsUiState,
    onDraft: (Int, String) -> Unit,
    onSave: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().testTag("settings.cooldown"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = stringResource(R.string.phrase_cooldown),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp),
        )
        state.drafts.forEachIndexed { index, draft ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.level_d_hours, index + 1), modifier = Modifier.weight(1f))
                val hours = rememberFieldText(draft) { onDraft(index, it) }
                OutlinedTextField(
                    value = hours.text,
                    onValueChange = hours::edit,
                    singleLine = true,
                    label = { Text(stringResource(R.string.hours)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.width(120.dp).testTag("settings.cooldown.level.${index + 1}"),
                )
            }
        }
        OutlinedButton(
            onClick = onSave,
            enabled = state.loaded && state.values != null,
            modifier = Modifier.testTag("settings.cooldown.save"),
        ) { Text(stringResource(R.string.save_cooldowns)) }
        if (state.loaded && state.values == null) {
            Text(
                stringResource(R.string.enter_a_non_negative_number_of_hours_for_each_level),
                style = MaterialTheme.typography.bodySmall,
                color = AnswerColors.negative,
            )
        }
        if (state.saved) {
            Text(
                stringResource(R.string.cooldown_settings_saved),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag("settings.cooldown.saved"),
            )
        }
        Text(
            stringResource(R.string.global_settings_for_new_practice_rounds_set_0_to_disable_a),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}
