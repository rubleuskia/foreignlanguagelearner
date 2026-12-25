package com.rubleuskia.foreignlanguagelearner.ui.practice

import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackControllerFactory
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** What the practice card and the listening round see of a phrase player. */
data class PracticePlayback(
    val opened: PhraseAudioSource.Identity? = null,
    val isPlaying: Boolean = false,
    val errorMessage: LocalizableMessage? = null,
)

/** The phrase player of a practice screen; the view model owns one and releases it when cleared. */
interface PracticeAudio {
    val playback: Flow<PracticePlayback>

    /** Toggles the open clip, or opens [source] and plays it. */
    fun play(source: PhraseAudioSource, title: String, subtitle: String)

    fun close()

    fun release()
}

/** [PracticeAudio] over the Media3 [PhraseAudioPlayer]. */
class PhrasePracticeAudio(private val player: PhraseAudioPlayer) : PracticeAudio {
    override val playback: Flow<PracticePlayback> = combine(player.openedIdentity, player.state) { opened, state ->
        PracticePlayback(opened, state.isPlaying, state.errorMessage)
    }

    override fun play(source: PhraseAudioSource, title: String, subtitle: String) = player.play(source, title, subtitle)

    override fun close() = player.close()

    override fun release() = player.release()
}

/** A player that records what it is asked to play; the screen and view-model tests use it. */
class RecordingPracticeAudio : PracticeAudio {
    val played = ArrayList<PhraseAudioSource>()
    var closed = 0
    private val state = MutableStateFlow(PracticePlayback())

    override val playback: Flow<PracticePlayback> = state

    override fun play(source: PhraseAudioSource, title: String, subtitle: String) {
        played.add(source)
        state.value = PracticePlayback(source.identity, isPlaying = true)
    }

    override fun close() {
        closed += 1
        state.value = PracticePlayback()
    }

    override fun release() = close()
}

fun PlaybackControllerFactory.practiceAudio(): PracticeAudio = PhrasePracticeAudio(phrasePlayer())
