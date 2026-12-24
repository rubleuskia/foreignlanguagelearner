package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting

/** The audio tracks of the review step, in the order the book will have. */
@Composable
internal fun TracksSection(state: ImportWizardUiState) {
    Section(stringResource(R.string.audio_tracks)) {
        state.synchronization?.let { Caption(stringResource(it.caption)) }
        state.tracks.forEachIndexed { index, track ->
            Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("import.track.${track.id}")) {
                Text("${index + 1}. ${track.title}", style = MaterialTheme.typography.bodyMedium)
                Text(
                    Formatting.time(track.duration),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        val ignored = state.preview?.ignoredFileCount ?: 0
        if (ignored > 0) Caption(stringResource(R.string.d_unrelated_files_will_be_ignored, ignored))
    }
}

private val BookSynchronizationState.caption: Int
    get() = when (this) {
        BookSynchronizationState.Untimed -> R.string.no_synchronization_you_can_read_and_listen_independently
        else -> R.string.synchronization_included_tracks_marked_for_review_may_need
    }
