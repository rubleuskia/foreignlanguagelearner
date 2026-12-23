package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.library.BookSynchronizationState
import com.rubleuskia.foreignlanguagelearner.data.importing.BookImportService
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.Formatting
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.VocabularyStatisticsView
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.premium.LibraryLimitSheet
import java.io.File

private val ZIP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
private val TEXT_TYPES = arrayOf("text/plain", "application/octet-stream")
private val AUDIO_TYPES = arrayOf("audio/*", "application/octet-stream")

/** The book wizard: step 1 chooses the files, step 2 reviews the book, then "Book added" (`BookImportView`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportWizardScreen(
    navController: NavController,
    viewModel: ImportWizardViewModel = hiltViewModel(),
    limitSheet: @Composable (LibraryLimit?, () -> Unit) -> Unit = { limit, dismiss ->
        LibraryLimitSheet(limit, dismiss)
    },
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    limitSheet(state.limit, viewModel::dismissLimit)
    val leave = {
        viewModel.cancel()
        navController.popBackStack()
        Unit
    }
    BackHandler(onBack = leave)
    val title = when {
        state.step == WizardStep.DONE -> stringResource(
            if (state.isUpdate) R.string.book_updated else R.string.book_added,
        )
        state.isUpdate -> stringResource(R.string.update_book)
        state.step == WizardStep.REVIEW || state.step == WizardStep.COMMITTING -> stringResource(
            R.string.step_2_of_2_review_book,
        )
        else -> stringResource(R.string.step_1_of_2_choose_files)
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            TopAppBar(
                windowInsets = WindowInsets(0),
                title = { Text(title, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = leave, modifier = Modifier.testTag("import.cancel")) {
                        Icon(
                            if (state.step == WizardStep.DONE) Icons.AutoMirrored.Filled.ArrowBack else Icons.Filled.Close,
                            contentDescription = stringResource(
                                if (state.step == WizardStep.DONE) R.string.done else R.string.cancel,
                            ),
                        )
                    }
                },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(
                padding,
            ).verticalScroll(rememberScrollState()).padding(16.dp).testTag("import.wizard"),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when (state.step) {
                WizardStep.CHOOSE, WizardStep.CHECKING -> ChooseStep(state, viewModel)
                WizardStep.REVIEW, WizardStep.COMMITTING -> ReviewStep(state, viewModel)
                WizardStep.DONE -> DoneStep(state, navController)
            }
            localizedMessage(state.error)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("import.error"))
            }
        }
    }
}

@Composable
private fun ChooseStep(state: ImportWizardUiState, viewModel: ImportWizardViewModel) {
    val resolver = LocalContext.current.contentResolver
    val textPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { it?.let { viewModel.pickText(resolver, it) } }
    val audioPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { it?.let { viewModel.pickAudio(resolver, it) } }
    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { it?.let { viewModel.pickArchive(resolver, it) } }
    state.action?.let { UpdateNotice(it) }
    Section(stringResource(R.string.what_do_you_have)) {
        state.kinds.forEach { kind ->
            Row(
                Modifier.fillMaxWidth().clickable {
                    viewModel.setKind(
                        kind,
                    )
                }.padding(vertical = 6.dp).testTag("import.source.${kind.id}"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(selected = state.kind == kind, onClick = { viewModel.setKind(kind) })
                Column(Modifier.padding(start = 8.dp)) {
                    Text(stringResource(kind.title), style = MaterialTheme.typography.bodyLarge)
                    Text(
                        stringResource(kind.details),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
        if (state.action == null) {
            Caption(stringResource(R.string.start_with_text_or_audio_add_missing_files_to_the_same_book))
        }
    }
    when (state.kind) {
        ImportSourceKind.TEXT -> Section(stringResource(R.string.text)) {
            FilePick(
                state.text?.displayName,
                stringResource(R.string.choose_txt),
                "import.pick.text",
            ) { textPicker.launch(TEXT_TYPES) }
        }
        ImportSourceKind.AUDIO -> {
            Section(stringResource(R.string.audio_source)) {
                Row(
                    Modifier.fillMaxWidth().clickable { viewModel.setAudioZip(false) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = !state.audioZip, onClick = { viewModel.setAudioZip(false) })
                    Text(stringResource(R.string.one_audio_file))
                }
                Row(
                    Modifier.fillMaxWidth().clickable { viewModel.setAudioZip(true) },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    RadioButton(selected = state.audioZip, onClick = { viewModel.setAudioZip(true) })
                    Text(stringResource(R.string.audio_zip))
                }
                if (state.audioZip) {
                    FilePick(
                        state.archive?.displayName,
                        stringResource(R.string.choose_zip),
                        "import.pick.zip",
                    ) { zipPicker.launch(ZIP_TYPES) }
                } else {
                    FilePick(
                        state.audio?.displayName,
                        stringResource(R.string.choose_audio),
                        "import.pick.audio",
                    ) { audioPicker.launch(AUDIO_TYPES) }
                }
            }
            Section(stringResource(R.string.add_text_optional)) {
                FilePick(
                    state.text?.displayName,
                    stringResource(R.string.choose_txt),
                    "import.pick.text",
                ) { textPicker.launch(TEXT_TYPES) }
            }
        }
        ImportSourceKind.TRACKS -> {
            Section(stringResource(R.string.audio_zip)) {
                FilePick(
                    state.archive?.displayName,
                    stringResource(R.string.choose_zip),
                    "import.pick.zip",
                ) { zipPicker.launch(ZIP_TYPES) }
            }
            Section(stringResource(R.string.add_separate_txt_optional)) {
                FilePick(
                    state.text?.displayName,
                    stringResource(R.string.choose_txt),
                    "import.pick.text",
                ) { textPicker.launch(TEXT_TYPES) }
            }
        }
        ImportSourceKind.PACKAGE -> Section(stringResource(R.string.complete_book_zip)) {
            FilePick(
                state.archive?.displayName,
                stringResource(R.string.choose_zip),
                "import.pick.zip",
            ) { zipPicker.launch(ZIP_TYPES) }
            Caption(stringResource(R.string.choose_a_complete_synchronized_book_package_made_from_the))
        }
    }
    Caption(stringResource(R.string.text_utf_8_txt_under_10_mb_zip_up_to_4_gib_and_100_mp3_m4a))
    if (state.step == WizardStep.CHECKING) {
        InlineProgress(stringResource(R.string.checking_and_preparing_files))
    } else {
        Button(
            onClick = viewModel::check,
            enabled = state.canCheck,
            modifier = Modifier.fillMaxWidth().testTag("import.check"),
        ) { Text(stringResource(if (state.error != null) R.string.check_files_again else R.string.check_files)) }
    }
}

@Composable
private fun UpdateNotice(action: BookResourceAction) {
    Caption(
        stringResource(
            when (action) {
                BookResourceAction.TEXT -> R.string.the_new_text_replaces_the_current_text_and_resets_its
                BookResourceAction.AUDIO -> R.string.this_replaces_the_entire_audio_track_set_book_text_and
                BookResourceAction.SYNCHRONIZATION -> R.string.audio_and_text_must_match_this_book_track_identities_and
            },
        ),
    )
}

@Composable
private fun ReviewStep(state: ImportWizardUiState, viewModel: ImportWizardViewModel) {
    val resolver = LocalContext.current.contentResolver
    val preview = state.preview ?: return
    Section(stringResource(R.string.book)) {
        OutlinedTextField(
            value = state.title,
            onValueChange = viewModel::setTitle,
            label = { Text(stringResource(R.string.title)) },
            enabled = !state.isUpdate,
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("import.title"),
        )
        LanguagePicker(state.language, enabled = !state.isUpdate, onSelect = viewModel::setLanguage)
    }
    if (state.action != BookResourceAction.AUDIO) TextSection(preview, state, viewModel)
    if (state.orderedTracks.isNotEmpty()) TracksSection(preview, state, viewModel)
    if (!state.isUpdate) {
        val archiveCover = preview.coverFilename?.let { File(viewModel.stagedBook(preview), it) }
        BookCoverPicker(state.cover, archiveCover, onSelect = viewModel::setCover) { viewModel.pickCover(resolver, it) }
    }
    if (state.hasText) {
        Section(stringResource(R.string.reading_vocabulary)) {
            Text(stringResource(R.string.effect_on_this_book), style = MaterialTheme.typography.bodyMedium)
            VocabularyStatisticsView(
                statistics = state.statistics,
                totalStudied = 0,
                language = state.language,
                ready = state.statistics != null,
                error = state.vocabularyError,
                showsBars = true,
            )
        }
    }
    if (state.step == WizardStep.COMMITTING) {
        InlineProgress(stringResource(R.string.importing))
    } else {
        Button(
            onClick = viewModel::commit,
            enabled = state.canCommit,
            modifier = Modifier.fillMaxWidth().testTag("import.commit"),
        ) {
            Text(
                stringResource(
                    when {
                        state.action == BookResourceAction.AUDIO -> R.string.replace_and_save
                        state.isUpdate -> R.string.save_changes
                        else -> R.string.add_book
                    },
                ),
            )
        }
    }
}

@Composable
private fun TextSection(
    preview: BookImportService.Preview,
    state: ImportWizardUiState,
    viewModel: ImportWizardViewModel,
) {
    val resolver = LocalContext.current.contentResolver
    val transcriptPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> viewModel.pickExternalTranscript(resolver, uri) }
    }
    Section(stringResource(R.string.text)) {
        if (preview.transcriptCandidates.isEmpty() && state.externalTranscript == null) {
            Caption(stringResource(R.string.choose_txt_or_continue_without_text))
        }
        preview.transcriptCandidates.forEach { candidate ->
            Row(
                Modifier.fillMaxWidth().clickable { viewModel.setTranscript(candidate) },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = state.transcriptPath == candidate,
                    onClick = { viewModel.setTranscript(candidate) },
                )
                Text(candidate, style = MaterialTheme.typography.bodyMedium)
            }
        }
        state.externalTranscript?.let { Text(it.displayName, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { transcriptPicker.launch(TEXT_TYPES) },
                modifier = Modifier.testTag("import.transcript"),
            ) {
                Text(stringResource(R.string.choose_txt))
            }
            if (state.hasText && !state.isUpdate) {
                TextButton(onClick = { viewModel.setTranscript(null) }) { Text(stringResource(R.string.add_later)) }
            }
        }
    }
}

@Composable
private fun TracksSection(
    preview: BookImportService.Preview,
    state: ImportWizardUiState,
    viewModel: ImportWizardViewModel,
) {
    Section(stringResource(R.string.audio_tracks)) {
        state.synchronization?.let { Caption(stringResource(it.caption)) }
        Caption(stringResource(R.string.check_the_track_order_drag_rows_to_reorder))
        Text(stringResource(R.string.track_order), style = MaterialTheme.typography.labelLarge)
        state.orderedTracks.forEachIndexed { index, track ->
            TrackRow(track, index, state.orderedTracks.size, onMove = { viewModel.moveTrack(index, it) })
        }
        if (preview.ignoredFileCount > 0) {
            Caption(stringResource(R.string.d_unrelated_files_will_be_ignored, preview.ignoredFileCount))
        }
    }
}

@Composable
private fun TrackRow(track: BookImportService.PreviewTrack, index: Int, count: Int, onMove: (Int) -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp).testTag("import.track.${track.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("${index + 1}. ${track.title}", style = MaterialTheme.typography.bodyMedium)
            Text(
                Formatting.time(track.duration),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(onClick = { onMove(-1) }, enabled = index > 0) {
            Icon(Icons.Filled.ArrowUpward, contentDescription = stringResource(R.string.android_move_up))
        }
        IconButton(onClick = { onMove(1) }, enabled = index < count - 1) {
            Icon(Icons.Filled.ArrowDownward, contentDescription = stringResource(R.string.android_move_down))
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

@Composable
private fun DoneStep(state: ImportWizardUiState, navController: NavController) {
    val item = state.result ?: return
    Text(item.title, style = MaterialTheme.typography.headlineSmall)
    if (state.alreadyImported) Caption(stringResource(R.string.already_in_library))
    Button(
        onClick = {
            navController.popBackStack()
            navController.navigate(Route.BookDetail(item.id.toString()))
        },
        modifier = Modifier.fillMaxWidth().testTag("import.open-book"),
    ) { Text(stringResource(R.string.open_book)) }
    OutlinedButton(
        onClick = {
            navController.popBackStack()
            navController.navigate(Route.Reader(item.id.toString()))
        },
        modifier = Modifier.fillMaxWidth(),
    ) { Text(stringResource(if (item.hasText) R.string.start_reading else R.string.start_listening)) }
}

private val ImportSourceKind.title: Int
    get() = when (this) {
        ImportSourceKind.TEXT -> R.string.book_text
        ImportSourceKind.AUDIO -> R.string.audio_file
        ImportSourceKind.TRACKS -> R.string.audio_zip_separate_text
        ImportSourceKind.PACKAGE -> R.string.complete_book_zip
    }

private val ImportSourceKind.details: Int
    get() = when (this) {
        ImportSourceKind.TEXT -> R.string.utf_8_txt_read_and_save_phrases_now_add_audio_later
        ImportSourceKind.AUDIO -> R.string.listen_now_add_book_text_later
        ImportSourceKind.TRACKS -> R.string.mp3_m4a_or_wav_tracks_in_a_zip_you_can_add_a_separate_txt
        ImportSourceKind.PACKAGE -> R.string.audio_and_text_with_synchronization_when_the_package
    }

private val BookSynchronizationState.caption: Int
    get() = when (this) {
        BookSynchronizationState.Untimed -> R.string.no_synchronization_you_can_read_and_listen_independently
        else -> R.string.synchronization_included_tracks_marked_for_review_may_need
    }
