package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityReportRequest
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivitySnapshot
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityWord
import com.rubleuskia.foreignlanguagelearner.ui.assertNoBrokenWords
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The dashboard rendered from the `ActivityUIFixture` data of the iOS UI tests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class ActivityScreenTest {
    @get:Rule val compose = createComposeRule()

    private val now = Instant.parse("2026-10-28T12:00:00Z")
    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"), DayOfWeek.MONDAY)

    private fun state(report: ActivityDashboardReport, request: ActivityReportRequest) = ActivityUiState(
        anchor = now,
        calendar = calendar,
        now = now,
        period = request.period,
        language = "pl",
        report = report,
        preparedRequest = request,
        loading = false,
    )

    private fun sample(): ActivityUiState {
        val today = calendar.startOfDay(now)
        val yesterday = calendar.addingDays(today, -1)
        val phrases = listOf(Triple("Dzień dobry", 3, 4), Triple("Nie ma za co", 2, 3), Triple("Mam na imię…", 1, 2))
        val events = phrases.map { (text, from, to) ->
            ActivityRecord(
                language = "pl",
                date = now.minusSeconds(1),
                kind = "level",
                entryID = UUID.randomUUID(),
                phrase = text,
                translation = "…",
                fromLevel = from,
                toLevel = to,
                origin = "practice",
            )
        } + listOf(
            ActivityRecord(language = "pl", date = now.minusSeconds(1), kind = "time", seconds = 1920.0),
            ActivityRecord(language = "pl", date = calendar.addingHours(yesterday, 8), kind = "time", seconds = 3600.0),
            ActivityRecord(language = "en", date = today, kind = "time", seconds = 60.0),
        )
        val snapshot = ActivitySnapshot(
            words = listOf(
                ActivityWord("pl", now.minusSeconds(1), 18),
                ActivityWord("pl", calendar.addingHours(yesterday, 8), 28),
            ),
            events = events,
            languageCodes = listOf("en", "pl"),
        )
        val request = ActivityReportRequest("pl", ActivityPeriod.WEEK, now, calendar)
        return state(ActivityDashboardReport.build(snapshot, request, now), request)
    }

    private fun render(state: ActivityUiState) {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                ActivityDashboard(state, onPeriod = {}, onMove = {}, onToday = {}, onRefresh = {}, onSelect = {})
            }
        }
    }

    @Test
    fun cardsShowTheReportValues() {
        render(sample())
        compose.onNodeWithTag("activity.metric.words", useUnmergedTree = true).assertTextEquals("46")
        compose.onNodeWithTag("activity.metric.advanced", useUnmergedTree = true).assertTextEquals("3")
        compose.onNodeWithTag("activity.metric.learned", useUnmergedTree = true).assertTextEquals("1")
        compose.onNodeWithTag("activity.metric.time", useUnmergedTree = true).assertTextEquals("1 h 32 min")
        compose.onNodeWithTag("activity.period.week").assertIsSelected()
        compose.onNodeWithText("Current period").assertExists()
        compose.onNodeWithText("New words by day").assertExists()
        compose.onNodeWithTag("activity.chart").assertExists()
        compose.onNodeWithTag("activity.calendar").assertExists()
        compose.onNodeWithText("2 day streak").assertExists()
        compose.onNodeWithText("Different phrases: 3 · promotions: 3").assertExists()
        compose.onNodeWithText("Dzień dobry").assertExists()
        compose.onNodeWithText("3 → 4").assertExists()
        compose.onAllNodesWithText("Phrases: 1").assertCountEquals(3) // one phrase at each of the levels 2, 3 and 4
        compose.onNodeWithText("First encounters in completed chapters").assertExists()
    }

    @Test
    fun emptyReportShowsTheIosHints() {
        val request = ActivityReportRequest("pl", ActivityPeriod.DAY, now, calendar)
        render(state(ActivityDashboardReport.build(ActivitySnapshot(), request, now), request))
        compose.onNodeWithTag("activity.metric.words", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("activity.metric.time", useUnmergedTree = true).assertTextEquals("0 min")
        compose.onNodeWithText("Daily rhythm").assertExists()
        compose.onNodeWithText(
            "No new reading words in this period. Complete a chapter to add its new words.",
        ).assertExists()
        compose.onNodeWithText("Practice phrases to see their progress here.").assertExists()
        compose.onNodeWithText("0 day streak").assertExists()
    }

    @Test
    @Config(qualifiers = "en-w1000dp-h800dp")
    fun wideWindowsUseTheFourMetricCardsWithSubtitles() {
        render(sample())
        compose.onNodeWithText("Reading and audio").assertExists()
        compose.onNodeWithText("Reached level 4").assertExists()
        compose.onNodeWithTag("activity.metric.time", useUnmergedTree = true).assertTextEquals("1 h 32 min")
    }

    /** R3-AND2-07, R3-AND2-11: the date of the update is no column of letters, and no title loses its last one. */
    @Test
    @Config(qualifiers = "ru-w411dp-h891dp", fontScale = 2f)
    fun noWordIsBrokenAtTheLargestFont() {
        render(sample())
        compose.onNodeWithTag("activity.updated").assertExists()
        compose.assertNoBrokenWords()
    }

    @Test
    @Config(qualifiers = "ru-w411dp-h891dp", fontScale = 1.8f)
    fun noWordIsBrokenAtALargeFont() {
        render(sample())
        compose.assertNoBrokenWords()
    }
}
