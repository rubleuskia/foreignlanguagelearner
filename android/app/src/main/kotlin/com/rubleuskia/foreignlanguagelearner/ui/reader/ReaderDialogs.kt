package com.rubleuskia.foreignlanguagelearner.ui.reader

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.reader.ChapterPicker
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.syncreport.SyncReportSheet

/**
 * The chapter sheet, the sync report sheet, the "Mark read" confirmation, the playback error, the blocked page turn
 * and the plain message alert.
 */
@Composable
internal fun ReaderDialogs(state: ReaderUiState, viewModel: ReaderViewModel) {
    state.syncReport?.let { moment ->
        SyncReportSheet(
            source = moment.source,
            track = moment.track,
            document = moment.document,
            playback = moment.playback,
            onDismiss = viewModel::closeSyncReport,
            onSent = viewModel::syncReportSent,
        )
    }
    if (state.autoTranslation.showBlockedPopup) {
        AlertDialog(
            onDismissRequest = viewModel::dismissBlockedPopup,
            title = { Text(stringResource(R.string.translations_in_progress)) },
            text = { Text(stringResource(R.string.translations_are_still_running_wait_until_they_finish_or)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::dismissBlockedPopup,
                    modifier = Modifier.testTag("reader.blocked-turn.ok"),
                ) {
                    Text(stringResource(R.string.ok))
                }
            },
            modifier = Modifier.testTag("reader.blocked-turn"),
        )
    }
    state.chapterPicker?.let { snapshot ->
        ChapterPicker(snapshot = snapshot, onSelect = viewModel::selectTrack, onDismiss = viewModel::closeChapterPicker)
    }
    state.completion?.let { prompt ->
        val proposal = prompt.proposal
        val body = when {
            !proposal.hasText -> stringResource(R.string.no_text_is_attached_to_this_selection_completion_will_be)
            prompt.isBook -> stringResource(
                R.string.d_new_unique_words_will_become_studied_this_cannot_be,
                proposal.added,
                stringResource(R.string.all_chapters_will_be_marked_read_full_text_and_available),
            )
            else -> stringResource(R.string.d_new_unique_words_will_become_studied_this_cannot_be, proposal.added, "")
        }
        AlertDialog(
            onDismissRequest = viewModel::cancelCompletion,
            title = {
                val title = if (prompt.isBook) R.string.mark_whole_book_read_76e30efb else R.string.mark_chapter_read_949a9330
                Text(stringResource(title))
            },
            text = { Text(body) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmCompletion,
                    modifier = Modifier.testTag("reader.confirm-completion"),
                ) {
                    Text(stringResource(R.string.mark_read))
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelCompletion) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
    localizedMessage(state.playback.error)?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::stopPlayback,
            title = { Text(stringResource(R.string.playback_error)) },
            text = { Text(message) },
            confirmButton = {
                TextButton(onClick = viewModel::retryPlayback) { Text(stringResource(R.string.retry)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::stopPlayback) { Text(stringResource(R.string.stop)) }
            },
        )
    }
    state.message?.let { message ->
        AlertDialog(
            onDismissRequest = viewModel::dismissMessage,
            text = { Text(message.resolve()) },
            confirmButton = {
                TextButton(onClick = viewModel::dismissMessage, modifier = Modifier.testTag("reader.message.ok")) {
                    Text(stringResource(R.string.ok))
                }
            },
            modifier = Modifier.testTag("reader.message"),
        )
    }
}
