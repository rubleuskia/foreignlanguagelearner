package com.rubleuskia.foreignlanguagelearner.playback.phrase

import android.net.Uri
import com.rubleuskia.foreignlanguagelearner.core.audio.PhraseAudioSource
import com.rubleuskia.foreignlanguagelearner.core.util.LocalizableMessage
import com.rubleuskia.foreignlanguagelearner.playback.PlaybackController
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File

/**
 * Plays the clip a [PhraseAudioSource] resolved to (the dictionary entry, the selection dock, the practice card)
 * on a dedicated controller: the same source toggles, a different one opens its clip at `range.start` and plays.
 * Mirrors what `DictionaryEntryPage`, `SelectionTranslationView` and `ReaderSelectionDock` do with their own
 * `PlaybackController`.
 */
class PhraseAudioPlayer(val playback: PlaybackController) {
    private val opened = MutableStateFlow<PhraseAudioSource.Identity?>(null)

    /** The clip currently loaded, for the play/pause label of the matching button. */
    val openedIdentity: StateFlow<PhraseAudioSource.Identity?> = opened.asStateFlow()

    val state: StateFlow<PlaybackController.State> get() = playback.state
    val isPlaying: Boolean get() = playback.isPlaying
    val errorMessage: LocalizableMessage? get() = playback.errorMessage

    fun play(source: PhraseAudioSource, title: String = source.itemTitle, subtitle: String = PHRASE_AUDIO) {
        if (opened.value == source.identity && playback.hasItem) {
            playback.toggle()
            return
        }
        val identity = source.identity
        playback.open(Uri.fromFile(File(identity.path)), position = identity.range.start, range = identity.range)
        playback.mediaTitle = title
        playback.mediaSubtitle = subtitle
        opened.value = identity
        playback.play()
    }

    fun pause() = playback.pause()

    fun retry() = playback.retry()

    fun dismissError() = playback.dismissError()

    fun close() {
        playback.close()
        opened.value = null
    }

    fun release() {
        close()
        playback.release()
    }

    private companion object {
        const val PHRASE_AUDIO = "Phrase audio"
    }
}
