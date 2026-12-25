package com.rubleuskia.foreignlanguagelearner.ui.syncreport

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import com.rubleuskia.foreignlanguagelearner.core.library.LearningTrack
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptDocument
import com.rubleuskia.foreignlanguagelearner.core.transcript.TranscriptSegment
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportKind
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReportSource
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The report form rendered from a captured moment: the summary, the kind picker, the comment and the send button. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class SyncReportSheetTest {
    @get:Rule val compose = createComposeRule()

    private fun report(): SyncReport {
        val track = LearningTrack("t1", "Rozdział 1", "a.m4a", duration = 4000.0)
        val document = TranscriptDocument((0 until 10).map { TranscriptSegment(it * 10.0, it * 10.0 + 9, "Fraza $it") })
        return SyncReport.capture(
            SyncReportSource("Lalka", null, "pl", "", listOf(track)),
            track,
            document,
            SyncReport.PlaybackState(3665.0, 1.0, true, "track"),
            SyncReport.Client("1", "Android", "x", "en"),
        )
    }

    @Test fun formShowsTheMomentAndReportsTheChoices() {
        val kinds = ArrayList<SyncReportKind>()
        val comments = ArrayList<String>()
        var sends = 0
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                SyncReportForm(
                    SyncReportUiState(report = report(), kind = SyncReportKind.LATE),
                    onKind = { kinds += it },
                    onComment = { comments += it },
                    onSend = { sends += 1 },
                    onCancel = {},
                )
            }
        }
        compose.onNodeWithText("Report a sync issue").assertExists()
        compose.onNodeWithText("Rozdział 1").assertExists()
        compose.onNodeWithText("1:01:05").assertExists()
        compose.onNodeWithText("Fraza 9").assertExists()
        compose.onNodeWithTag("sync-report.kind.late").assertIsSelected()
        compose.onNodeWithTag("sync-report.kind.early").performScrollTo().performClick()
        assertEquals(listOf(SyncReportKind.EARLY), kinds)
        compose.onNodeWithTag("sync-report.comment").performScrollTo().performTextInput("one sentence behind")
        assertEquals(listOf("one sentence behind"), comments)
        compose.onNodeWithTag("sync-report.send").performScrollTo().assertIsEnabled().performClick()
        assertEquals(1, sends)
    }

    @Test fun sendingDisablesCancelAndAnErrorIsShown() {
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) {
                SyncReportForm(
                    SyncReportUiState(
                        report = report(),
                        sending = true,
                        error = LocalizableMessage("The report was not sent (%d). Please try again.", 503),
                    ),
                    onKind = {},
                    onComment = {},
                    onSend = {},
                    onCancel = {},
                )
            }
        }
        compose.onNodeWithTag("sync-report.cancel").performScrollTo().assertIsNotEnabled()
        compose.onNodeWithTag("sync-report.send").assertDoesNotExist()
        compose.onNodeWithTag("sync-report.error").assertExists()
    }
}
