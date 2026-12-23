package com.rubleuskia.foreignlanguagelearner.ui.cloud

import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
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
