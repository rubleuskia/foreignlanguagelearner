package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import java.io.File

/** `Language · N chapters · duration`, the metadata line of a book. */
@Composable
fun bookMetadata(item: LearningItemEntity): String {
    val values = mutableListOf(languageName(item.sourceLanguageCode))
    if (item.tracks.isNotEmpty()) values += pluralStringResource(R.plurals.d_chapters, item.tracks.size, item.tracks.size)
    if (item.hasAudio || item.youtubeVideoID != null) values += Formatting.time(item.duration)
    return values.joinToString(" · ")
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
