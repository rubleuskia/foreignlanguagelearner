package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocalFireDepartment
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.ui.theme.MarkColors
import java.time.Instant
import java.time.YearMonth
import java.time.format.TextStyle

/** The rounded surface every dashboard block sits on (`activityCard` on iOS). */
@Composable
fun Modifier.activityCard(): Modifier = this
    .fillMaxWidth()
    .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(22.dp))
    .padding(18.dp)

@Composable
private fun Caption(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = modifier,
    )
}

/** New reading words per hour or per day, with the empty-period hint below the chart. */
@Composable
fun WordChartCard(
    report: ActivityDashboardReport,
    period: ActivityPeriod,
    selectedDate: Instant?,
    onSelect: (Instant?) -> Unit,
    calendar: ActivityCalendar,
    modifier: Modifier = Modifier,
) {
    Column(modifier.activityCard(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(
            stringResource(if (period == ActivityPeriod.DAY) R.string.daily_rhythm else R.string.new_words_by_day),
            style = MaterialTheme.typography.titleMedium,
        )
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
            Text(
                stringResource(R.string.reading_words),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        ActivityChart(report.buckets, period, report.chartMaximum, selectedDate, onSelect, calendar)
        if (report.words == 0) {
            Caption(stringResource(R.string.no_new_reading_words_in_this_period_complete_a_chapter_to))
        }
    }
}

/** Levels 2–4 as capsules: how many phrases reached each level in the period, at their highest level. */
@Composable
fun PhraseProgressCard(report: ActivityDashboardReport, modifier: Modifier = Modifier) {
    Column(modifier.activityCard(), verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Text(stringResource(R.string.phrase_progress), style = MaterialTheme.typography.titleMedium)
        for (target in 2..4) {
            val count = report.levelCounts[target] ?: 0
            val color = levelColor(target)
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(
                        stringResource(R.string.level_d_ec7cc183, target),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Bold,
                        color = color,
                        modifier = Modifier.weight(1f),
                    )
                    Text(stringResource(R.string.phrases_d, count), style = MaterialTheme.typography.bodyMedium)
                }
                Caption(stringResource(ActivityFormatting.levelTitle(target)))
                Box(
                    Modifier.fillMaxWidth().height(
                        6.dp,
                    ).background(MaterialTheme.colorScheme.outlineVariant, CircleShape),
                ) {
                    val fraction = count.toFloat() / maxOf(1, report.phraseCount)
                    Box(Modifier.fillMaxWidth(fraction).height(6.dp).background(color, CircleShape))
                }
            }
        }
        Caption(stringResource(R.string.different_phrases_d_promotions_d, report.phraseCount, report.promotions))
        Caption(stringResource(R.string.each_phrase_appears_once_at_its_highest_reached_level))
    }
}

/** The month of the anchor as a grid of days, active ones in the accent colour, with the streak (`regularity` on iOS). */
@Composable
fun RegularityCard(
    report: ActivityDashboardReport,
    anchor: Instant,
    now: Instant,
    calendar: ActivityCalendar,
    modifier: Modifier = Modifier,
) {
    val locale = activityLocale()
    val monthFormatter = rememberActivityFormatter("MMMMy", calendar)
    val dayFormatter = rememberActivityFormatter("dMMM", calendar)
    val month = YearMonth.from(calendar.localDate(anchor))
    val first = month.atDay(1)
    val offset = (first.dayOfWeek.value - calendar.firstDayOfWeek.value + DAYS_PER_WEEK) % DAYS_PER_WEEK
    val today = calendar.localDate(now)
    val updatedAt = report.updatedAt
    Column(modifier.activityCard(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.consistency), style = MaterialTheme.typography.titleMedium)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    Icons.Filled.LocalFireDepartment,
                    contentDescription = null,
                    tint = MarkColors.streak,
                    modifier = Modifier.size(16.dp),
                )
                Spacer(Modifier.width(4.dp))
                Text(
                    stringResource(R.string.d_day_streak, report.streak),
                    style = MaterialTheme.typography.bodySmall,
                    color = MarkColors.streak,
                )
            }
        }
        Text(
            monthFormatter.format(anchor),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Column(Modifier.testTag("activity.calendar"), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for (index in 0 until DAYS_PER_WEEK) {
                    val weekday = calendar.firstDayOfWeek.plus(index.toLong())
                    Text(
                        weekday.getDisplayName(TextStyle.NARROW, locale),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            val cells = offset + month.lengthOfMonth()
            val rows = (cells + DAYS_PER_WEEK - 1) / DAYS_PER_WEEK
            for (row in 0 until rows) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (column in 0 until DAYS_PER_WEEK) {
                        val index = row * DAYS_PER_WEEK + column
                        val day = index - offset
                        if (day < 0 || day >= month.lengthOfMonth()) {
                            Box(Modifier.weight(1f).height(32.dp))
                        } else {
                            val date = first.plusDays(day.toLong())
                            val instant = calendar.instant(date)
                            val future = instant > updatedAt
                            val active = instant in report.activeDays
                            val state = stringResource(
                                when {
                                    future -> R.string.future_day
                                    active -> R.string.active_day
                                    else -> R.string.no_activity
                                },
                            )
                            val label = dayFormatter.format(instant)
                            DayCell(day + 1, active, future, date == today, "$label, $state", Modifier.weight(1f))
                        }
                    }
                }
            }
        }
        Caption(stringResource(R.string.the_marked_days_had_reading_listening_or_phrase_practice))
    }
}

@Composable
private fun DayCell(
    number: Int,
    active: Boolean,
    future: Boolean,
    today: Boolean,
    description: String,
    modifier: Modifier,
) {
    val fill = when {
        active -> MaterialTheme.colorScheme.primary.copy(alpha = 0.65f)
        future -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.03f)
        else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    }
    val border = if (today) MaterialTheme.colorScheme.onSurface else Color.Transparent
    Box(
        modifier
            .height(32.dp)
            .background(fill, RoundedCornerShape(7.dp))
            .border(1.dp, border, RoundedCornerShape(7.dp))
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            number.toString(),
            style = MaterialTheme.typography.bodySmall,
            color = if (future) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/** The ten most recent phrases that moved forward, each with its level transition. */
@Composable
fun PhraseListCard(report: ActivityDashboardReport, modifier: Modifier = Modifier) {
    Column(modifier.activityCard(), verticalArrangement = Arrangement.spacedBy(16.dp)) {
        Text(stringResource(R.string.what_moved_forward), style = MaterialTheme.typography.titleMedium)
        if (report.phraseCount == 0) {
            Row(
                Modifier.padding(vertical = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    Icons.Outlined.Layers,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    stringResource(R.string.practice_phrases_to_see_their_progress_here),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        report.recentPhrases.forEachIndexed { index, record ->
            PhraseRow(record)
            if (index < report.recentPhrases.lastIndex) HorizontalDivider()
        }
        if (report.phraseCount > ActivityDashboardReport.RECENT_PHRASES) {
            Caption(stringResource(R.string.showing_the_10_most_recent_phrases))
        }
    }
}

@Composable
private fun PhraseRow(record: ActivityRecord) {
    val color = levelColor(record.toLevel)
    Row(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Text(record.phrase, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Caption(record.translation)
            if (record.origin == "manual") Caption(stringResource(R.string.manual_change))
        }
        Text(
            "${record.fromLevel} → ${record.toLevel}",
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Bold,
            color = color,
            modifier = Modifier.background(
                color.copy(alpha = 0.12f),
                CircleShape,
            ).padding(horizontal = 10.dp, vertical = 7.dp),
        )
    }
}

private const val DAYS_PER_WEEK = 7
