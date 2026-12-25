package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentException
import com.rubleuskia.foreignlanguagelearner.network.cloud.CloudAlignmentJob
import com.rubleuskia.foreignlanguagelearner.ui.theme.ForeignLanguageLearnerTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** The status of a waiting alignment when every server is busy, and the time left. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "en")
class AlignmentStatusTextTest {
    @get:Rule val compose = createComposeRule()

    @Test fun busyServersShowTheQueuePlaceAndTheTimeLeft() {
        val job = CloudAlignmentJob(
            jobId = "j",
            title = "Book",
            language = "pl",
            status = "queued",
            progress = 5,
            queuePosition = 3,
            workersBusy = true,
            remainingSeconds = 4_800,
        )
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { CloudAlignmentStatusView(job, ResultImport()) {} }
        }
        compose.onNodeWithTag("alignment.status")
            .assertTextEquals("All alignment servers are busy. Your book is #3 in the queue.")
        compose.onNodeWithText("About 1 hr, 20 min left").assertExists()
    }

    /** The audio turned out longer than the Premium hours left: the failed job says so. */
    @Test fun aBookLongerThanTheHoursLeftSaysSo() {
        val job = CloudAlignmentJob(
            jobId = "j",
            title = "Book",
            language = "pl",
            status = "failed",
            progress = 15,
            errorCode = "ALIGNMENT_HOURS_LIMIT",
        )
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { CloudAlignmentStatusView(job, ResultImport()) {} }
        }
        compose.onNodeWithTag("alignment.status").assertTextEquals("Alignment failed")
        compose
            .onNodeWithText(
                "This book is longer than the synchronization hours left this month. New hours start on the 1st.",
            )
            .assertExists()
        compose.onNodeWithTag("alignment.import").assertDoesNotExist()
    }

    /** The day's download budget is used up: the result stays, with the reason under its button. */
    @Test fun aRefusedDownloadSaysWhenToTryAgain() {
        val job = CloudAlignmentJob(jobId = "j", title = "Book", language = "pl", status = "succeeded", progress = 100)
        val refused = ResultImport(error = CloudAlignmentException("DOWNLOAD_LIMIT_REACHED").text)
        compose.setContent {
            ForeignLanguageLearnerTheme(darkTheme = false) { CloudAlignmentStatusView(job, refused) {} }
        }
        compose.onNodeWithText("You have reached today's download limit. Try again tomorrow.").assertExists()
        compose.onNodeWithTag("alignment.import").assertExists()
    }

    @Test fun durationsKeepTwoUnits() {
        assertEquals(listOf(1L to AlignmentDuration.Unit.MINUTE), AlignmentDuration.parts(0))
        assertEquals(listOf(45L to AlignmentDuration.Unit.MINUTE), AlignmentDuration.parts(45))
        assertEquals(listOf(2L to AlignmentDuration.Unit.HOUR), AlignmentDuration.parts(120))
        assertEquals(
            listOf(1L to AlignmentDuration.Unit.DAY, 3L to AlignmentDuration.Unit.HOUR),
            AlignmentDuration.parts(27 * 60 + 59),
        )
    }
}
