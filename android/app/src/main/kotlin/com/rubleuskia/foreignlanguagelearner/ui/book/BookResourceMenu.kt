package com.rubleuskia.foreignlanguagelearner.ui.book

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Description
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction

/**
 * The ⋮ menu of a library item. A YouTube video keeps the subtitles its words are timed by, and it has no menu;
 * the files of any other book can be added or replaced.
 */
@Composable
fun LibraryItemMenu(
    item: LearningItemEntity,
    onUpdate: (BookResourceAction) -> Unit,
    onFiles: () -> Unit,
) {
    if (item.youtubeVideoID == null) BookResourceMenu(item, onUpdate, onFiles)
}

/** The ⋮ menu of a book: add or replace text, audio, synchronization; Book files (`BookResourceMenu`). */
@Composable
private fun BookResourceMenu(
    item: LearningItemEntity,
    onUpdate: (BookResourceAction) -> Unit,
    onFiles: () -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    // A menu opens at its parent: the box makes that the button.
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("book.resources")) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.book_actions))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(if (item.hasText) R.string.replace_text else R.string.add_text)) },
                leadingIcon = { Icon(Icons.Filled.Description, contentDescription = null) },
                onClick = {
                    expanded = false
                    onUpdate(BookResourceAction.TEXT)
                },
                modifier = Modifier.testTag("book.resources.text"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(if (item.hasAudio) R.string.replace_audio else R.string.add_audio)) },
                leadingIcon = { Icon(Icons.Filled.Headphones, contentDescription = null) },
                onClick = {
                    expanded = false
                    onUpdate(BookResourceAction.AUDIO)
                },
                modifier = Modifier.testTag("book.resources.audio"),
            )
            if (item.hasAudio && item.mediaKind != "video") {
                val synchronized = item.tracks.any { it.subtitleFilename != null }
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(
                                if (synchronized) R.string.update_synchronization else R.string.add_synchronization,
                            ),
                        )
                    },
                    leadingIcon = { Icon(Icons.Filled.Subtitles, contentDescription = null) },
                    onClick = {
                        expanded = false
                        onUpdate(BookResourceAction.SYNCHRONIZATION)
                    },
                    modifier = Modifier.testTag("book.resources.synchronization"),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.book_files)) },
                leadingIcon = { Icon(Icons.Filled.Folder, contentDescription = null) },
                onClick = {
                    expanded = false
                    onFiles()
                },
                modifier = Modifier.testTag("book.resources.files"),
            )
        }
    }
}
