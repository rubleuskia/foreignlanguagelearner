package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Snackbar
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavController
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import com.rubleuskia.foreignlanguagelearner.data.db.DictionaryEntryEntity
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryFilter
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DueLabel
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NextReady
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.PrimaryAction
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingTip

/** The Dictionary tab (`DictionaryView.swift`): counters, round entry, filters, search and the phrase list. */
@Composable
fun DictionaryScreen(navController: NavController, viewModel: DictionaryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().testTag("dictionary.screen")) {
        LazyColumn(Modifier.fillMaxSize()) {
            // "Your personal dictionary", the top inset of `DictionaryView`; shown once there are phrases.
            item {
                OnboardingTip(
                    OnboardingStep.DICTIONARY,
                    Modifier.padding(horizontal = 8.dp),
                    allowed = !state.isEmpty,
                )
            }
            item {
                DictionaryHeader(
                    state = state,
                    onLanguage = viewModel::setActiveLanguage,
                    onResume = { navController.navigate(Route.Practice(resume = true)) },
                    onRepeat = { navController.navigate(Route.Practice()) },
                    onListen = { navController.navigate(Route.Listening) },
                )
            }
            if (state.isEmpty) {
                item { EmptyNotice(stringResource(R.string.no_saved_phrases)) }
            } else {
                item {
                    DictionaryControlsRow(
                        state = state,
                        onFilter = viewModel::setFilter,
                        onSearch = viewModel::setSearch,
                        onGroup = viewModel::setGroupByBook,
                    )
                }
                if (state.visible.isEmpty()) item { EmptyNotice(emptyFilterText(state)) }
                if (state.controls.groupByBook) {
                    state.groups.forEach { group ->
                        item(key = "group.${group.title}") {
                            Text(
                                group.title,
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            )
                        }
                        entryRows(group.entries, state, viewModel, navController)
                    }
                } else {
                    entryRows(state.visible, state, viewModel, navController)
                }
            }
        }
        state.pendingDeletion?.let { pending ->
            Snackbar(
                modifier = Modifier.align(Alignment.BottomCenter).padding(16.dp).testTag("dictionary.deleted"),
                action = {
                    TextButton(onClick = viewModel::undoDelete, modifier = Modifier.testTag("dictionary.undo-delete")) {
                        Text(stringResource(R.string.undo))
                    }
                },
            ) { Text(stringResource(R.string.deleted, pending.title)) }
        }
    }
    MessageAlert(stringResource(R.string.dictionary_error), state.controls.error, viewModel::clearError)
}

private fun androidx.compose.foundation.lazy.LazyListScope.entryRows(
    entries: List<DictionaryEntryEntity>,
    state: DictionaryUiState,
    viewModel: DictionaryViewModel,
    navController: NavController,
) {
    items(entries, key = { it.id }) { entry ->
        DictionaryRow(
            entry = entry,
            due = state.dueLabels[entry.id] ?: DueLabel.None,
            onOpen = { navController.navigate(Route.DictionaryEntry(entry.id.toString())) },
            onDelete = { viewModel.delete(entry) },
        )
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun DictionaryHeader(
    state: DictionaryUiState,
    onLanguage: (String) -> Unit,
    onResume: () -> Unit,
    onRepeat: () -> Unit,
    onListen: () -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.languages.size > 1) LanguagePicker(state, onLanguage)
        LevelSummary(state.levelCounts)
        state.unfinishedRound?.let { round ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryAction(
                    stringResource(R.string.continue_the_round),
                    onResume,
                    Modifier.testTag("dictionary.resume"),
                )
                Text(
                    stringResource(R.string.d_of_d_answered, round.answered, round.total),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (state.roundAvailable > 0) {
            OutlinedButton(onClick = onRepeat, modifier = Modifier.fillMaxWidth().testTag("dictionary.repeat")) {
                Text(pluralStringResource(R.plurals.repeat_d_phrases, state.roundAvailable, state.roundAvailable))
            }
        } else if (state.total > 0) {
            OutlinedButton(
                onClick = {},
                enabled = false,
                modifier = Modifier.fillMaxWidth().testTag("dictionary.repeat"),
            ) {
                Text(stringResource(R.string.repeat_phrases))
            }
            Text(
                nextReadyText(state.nextReady),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (state.total > 0) {
            OutlinedButton(onClick = onListen, modifier = Modifier.fillMaxWidth().testTag("dictionary.listen")) {
                Text(stringResource(R.string.android_listen_to_phrases))
            }
        }
    }
}

@Composable
private fun LanguagePicker(state: DictionaryUiState, onLanguage: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(onClick = { expanded = true }, modifier = Modifier.testTag("source-language.picker")) {
            Text("${stringResource(R.string.source_language)}: ${languageName(state.activeLanguage)}")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            state.languages.forEach { language ->
                DropdownMenuItem(
                    text = { Text("${language.flag} ${languageName(language.code)}") },
                    onClick = {
                        expanded = false
                        onLanguage(language.code)
                    },
                    modifier = Modifier.testTag("source-language.${language.code}"),
                )
            }
        }
    }
}

/** The four level counters (`LevelSummary` on iOS). */
@Composable
private fun LevelSummary(counts: Map<Int, Int>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (level in LearningLevel.NEW..LearningLevel.LEARNT) {
            Column(
                Modifier
                    .weight(1f)
                    .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(10.dp))
                    .padding(vertical = 10.dp)
                    .testTag("dictionary.stats.level.$level"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    (counts[level] ?: 0).toString(),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    levelTitle(level),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
fun levelTitle(level: Int): String = when (level) {
    LearningLevel.NEW -> stringResource(R.string.new__6403f2b7)
    2 -> stringResource(R.string.learning)
    3 -> stringResource(R.string.practising)
    else -> stringResource(R.string.learnt_ea44d6cf)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DictionaryControlsRow(
    state: DictionaryUiState,
    onFilter: (DictionaryFilter) -> Unit,
    onSearch: (String) -> Unit,
    onGroup: (Boolean) -> Unit,
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(
            value = state.search,
            onValueChange = onSearch,
            singleLine = true,
            placeholder = { Text(stringResource(R.string.phrase_or_translation)) },
            modifier = Modifier.fillMaxWidth().testTag("dictionary.search"),
        )
        Row(
            Modifier.horizontalScroll(rememberScrollState()).testTag("dictionary.filter"),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DictionaryFilter.entries.forEach { filter ->
                FilterChip(
                    selected = state.filter == filter,
                    onClick = { onFilter(filter) },
                    label = { Text(filterTitle(filter, state.filterCounts[filter] ?: 0)) },
                    modifier = Modifier.testTag("dictionary.filter.${filter.name.lowercase()}"),
                )
            }
            FilterChip(
                selected = state.controls.groupByBook,
                onClick = { onGroup(!state.controls.groupByBook) },
                label = { Text(stringResource(R.string.android_group_by_book)) },
                modifier = Modifier.testTag("dictionary.group"),
            )
        }
    }
}

@Composable
private fun filterTitle(filter: DictionaryFilter, count: Int): String = when (filter) {
    DictionaryFilter.ALL -> stringResource(R.string.all)
    DictionaryFilter.LEARNING -> stringResource(R.string.learning_d, count)
    DictionaryFilter.READY -> stringResource(R.string.to_repeat_d, count)
    DictionaryFilter.LEARNT -> "${stringResource(R.string.learnt_ea44d6cf)} $count"
}

@Composable
private fun emptyFilterText(state: DictionaryUiState): String = when {
    state.search.isNotBlank() -> stringResource(R.string.nothing_found)
    state.filter == DictionaryFilter.LEARNING -> stringResource(R.string.no_phrases_in_progress)
    state.filter == DictionaryFilter.READY -> stringResource(R.string.no_phrases_ready_to_repeat)
    state.filter == DictionaryFilter.LEARNT -> stringResource(R.string.no_learnt_phrases_yet)
    else -> stringResource(R.string.no_saved_phrases)
}

@Composable
private fun nextReadyText(next: NextReady): String = when (next) {
    is NextReady.In -> stringResource(R.string.nothing_to_repeat_now_next_phrase_in, shortDuration(next.seconds))
    NextReady.WaitingForTranslation -> stringResource(R.string.phrases_are_waiting_for_a_translation)
    NextReady.AddPhrases -> stringResource(R.string.add_phrases_from_your_books)
}
