package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/** The pixel layout of the chart: the value axis on the right, the date axis below, the bars in between. */
internal class ChartGeometry(val size: Size, density: Density, texts: ChartTexts) {
    val left = 0f
    val top = with(density) { maxOf(ChartLayout.topInset.toPx(), texts.annotationHeight + annotationPadding() * 2) }
    val right = size.width - with(density) { maxOf(ChartLayout.axisWidth.toPx(), texts.valueWidth + annotationPadding()) }
    val bottom = size.height - with(density) { maxOf(ChartLayout.labelHeight.toPx(), texts.labelHeight) }
    val plotHeight = bottom - top
    val corner = with(density) { ChartLayout.corner.toPx() }
    val padding = density.annotationPadding()

    fun slot(count: Int): Float = if (count == 0) 0f else (right - left) / count

    fun center(index: Int, count: Int): Float = left + slot(count) * index + slot(count) / 2

    fun index(x: Float, count: Int): Int? {
        val slot = slot(count)
        if (slot <= 0f || x < left || x >= right) return null
        return ((x - left) / slot).toInt().coerceIn(0, count - 1)
    }
}

private fun Density.annotationPadding(): Float = ChartLayout.annotationPadding.toPx()

/** The largest texts around the bars, in pixels: the room for them grows with the font. */
internal class ChartTexts(
    val valueWidth: Float,
    val labelWidth: Float,
    val labelHeight: Float,
    val annotationHeight: Float,
)

internal fun chartTexts(style: ChartStyle, ticks: List<Int>, labels: List<String>): ChartTexts {
    val measured = labels.map(style::label)
    return ChartTexts(
        valueWidth = ticks.maxOf { style.label(it.toString()).size.width }.toFloat(),
        labelWidth = (measured.maxOfOrNull { it.size.width } ?: 0).toFloat(),
        labelHeight = (measured.maxOfOrNull { it.size.height } ?: 0).toFloat(),
        annotationHeight = style.annotation("0").size.height.toFloat(),
    )
}

/** The values of the y axis. */
internal fun ticks(maximum: Int): List<Int> = (0..ChartLayout.TICKS).map { maximum * it / ChartLayout.TICKS }.distinct()

/** Every [base]th bucket has its date; with a large font fewer do, so that one date does not lie on the next. */
internal fun labelStride(base: Int, slot: Float, widest: Float): Int {
    if (slot <= 0f) return base
    return base * maxOf(1, ceil(widest / (slot * base)).toInt())
}

/** The theme-derived colours and text styles of the chart, read once in the composable. */
internal class ChartStyle(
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

internal object ChartLayout {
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
