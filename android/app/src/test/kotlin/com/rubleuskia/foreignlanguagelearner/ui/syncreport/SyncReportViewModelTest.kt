package com.rubleuskia.foreignlanguagelearner.ui.syncreport

import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.library.TrackAlignmentStatus
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportException
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportKind
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** `SyncReportSheet.send`: the kind and the trimmed, clipped comment go out; the moment is captured once. */
@OptIn(ExperimentalCoroutinesApi::class)
class SyncReportViewModelTest {
    private val sent = ArrayList<SyncReport>()
    private var failure: Exception? = null
    private val sender = SyncReportSender { report ->
        failure?.let { throw it }
        sent += report
    }
    private val client = SyncReport.Client("1.0 (1)", "Android 15", "Pixel", "ru_RU")
    private val track = LearningTrack(
        "t1",
        "Rozdział 1",
        "a.m4a",
        duration = 100.0,
        alignmentStatus = TrackAlignmentStatus.ALIGNED,
    )
    private val source = SyncReportSource("Lalka", "lalka", "pl", "r1", listOf(track))
    private val document = TranscriptDocument(
        (0 until 10).map { TranscriptSegment(it * 10.0, it * 10.0 + 9, "Fraza $it") },
    )

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    private fun viewModel(position: Double = 52.0): SyncReportViewModel = SyncReportViewModel(sender, client).apply {
        prepare(source, track, document, SyncReport.PlaybackState(position, 1.25, true, "track"))
    }

    @Test fun sendsTheChosenKindWithTheTrimmedClippedComment() {
        val viewModel = viewModel()
        assertEquals("Fraza 5", viewModel.state.value.activeText)
        viewModel.setKind(SyncReportKind.EARLY)
        viewModel.setComment("  " + "x".repeat(1200) + "  ")
        viewModel.send()
        val report = sent.single()
        assertEquals("early", report.kind)
        assertEquals(1000, report.comment?.length)
        assertEquals(52.0, report.playback.position, 0.0)
        assertEquals("1.0 (1)", report.client.appVersion)
        assertTrue(viewModel.state.value.sent)
        assertFalse(viewModel.state.value.sending)
    }

    @Test fun blankCommentIsLeftOutAndAFailureIsShown() {
        val viewModel = viewModel()
        viewModel.setComment("   ")
        val message = LocalizableMessage("The report was not sent (%d). Please try again.", 503)
        failure = SyncReportException(503, message)
        viewModel.send()
        assertEquals(message, viewModel.state.value.error)
        assertFalse(viewModel.state.value.sent)
        failure = null
        viewModel.send()
        assertNull(sent.single().comment)
        assertEquals("late", sent.single().kind)
        assertNull(viewModel.state.value.error)
    }

    @Test fun theMomentIsCapturedOnceForTheSameTrackAndPosition() {
        val viewModel = viewModel()
        val first = viewModel.state.value.report
        viewModel.setComment("note")
        viewModel.prepare(source, track, document, SyncReport.PlaybackState(52.0, 1.0, false, "track"))
        assertEquals(first?.reportId, viewModel.state.value.report?.reportId)
        assertEquals("note", viewModel.state.value.comment)
        viewModel.prepare(source, track, document, SyncReport.PlaybackState(70.0, 1.0, false, "track"))
        assertTrue(first?.reportId != viewModel.state.value.report?.reportId)
        assertEquals("", viewModel.state.value.comment)
    }

    @Test fun aSentMomentIsCapturedAnewAndResetForgetsTheForm() {
        val viewModel = viewModel()
        val first = viewModel.state.value.report
        viewModel.send()
        assertTrue(viewModel.state.value.sent)
        viewModel.prepare(source, track, document, SyncReport.PlaybackState(52.0, 1.25, true, "track"))
        assertFalse(viewModel.state.value.sent)
        assertTrue(first?.reportId != viewModel.state.value.report?.reportId)
        viewModel.setComment("note")
        viewModel.reset()
        assertNull(viewModel.state.value.report)
        assertEquals("", viewModel.state.value.comment)
    }

    @Test fun positionIsFormattedLikeIos() {
        assertEquals("0:52", formatTime(52.4))
        assertEquals("1:05:09", formatTime(3909.0))
    }
}
