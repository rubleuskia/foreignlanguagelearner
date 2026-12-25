package com.rubleuskia.foreignlanguagelearner.ui.importing

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.closePage
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.VocabularyStatisticsView
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import com.rubleuskia.foreignlanguagelearner.ui.common.presentsError
import com.rubleuskia.foreignlanguagelearner.ui.premium.LibraryLimitSheet

private val MEDIA_TYPES = arrayOf("audio/*", "video/*", "application/octet-stream")
private val TRANSCRIPT_TYPES = arrayOf("text/plain", "application/x-subrip", "text/vtt", "application/octet-stream")

/** "Add material": the legacy import of one recording with its transcript (`ImportItemView`). */
@Composable
fun LegacyImportScreen(navController: NavController, viewModel: LegacyImportViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    LibraryLimitSheet(state.limit, onDismiss = viewModel::dismissLimit)
    val resolver = LocalContext.current.contentResolver
    val mediaPicker =
        rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
            it?.let { viewModel.pickMedia(resolver, it) }
        }
    val transcriptPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) {
        it?.let { uri -> viewModel.pickTranscript(resolver, uri) }
    }
    LaunchedEffect(state.result) {
        val item = state.result ?: return@LaunchedEffect
        navController.popBackStack<Route.LegacyImport>(inclusive = true)
        navController.navigate(Route.BookDetail(item.id.toString()))
    }
    val editable = !state.importing
    // Leaving would cancel the import; like the iOS sheet, the page stays until it is over.
    BackHandler(enabled = state.importing) {}
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        contentWindowInsets = WindowInsets(0),
        topBar = {
            ImportTopBar(
                title = stringResource(R.string.add_material),
                navigationIcon = { CancelButton(onClick = { navController.closePage() }, enabled = editable) },
            )
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(
                padding,
            ).verticalScroll(rememberScrollState()).padding(16.dp).testTag("legacy.import"),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            Section(stringResource(R.string.media)) {
                FilePick(
                    state.media?.displayName,
                    stringResource(R.string.choose_audio_or_video),
                    "import.media",
                    editable,
                ) {
                    mediaPicker.launch(MEDIA_TYPES)
                }
            }
            Section(stringResource(R.string.transcript)) {
                FilePick(
                    state.transcript?.displayName,
                    stringResource(R.string.choose_transcript),
                    "import.transcript",
                    editable,
                ) {
                    transcriptPicker.launch(TRANSCRIPT_TYPES)
                }
                Caption(stringResource(R.string.srt_and_webvtt_support_synchronized_scrolling_plain_utf_8))
            }
            Section(stringResource(R.string.source_language)) {
                LanguagePicker(state.language, enabled = editable, onSelect = viewModel::setLanguage)
                Caption(stringResource(R.string.used_to_translate_saved_phrases_into_russian))
            }
            Section(stringResource(R.string.parts)) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .toggleable(
                            value = state.split,
                            enabled = editable,
                            role = Role.Switch,
                            onValueChange = viewModel::setSplit,
                        )
                        .padding(vertical = 8.dp)
                        .testTag("import.split"),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(R.string.split_into_parts), Modifier.weight(1f))
                    Switch(checked = state.split, onCheckedChange = null, enabled = editable)
                }
                if (state.split) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(R.string.android_part_length_minutes, state.partMinutes),
                            Modifier.weight(1f),
                        )
                        OutlinedButton(onClick = {
                            viewModel.setPartMinutes(state.partMinutes - 1)
                        }, enabled = editable && state.partMinutes > 1) { Text("−") }
                        OutlinedButton(
                            onClick = { viewModel.setPartMinutes(state.partMinutes + 1) },
                            enabled = editable && state.partMinutes < LegacyImportUiState.MAX_PART_MINUTES,
                            modifier = Modifier.padding(start = 8.dp),
                        ) { Text("+") }
                    }
                }
                Caption(stringResource(R.string.parts_share_the_imported_media_file_splitting_requires_a))
            }
            if (state.transcript != null) {
                Section(stringResource(R.string.reading_vocabulary)) {
                    VocabularyStatisticsView(
                        statistics = state.statistics,
                        totalStudied = 0,
                        language = state.language,
                        ready = state.statistics != null,
                        error = localizedMessage(state.vocabularyError),
                        showsBars = true,
                        modifier = Modifier.presentsError(localizedMessage(state.vocabularyError)),
                    )
                }
            }
            localizedMessage(state.error)?.let {
                Text(
                    it,
                    Modifier.presentsError(it).testTag("import.error"),
                    color = MaterialTheme.colorScheme.error,
                )
            }
            if (state.importing) {
                InlineProgress(stringResource(R.string.importing))
            } else {
                Button(
                    onClick = viewModel::import,
                    enabled = state.canImport,
                    modifier = Modifier.fillMaxWidth().testTag("import.commit"),
                ) {
                    Text(stringResource(R.string.import_))
                }
            }
        }
    }
}
