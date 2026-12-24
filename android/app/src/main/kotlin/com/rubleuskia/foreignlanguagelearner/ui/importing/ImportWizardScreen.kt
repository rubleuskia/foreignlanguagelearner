package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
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
import com.rubleuskia.foreignlanguagelearner.data.library.BookResourceAction
import com.rubleuskia.foreignlanguagelearner.network.cloud.LibraryLimit
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.VocabularyStatisticsView
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.premium.LibraryLimitSheet
import java.io.File

private val ZIP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
internal val TEXT_TYPES = arrayOf("text/plain", "application/octet-stream")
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
    // System Back on the review step returns to the chosen files, as the "Back" button does; while the wizard
    // checks or imports, Back waits, as the iOS sheet cannot be dismissed then.
    BackHandler {
        when (state.step) {
            WizardStep.REVIEW -> viewModel.back()
            WizardStep.CHECKING, WizardStep.COMMITTING -> Unit
            WizardStep.CHOOSE, WizardStep.DONE -> leave()
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = { WizardTopBar(state, onBack = viewModel::back, onLeave = leave) },
    ) { padding ->
        // Each step scrolls on its own: the review step opens at its top however far step 1 was scrolled.
        val page = when (state.step) {
            WizardStep.CHOOSE, WizardStep.CHECKING -> 1
            WizardStep.REVIEW, WizardStep.COMMITTING -> 2
            WizardStep.DONE -> 3
        }
        val scroll = rememberSaveable(page, saver = ScrollState.Saver) { ScrollState(0) }
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(scroll).padding(16.dp).testTag("import.wizard"),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            when (state.step) {
                WizardStep.CHOOSE, WizardStep.CHECKING -> ChooseStep(
                    state,
                    viewModel,
                    onAligned = { navController.navigate(Route.CloudAlignment) },
                    onLegacyImport = { navController.navigate(Route.LegacyImport) },
                )
                WizardStep.REVIEW, WizardStep.COMMITTING -> ReviewStep(state, viewModel)
                WizardStep.DONE -> DoneStep(state, navController)
            }
            localizedMessage(state.error)?.let {
                Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.testTag("import.error"))
            }
        }
    }
}

/** The wizard's title and buttons: Back (step 2), Close, or Done's arrow; both disabled while the wizard works. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WizardTopBar(state: ImportWizardUiState, onBack: () -> Unit, onLeave: () -> Unit) {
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
    TopAppBar(
        windowInsets = WindowInsets(0),
        title = { Text(title, style = MaterialTheme.typography.titleMedium) },
        navigationIcon = {
            when (state.step) {
                WizardStep.REVIEW, WizardStep.COMMITTING -> IconButton(
                    onClick = onBack,
                    enabled = state.step == WizardStep.REVIEW,
                    modifier = Modifier.testTag("import.back"),
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.back))
                }
                WizardStep.DONE -> IconButton(onClick = onLeave, modifier = Modifier.testTag("import.cancel")) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.done))
                }
                WizardStep.CHOOSE, WizardStep.CHECKING -> CancelButton(
                    onLeave,
                    enabled = state.step == WizardStep.CHOOSE,
                )
            }
        },
        actions = {
            if (state.step == WizardStep.REVIEW || state.step == WizardStep.COMMITTING) {
                CancelButton(onLeave, enabled = state.step == WizardStep.REVIEW)
            }
        },
    )
}

@Composable
private fun CancelButton(onClick: () -> Unit, enabled: Boolean) {
    IconButton(onClick = onClick, enabled = enabled, modifier = Modifier.testTag("import.cancel")) {
        Icon(Icons.Filled.Close, contentDescription = stringResource(R.string.cancel))
    }
}

/**
 * Step 1 (`BookImportView` steps 0 and 1): for a new book the "Audio and text" card opens cloud synchronization,
 * "Only one of them" lists the file sources, and the legacy SRT / VTT import is the last button; a resource
 * update offers only the sources of the resource being replaced.
 */
@Composable
private fun ChooseStep(
    state: ImportWizardUiState,
    viewModel: ImportWizardViewModel,
    onAligned: () -> Unit,
    onLegacyImport: () -> Unit,
) {
    state.action?.let { UpdateNotice(it) }
    if (state.action == null) {
        Section(stringResource(R.string.what_do_you_have)) { AlignedSourceCard(onAligned) }
    }
    Section(stringResource(if (state.action == null) R.string.only_one_of_them else R.string.what_do_you_have)) {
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
    SourceFiles(state, viewModel)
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
    if (state.action == null) {
        OutlinedButton(onClick = onLegacyImport, modifier = Modifier.fillMaxWidth().testTag("import.legacy")) {
            Text(stringResource(R.string.audio_or_video_with_srt_vtt_subtitles))
        }
    }
}

/** The file pickers of the chosen source kind: text, audio with optional text, a tracks ZIP, or a package. */
@Composable
private fun SourceFiles(state: ImportWizardUiState, viewModel: ImportWizardViewModel) {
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
}

/** The `import.source.aligned` card: the recording and the text of one book, synchronized by the service. */
@Composable
private fun AlignedSourceCard(onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable(onClick = onClick).padding(vertical = 6.dp).testTag("import.source.aligned"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(Icons.Filled.Subtitles, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
        Column(Modifier.padding(start = 16.dp)) {
            Text(stringResource(R.string.audio_and_text), style = MaterialTheme.typography.titleMedium)
            Text(
                stringResource(R.string.choose_the_recording_and_the_text_of_one_book_we),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun UpdateNotice(action: BookResourceAction) {
    Caption(stringResource(action.consequences))
}

/** What replacing the resource does to the book (`consequences(_:)` on iOS). */
private val BookResourceAction.consequences: Int
    get() = when (this) {
        BookResourceAction.TEXT -> R.string.the_new_text_replaces_the_current_text_and_resets_its
        BookResourceAction.AUDIO -> R.string.this_replaces_the_entire_audio_track_set_book_text_and
        BookResourceAction.SYNCHRONIZATION -> R.string.audio_and_text_must_match_this_book_track_identities_and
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
    if (state.action != BookResourceAction.AUDIO) {
        TextSection(
            preview,
            state,
            onSelectCandidate = viewModel::setTranscript,
            onPickExternal = { viewModel.pickExternalTranscript(resolver, it) },
            onAddLater = { viewModel.setTranscript(null) },
        )
    }
    if (state.orderedTracks.isNotEmpty()) TracksSection(preview, state, onMove = viewModel::moveTrack)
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
    var confirming by rememberSaveable { mutableStateOf(false) }
    if (confirming) {
        ReplaceConfirmation(
            state.action,
            onConfirm = {
                confirming = false
                viewModel.commit()
            },
            onDismiss = { confirming = false },
        )
    }
    if (state.step == WizardStep.COMMITTING) {
        InlineProgress(stringResource(R.string.importing))
    } else {
        Button(
            onClick = { if (state.replacing) confirming = true else viewModel.commit() },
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

/** "Replace existing files?": what the replacement does to the book, then "Replace and save" or "Cancel". */
@Composable
private fun ReplaceConfirmation(action: BookResourceAction?, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.replace_existing_files)) },
        text = { action?.let { Text(stringResource(it.consequences)) } },
        confirmButton = {
            TextButton(onClick = onConfirm, modifier = Modifier.testTag("import.replace.confirm")) {
                Text(stringResource(R.string.replace_and_save), color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("import.replace.cancel")) {
                Text(stringResource(R.string.cancel))
            }
        },
        modifier = Modifier.testTag("import.replace"),
    )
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
