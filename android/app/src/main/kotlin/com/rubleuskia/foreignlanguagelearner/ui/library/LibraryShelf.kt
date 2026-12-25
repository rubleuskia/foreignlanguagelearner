package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.data.db.LearningItemEntity
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.data.vocabulary.ReadingVocabularyState
import com.rubleuskia.foreignlanguagelearner.ui.book.LibraryItemMenu
import com.rubleuskia.foreignlanguagelearner.ui.common.BookCoverImage
import com.rubleuskia.foreignlanguagelearner.ui.common.BookProgressBar
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.SearchField
import com.rubleuskia.foreignlanguagelearner.ui.common.keyboardHeight
import java.io.File

/** The shelf of `BookLibraryShelfContent`: search, filter, "Continue reading", the list with swipe to delete. */
@Composable
fun LibraryShelf(
    state: LibraryUiState,
    viewModel: LibraryViewModel,
    onOpenBook: (LearningItemEntity) -> Unit,
    onResume: (LearningItemEntity) -> Unit,
    onUpdate: (LearningItemEntity, BookResourceAction) -> Unit,
    onFiles: (LearningItemEntity) -> Unit,
) {
    val filtered = state.filtered
    LazyColumn(
        Modifier.fillMaxWidth().testTag("library.shelf"),
        contentPadding = PaddingValues(bottom = 24.dp + keyboardHeight()),
    ) {
        item {
            Column(Modifier.padding(horizontal = 16.dp)) {
                SearchField(
                    state.search,
                    viewModel::setSearch,
                    R.string.search_library,
                    Modifier.fillMaxWidth().testTag("library.search"),
                )
                LibraryFilterRow(state.filter, viewModel::setFilter, Modifier.padding(top = 8.dp))
            }
        }
        val recent = state.recent
        if (state.showsContinueReading && recent != null) {
            item {
                ContinueReading(
                    item = recent,
                    directory = viewModel.bookDirectory(recent.id),
                    locked = recent.id in state.locked,
                    onOpen = { onOpenBook(recent) },
                    onResume = { onResume(recent) },
                )
            }
        }
        item {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.all_books),
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                )
                SortMenu(state.sortByTitle, viewModel::setSortByTitle)
            }
        }
        items(filtered, key = { it.id }) { item ->
            BookRow(
                item = item,
                directory = viewModel.bookDirectory(item.id),
                locked = item.id in state.locked,
                phraseCount = state.phraseCounts[item.id] ?: 0,
                vocabulary = state.vocabulary,
                onOpen = { onOpenBook(item) },
                onDelete = { viewModel.requestDeletion(listOf(item)) },
                onRebuildVocabulary = viewModel::rebuildVocabulary,
                onUpdate = { onUpdate(item, it) },
                onFiles = { onFiles(item) },
            )
            HorizontalDivider(Modifier.padding(horizontal = 16.dp), color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (filtered.isEmpty()) {
            item {
                Text(
                    stringResource(R.string.no_matching_books),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
    DeletionAlert(state.pendingDeletion, onConfirm = viewModel::confirmDeletion, onCancel = viewModel::cancelDeletion)
}

/**
 * The All / In progress / Read chips of the iOS segmented picker. Each is as wide as its label, and a chip that has
 * no room left goes to the next line: a label is never cut or shrunk, whatever the language and the font size.
 */
@Composable
internal fun LibraryFilterRow(
    selected: LibraryFilter,
    onSelect: (LibraryFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    FlowRow(
        modifier.fillMaxWidth().testTag("library.filter"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        FilterOption(R.string.all_books, LibraryFilter.ALL, selected, onSelect)
        FilterOption(R.string.in_progress_, LibraryFilter.IN_PROGRESS, selected, onSelect)
        FilterOption(R.string.read_852b438f, LibraryFilter.READ, selected, onSelect)
    }
}

@Composable
private fun FilterOption(
    label: Int,
    value: LibraryFilter,
    selected: LibraryFilter,
    onSelect: (LibraryFilter) -> Unit,
) {
    FilterChip(
        selected = value == selected,
        onClick = { onSelect(value) },
        label = { Text(stringResource(label)) },
        modifier = Modifier.testTag("library.filter.${value.name.lowercase()}"),
    )
}

@Composable
private fun SortMenu(sortByTitle: Boolean, onChange: (Boolean) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    // A menu opens at its parent: the box makes that the button.
    Box {
        TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("library.sort")) {
            Text(
                stringResource(if (sortByTitle) R.string.title else R.string.recent),
                style = MaterialTheme.typography.labelMedium,
            )
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.recent)) },
                onClick = {
                    onChange(false)
                    expanded = false
                },
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.title)) },
                onClick = {
                    onChange(true)
                    expanded = false
                },
            )
        }
    }
}

@Composable
private fun ContinueReading(
    item: LearningItemEntity,
    directory: File,
    locked: Boolean,
    onOpen: () -> Unit,
    onResume: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp)) {
        Text(
            bookMetadata(item).uppercase(),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(Modifier.fillMaxWidth().padding(top = 14.dp), verticalAlignment = Alignment.Top) {
            Text(
                item.title,
                style = MaterialTheme.typography.headlineMedium,
                modifier = Modifier.weight(1f).clickable(onClick = onOpen).testTag("library.recent.title"),
            )
            ShelfCover(
                item,
                directory,
                lockTag = "library.recent.locked".takeIf { locked },
                Modifier.padding(
                    start = 16.dp,
                ).size(72.dp, 100.dp).clip(RoundedCornerShape(6.dp)).clickable(onClick = onOpen),
            )
        }
        Text(
            resumeLabel(item),
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.padding(top = 14.dp),
        )
        ProgressLine(item, Modifier.padding(top = 8.dp))
        HorizontalDivider(Modifier.padding(vertical = 14.dp), color = MaterialTheme.colorScheme.outlineVariant)
        Button(onClick = onResume, modifier = Modifier.fillMaxWidth().testTag("library.continue")) {
            Icon(Icons.Filled.MenuBook, contentDescription = null)
            Text(stringResource(R.string.continue_reading), Modifier.padding(start = 8.dp))
        }
    }
}

@Composable
private fun ProgressLine(item: LearningItemEntity, modifier: Modifier = Modifier) {
    val label = stringResource(R.string.reading_progress)
    Row(
        modifier.fillMaxWidth().semantics(mergeDescendants = true) {
            contentDescription = "$label ${Formatting.percent(item.readingProgress)}"
        },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BookProgressBar(item.readingProgress, Modifier.weight(1f))
        Text(
            Formatting.percent(item.readingProgress),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

/**
 * The cover of a book on the shelf. A catalog book that was added with Premium and does not open now that it has ended
 * stays on the shelf with a lock ([lockTag]): its progress and words are kept, and it can still be deleted.
 */
@Composable
private fun ShelfCover(item: LearningItemEntity, directory: File, lockTag: String?, modifier: Modifier = Modifier) {
    Box(modifier) {
        BookCoverImage(Modifier.fillMaxSize(), file = coverFile(item, directory), bundledName = item.bundledCoverName)
        if (lockTag != null) {
            Icon(
                Icons.Filled.Lock,
                contentDescription = stringResource(R.string.needs_premium),
                tint = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(4.dp)
                    .size(24.dp)
                    .background(MaterialTheme.colorScheme.surface, CircleShape)
                    .padding(4.dp)
                    .testTag(lockTag),
            )
        }
    }
}

/** A shelf row: swipe left to delete; the row is opaque, so the red delete icon shows only behind a swipe. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
@Suppress("LongParameterList")
internal fun BookRow(
    item: LearningItemEntity,
    directory: File,
    locked: Boolean,
    phraseCount: Int,
    vocabulary: ReadingVocabularyState,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onRebuildVocabulary: () -> Unit,
    onUpdate: (BookResourceAction) -> Unit,
    onFiles: () -> Unit,
) {
    val dismissState = rememberSwipeToDismissBoxState()
    LaunchedEffect(dismissState.currentValue) {
        if (dismissState.currentValue == SwipeToDismissBoxValue.EndToStart) {
            onDelete()
            dismissState.reset()
        }
    }
    SwipeToDismissBox(
        state = dismissState,
        enableDismissFromStartToEnd = false,
        modifier = Modifier.testTag("library.row.${item.id}"),
        backgroundContent = {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 24.dp),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    Icons.Filled.Delete,
                    contentDescription = stringResource(R.string.delete_f6fdbe48),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        },
    ) {
        Surface(color = MaterialTheme.colorScheme.background) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Row(
                    Modifier.weight(1f).clickable(onClick = onOpen).testTag("library.book.${item.id}"),
                    verticalAlignment = Alignment.Top,
                ) {
                    ShelfCover(
                        item,
                        directory,
                        lockTag = "library.locked.${item.id}".takeIf { locked },
                        Modifier.size(64.dp, 88.dp).clip(RoundedCornerShape(6.dp)),
                    )
                    Column(
                        Modifier.padding(start = 14.dp).weight(1f),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(item.title, style = MaterialTheme.typography.titleMedium)
                        BookMetadataLine(item)
                        ProgressLine(item)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (item.hasText) BookVocabularyBadge(item, vocabulary, onRebuildVocabulary)
                            Text(
                                stringResource(R.string.phrases_d, phraseCount),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                LibraryItemMenu(item, onUpdate, onFiles)
            }
        }
    }
}

/** New or total word count of a book (`BookVocabularyBadge`). */
@Composable
fun BookVocabularyBadge(item: LearningItemEntity, vocabulary: ReadingVocabularyState, onRebuild: () -> Unit) {
    val error = vocabulary.bookErrors[item.id]
    val summary = vocabulary.bookSummaries[item.id]
    val text = when {
        error != null -> stringResource(R.string.could_not_count_words_retry)
        summary == null -> stringResource(R.string.counting_words)
        item.isBookCompleted -> stringResource(R.string.words_d, summary.total)
        else -> stringResource(R.string.new_words_d, summary.new)
    } + if (error == null && summary != null && vocabulary.summariesUpdating) " " + stringResource(R.string.updating) else ""
    val modifier = Modifier.testTag("library.vocabulary.${item.id}")
    Text(
        text,
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = if (error != null) modifier.clickable(onClick = onRebuild) else modifier,
    )
}

@Composable
private fun DeletionAlert(pending: PendingDeletion?, onConfirm: () -> Unit, onCancel: () -> Unit) {
    if (pending == null) return
    val title = if (pending.items.size == 1) {
        stringResource(R.string.delete_3d7bb080, pending.items[0].title)
    } else {
        stringResource(R.string.delete_d_books, pending.items.size)
    }
    val message = if (pending.phraseCount > 0) {
        stringResource(R.string.dictionary_phrases_from_this_book_will_also_be_deleted_d, pending.phraseCount)
    } else {
        stringResource(R.string.this_book_has_no_dictionary_phrases)
    }
    AlertDialog(
        onDismissRequest = onCancel,
        title = { Text(title) },
        text = { Text(message) },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("library.delete.confirm")) {
                Text(stringResource(R.string.delete_f6fdbe48), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = { TextButton(onClick = onCancel) { Text(stringResource(R.string.cancel)) } },
    )
}
