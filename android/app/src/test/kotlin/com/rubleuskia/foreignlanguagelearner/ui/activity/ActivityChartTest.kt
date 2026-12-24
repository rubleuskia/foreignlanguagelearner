package com.rubleuskia.foreignlanguagelearner.ui.activity

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId

/** The values and dates of the axes were cut off with the largest font: their room did not grow with the text. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActivityChartTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"), DayOfWeek.MONDAY)
    private val monday = calendar.startOfDay(Instant.parse("2026-10-26T12:00:00Z"))

    @Test
    @Config(qualifiers = "ru-w411dp-h891dp-xhdpi", fontScale = 2f)
    fun theLargestFontStaysInsideTheChart() = assertNothingIsDrawnOutside()

    @Test
    @Config(qualifiers = "ru-w411dp-h891dp-xhdpi")
    fun theUsualFontStaysInsideTheChart() = assertNothingIsDrawnOutside()

    @Test
    fun aDateThatNeedsMoreRoomThanItsBarsSkipsTheNextOnes() {
        assertEquals(1, labelStride(base = 1, slot = 50f, widest = 40f))
        assertEquals(2, labelStride(base = 1, slot = 50f, widest = 80f))
        assertEquals(4, labelStride(base = 4, slot = 20f, widest = 60f))
        assertEquals(8, labelStride(base = 4, slot = 10f, widest = 60f))
        assertEquals(7, labelStride(base = 7, slot = 0f, widest = 60f))
    }

    private fun assertNothingIsDrawnOutside() {
        val week = (0L until WEEK).map {
            ActivityDashboardReport.Bucket(
                calendar.addingDays(monday, it),
                calendar.addingDays(monday, it + 1),
                WORDS,
                false,
            )
        }
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                Box(Modifier.fillMaxSize().background(Color.White).padding(AROUND)) {
                    ActivityChart(week, ActivityPeriod.WEEK, WORDS, null, {}, calendar)
                }
            }
        }
        val chart = compose.onNodeWithTag("activity.chart").fetchSemanticsNode().boundsInWindow
        val view = compose.activity.window.decorView
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        compose.runOnUiThread { view.draw(Canvas(bitmap)) }
        val top = chart.top.toInt()
        val outside = mutableListOf<String>()
        var inside = 0
        for (y in top until chart.bottom.toInt() + MARGIN) {
            for (x in 0 until bitmap.width) {
                val drawn = bitmap.getPixel(x, y) != Color.White.toArgb()
                val within = x >= chart.left && x < chart.right && y < chart.bottom
                if (drawn && within) inside += 1
                if (drawn && !within) outside += "$x,$y"
            }
        }
        assertEquals("the chart is drawn", true, inside > 0)
        assertEquals("outside $chart: ${outside.take(SHOWN)}", 0, outside.size)
    }

    private companion object {
        const val WEEK = 7
        const val WORDS = 12_500
        const val MARGIN = 40
        const val SHOWN = 5
        val AROUND = 32.dp
    }
}
