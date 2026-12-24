package com.rubleuskia.foreignlanguagelearner.ui.dictionary

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.ime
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
import androidx.compose.material3.Text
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
import com.rubleuskia.foreignlanguagelearner.core.text.SearchQuery
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DictionaryFilter
import com.rubleuskia.foreignlanguagelearner.data.dictionary.DueLabel
import com.rubleuskia.foreignlanguagelearner.data.dictionary.NextReady
import com.rubleuskia.foreignlanguagelearner.reader.FittingText
import com.rubleuskia.foreignlanguagelearner.ui.Route
import com.rubleuskia.foreignlanguagelearner.ui.common.MessageAlert
import com.rubleuskia.foreignlanguagelearner.ui.common.PrimaryAction
import com.rubleuskia.foreignlanguagelearner.ui.common.SearchField
import com.rubleuskia.foreignlanguagelearner.ui.common.UndoSnackbar
import com.rubleuskia.foreignlanguagelearner.ui.common.languageName
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingStep
import com.rubleuskia.foreignlanguagelearner.ui.onboarding.OnboardingTip
import com.rubleuskia.foreignlanguagelearner.ui.openPage

/** The Dictionary tab (`DictionaryView.swift`): counters, round entry, filters, search and the phrase list. */
@Composable
fun DictionaryScreen(navController: NavController, viewModel: DictionaryViewModel = hiltViewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions = remember(viewModel, navController) {
        DictionaryActions(
            setLanguage = viewModel::setActiveLanguage,
            setFilter = viewModel::setFilter,
            setSearch = viewModel::setSearch,
            resumeRound = { navController.openPage(Route.Practice(resume = true)) },
            startRound = { navController.openPage(Route.Practice()) },
            open = { navController.openPage(Route.DictionaryEntry(it.id.toString())) },
            delete = viewModel::delete,
            undoDelete = viewModel::undoDelete,
        )
    }
    DictionaryContent(state, actions) {
        // "Your personal dictionary", the top inset of `DictionaryView`; shown once there are phrases.
        OnboardingTip(OnboardingStep.DICTIONARY, Modifier.padding(horizontal = 8.dp), allowed = !state.isEmpty)
    }
    MessageAlert(stringResource(R.string.dictionary_error), state.controls.error, viewModel::clearError)
}

/** The stateless screen: the tests drive it with a state of their own. */
@Composable
internal fun DictionaryContent(state: DictionaryUiState, actions: DictionaryActions, tip: @Composable () -> Unit) {
    // While the learner searches, the list belongs to what is found: the keyboard leaves no room for the round too.
    val searching = !state.isEmpty && !SearchQuery(state.controls.search).isEmpty
    Box(Modifier.fillMaxSize().testTag("dictionary.screen")) {
        // The list ends above the keyboard, so its last phrase can be scrolled out from under it.
        LazyColumn(Modifier.fillMaxSize(), contentPadding = WindowInsets.ime.asPaddingValues()) {
            if (!searching) {
                item(key = "tip") { tip() }
                item(key = "header") { DictionaryHeader(state, actions) }
            }
            if (state.isEmpty) {
                item { EmptyNotice(stringResource(R.string.no_saved_phrases)) }
            } else {
                // The key keeps the field, its focus and the keyboard while the rows above it come and go.
                item(key = "controls") {
                    DictionaryControlsRow(state, onFilter = actions.setFilter, onSearch = actions.setSearch)
                }
                if (state.visible.isEmpty()) item { EmptyNotice(emptyFilterText(state)) }
                // One section per book, as `DictionaryView` always lists them: "title · count" over the phrases.
                state.groups.forEach { group ->
                    item(key = "group.${group.title}") {
                        Text(
                            "${group.title} · ${group.entries.size}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(
                                horizontal = 16.dp,
                                vertical = 8.dp,
                            ).testTag("dictionary.group.${group.title}"),
                        )
                    }
                    items(group.entries, key = { it.id }) { entry ->
                        DictionaryRow(
                            entry = entry,
                            due = state.dueLabels[entry.id] ?: DueLabel.None,
                            onOpen = { actions.open(entry) },
                            onDelete = { actions.delete(entry) },
                        )
                        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    }
                }
            }
        }
        state.pendingDeletion?.let { pending ->
            UndoSnackbar(
                "dictionary.undo-delete",
                actions.undoDelete,
                Modifier.align(Alignment.BottomCenter).testTag("dictionary.deleted"),
            ) { Text(stringResource(R.string.deleted, pending.title)) }
        }
    }
}

@Composable
private fun DictionaryHeader(state: DictionaryUiState, actions: DictionaryActions) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        if (state.languages.size > 1) LanguagePicker(state, actions.setLanguage)
        LevelSummary(state.levelCounts)
        state.unfinishedRound?.let { round ->
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                PrimaryAction(
                    stringResource(R.string.continue_the_round),
                    actions.resumeRound,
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
            OutlinedButton(
                onClick = actions.startRound,
                modifier = Modifier.fillMaxWidth().testTag("dictionary.repeat"),
            ) {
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
        // Listening practice (`Route.Listening`) is withdrawn on both platforms until it is redesigned: no entry here.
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
                FittingText(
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
) {
    Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SearchField(
            state.search,
            onSearch,
            R.string.phrase_or_translation,
            Modifier.fillMaxWidth().testTag("dictionary.search"),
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
    !SearchQuery(state.search).isEmpty -> stringResource(R.string.nothing_found)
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
