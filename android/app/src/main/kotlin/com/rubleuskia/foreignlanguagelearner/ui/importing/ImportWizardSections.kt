package com.rubleuskia.foreignlanguagelearner.ui.importing

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting

/**
 * The text of the book on the review step. A TXT chosen outside the archive is the text (`Text: <file>`), and the
 * archive's candidates are hidden, as on iOS; otherwise each candidate is a radio row.
 */
@Composable
internal fun TextSection(
    preview: BookImportService.Preview,
    state: ImportWizardUiState,
    onSelectCandidate: (String) -> Unit,
    onPickExternal: (Uri) -> Unit,
    onAddLater: () -> Unit,
) {
    val transcriptPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let(onPickExternal)
    }
    Section(stringResource(R.string.text)) {
        val external = state.externalTranscript
        if (preview.transcriptCandidates.isEmpty() && external == null) {
            Caption(stringResource(R.string.choose_txt_or_continue_without_text))
        }
        if (external == null) {
            preview.transcriptCandidates.forEach { candidate ->
                Row(
                    Modifier.fillMaxWidth().clickable {
                        onSelectCandidate(
                            candidate,
                        )
                    }.testTag("import.text.$candidate"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(
                        selected = state.transcriptPath == candidate,
                        onClick = { onSelectCandidate(candidate) },
                    )
                    Text(candidate, style = MaterialTheme.typography.bodyMedium)
                }
            }
        } else {
            Text(
                "${stringResource(R.string.text)}: ${external.displayName}",
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.testTag("import.text.external"),
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { transcriptPicker.launch(TEXT_TYPES) },
                modifier = Modifier.testTag("import.transcript"),
            ) {
                Text(stringResource(R.string.choose_txt))
            }
            if (state.hasText && !state.isUpdate) {
                TextButton(onClick = onAddLater) { Text(stringResource(R.string.add_later)) }
            }
        }
    }
}

/** The audio tracks of the review step; the order hint and the arrows show only when the order may change. */
@Composable
internal fun TracksSection(
    preview: BookImportService.Preview,
    state: ImportWizardUiState,
    onMove: (index: Int, offset: Int) -> Unit,
) {
    Section(stringResource(R.string.audio_tracks)) {
        state.synchronization?.let { Caption(stringResource(it.caption)) }
        if (state.canReorderTracks) Caption(stringResource(R.string.android_check_the_track_order_use_the_arrows))
        Text(stringResource(R.string.track_order), style = MaterialTheme.typography.labelLarge)
        state.orderedTracks.forEachIndexed { index, track ->
            TrackRow(
                track,
                index,
                state.orderedTracks.size,
                reorderable = state.canReorderTracks,
                onMove = { onMove(index, it) },
            )
        }
        if (preview.ignoredFileCount > 0) {
            Caption(stringResource(R.string.d_unrelated_files_will_be_ignored, preview.ignoredFileCount))
        }
    }
}

@Composable
private fun TrackRow(
    track: BookImportService.PreviewTrack,
    index: Int,
    count: Int,
    reorderable: Boolean,
    onMove: (Int) -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("import.track.${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("${index + 1}. ${track.title}", style = MaterialTheme.typography.bodyMedium)
            Text(
                Formatting.time(track.duration),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (reorderable) {
            IconButton(
                onClick = { onMove(-1) },
                enabled = index > 0,
                modifier = Modifier.testTag("import.track.${track.id}.up"),
            ) {
                Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.android_move_up))
            }
            IconButton(
                onClick = { onMove(1) },
                enabled = index < count - 1,
                modifier = Modifier.testTag("import.track.${track.id}.down"),
            ) {
                Icon(Icons.Filled.ArrowDownward, contentDescription = stringResource(R.string.android_move_down))
            }
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

private val BookSynchronizationState.caption: Int
    get() = when (this) {
        BookSynchronizationState.Untimed -> R.string.no_synchronization_you_can_read_and_listen_independently
        else -> R.string.synchronization_included_tracks_marked_for_review_may_need
    }
