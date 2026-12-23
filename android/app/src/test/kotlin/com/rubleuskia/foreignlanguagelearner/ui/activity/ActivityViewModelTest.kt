package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityRecord
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityHistoryRepository
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityStatistics
import com.rubleuskia.foreignlanguagelearner.data.activity.ActivityTimeDriver
import com.rubleuskia.foreignlanguagelearner.data.db.ProfileDatabase
import com.rubleuskia.foreignlanguagelearner.data.settings.ProfileSettings
import com.rubleuskia.foreignlanguagelearner.di.ActivityEntryPoint
import com.rubleuskia.foreignlanguagelearner.di.ActivityServices
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.time.DayOfWeek
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

/** The dashboard view model over an in-memory profile store: selection, navigation and reloads on writes. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class ActivityViewModelTest {
    @get:Rule val folder = TemporaryFolder()

    private val now = Instant.parse("2026-10-28T12:00:00Z") // a Wednesday
    private val calendar = ActivityCalendar(ZoneId.of("Europe/Warsaw"), DayOfWeek.MONDAY)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var database: ProfileDatabase
    private lateinit var history: ActivityHistoryRepository
    private lateinit var services: ActivityServices

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        database = ProfileDatabase.inMemory(ApplicationProvider.getApplicationContext())
        val settings =
            ProfileSettings(
                PreferenceDataStoreFactory.create(scope = scope) { File(folder.root, "defaults.preferences_pb") },
            )
        val statistics = ActivityStatistics(database, File(folder.root, "statistics-v1.json"), scope, now = { now })
        history = ActivityHistoryRepository(database, statistics::invalidate)
        val driver = ActivityTimeDriver(history, { "pl" }, scope)
        val entry = object : ActivityEntryPoint {
            override fun database() = this@ActivityViewModelTest.database
            override fun settings() = settings
            override fun history() = history
            override fun statistics() = statistics
            override fun timeDriver() = driver
        }
        services = object : ActivityServices {
            override val entry = entry
            override val calendar = this@ActivityViewModelTest.calendar
            override fun now() = this@ActivityViewModelTest.now
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        scope.cancel()
        database.close()
    }

    private fun levelChange(phrase: String, to: Int) = ActivityRecord(
        language = "pl",
        date = now.minusSeconds(1),
        kind = "level",
        entryID = UUID.randomUUID(),
        phrase = phrase,
        translation = "…",
        fromLevel = to - 1,
        toLevel = to,
        origin = "practice",
    )

    private suspend fun ActivityViewModel.await(predicate: (ActivityUiState) -> Boolean): ActivityUiState =
        withTimeout(TIMEOUT_MILLIS) { uiState.first { it.prepared && !it.loading && predicate(it) } }

    @Test
    fun reportFollowsTheSelectionAndReloadsAfterAWrite() = runBlocking {
        history.insert(levelChange("Dzień dobry", 4))
        history.insert(
            ActivityRecord(language = "pl", date = calendar.startOfDay(now), kind = "time", seconds = 1920.0),
        )
        val viewModel = ActivityViewModel(services)
        val week = viewModel.await { it.period == ActivityPeriod.WEEK }
        assertEquals(1, week.report.phraseCount)
        assertEquals(1, week.report.learned)
        assertEquals(1920.0, week.report.seconds, 0.0)
        assertEquals("pl", week.report.language)
        assertTrue(week.isCurrentPeriod)
        assertFalse(week.canMoveForward)
        assertNull(week.error)

        viewModel.selectPeriod(ActivityPeriod.MONTH)
        val month = viewModel.await { it.period == ActivityPeriod.MONTH }
        assertEquals(1, month.report.phraseCount)
        assertEquals(calendar.monthInterval(now).start, month.request.anchor)

        viewModel.move(-1)
        val previous = viewModel.await { it.anchor < calendar.monthInterval(now).start }
        assertEquals(0, previous.report.phraseCount)
        assertFalse(previous.isCurrentPeriod)
        assertTrue(previous.canMoveForward)

        viewModel.today()
        viewModel.await { it.isCurrentPeriod }

        // A write through the repository reaches the screen without pull-to-refresh.
        history.insert(levelChange("Nie ma za co", 3))
        val updated = viewModel.await { it.report.phraseCount == 2 }
        assertEquals(mapOf(4 to 1, 3 to 1), updated.report.levelCounts)
        assertEquals(
            listOf("Dzień dobry", "Nie ma za co").toSet(),
            updated.report.recentPhrases.map { it.phrase }.toSet(),
        )

        viewModel.select(now)
        assertEquals(now, viewModel.uiState.value.selectedDate)
        viewModel.selectPeriod(ActivityPeriod.DAY)
        assertNull(viewModel.uiState.value.selectedDate)
        viewModel.await { it.period == ActivityPeriod.DAY }
        assertEquals(ActivityPeriod.DAY, viewModel.uiState.value.period)
    }

    @Test
    fun refreshReadsNewRowsWrittenAroundTheRepository() = runBlocking {
        val viewModel = ActivityViewModel(services)
        assertEquals(0, viewModel.await { true }.report.phraseCount)
        // The Room flow notices the row and reloads; an explicit refresh does too and clears `refreshing`.
        history.insert(levelChange("Mam na imię…", 2))
        assertEquals(1, viewModel.await { it.report.phraseCount == 1 }.report.phraseCount)
        viewModel.refresh()
        val refreshed = viewModel.await { !it.refreshing }
        assertEquals(1, refreshed.report.phraseCount)
        assertEquals(now, refreshed.report.updatedAt)
    }

    private companion object {
        const val TIMEOUT_MILLIS = 10_000L
    }
}
