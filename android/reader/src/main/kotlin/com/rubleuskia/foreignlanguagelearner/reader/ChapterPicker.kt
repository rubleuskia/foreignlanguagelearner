package com.rubleuskia.foreignlanguagelearner.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.VolumeUp
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/**
 * The chapter list as a bottom sheet (`ChapterPickerView` on iOS): title, "Current chapter" /
 * "Read" / "Not read yet", the audio duration, and marks for read and playing chapters. Choosing a
 * row calls `onSelect` and the host dismisses the sheet.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChapterPicker(
    snapshot: ChapterPickerSnapshot,
    onSelect: (String) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        modifier = modifier,
    ) {
        Row(
            Modifier.fillMaxWidth().padding(start = 24.dp, end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                stringResource(R.string.reader_chapters),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("reader.chapters.done")) {
                Text(stringResource(R.string.reader_done))
            }
        }
        LazyColumn(Modifier.fillMaxWidth().testTag("reader.chapters-list")) {
            items(snapshot.chapters, key = { it.id }) { chapter ->
                ChapterRow(chapter, isCurrent = chapter.id == snapshot.selectedID, onSelect = { onSelect(chapter.id) })
            }
        }
    }
}

@Composable
private fun ChapterRow(chapter: ChapterPickerSnapshot.Chapter, isCurrent: Boolean, onSelect: () -> Unit) {
    val duration = ChapterPickerSnapshot.formattedDuration(chapter.durationSeconds)
    val durationLabel = stringResource(R.string.reader_audio_duration, duration)
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
            .heightIn(min = 56.dp)
            .padding(horizontal = 24.dp, vertical = 8.dp)
            .testTag("reader.chapter.${chapter.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(
                chapter.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                stringResource(
                    when {
                        isCurrent -> R.string.reader_current_chapter
                        chapter.completed -> R.string.reader_chapter_read
                        else -> R.string.reader_not_read_yet
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Text(
            duration,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { contentDescription = durationLabel },
        )
        if (chapter.completed) {
            Icon(
                Icons.Filled.CheckCircle,
                contentDescription = stringResource(R.string.reader_chapter_read),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
        if (isCurrent) {
            Icon(
                Icons.Filled.VolumeUp,
                contentDescription = stringResource(R.string.reader_current_chapter),
                tint = MaterialTheme.colorScheme.primary,
            )
        }
    }
}
