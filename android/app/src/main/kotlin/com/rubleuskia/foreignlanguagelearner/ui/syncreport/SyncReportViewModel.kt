package com.rubleuskia.foreignlanguagelearner.ui.syncreport

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportKind
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportSource
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** Sends a report; `SyncReportService.send` in the app, a fake in tests. */
fun interface SyncReportSender {
    suspend fun send(report: SyncReport)
}

/** The sheet's state: the captured report and what the user adds to it. */
data class SyncReportUiState(
    val report: SyncReport? = null,
    val kind: SyncReportKind = SyncReportKind.LATE,
    val comment: String = "",
    val sending: Boolean = false,
    /** The English message of the last failure; the sheet localizes it. */
    val error: LocalizableMessage? = null,
    /** The report went out: the sheet closes. */
    val sent: Boolean = false,
) {
    /** The text spoken at the captured moment: the active cue, else the last cue started before the position. */
    val activeText: String?
        get() {
            val report = report ?: return null
            return (
                report.segments.firstOrNull { it.active }
                    ?: report.segments.lastOrNull { (it.start ?: Double.POSITIVE_INFINITY) <= report.playback.position }
                )?.text
        }
}

/**
 * `SyncReportSheet`: captures the moment once when the sheet opens, keeps the kind and the comment, sends.
 * The comment is trimmed and clipped to 1000 characters; a blank one is left out.
 */
@HiltViewModel
class SyncReportViewModel @Inject constructor(
    private val sender: SyncReportSender,
    private val client: SyncReport.Client,
) : ViewModel() {
    private val _state = MutableStateFlow(SyncReportUiState())
    val state: StateFlow<SyncReportUiState> = _state.asStateFlow()

    /**
     * Captures the report for the moment described; a second call with the same moment keeps the first capture
     * (a recomposition, a rotation). A moment whose report already went out is captured anew.
     */
    fun prepare(
        source: SyncReportSource,
        track: LearningTrack,
        document: TranscriptDocument,
        playback: SyncReport.PlaybackState,
    ) {
        val state = _state.value
        val current = state.report
        if (
            current != null && !state.sent && current.track.id == track.id &&
            current.playback.position == playback.position
        ) {
            return
        }
        _state.value = SyncReportUiState(report = SyncReport.capture(source, track, document, playback, client))
    }

    /** The sheet closed: the capture, the kind and the comment are forgotten. */
    fun reset() {
        _state.value = SyncReportUiState()
    }

    fun setKind(kind: SyncReportKind) = _state.update { it.copy(kind = kind) }

    fun setComment(comment: String) = _state.update { it.copy(comment = comment) }

    fun send() {
        val current = _state.value
        val report = current.report ?: return
        if (current.sending) return
        _state.update { it.copy(sending = true, error = null) }
        viewModelScope.launch {
            try {
                sender.send(prepared(report, current.kind, current.comment))
                _state.update { it.copy(sending = false, sent = true) }
            } catch (error: CancellationException) {
                _state.update { it.copy(sending = false) }
                throw error
            } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
                _state.update { it.copy(sending = false, error = error.localizableMessage) }
            }
        }
    }

    companion object {
        const val COMMENT_LIMIT = 1000

        /** The report as sent: the chosen kind and the trimmed, clipped comment. */
        fun prepared(report: SyncReport, kind: SyncReportKind, comment: String): SyncReport {
            val trimmed = comment.trim()
            return report.copy(kind = kind.rawValue, comment = trimmed.ifEmpty { null }?.take(COMMENT_LIMIT))
        }
    }
}
