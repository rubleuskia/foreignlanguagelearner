package com.rubleuskia.foreignlanguagelearner.ui.cloud

import android.icu.text.MeasureFormat
import android.icu.util.Measure
import android.icu.util.MeasureUnit
import android.icu.util.ULocale
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.core.os.ConfigurationCompat
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.ui.common.Localize
import java.util.Locale

/** The localized status of a cloud alignment, with the queue place when every server is busy (`statusText` on iOS). */
@Composable
fun alignmentStatusText(job: CloudAlignmentJob): String {
    val context = LocalContext.current
    val message = job.statusMessage
    return message.position?.let { Localize.format(context, message.key, it) } ?: Localize.text(context, message.key)
}

/** "About 1 h 20 min left" while the server has an estimate (`remainingText` on iOS); null otherwise. */
@Composable
fun alignmentRemainingText(job: CloudAlignmentJob): String? {
    val minutes = job.remainingMinutes ?: return null
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.getDefault()
    return Localize.format(LocalContext.current, CloudAlignmentJob.REMAINING, AlignmentDuration.format(minutes, locale))
}

/** The status and, when known, the time left, for one-line rows (`statusLine` on iOS). */
@Composable
fun alignmentStatusLine(job: CloudAlignmentJob): String =
    listOfNotNull(alignmentStatusText(job), alignmentRemainingText(job)).joinToString(" · ")

/** A duration in whole minutes as at most two units: hours and minutes below a day, then days and hours. */
object AlignmentDuration {
    private const val MINUTES_PER_HOUR = 60L
    private const val MINUTES_PER_DAY = 24 * MINUTES_PER_HOUR

    /** The (value, unit) pairs shown, largest first, without zero parts. */
    fun parts(minutes: Long): List<Pair<Long, Unit>> {
        val total = maxOf(1, minutes)
        val parts = if (total < MINUTES_PER_DAY) {
            listOf(total / MINUTES_PER_HOUR to Unit.HOUR, total % MINUTES_PER_HOUR to Unit.MINUTE)
        } else {
            listOf(total / MINUTES_PER_DAY to Unit.DAY, total % MINUTES_PER_DAY / MINUTES_PER_HOUR to Unit.HOUR)
        }
        return parts.filter { it.first > 0 }
    }

    fun format(minutes: Long, locale: Locale): String {
        val measures = parts(minutes).map { (value, unit) -> Measure(value, unit.icu) }
        val format = MeasureFormat.getInstance(ULocale.forLocale(locale), MeasureFormat.FormatWidth.SHORT)
        // parts() gives one or two units.
        return if (measures.size == 1) {
            format.formatMeasures(measures[0])
        } else {
            format.formatMeasures(measures[0], measures[1])
        }
    }

    enum class Unit(val icu: MeasureUnit) { DAY(MeasureUnit.DAY), HOUR(MeasureUnit.HOUR), MINUTE(MeasureUnit.MINUTE) }
}
