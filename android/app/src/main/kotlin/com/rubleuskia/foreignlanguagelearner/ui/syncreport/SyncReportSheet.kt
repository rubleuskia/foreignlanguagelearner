package com.rubleuskia.foreignlanguagelearner.ui.syncreport

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportKind
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportSource
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import java.util.Locale

private const val SECONDS_PER_MINUTE = 60
private const val SECONDS_PER_HOUR = 3600

/**
 * "Report a sync issue" (`SyncReportSheet`): the moment is captured when the sheet opens, so the position and the cues
 * around it describe that moment even if playback continues while the user writes. The reader screen opens it;
 * [onSent] runs before [onDismiss] when the report went out (the reader's thank-you alert), and closing the sheet
 * either way forgets its form, so the next report starts afresh as a new iOS sheet would.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SyncReportSheet(
    source: SyncReportSource,
    track: LearningTrack,
    document: TranscriptDocument,
    playback: SyncReport.PlaybackState,
    onDismiss: () -> Unit,
    onSent: () -> Unit = {},
    viewModel: SyncReportViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val close = {
        viewModel.reset()
        onDismiss()
    }
    LaunchedEffect(source, track, playback) { viewModel.prepare(source, track, document, playback) }
    LaunchedEffect(state.sent) {
        if (state.sent) {
            onSent()
            close()
        }
    }
    ModalBottomSheet(
        onDismissRequest = { if (!state.sending) close() },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        SyncReportForm(
            state,
            onKind = viewModel::setKind,
            onComment = viewModel::setComment,
            onSend = viewModel::send,
            onCancel = close,
        )
    }
}

/** The form of the sheet; stateless so tests render it from a state value. */
@Composable
fun SyncReportForm(
    state: SyncReportUiState,
    onKind: (SyncReportKind) -> Unit,
    onComment: (String) -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val report = state.report
    Column(
        Modifier.fillMaxWidth().verticalScroll(
            rememberScrollState(),
        ).padding(horizontal = 20.dp, vertical = 8.dp).testTag("sync-report.sheet"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            stringResource(R.string.report_a_sync_issue),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(stringResource(R.string.captured_moment), style = MaterialTheme.typography.labelLarge)
        if (report != null) {
            LabeledRow(stringResource(R.string.track), report.track.title)
            LabeledRow(stringResource(R.string.position), formatTime(report.playback.position))
            state.activeText?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 4,
                )
            }
        }
        Text(
            stringResource(R.string.the_report_includes_the_book_and_track_this_position_the),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(stringResource(R.string.what_is_wrong), style = MaterialTheme.typography.labelLarge)
        Column(Modifier.selectableGroup().testTag("sync-report.kind")) {
            for (kind in SyncReportKind.entries) {
                Row(
                    Modifier.fillMaxWidth()
                        .selectable(selected = state.kind == kind, onClick = { onKind(kind) }, role = Role.RadioButton)
                        .padding(vertical = 4.dp)
                        .testTag("sync-report.kind.${kind.rawValue}"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = state.kind == kind, onClick = null)
                    Text(localizedMessage(kind.title).orEmpty(), Modifier.padding(start = 8.dp))
                }
            }
        }
        Text(stringResource(R.string.comment_optional), style = MaterialTheme.typography.labelLarge)
        val commentField = rememberFieldText(state.comment, onComment)
        OutlinedTextField(
            value = commentField.text,
            onValueChange = commentField::edit,
            placeholder = { Text(stringResource(R.string.for_example_the_highlight_is_one_sentence_behind)) },
            minLines = 2,
            maxLines = 6,
            modifier = Modifier.fillMaxWidth().testTag("sync-report.comment"),
        )
        state.error?.let {
            Text(
                localizedMessage(it).orEmpty(),
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.testTag("sync-report.error"),
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(bottom = 16.dp),
            horizontalArrangement = Arrangement.End,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onCancel,
                enabled = !state.sending,
                modifier = Modifier.testTag("sync-report.cancel"),
            ) {
                Text(stringResource(R.string.cancel))
            }
            if (state.sending) {
                CircularProgressIndicator(Modifier.size(24.dp).padding(start = 8.dp), strokeWidth = 2.dp)
            } else {
                TextButton(
                    onClick = onSend,
                    enabled = report != null,
                    modifier = Modifier.testTag("sync-report.send"),
                ) {
                    Text(stringResource(R.string.send))
                }
            }
        }
    }
}

@Composable
private fun LabeledRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value)
    }
}

/** `SyncReportSheet.time`: `m:ss`, or `h:mm:ss` from an hour. */
fun formatTime(seconds: Double): String {
    val total = seconds.toLong().coerceAtLeast(0)
    return if (total >= SECONDS_PER_HOUR) {
        String.format(
            Locale.ROOT,
            "%d:%02d:%02d",
            total / SECONDS_PER_HOUR,
            total / SECONDS_PER_MINUTE % SECONDS_PER_MINUTE,
            total % SECONDS_PER_MINUTE,
        )
    } else {
        String.format(Locale.ROOT, "%d:%02d", total / SECONDS_PER_MINUTE, total % SECONDS_PER_MINUTE)
    }
}
