package com.rubleuskia.foreignlanguagelearner.ui.activity

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.ConfigurationCompat
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.learning.LearningLevel
import java.time.Instant
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The dashboard's wording helpers: durations, comparisons and the locale-shaped dates of `ActivityDashboardView`. */
object ActivityFormatting {
    private const val SECONDS_PER_MINUTE = 60
    private const val MINUTES_PER_HOUR = 60
    private const val PERCENT = 100

    /** `%d h %d min` from one hour on, `%d min` below it. */
    fun duration(context: Context, seconds: Double): String {
        val minutes = (seconds / SECONDS_PER_MINUTE).toInt()
        return if (minutes >= MINUTES_PER_HOUR) {
            context.getString(R.string.d_h_d_min, minutes / MINUTES_PER_HOUR, minutes % MINUTES_PER_HOUR)
        } else {
            context.getString(R.string.d_min_22cb980a, minutes)
        }
    }

    /** The word card's subtitle: the change against the same part of the previous period. */
    fun comparison(context: Context, words: Int, previousWords: Int): String {
        if (previousWords <= 0) return context.getString(R.string.first_encounters_in_completed_chapters)
        val delta = Math.round((words - previousWords).toDouble() / previousWords * PERCENT).toInt()
        return context.getString(R.string.d_vs_the_same_part_of_the_previous_period, delta)
    }

    /** `LearningLevel.title` as a resource. */
    fun levelTitle(level: Int): Int = when (LearningLevel.title(level)) {
        "New" -> R.string.new__6403f2b7
        "Learning" -> R.string.learning
        "Practising" -> R.string.practising
        else -> R.string.learnt_ea44d6cf
    }

    /** A formatter for a locale-shaped date skeleton (`DateFormat.getBestDateTimePattern`) in the calendar's zone. */
    fun formatter(locale: Locale, skeleton: String, calendar: ActivityCalendar): DateTimeFormatter =
        DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).withZone(calendar.zone)

    /** The title between the arrows: the day, the month or the week's first and last day. */
    fun periodTitle(locale: Locale, period: ActivityPeriod, anchor: Instant, calendar: ActivityCalendar): String =
        when (period) {
            ActivityPeriod.DAY -> formatter(locale, "dMMMMy", calendar).format(anchor)
            ActivityPeriod.MONTH -> formatter(locale, "MMMMy", calendar).format(anchor)
            ActivityPeriod.WEEK -> {
                val interval = period.interval(anchor, calendar)
                formatter(locale, "dMMM", calendar).format(interval.start) + " — " +
                    formatter(locale, "dMMMy", calendar).format(calendar.addingDays(interval.end, -1))
            }
        }
}

@Composable
internal fun activityLocale(): Locale {
    val configuration = LocalConfiguration.current
    return ConfigurationCompat.getLocales(configuration)[0] ?: Locale.getDefault()
}

@Composable
internal fun rememberActivityFormatter(skeleton: String, calendar: ActivityCalendar): DateTimeFormatter {
    val locale = activityLocale()
    return remember(locale, skeleton, calendar) { ActivityFormatting.formatter(locale, skeleton, calendar) }
}

@Composable
internal fun durationText(seconds: Double): String = ActivityFormatting.duration(LocalContext.current, seconds)

/** The answer colour of `Theme.Answer.positiveText`, which the Material scheme has no slot for. */
@Composable
internal fun positiveColor(): Color = if (isSystemInDarkTheme()) Color(0xFFF3C98D) else Color(0xFF6B4A12)

/** `levelColor` of the iOS dashboard: new phrases muted, learning ones warm, learnt ones in the accent. */
@Composable
internal fun levelColor(level: Int): Color = when (level) {
    1 -> MaterialTheme.colorScheme.onSurfaceVariant
    2, 3 -> positiveColor()
    else -> MaterialTheme.colorScheme.primary
}
