package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.R
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import java.time.Instant

/** The pixel layout of the chart: the value axis on the right, the date axis below, the bars in between. */
private class ChartGeometry(val size: Size, density: Density) {
    val left = 0f
    val top = with(density) { ChartLayout.topInset.toPx() }
    val right = size.width - with(density) { ChartLayout.axisWidth.toPx() }
    val bottom = size.height - with(density) { ChartLayout.labelHeight.toPx() }
    val plotHeight = bottom - top
    val corner = with(density) { ChartLayout.corner.toPx() }
    val padding = with(density) { ChartLayout.annotationPadding.toPx() }

    fun slot(count: Int): Float = if (count == 0) 0f else (right - left) / count

    fun center(index: Int, count: Int): Float = left + slot(count) * index + slot(count) / 2

    fun index(x: Float, count: Int): Int? {
        val slot = slot(count)
        if (slot <= 0f || x < left || x >= right) return null
        return ((x - left) / slot).toInt().coerceIn(0, count - 1)
    }
}

/** The theme-derived colours and text styles of the chart, read once in the composable. */
private class ChartStyle(
    val bar: Color,
    val grid: Color,
    val annotationBackground: Color,
    private val label: TextStyle,
    private val annotation: TextStyle,
    private val measurer: TextMeasurer,
) {
    fun label(text: String): TextLayoutResult = measurer.measure(text, label)

    fun annotation(text: String): TextLayoutResult = measurer.measure(text, annotation)
}

private object ChartLayout {
    val height = 210.dp
    val axisWidth = 32.dp
    val labelHeight = 20.dp
    val topInset = 36.dp
    val corner = 4.dp
    val annotationPadding = 6.dp
    const val BAR_WIDTH_FRACTION = 0.7f
    const val FUTURE_ALPHA = 0.15f
    const val RULE_ALPHA = 0.5f
    const val DAY_LABEL_STRIDE = 4
    const val MONTH_LABEL_STRIDE = 7
    const val TICKS = 2
}

/** Hours for a day, weekday names for a week, day numbers for a month (`chartXAxis` on iOS). */
private fun ActivityPeriod.labelSkeleton(): String = when (this) {
    ActivityPeriod.DAY -> "H"
    ActivityPeriod.WEEK -> "EEE"
    ActivityPeriod.MONTH -> "d"
}

/** Every fourth hour, every weekday, every seventh day. */
private fun ActivityPeriod.labelStride(): Int = when (this) {
    ActivityPeriod.DAY -> ChartLayout.DAY_LABEL_STRIDE
    ActivityPeriod.WEEK -> 1
    ActivityPeriod.MONTH -> ChartLayout.MONTH_LABEL_STRIDE
}

private fun selectedBucket(buckets: List<ActivityDashboardReport.Bucket>, date: Instant?): ActivityDashboardReport.Bucket? =
    buckets.firstOrNull { date != null && date >= it.start && date < it.end && !it.future }

/** A tap on a bar selects it, a tap on the selected bar, a future bar or the margins clears the selection. */
private fun tapped(
    frame: ChartGeometry,
    buckets: List<ActivityDashboardReport.Bucket>,
    selected: ActivityDashboardReport.Bucket?,
    x: Float,
): Instant? {
    val bucket = frame.index(x, buckets.size)?.let(buckets::getOrNull) ?: return null
    return if (bucket.future || bucket == selected) null else bucket.start
}

/**
 * New reading words per hour (day) or per day (week, month) as a bar chart drawn on a `Canvas`, the
 * `Chart(report.buckets)` of the iOS dashboard: future buckets are faded, a tap selects a bar and shows its count,
 * a second tap on it clears the selection. The y axis starts at zero and ends at the report's `chartMaximum`.
 */
@Composable
fun ActivityChart(
    buckets: List<ActivityDashboardReport.Bucket>,
    period: ActivityPeriod,
    maximum: Int,
    selectedDate: Instant?,
    onSelect: (Instant?) -> Unit,
    calendar: ActivityCalendar,
    modifier: Modifier = Modifier,
) {
    val formatter = rememberActivityFormatter(period.labelSkeleton(), calendar)
    val measurer = rememberTextMeasurer()
    val style = ChartStyle(
        bar = MaterialTheme.colorScheme.primary,
        grid = MaterialTheme.colorScheme.outlineVariant,
        annotationBackground = MaterialTheme.colorScheme.surfaceContainerHigh,
        label = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant),
        annotation = MaterialTheme.typography.labelMedium.copy(
            color = MaterialTheme.colorScheme.onSurface,
            fontWeight = FontWeight.Bold,
        ),
        measurer = measurer,
    )
    val selected = remember(buckets, selectedDate) { selectedBucket(buckets, selectedDate) }
    val annotation = selected?.let { stringResource(R.string.words_d, it.value) }
    val description = stringResource(R.string.words_d, buckets.sumOf { it.value })
    val density = LocalDensity.current
    val stride = period.labelStride()
    Canvas(
        modifier
            .fillMaxWidth()
            .height(ChartLayout.height)
            .testTag("activity.chart")
            .semantics { contentDescription = description }
            .pointerInput(buckets, selected) {
                detectTapGestures { offset ->
                    val frame = ChartGeometry(Size(size.width.toFloat(), size.height.toFloat()), density)
                    onSelect(tapped(frame, buckets, selected, offset.x))
                }
            },
    ) {
        val frame = ChartGeometry(size, density)
        drawGrid(frame, maximum, style)
        drawBars(frame, buckets, maximum, style)
        drawLabels(frame, buckets, stride) { style.label(formatter.format(it.start)) }
        if (selected != null && annotation != null) {
            drawSelection(frame, buckets.indexOf(selected), buckets.size, style.annotation(annotation), style)
        }
    }
}

private fun DrawScope.drawGrid(frame: ChartGeometry, maximum: Int, style: ChartStyle) {
    val ticks = (0..ChartLayout.TICKS).map { maximum * it / ChartLayout.TICKS }.distinct()
    for (value in ticks) {
        val y = frame.bottom - frame.plotHeight * value / maximum
        drawLine(style.grid, Offset(frame.left, y), Offset(frame.right, y), strokeWidth = 1f)
        val layout = style.label(value.toString())
        drawText(layout, topLeft = Offset(frame.right + frame.padding, y - layout.size.height / 2))
    }
}

private fun DrawScope.drawBars(
    frame: ChartGeometry,
    buckets: List<ActivityDashboardReport.Bucket>,
    maximum: Int,
    style: ChartStyle,
) {
    val slot = frame.slot(buckets.size)
    val width = slot * ChartLayout.BAR_WIDTH_FRACTION
    buckets.forEachIndexed { index, bucket ->
        val height = if (maximum > 0) frame.plotHeight * bucket.value / maximum else 0f
        if (height <= 0f) return@forEachIndexed
        drawRoundRect(
            color = style.bar,
            topLeft = Offset(frame.center(index, buckets.size) - width / 2, frame.bottom - height),
            size = Size(width, height),
            cornerRadius = CornerRadius(frame.corner),
            alpha = if (bucket.future) ChartLayout.FUTURE_ALPHA else 1f,
        )
    }
}

private fun DrawScope.drawLabels(
    frame: ChartGeometry,
    buckets: List<ActivityDashboardReport.Bucket>,
    stride: Int,
    label: (ActivityDashboardReport.Bucket) -> TextLayoutResult,
) {
    buckets.forEachIndexed { index, bucket ->
        if (index % stride != 0) return@forEachIndexed
        val layout = label(bucket)
        val x = (frame.center(index, buckets.size) - layout.size.width / 2)
            .coerceIn(frame.left, maxOf(frame.left, frame.right - layout.size.width))
        drawText(
            layout,
            topLeft = Offset(x, frame.bottom + (frame.size.height - frame.bottom - layout.size.height) / 2),
        )
    }
}

private fun DrawScope.drawSelection(
    frame: ChartGeometry,
    index: Int,
    count: Int,
    layout: TextLayoutResult,
    style: ChartStyle,
) {
    val x = frame.center(index, count)
    drawLine(
        style.grid.copy(alpha = ChartLayout.RULE_ALPHA),
        Offset(x, frame.top),
        Offset(x, frame.bottom),
        strokeWidth = 2f,
    )
    val boxWidth = layout.size.width + frame.padding * 2
    val boxLeft = (x - frame.padding).coerceIn(frame.left, maxOf(frame.left, frame.right - boxWidth))
    drawRoundRect(
        color = style.annotationBackground,
        topLeft = Offset(boxLeft, 0f),
        size = Size(boxWidth, layout.size.height + frame.padding * 2),
        cornerRadius = CornerRadius(frame.corner * 2),
    )
    drawText(layout, topLeft = Offset(boxLeft + frame.padding, frame.padding))
}
