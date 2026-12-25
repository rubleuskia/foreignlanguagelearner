package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RangeSlider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.PrimaryAction
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import java.util.Locale

/** `PhraseAudioEditing.swift`: two handles over a ±5 s window, a numeric nudge, a preview and Save. */
@Composable
fun PhraseAudioEditorScreen(navController: NavController, viewModel: PhraseAudioEditorViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(state.saved) {
        if (state.saved) navController.popBackStack<Route.PhraseAudioEditor>(inclusive = true)
    }
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("audio-editor"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(state.title, style = MaterialTheme.typography.titleLarge)
        SectionTitle(
            stringResource(
                if (viewModel.mode == PhraseAudioMode.SENTENCE) R.string.phrase_boundaries else R.string.audio_boundaries,
            ),
        )
        val bounds = state.bounds
        if (!state.loaded || bounds == null) {
            Text(stringResource(R.string.audio_boundaries_0_1_s), color = MaterialTheme.colorScheme.onSurfaceVariant)
            return
        }
        Text(
            stringResource(R.string.start_s_end_s, seconds(bounds.start), seconds(bounds.end)),
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("audio-editor.seconds"),
        )
        val window = state.window
        RangeSlider(
            value = bounds.start.toFloat()..bounds.end.toFloat(),
            onValueChange = { range ->
                if (range.start.toDouble() != bounds.start) {
                    viewModel.changeBoundary(
                        range.start.toDouble(),
                        isEnd = false,
                    )
                }
                if (range.endInclusive.toDouble() != bounds.end) {
                    viewModel.changeBoundary(
                        range.endInclusive.toDouble(),
                        isEnd = true,
                    )
                }
            },
            valueRange = window.start.toFloat()..window.endInclusive.toFloat(),
            modifier = Modifier.fillMaxWidth().testTag("audio-editor.range"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = state.zoomed,
                onClick = { viewModel.setZoomed(true) },
                label = { Text(stringResource(R.string.zoom_to_phrase)) },
            )
            FilterChip(
                selected = !state.zoomed,
                onClick = { viewModel.setZoomed(false) },
                label = { Text(stringResource(R.string.show_whole_track)) },
            )
        }
        SectionTitle(stringResource(R.string.move_boundary))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !state.editingEnd,
                onClick = { viewModel.setEditingEnd(false) },
                label = { Text(stringResource(R.string.start)) },
                modifier = Modifier.testTag("audio-editor.start-slider"),
            )
            FilterChip(
                selected = state.editingEnd,
                onClick = { viewModel.setEditingEnd(true) },
                label = { Text(stringResource(R.string.end)) },
                modifier = Modifier.testTag("audio-editor.end-slider"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = !state.later,
                onClick = { viewModel.setLater(false) },
                label = { Text(stringResource(R.string.earlier)) },
            )
            FilterChip(
                selected = state.later,
                onClick = { viewModel.setLater(true) },
                label = { Text(stringResource(R.string.later)) },
            )
        }
        val amount = rememberFieldText(state.amountText, viewModel::setAmountText)
        OutlinedTextField(
            value = amount.text,
            onValueChange = amount::edit,
            label = { Text(stringResource(R.string.seconds_5fb1db52)) },
            singleLine = true,
            isError = state.invalidAmount,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier = Modifier.fillMaxWidth().testTag("audio-editor.amount"),
        )
        if (state.invalidAmount) {
            Text(
                stringResource(R.string.choose_a_positive_number_of_seconds_boundaries_must_stay),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
        OutlinedButton(onClick = viewModel::applyShift, modifier = Modifier.testTag("audio-editor.apply")) {
            Text(stringResource(R.string.apply_shift))
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = viewModel::togglePreview, modifier = Modifier.testTag("audio-editor.preview")) {
                Text(stringResource(if (state.isPreviewing) R.string.stop_preview else R.string.play_preview))
            }
            if (state.isManual || state.resetRequested) {
                OutlinedButton(
                    onClick = viewModel::resetToAutomatic,
                    modifier = Modifier.testTag("audio-editor.reset"),
                ) {
                    Text(stringResource(R.string.reset_to_automatic_boundaries))
                }
            }
        }
        if (state.resetRequested) {
            Text(
                stringResource(R.string.automatic_boundaries_will_be_restored_when_you_save),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        PrimaryAction(
            stringResource(R.string.save),
            viewModel::save,
            Modifier.testTag("audio-editor.save"),
            enabled = state.isValid,
        )
        Button(
            onClick = { navController.closePage() },
            modifier = Modifier.fillMaxWidth().testTag("audio-editor.cancel"),
        ) {
            Text(stringResource(R.string.cancel))
        }
    }
    MessageAlert(
        stringResource(R.string.dictionary_error),
        state.error?.let { Localize.text(context, it) },
        viewModel::clearError,
    )
}

private fun seconds(value: Double): String = String.format(Locale.ROOT, "%.1f", value)
