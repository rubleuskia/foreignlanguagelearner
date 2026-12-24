package com.rubleuskia.foreignlanguagelearner.ui.feedback

import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackDraft
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackLimitException
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackList
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackMessage
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackStatus
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class FeedbackViewModelTest {
    private val drafts = ArrayList<FeedbackDraft>()
    private var failure: Exception? = null
    private var waiting = 0
    private val backend = object : FeedbackBackend {
        override suspend fun list() = FeedbackList(3, List(waiting) { message("$it") })

        override suspend fun send(draft: FeedbackDraft): FeedbackMessage {
            drafts += draft
            failure?.let { throw it }
            return message(draft.feedbackId, draft.text)
        }
    }

    private fun message(id: String, text: String = "text") = FeedbackMessage(id, text, FeedbackStatus.PENDING, 1)

    private fun viewModel() =
        FeedbackViewModel(backend, SyncReport.Client("1.0", "Android 15", "Pixel", "ru_RU")).apply { load() }

    @Before fun setUp() = Dispatchers.setMain(UnconfinedTestDispatcher())

    @After fun tearDown() = Dispatchers.resetMain()

    @Test fun aRetryKeepsTheIdentifierUntilTheTextChanges() {
        val viewModel = viewModel()
        failure = IOException("offline")
        viewModel.setText("  First ")
        viewModel.send()
        assertEquals("offline", viewModel.state.value.error)
        assertEquals("  First ", viewModel.state.value.text)
        viewModel.send()
        failure = null
        viewModel.setText("Second")
        viewModel.send()
        assertEquals(listOf("First", "First", "Second"), drafts.map { it.text })
        assertEquals(drafts[0].feedbackId, drafts[1].feedbackId)
        assertNotEquals(drafts[1].feedbackId, drafts[2].feedbackId)
        val state = viewModel.state.value
        assertEquals("", state.text)
        assertNull(state.error)
        assertFalse(state.sending)
        assertEquals(listOf("Second"), state.list?.items?.map { it.text })
    }

    @Test fun theFormStopsAtTheLimitAndAtTheLongestText() {
        waiting = 2
        val viewModel = viewModel()
        assertFalse(viewModel.state.value.canSend)
        viewModel.setText("я".repeat(2001))
        assertFalse(viewModel.state.value.canSend)
        viewModel.setText("я".repeat(2000))
        assertTrue(viewModel.state.value.canSend)
        viewModel.send()
        viewModel.setText("One more")
        assertTrue(viewModel.state.value.limitReached)
        viewModel.send()
        assertEquals(1, drafts.size)
    }

    @Test fun aLimitReachedOnAnotherDeviceReloadsTheMessages() {
        val viewModel = viewModel()
        waiting = 3
        failure = FeedbackLimitException()
        viewModel.setText("Text")
        viewModel.send()
        assertTrue(viewModel.state.value.limitReached)
        assertEquals("Text", viewModel.state.value.text)
        assertFalse(viewModel.state.value.sending)
    }
}
