package com.rubleuskia.foreignlanguagelearner.ui.activity

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityCalendar
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityDashboardReport
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityInterval
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityPeriod
import com.rubleuskia.foreignlanguagelearner.core.activity.ActivityReportRequest
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.data.activity.ActiveSourceLanguage
import com.rubleuskia.foreignlanguagelearner.di.ActivityServices
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.withIndex
import kotlinx.coroutines.launch
import java.time.Instant
import javax.inject.Inject

/** The dashboard's selection and the report prepared for it (`ActivityDashboardView`'s `@State`). */
data class ActivityUiState(
    val anchor: Instant,
    val calendar: ActivityCalendar,
    val now: Instant,
    val period: ActivityPeriod = ActivityPeriod.WEEK,
    val language: String = ActiveSourceLanguage.DEFAULT,
    val report: ActivityDashboardReport = ActivityDashboardReport.empty,
    val preparedRequest: ActivityReportRequest? = null,
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val error: LocalizableMessage? = null,
    val selectedDate: Instant? = null,
) {
    val request: ActivityReportRequest get() = ActivityReportRequest(language, period, anchor, calendar)
    val interval: ActivityInterval get() = period.interval(anchor, calendar)

    /** The report on screen belongs to the current selection; until then a progress indicator shows. */
    val prepared: Boolean get() = preparedRequest == request
    val showsProgress: Boolean get() = loading || (!prepared && error == null)
    val isCurrentPeriod: Boolean get() = interval.contains(now)
    val canMoveForward: Boolean get() = interval.end <= now
}

/**
 * Prepares reports through the profile's statistics cache: a new selection or language reads the prepared snapshot,
 * a write to the activity table reloads it, pull-to-refresh reloads explicitly. The loader is cancelled by a newer
 * selection, as `.task(id: request)` on iOS.
 */
@HiltViewModel
class ActivityViewModel @Inject constructor(private val services: ActivityServices) : ViewModel() {
    private data class Selection(val period: ActivityPeriod, val anchor: Instant)

    private data class Input(val language: String, val selection: Selection, val version: Int)

    private val entry = services.entry
    private val statistics = entry.statistics()
    private val state = MutableStateFlow(
        ActivityUiState(anchor = services.now(), calendar = services.calendar, now = services.now()),
    )
    private var loadedVersion = 0

    val uiState: StateFlow<ActivityUiState> = state

    init {
        val selection = state.map { Selection(it.period, it.anchor) }.distinctUntilChanged()
        val language = ActiveSourceLanguage.flow(entry.settings())
        // Every change of the activity table bumps the version; the first value is the data already on disk.
        val versions = entry.database().userActivityEvents().observeAll()
            .map { it.hashCode() }.distinctUntilChanged().withIndex().map { it.index }
        viewModelScope.launch {
            combine(selection, language, versions) { chosen, code, version -> Input(code, chosen, version) }
                .collectLatest { load(it) }
        }
    }

    fun selectPeriod(period: ActivityPeriod) = state.update { it.copy(period = period, selectedDate = null) }

    /** One period back or forward from the start of the visible one. */
    fun move(direction: Int) = state.update {
        it.copy(anchor = it.period.adding(direction.toLong(), it.interval.start, it.calendar), selectedDate = null)
    }

    fun today() = state.update { it.copy(anchor = services.now(), now = services.now(), selectedDate = null) }

    fun select(date: Instant?) = state.update { it.copy(selectedDate = date) }

    fun refresh() {
        if (state.value.refreshing) return
        viewModelScope.launch {
            state.update { it.copy(refreshing = true) }
            val request = state.value.request
            try {
                val report = statistics.report(request, refresh = true)
                // A successful explicit load replaces the visible results when the selection is still the same.
                if (request == state.value.request) {
                    state.update { it.copy(report = report, preparedRequest = request, error = null, loading = false) }
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
                state.update { it.copy(error = failure.localizableMessage, loading = false) }
            } finally {
                state.update { it.copy(refreshing = false, now = services.now()) }
            }
        }
    }

    private suspend fun load(input: Input) {
        val now = services.now()
        state.update {
            it.copy(
                language = input.language,
                now = now,
                selectedDate = if (it.language == input.language) it.selectedDate else null,
            )
        }
        val request = state.value.request
        try {
            val report = statistics.report(request, refresh = input.version != loadedVersion)
            loadedVersion = input.version
            state.update { it.copy(report = report, preparedRequest = request, error = null, loading = false) }
        } catch (failure: CancellationException) {
            throw failure
        } catch (@Suppress("TooGenericExceptionCaught") failure: Exception) {
            state.update { it.copy(error = failure.localizableMessage, loading = false) }
        }
    }
}
