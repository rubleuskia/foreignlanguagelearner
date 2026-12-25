package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MenuBook
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.School
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.reader.WholeWordsText
import com.rubleuskia.foreignlanguagelearner.ui.common.localizedMessage
import java.time.Instant

/** The Activity tab: `ActivityDashboardView.swift`. */
@Composable
fun ActivityScreen(viewModel: ActivityViewModel = hiltViewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    ActivityDashboard(
        state = state,
        onPeriod = viewModel::selectPeriod,
        onMove = viewModel::move,
        onToday = viewModel::today,
        onRefresh = viewModel::refresh,
        onSelect = viewModel::select,
    )
}

/** The dashboard for a prepared state; two columns from 800 dp unless the font scale is an accessibility size. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ActivityDashboard(
    state: ActivityUiState,
    onPeriod: (ActivityPeriod) -> Unit,
    onMove: (Int) -> Unit,
    onToday: () -> Unit,
    onRefresh: () -> Unit,
    onSelect: (Instant?) -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val wide = maxWidth >= 800.dp && fontScale < 1.5f
        PullToRefreshBox(isRefreshing = state.refreshing, onRefresh = onRefresh, modifier = Modifier.fillMaxSize()) {
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .testTag("activity.scroll"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Column(
                    Modifier.widthIn(max = 1200.dp).fillMaxWidth().padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Controls(state, onPeriod, onMove, onToday)
                    if (state.showsProgress) {
                        Box(
                            Modifier.fillMaxWidth(),
                            contentAlignment = Alignment.Center,
                        ) { CircularProgressIndicator() }
                    }
                    state.error?.let { ErrorCard(it, onRefresh) }
                    if (state.prepared) {
                        Metrics(state, wide)
                        if (wide) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                WordChartCard(
                                    state.report,
                                    state.period,
                                    state.selectedDate,
                                    onSelect,
                                    state.calendar,
                                    Modifier.weight(1f),
                                )
                                PhraseProgressCard(state.report, Modifier.weight(1f))
                            }
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(20.dp),
                                verticalAlignment = Alignment.Top,
                            ) {
                                RegularityCard(
                                    state.report,
                                    state.anchor,
                                    state.now,
                                    state.calendar,
                                    Modifier.weight(1f),
                                )
                                PhraseListCard(state.report, Modifier.weight(1f))
                            }
                        } else {
                            WordChartCard(state.report, state.period, state.selectedDate, onSelect, state.calendar)
                            PhraseProgressCard(state.report)
                            RegularityCard(state.report, state.anchor, state.now, state.calendar)
                            PhraseListCard(state.report)
                        }
                    }
                    Footnote(stringResource(R.string.reading_words_and_phrase_learning_are_counted_separately))
                    Footnote(stringResource(R.string.time_includes_an_open_reader_in_the_foreground_and_actual))
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Controls(
    state: ActivityUiState,
    onPeriod: (ActivityPeriod) -> Unit,
    onMove: (Int) -> Unit,
    onToday: () -> Unit,
) {
    val locale = activityLocale()
    val updatedFormatter = rememberActivityFormatter("dMMMjmm", state.calendar)
    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth().testTag("activity.period")) {
            ActivityPeriod.entries.forEachIndexed { index, period ->
                SegmentedButton(
                    selected = period == state.period,
                    onClick = { onPeriod(period) },
                    shape = SegmentedButtonDefaults.itemShape(index, ActivityPeriod.entries.size),
                    modifier = Modifier.testTag("activity.period.${period.name.lowercase()}"),
                    label = { Text(stringResource(periodTitle(period))) },
                )
            }
        }
        if (state.preparedRequest != null) {
            // Each text keeps its words whole: with a large font they stand one under the other.
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(
                    stringResource(R.string.updated, updatedFormatter.format(state.report.updatedAt)),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.testTag("activity.updated"),
                )
                Text(
                    stringResource(R.string.pull_down_to_refresh),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onMove(-1) }, modifier = Modifier.size(44.dp).testTag("activity.previous")) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowLeft,
                    contentDescription = stringResource(R.string.previous_period),
                )
            }
            Column(
                Modifier.weight(1f),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    ActivityFormatting.periodTitle(locale, state.period, state.anchor, state.calendar),
                    style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.testTag("activity.dates"),
                )
                if (state.isCurrentPeriod) {
                    Text(
                        stringResource(R.string.current_period),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    TextButton(onClick = onToday, modifier = Modifier.heightIn(min = 24.dp).testTag("activity.today")) {
                        Text(stringResource(R.string.today), style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            IconButton(
                onClick = { onMove(1) },
                enabled = state.canMoveForward,
                modifier = Modifier.size(44.dp).testTag("activity.next"),
            ) {
                Icon(
                    Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = stringResource(R.string.next_period),
                )
            }
        }
    }
}

private fun periodTitle(period: ActivityPeriod): Int = when (period) {
    ActivityPeriod.DAY -> R.string.day
    ActivityPeriod.WEEK -> R.string.week
    ActivityPeriod.MONTH -> R.string.month
}

@Composable
private fun ErrorCard(error: LocalizableMessage, onRetry: () -> Unit) {
    Column(Modifier.activityCard(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.activity_could_not_be_loaded), style = MaterialTheme.typography.titleMedium)
        Text(
            localizedMessage(error).orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Button(onClick = onRetry) { Text(stringResource(R.string.android_try_again)) }
    }
}

@Composable
private fun Metrics(state: ActivityUiState, wide: Boolean) {
    val report = state.report
    val context = LocalContext.current
    val comparison = ActivityFormatting.comparison(context, report.words, report.previousWords)
    val time = durationText(report.seconds)
    if (wide) {
        Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.Top) {
            MetricCard(
                R.string.new_reading_words,
                report.words.toString(),
                Icons.Filled.MenuBook,
                MaterialTheme.colorScheme.primary,
                comparison,
                "words",
                Modifier.weight(1f),
            )
            MetricCard(
                R.string.phrases_advanced,
                report.phraseCount.toString(),
                Icons.Filled.Forum,
                positiveColor(),
                stringResource(R.string.different_phrases_in_this_period),
                "advanced",
                Modifier.weight(1f),
            )
            MetricCard(
                R.string.phrases_learned,
                report.learned.toString(),
                Icons.Filled.School,
                MaterialTheme.colorScheme.onSurface,
                stringResource(R.string.reached_level_4),
                "learned",
                Modifier.weight(1f),
            )
            MetricCard(
                R.string.time_with_books,
                time,
                Icons.Filled.Schedule,
                MaterialTheme.colorScheme.onSurface,
                stringResource(R.string.reading_and_audio),
                "time",
                Modifier.weight(1f),
            )
        }
    } else {
        MetricCard(
            R.string.new_reading_words,
            report.words.toString(),
            Icons.Filled.MenuBook,
            MaterialTheme.colorScheme.primary,
            comparison,
            "words",
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
            MetricCard(
                R.string.phrases_advanced,
                report.phraseCount.toString(),
                Icons.Filled.Forum,
                positiveColor(),
                null,
                "advanced",
                Modifier.weight(1f),
                compact = true,
            )
            MetricCard(
                R.string.phrases_learned,
                report.learned.toString(),
                Icons.Filled.School,
                MaterialTheme.colorScheme.onSurface,
                null,
                "learned",
                Modifier.weight(1f),
                compact = true,
            )
        }
        Row(
            Modifier.activityCard().semantics(mergeDescendants = true) {}.testTag("activity.card.time"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Filled.Schedule, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(
                stringResource(R.string.time_with_books),
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f),
            )
            Text(
                time,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.testTag("activity.metric.time"),
            )
        }
    }
}

@Composable
private fun MetricCard(
    title: Int,
    value: String,
    icon: ImageVector,
    color: Color,
    subtitle: String?,
    id: String,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    Column(
        modifier.activityCard().semantics(mergeDescendants = true) {}.testTag("activity.card.$id"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(22.dp))
            Text(
                value,
                fontSize = if (compact) 30.sp else 36.sp,
                fontWeight = FontWeight.SemiBold,
                color = color,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.testTag("activity.metric.$id"),
            )
        }
        WholeWordsText(
            stringResource(title),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
            modifier = if (compact) Modifier.heightIn(min = 40.dp) else Modifier,
        )
        if (!compact && subtitle != null) {
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun Footnote(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}
