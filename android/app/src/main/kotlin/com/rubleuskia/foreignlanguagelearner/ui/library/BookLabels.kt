package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.theme.MarkColors
import java.io.File

/** `Language · N chapters · duration`, the metadata line of a book. */
@Composable
fun bookMetadata(item: LearningItemEntity): String {
    val values = mutableListOf(languageName(item.sourceLanguageCode))
    if (item.tracks.isNotEmpty()) values += pluralStringResource(R.plurals.d_chapters, item.tracks.size, item.tracks.size)
    if (item.hasAudio || item.youtubeVideoID != null) values += Formatting.time(item.duration)
    return values.joinToString(" · ")
}

/** The metadata line of a shelf row: the red "YouTube" label of a captured video, then [bookMetadata]. */
@Composable
fun BookMetadataLine(item: LearningItemEntity, modifier: Modifier = Modifier) {
    Row(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        if (item.youtubeVideoID != null) YouTubeBadge()
        Text(
            bookMetadata(item),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** `Label("YouTube", systemImage: "play.rectangle.fill").foregroundStyle(.red)` of the iOS shelf and book page. */
@Composable
fun YouTubeBadge(modifier: Modifier = Modifier) {
    Row(
        modifier.testTag("book.youtube-badge"),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            Icons.Filled.PlayCircle,
            contentDescription = null,
            tint = MarkColors.youtube,
            modifier = Modifier.size(14.dp),
        )
        Text(
            stringResource(R.string.youtube),
            style = MaterialTheme.typography.bodySmall,
            color = MarkColors.youtube,
        )
    }
}

/** Where the reader stopped (`BookResumeLabel`). */
@Composable
fun resumeLabel(item: LearningItemEntity): String {
    val track = item.tracks.firstOrNull { it.id == item.lastTrackID } ?: item.tracks.firstOrNull()
    return when {
        track != null -> "${track.title} · ${Formatting.time(track.lastPosition)}"
        item.parts.isNotEmpty() -> stringResource(
            R.string.chapter_d_a9d872c6,
            item.partIndex(item.lastPosition) + 1,
            Formatting.time(item.lastPosition),
        )
        item.hasAudio || item.youtubeVideoID != null -> Formatting.time(item.lastPosition)
        else -> stringResource(R.string.saved_reading_position)
    }
}

fun coverFile(item: LearningItemEntity, directory: File): File? =
    item.coverFilename.takeIf { it.isNotEmpty() }?.let { File(directory, it) }
