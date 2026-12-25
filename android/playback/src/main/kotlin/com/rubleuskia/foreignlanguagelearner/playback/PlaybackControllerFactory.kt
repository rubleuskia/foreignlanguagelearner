package com.rubleuskia.foreignlanguagelearner.playback

import android.content.Context
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import com.rubleuskia.foreignlanguagelearner.playback.book.BookMediaLocator
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackAccess
import com.rubleuskia.foreignlanguagelearner.playback.book.BookPlaybackController
import com.rubleuskia.foreignlanguagelearner.playback.book.PlaybackPositionStore
import com.rubleuskia.foreignlanguagelearner.playback.phrase.PhraseAudioPlayer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Builds controllers on real ExoPlayers for view models. Each controller owns its player and scope; the view
 * model releases it in `onCleared`. The audio session (focus, headphones, the session service) is shared.
 */
@Singleton
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackControllerFactory @Inject constructor(
    @ApplicationContext private val context: Context,
    private val positionStore: PlaybackPositionStore,
    private val access: BookPlaybackAccess,
) {
    private val audioSession = AndroidPlaybackAudioSession(context)

    fun controller(): PlaybackController = PlaybackController(buildPlayer(), audioSession, mainScope())

    fun bookController(mediaLocator: BookMediaLocator): BookPlaybackController =
        BookPlaybackController(controller(), mediaLocator, positionStore, mainScope(), access)

    fun phrasePlayer(): PhraseAudioPlayer = PhraseAudioPlayer(controller())

    private fun buildPlayer(): ExoPlayer = ExoPlayer.Builder(context)
        .setSeekParameters(SeekParameters.EXACT)
        // Focus and headphone removal pause through the shared audio session, not per player.
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
            false,
        )
        .setHandleAudioBecomingNoisy(false)
        .setWakeMode(C.WAKE_MODE_LOCAL)
        .build()

    private fun mainScope(): CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
}
