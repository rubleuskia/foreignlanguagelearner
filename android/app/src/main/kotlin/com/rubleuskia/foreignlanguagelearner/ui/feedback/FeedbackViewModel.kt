package com.rubleuskia.foreignlanguagelearner.ui.feedback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.core.util.localizableMessage
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackDraft
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackLimitException
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackList
import com.rubleuskia.foreignlanguagelearner.network.feedback.FeedbackMessage
import com.rubleuskia.foreignlanguagelearner.network.report.SyncReport
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID
import javax.inject.Inject

/** The account backend as the feedback screen needs it; `FeedbackService` in the app, a fake in tests. */
interface FeedbackBackend {
    suspend fun list(): FeedbackList
    suspend fun send(draft: FeedbackDraft): FeedbackMessage
}

data class FeedbackUiState(
    val text: String = "",
    /** Null until the messages are loaded. */
    val list: FeedbackList? = null,
    val loading: Boolean = false,
    val sending: Boolean = false,
    /** Why the last message was not sent. */
    val error: LocalizableMessage? = null,
    /** Why the messages did not load; they can be requested again. */
    val loadError: LocalizableMessage? = null,
) {
    val limitReached: Boolean get() = list?.limitReached == true
    val length: Int get() = FeedbackDraft.clean(text).length
    val canSend: Boolean get() = !sending && !limitReached && length in 1..FeedbackDraft.MAXIMUM_LENGTH
}

/** `FeedbackModel`: the form and the messages of the signed-in account. */
@HiltViewModel
class FeedbackViewModel @Inject constructor(
    private val backend: FeedbackBackend,
    private val client: SyncReport.Client,
) : ViewModel() {
    private val _state = MutableStateFlow(FeedbackUiState())
    val state: StateFlow<FeedbackUiState> = _state.asStateFlow()
    private var loading: Job? = null

    /** The last draft that may have reached the server: the same text goes out again under the same identifier. */
    private var draft: FeedbackDraft? = null

    fun setText(text: String) = _state.update { it.copy(text = text) }

    fun load() {
        loading?.cancel()
        loading = viewModelScope.launch { refresh() }
    }

    /** The user asks for the messages again. Not while one is on its way: the older list would replace the one with it. */
    fun reload() {
        if (!_state.value.sending) load()
    }

    fun send() {
        val current = _state.value
        if (!current.canSend) return
        // A list requested before this message would replace the one that shows it.
        loading?.cancel()
        val text = FeedbackDraft.clean(current.text)
        val sent = draft?.takeIf { it.text == text }
            ?: FeedbackDraft(FeedbackDraft.SCHEMA_VERSION, UUID.randomUUID().toString(), text, client)
        draft = sent
        _state.update { it.copy(sending = true, loading = false, error = null) }
        viewModelScope.launch {
            attemptSending {
                val message = backend.send(sent)
                draft = null
                _state.update { state ->
                    state.copy(
                        text = "",
                        list = state.list?.let { list ->
                            list.copy(items = listOf(message) + list.items.filter { it.id != message.id })
                        },
                    )
                }
                if (_state.value.list == null) refresh()
            }
            _state.update { it.copy(sending = false) }
        }
    }

    private suspend fun refresh() {
        _state.update { it.copy(loading = true, error = null, loadError = null) }
        try {
            val list = backend.list()
            _state.update { it.copy(list = list) }
        } catch (error: CancellationException) {
            throw error
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(loadError = error.localizableMessage) }
        }
        _state.update { it.copy(loading = false) }
    }

    private suspend fun attemptSending(action: suspend () -> Unit) {
        try {
            action()
        } catch (error: CancellationException) {
            throw error
        } catch (error: FeedbackLimitException) {
            // Messages sent from another device: the list shows what is waiting.
            refresh()
            _state.update { it.copy(error = error.text) }
        } catch (@Suppress("TooGenericExceptionCaught") error: Exception) {
            _state.update { it.copy(error = error.localizableMessage) }
        }
    }
}
