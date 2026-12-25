package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioMode
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.translation.ContextualTranslationStatus
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.InlineProgress
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.rememberFieldText
import com.rubleuskia.foreignlanguagelearner.ui.openPage
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpButton
import com.rubleuskia.foreignlanguagelearner.ui.translation.TranslationHelpScreen

/** The phrase page (`DictionaryEntryPage.swift`). */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionaryEntryScreen(navController: NavController, viewModel: DictionaryEntryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    var showsTranslationHelp by rememberSaveable { mutableStateOf(false) }
    val openTranslationHelp = { showsTranslationHelp = true }
    LaunchedEffect(state.deleted) {
        if (state.deleted) navController.popBackStack<Route.DictionaryEntry>(inclusive = true)
    }
    val entry = state.entry
    if (entry == null) {
        Box(Modifier.fillMaxSize().testTag("dictionary.entry.page"))
        return
    }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp).testTag("dictionary.entry.page"),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        PhraseHeader(entry, state, viewModel)
        TranslationSection(entry, state, viewModel, openTranslationHelp)
        ContextSection(entry, state, viewModel, navController, openTranslationHelp)
        BreakdownSection(state, viewModel, openTranslationHelp)
        InterpretationSection(entry, state, viewModel)
        LevelSection(entry, viewModel)
        AudioEditingSection(entry, state, navController)
    }
    if (showsTranslationHelp) {
        ModalBottomSheet(onDismissRequest = { showsTranslationHelp = false }) {
            TranslationHelpScreen(
                navController,
                onEnterManually = {
                    showsTranslationHelp = false
                    viewModel.editTranslation()
                },
            )
        }
    }
    if (state.confirmDelete) {
        AlertDialog(
            onDismissRequest = viewModel::cancelDelete,
            title = { Text(stringResource(R.string.delete_3d7bb080, entry.text)) },
            text = { Text(stringResource(R.string.its_learning_progress_is_deleted_too)) },
            confirmButton = {
                TextButton(
                    onClick = viewModel::confirmDelete,
                    modifier = Modifier.testTag("dictionary.confirm-delete"),
                ) {
                    Text(stringResource(R.string.delete_f6fdbe48))
                }
            },
            dismissButton = { TextButton(onClick = viewModel::cancelDelete) { Text(stringResource(R.string.cancel)) } },
        )
    }
    if (state.confirmReplace) {
        AlertDialog(
            onDismissRequest = viewModel::cancelReplace,
            title = { Text(stringResource(R.string.replace_saved_translation)) },
            text = { Text(stringResource(R.string.the_current_translation_will_be_replaced_with_a_new)) },
            confirmButton = {
                TextButton(onClick = viewModel::confirmReplace) { Text(stringResource(R.string.translate_again)) }
            },
            dismissButton = {
                TextButton(onClick = viewModel::cancelReplace) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
    MessageAlert(stringResource(R.string.dictionary_error), state.error, viewModel::clearError)
}

@Composable
private fun PhraseHeader(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                entry.text,
                style = MaterialTheme.typography.headlineSmall,
                modifier = Modifier.weight(1f).testTag("dictionary.original"),
            )
            MoreMenu(state, viewModel)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.selectionAudio?.let { source ->
                PlayButton(source, state, "dictionary.play-audio", stringResource(R.string.selected_word)) {
                    viewModel.togglePlayback(source)
                }
            }
            state.sentenceAudio?.let { source ->
                PlayButton(source, state, "dictionary.play-sentence", stringResource(R.string.whole_phrase)) {
                    viewModel.togglePlayback(source)
                }
            }
        }
    }
}

@Composable
private fun PlayButton(
    source: PhraseAudioSource,
    state: DictionaryEntryUiState,
    tag: String,
    label: String,
    onClick: () -> Unit,
) {
    val playing = state.playing == source.identity && state.isPlaying
    OutlinedButton(onClick = onClick, modifier = Modifier.testTag(tag)) {
        Icon(
            if (playing) Icons.Filled.Pause else Icons.Filled.PlayArrow,
            contentDescription = stringResource(if (playing) R.string.pause else R.string.play),
        )
        Text(label, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun MoreMenu(state: DictionaryEntryUiState, viewModel: DictionaryEntryViewModel) {
    var expanded by remember { mutableStateOf(false) }
    val context = LocalContext.current
    Box {
        IconButton(onClick = { expanded = true }, modifier = Modifier.testTag("dictionary.more")) {
            Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.more))
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            if (state.hasTranslation && !state.needsDownload) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.translate_again)) },
                    onClick = {
                        expanded = false
                        viewModel.requestReplaceTranslation()
                    },
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.share)) },
                onClick = {
                    expanded = false
                    share(context, state.shareText)
                },
                modifier = Modifier.testTag("dictionary.share"),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.delete_from_dictionary)) },
                onClick = {
                    expanded = false
                    viewModel.requestDelete()
                },
                modifier = Modifier.testTag("dictionary.delete"),
            )
        }
    }
}

/** The system share sheet with the phrase and its translation (`ShareLink` on iOS). */
private fun share(context: Context, text: String) {
    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
    context.startActivity(Intent.createChooser(send, null))
}

@Composable
private fun ContextSection(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
    navController: NavController,
    onOpenTranslationHelp: () -> Unit,
) {
    val context = entry.contextText ?: return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(entry.sourceTitle)
        val location = entry.contextSelectionLocation ?: 0
        val length = entry.contextSelectionLength ?: 0
        val highlighted = buildAnnotatedString {
            if (location in 0..context.length && location + length <= context.length && length > 0) {
                append(context.substring(0, location))
                withStyle(SpanStyle(fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)) {
                    append(context.substring(location, location + length))
                }
                append(context.substring(location + length))
            } else {
                append(context)
            }
        }
        Text(
            highlighted,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("dictionary.source-context"),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (state.canOpenBook) {
                OutlinedButton(
                    onClick = { state.item?.let { navController.openPage(Route.reader(it)) } },
                    modifier = Modifier.testTag("dictionary.open-book"),
                ) { Text(stringResource(R.string.open_the_book)) }
            }
            val translating = state.contextStatus == ContextualTranslationStatus.TranslatingContext
            OutlinedButton(
                onClick = viewModel::translateContext,
                enabled = !translating,
                modifier = Modifier.testTag("dictionary.context-translate"),
            ) {
                Text(
                    stringResource(
                        if (entry.contextTranslationText != null) R.string.refresh_context_translation else R.string.translate_in_context,
                    ),
                )
            }
        }
        when (val status = state.contextStatus) {
            ContextualTranslationStatus.TranslatingContext -> InlineProgress(
                stringResource(R.string.translating_selection_and_sentence),
            )
            is ContextualTranslationStatus.Failed -> {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "${stringResource(R.string.context_translation_failed)}: ${localized(status.message)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.weight(1f).testTag("dictionary.context-error"),
                    )
                    TextButton(onClick = viewModel::clearContextError) { Text(stringResource(R.string.ok)) }
                }
                if (status.needsSetup) TranslationHelpButton("dictionary.context-help", onOpenTranslationHelp)
            }
            ContextualTranslationStatus.Idle -> Unit
        }
    }
}

@Composable
private fun InterpretationSection(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    viewModel: DictionaryEntryViewModel,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val sense = rememberFieldText(state.senseDraft ?: entry.selectedSenseText.orEmpty(), viewModel::setSenseDraft)
        OutlinedTextField(
            value = sense.text,
            onValueChange = sense::edit,
            label = { Text(stringResource(R.string.preferred_meaning)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth().testTag("dictionary.meaning-editor"),
        )
        val note = rememberFieldText(state.noteDraft ?: entry.userNote.orEmpty(), viewModel::setNoteDraft)
        OutlinedTextField(
            value = note.text,
            onValueChange = note::edit,
            label = { Text(stringResource(R.string.add_a_note)) },
            modifier = Modifier.fillMaxWidth().testTag("dictionary.note-editor"),
        )
        if (state.senseDraft != null || state.noteDraft != null) {
            Button(
                onClick = viewModel::saveInterpretation,
                modifier = Modifier.testTag("dictionary.save-interpretation"),
            ) {
                Text(stringResource(R.string.save))
            }
        }
    }
}

@Composable
private fun LevelSection(entry: DictionaryEntryEntity, viewModel: DictionaryEntryViewModel) {
    var expanded by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.progress))
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            LevelDots(entry.learningLevel)
            Box {
                TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("dictionary.level")) {
                    Text(
                        stringResource(R.string.level_d_0550a6ba, entry.learningLevel, levelTitle(entry.learningLevel)),
                    )
                }
                DropdownMenu(expanded = expanded, onDismissRequest = {
                    expanded = false
                }, modifier = Modifier.testTag("dictionary.level-picker")) {
                    for (level in LearningLevel.NEW..LearningLevel.LEARNT) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.level_d_0550a6ba, level, levelTitle(level))) },
                            onClick = {
                                expanded = false
                                viewModel.setLevel(level)
                            },
                            modifier = Modifier.testTag("dictionary.level.$level"),
                        )
                    }
                }
            }
        }
        if (entry.learningLevel < LearningLevel.LEARNT) {
            OutlinedButton(onClick = viewModel::markLearnt, modifier = Modifier.testTag("dictionary.mark-learnt")) {
                Text(stringResource(R.string.mark_as_learnt))
            }
        } else {
            OutlinedButton(onClick = viewModel::startAgain, modifier = Modifier.testTag("dictionary.start-again")) {
                Text(stringResource(R.string.start_learning_again))
            }
        }
    }
}

@Composable
private fun AudioEditingSection(
    entry: DictionaryEntryEntity,
    state: DictionaryEntryUiState,
    navController: NavController,
) {
    if (state.selectionAudio == null && state.sentenceAudio == null) return
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SectionTitle(stringResource(R.string.phrase_audio))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val open: (PhraseAudioMode) -> Unit = { mode ->
                navController.openPage(Route.PhraseAudioEditor(entry.id.toString(), mode.name))
            }
            if (state.selectionAudio != null) {
                OutlinedButton(
                    onClick = { open(PhraseAudioMode.SELECTION) },
                    modifier = Modifier.testTag("dictionary.edit-audio"),
                ) {
                    Text(stringResource(R.string.edit_audio_boundaries))
                }
            }
            if (state.sentenceAudio != null) {
                OutlinedButton(
                    onClick = { open(PhraseAudioMode.SENTENCE) },
                    modifier = Modifier.testTag("dictionary.edit-phrase-audio"),
                ) {
                    Text(stringResource(R.string.phrase_boundaries))
                }
            }
        }
    }
}

@Composable
fun SectionTitle(text: String) {
    Text(
        text.uppercase(),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
