package com.rubleuskia.foreignlanguagelearner.ui.library

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ImportExport
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportMode
import com.rubleuskia.foreignlanguagelearner.core.dictionary.DictionaryImportPreview
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.data.backup.BackupImportPreview
import com.rubleuskia.foreignlanguagelearner.data.backup.LibraryBackupSummary
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private const val JSON_MIME = "application/json"

/** The ⇅ menu of the Library toolbar: export, import, dictionary JSON import modes. */
@Composable
fun BackupMenu(viewModel: BackupViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val ready by viewModel.vocabularyReady.collectAsStateWithLifecycle()
    val resolver = LocalContext.current.contentResolver
    var expanded by remember { mutableStateOf(false) }
    var modes by remember { mutableStateOf(false) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(JSON_MIME)) { uri ->
        if (uri != null) viewModel.export(resolver, uri)
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.readImport(resolver, uri)
    }
    // A menu opens at its parent: the box makes that the button.
    Box {
        IconButton(
            onClick = { expanded = true },
            enabled = ready && !state.preparing,
            modifier = Modifier.testTag("library.backup"),
        ) {
            if (state.preparing) {
                CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            } else {
                Icon(Icons.Filled.ImportExport, contentDescription = stringResource(R.string.backup_library))
            }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = {
            expanded = false
            modes = false
        }) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.backup_library)) },
                onClick = {
                    expanded = false
                    export.launch(viewModel.exportFileName())
                },
                modifier = Modifier.testTag("library.backup.export"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.import_library)) },
                onClick = {
                    expanded = false
                    viewModel.setMode(DictionaryImportMode.RESTORE)
                    import.launch(arrayOf(JSON_MIME, "*/*"))
                },
                modifier = Modifier.testTag("library.backup.import"),
            )
            if (!modes) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.import_dictionary_json)) },
                    onClick = { modes = true },
                    modifier = Modifier.testTag("library.backup.dictionary"),
                )
            } else {
                HorizontalDivider()
                DictionaryImportMode.entries.forEach { mode ->
                    DropdownMenuItem(
                        text = { Text(stringResource(modeTitle(mode))) },
                        onClick = {
                            expanded = false
                            modes = false
                            viewModel.setMode(mode)
                            import.launch(arrayOf(JSON_MIME, "*/*"))
                        },
                    )
                }
            }
        }
    }
    MessageAlert(
        stringResource(R.string.library_backup),
        localizedMessage(state.error),
        onDismiss = viewModel::clearError,
    )
    MessageAlert(
        stringResource(R.string.library_backup),
        localizedMessage(state.completion),
        onDismiss = viewModel::dismissCompletion,
    )
    state.preview?.let { preview ->
        BackupPreviewDialog(
            preview = preview,
            restoreError = state.restoreError,
            canRestore = ready,
            onRestore = viewModel::restore,
            onDismiss = viewModel::dismissPreview,
            onClearError = viewModel::clearError,
        )
    }
}

private fun modeTitle(mode: DictionaryImportMode): Int = when (mode) {
    DictionaryImportMode.MERGE -> R.string.android_merge_dictionary
    DictionaryImportMode.RESTORE -> R.string.android_restore_backup
    DictionaryImportMode.TRANSLATIONS -> R.string.android_update_translations_only
}

/** `LibraryBackupPreviewView` / `DictionaryImportPreviewView`: what the file holds, issues, Restore or Apply. */
@Composable
@Suppress("LongParameterList")
internal fun BackupPreviewDialog(
    preview: BackupImportPreview,
    restoreError: LocalizableMessage?,
    canRestore: Boolean,
    onRestore: () -> Unit,
    onDismiss: () -> Unit,
    onClearError: () -> Unit,
) {
    val library = preview is BackupImportPreview.Library
    val issues = when (preview) {
        is BackupImportPreview.Library -> preview.preview.issues
        is BackupImportPreview.Dictionary -> preview.preview.issues
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                stringResource(if (library) R.string.import_library else R.string.import_preview),
            )
        },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                when (preview) {
                    is BackupImportPreview.Library -> LibraryPreviewRows(preview.preview)
                    is BackupImportPreview.Dictionary -> DictionaryPreviewRows(preview.plan)
                }
                if (issues.isNotEmpty()) {
                    Text(
                        stringResource(R.string.resolve_before_restoring),
                        style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(top = 16.dp),
                    )
                    issues.forEach { Text(localizedMessage(it).orEmpty(), color = MaterialTheme.colorScheme.tertiary) }
                }
                localizedMessage(restoreError)?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 12.dp))
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onClearError()
                    onRestore()
                },
                enabled = issues.isEmpty() && canRestore,
                modifier = Modifier.testTag("library.backup.restore"),
            ) { Text(stringResource(if (library) R.string.restore else R.string.apply)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.cancel)) } },
    )
}

@Composable
internal fun LibraryPreviewRows(preview: LibraryBackupSummary) {
    val formatter = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT)
        .withLocale(LocalConfiguration.current.locales[0])
    Text(stringResource(R.string.restore_library), style = MaterialTheme.typography.titleSmall)
    PreviewRow(
        stringResource(R.string.backup_date),
        preview.exportedAt?.atZone(ZoneId.systemDefault())?.format(formatter) ?: "—",
    )
    PreviewRow(stringResource(R.string.matched_books), "${preview.matchedBooks} / ${preview.bookCount}")
    PreviewRow(stringResource(R.string.dictionary_entries), preview.dictionaryEntries.toString())
    PreviewRow(stringResource(R.string.studied_reading_words), preview.studiedWords.toString())
    PreviewRow(stringResource(R.string.saved_word_explanations), preview.wordExplanations.toString())
    if (preview.hasRound) Text(stringResource(R.string.includes_unfinished_training))
    Text(
        stringResource(R.string.restores_book_and_chapter_progress_playback_positions),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 8.dp),
    )
    Text(
        stringResource(R.string.book_files),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 16.dp),
    )
    Text(
        stringResource(R.string.import_the_same_books_on_this_phone_first_then_import_this),
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        stringResource(R.string.book_text_audio_subtitles_and_alignments_are_not_included),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** `DictionaryImportPreviewView`: the mode with its notes, the counted changes, the words from read texts. */
@Composable
internal fun DictionaryPreviewRows(plan: DictionaryImportPreview) {
    Text(stringResource(R.string.mode), style = MaterialTheme.typography.titleSmall)
    Text(stringResource(modeTitle(plan.mode)), modifier = Modifier.testTag("dictionary.preview.mode"))
    if (plan.mode == DictionaryImportMode.RESTORE) {
        Note(R.string.restores_saved_details_and_learning_progress_for_matching)
    }
    Note(R.string.audio_files_are_not_included_saved_audio_links_work_only)
    if (plan.document.schemaVersion == 1) Note(R.string.this_older_backup_does_not_contain_word_explanations)
    Text(
        stringResource(R.string.changes),
        style = MaterialTheme.typography.titleSmall,
        modifier = Modifier.padding(top = 16.dp),
    )
    PreviewRow(stringResource(R.string.new_entries), plan.additions.toString())
    PreviewRow(stringResource(R.string.translation_updates), plan.translationChanges.toString())
    if (plan.mode == DictionaryImportMode.RESTORE) {
        PreviewRow(stringResource(R.string.entries_to_restore), plan.restorations.toString())
    }
    PreviewRow(stringResource(R.string.conflicts_kept_local), plan.conflicts.toString())
    PreviewRow(stringResource(R.string.unchanged), plan.unchanged.toString())
    PreviewRow(stringResource(R.string.skipped), plan.skipped.toString())
    val words = plan.document.readingVocabulary?.words
    if (words != null) {
        Text(
            stringResource(R.string.words_from_read_texts),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.padding(top = 16.dp),
        )
        if (plan.mode == DictionaryImportMode.TRANSLATIONS) {
            Text(stringResource(R.string.d_reading_words_will_be_skipped_this_mode_updates, words.size))
        } else {
            PreviewRow(stringResource(R.string.new_studied_words), plan.vocabularyAdditions.toString())
            PreviewRow(stringResource(R.string.already_studied), plan.vocabularyDuplicates.toString())
            Note(R.string.reading_vocabulary_is_merged_no_local_studied_words_are)
        }
    }
    if (plan.conflicts > 0) {
        Text(
            stringResource(R.string.conflicting_local_translations_and_entry_identities_will_be),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 8.dp),
        )
    }
}

@Composable
private fun Note(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = 4.dp),
    )
}

@Composable
private fun PreviewRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        Text(value, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
