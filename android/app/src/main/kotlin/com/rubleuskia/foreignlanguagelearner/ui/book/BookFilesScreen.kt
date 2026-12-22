package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import java.io.File

/** "Book files": status, language, text, media and per-track files (`BookFilesView`). */
@Composable
fun BookFilesScreen(viewModel: BookFilesViewModel = hiltViewModel()) {
    val item by viewModel.item.collectAsStateWithLifecycle()
    val value = item ?: return
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("book.files")) {
        Section(value.title) {
            Line(localizedMessage(value.resourceStatus).orEmpty())
            Line(stringResource(R.string.language_01844f8d, languageName(value.sourceLanguageCode)))
            Line(
                stringResource(R.string.book_text) + ": " +
                    if (value.transcriptFilename.isEmpty()) stringResource(R.string.not_added) else File(value.transcriptFilename).name,
            )
        }
        if (value.mediaFilename.isNotEmpty()) {
            Section(
                stringResource(R.string.media),
            ) { Line(File(value.mediaFilename).name) }
        }
        value.tracks.forEach { track -> TrackSection(track) }
    }
}

@Composable
private fun TrackSection(track: com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack) {
    Section(track.title) {
        Line(stringResource(R.string.audio_76c2dc5e, File(track.mediaFilename).name))
        Line(
            stringResource(
                when {
                    track.subtitleFilename == null -> R.string.without_synchronization
                    track.alignmentStatus == TrackAlignmentStatus.REVIEW_REQUIRED -> R.string.synchronization_needs_review
                    else -> R.string.synchronized_
                },
            ),
        )
        Line(
            stringResource(
                if (track.wordTimingsFilename == null) R.string.no_word_timings else R.string.word_timings_included,
            ),
        )
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Column(Modifier.padding(bottom = 20.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.padding(bottom = 8.dp))
        content()
    }
}

@Composable
private fun Line(text: String) {
    Text(text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(vertical = 4.dp))
}
