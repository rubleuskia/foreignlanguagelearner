package com.rubleuskia.foreignlanguagelearner.ui.practice

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.rubleuskia.foreignlanguagelearner.data.activity.ActiveSourceLanguage
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningCard
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningOptions
import com.rubleuskia.foreignlanguagelearner.data.learning.ListeningSessionStore
import com.rubleuskia.foreignlanguagelearner.di.PracticeServices
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import javax.inject.Inject

/** `ListeningPracticeView` as the screen draws it: the current card, its options and the running score. */
data class ListeningUiState(
    val prepared: Boolean = false,
    val cards: List<ListeningCard> = emptyList(),
    val index: Int = 0,
    val options: List<String> = emptyList(),
    val correct: String? = null,
    val selected: String? = null,
    val loading: Boolean = false,
    /** The offline options are unavailable: too few translated phrases and no cloud analysis. */
    val unavailable: Boolean = false,
    val rightCount: Int = 0,
    val playback: PracticePlayback = PracticePlayback(),
) {
    val card: ListeningCard? get() = cards.getOrNull(index)
    val isFinished: Boolean get() = prepared && cards.isNotEmpty() && index >= cards.size
    val isEmpty: Boolean get() = prepared && cards.isEmpty()
    val isLast: Boolean get() = index + 1 == cards.size
    val answeredRight: Boolean? get() = selected?.let { it == correct }
}

private data class ListeningControls(
    val prepared: Boolean = false,
    val cards: List<ListeningCard> = emptyList(),
    val index: Int = 0,
    val options: List<String> = emptyList(),
    val correct: String? = null,
    val selected: String? = null,
    val loading: Boolean = false,
    val unavailable: Boolean = false,
    val rightCount: Int = 0,
)

/**
 * Listening round: hear a phrase, choose its meaning. It never changes dictionary levels, checkpoints or activity
 * history; a wrong answer only puts the phrase at the start of the next practice round (`ListeningMisses`).
 */
@HiltViewModel
class ListeningPracticeViewModel(
    private val services: PracticeServices,
    private val audio: PracticeAudio,
) : ViewModel() {
    @Inject
    constructor(
        services: PracticeServices,
        playbackFactory: PlaybackControllerFactory,
    ) : this(services, playbackFactory.practiceAudio())

    private val store: ListeningSessionStore get() = services.entry.listeningSessions()
    private val controls = MutableStateFlow(ListeningControls())
    private var generation: Job? = null

    val state: StateFlow<ListeningUiState> = combine(controls, audio.playback) { local, playback ->
        ListeningUiState(
            prepared = local.prepared,
            cards = local.cards,
            index = local.index,
            options = local.options,
            correct = local.correct,
            selected = local.selected,
            loading = local.loading,
            unavailable = local.unavailable,
            rightCount = local.rightCount,
            playback = playback,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MILLIS), ListeningUiState())

    init {
        viewModelScope.launch {
            val language = ActiveSourceLanguage.current(services.entry.settings())
            val cards = store.prepare(language)
            controls.update { it.copy(prepared = true, cards = cards) }
            generate()
        }
    }

    /** The generated choices when contextual analysis is configured; otherwise the offline options. */
    private fun generate() {
        generation?.cancel()
        val card = controls.value.cards.getOrNull(controls.value.index) ?: return
        controls.update { it.copy(loading = true, unavailable = false, options = emptyList(), correct = null) }
        generation = viewModelScope.launch {
            when (val options = store.options(card)) {
                is ListeningOptions.Ready -> controls.update {
                    it.copy(loading = false, options = options.options, correct = options.correct)
                }
                ListeningOptions.Unavailable -> controls.update { it.copy(loading = false, unavailable = true) }
            }
        }
    }

    fun retry() = generate()

    fun choose(option: String) {
        val current = controls.value
        if (current.selected != null) return
        val card = current.card ?: return
        val right = option == current.correct
        controls.update { it.copy(selected = option, rightCount = if (right) it.rightCount + 1 else it.rightCount) }
        if (!right) viewModelScope.launch { store.recordMiss(card.entryID) }
    }

    fun advance() {
        generation?.cancel()
        audio.close()
        controls.update {
            it.copy(
                loading = false,
                selected = null,
                correct = null,
                options = emptyList(),
                unavailable = false,
                index = it.index + 1,
            )
        }
        generate()
    }

    /** Keep the hidden source phrase out of system playback metadata too. */
    fun play() {
        val card = controls.value.card ?: return
        audio.play(card.audio, LISTENING_PRACTICE, "")
    }

    override fun onCleared() = audio.release()

    private val ListeningControls.card: ListeningCard? get() = cards.getOrNull(index)

    private companion object {
        const val STOP_TIMEOUT_MILLIS = 5_000L
        const val LISTENING_PRACTICE = "Listening practice"
    }
}
