package com.rubleuskia.foreignlanguagelearner.ui.youtube

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The state of the iframe player, published by the page every 200 ms through the `FllYouTube` JavaScript interface
 * (`YouTubePlayback` on iOS, which listened on `webkit.messageHandlers`). The position starts at the saved one and
 * is trusted only after the player reported progress (`hasReceivedPosition`), so an unloaded player never saves 0.
 */
class YouTubePlayback(initialPosition: Double = 0.0) {
    data class State(
        val position: Double,
        val isPlaying: Boolean = false,
        val hasReceivedPosition: Boolean = false,
        val autoplayBlocked: Boolean = false,
        /** The English key of the player error, localized by the screen. */
        val error: String? = null,
    )

    /** One sample from the page: `{time, playing}` every tick, `{autoplayBlocked}` or `{error}` on the events. */
    @Serializable
    data class Message(
        val time: Double? = null,
        val playing: Boolean? = null,
        val autoplayBlocked: Boolean? = null,
        val error: Int? = null,
    )

    private val mutableState = MutableStateFlow(
        State(position = if (initialPosition.isFinite()) maxOf(0.0, initialPosition) else 0.0),
    )
    val state: StateFlow<State> = mutableState

    /** Runs a script in the player page; set by the player view while it exists. */
    var evaluate: ((String) -> Unit)? = null

    fun pause() = command("player?.pauseVideo()")

    fun play() = command("player?.playVideo()")

    /** Jumps by [seconds] from the player's own clock, clamped at zero (`±10 s` of the bar). */
    fun seekBy(seconds: Int) = command(
        "if(player?.seekTo)player.seekTo(Math.max(0,player.getCurrentTime()+($seconds)),true)",
    )

    /** Applies a message the page posted; malformed text is ignored, as a foreign frame's would be. */
    fun receive(json: String) {
        val message = runCatching { parser.decodeFromString(Message.serializer(), json) }.getOrNull() ?: return
        mutableState.update { current ->
            var next = current
            message.error?.let { code ->
                next = next.copy(
                    error = "YouTube cannot play this video here ($code). It may be unavailable or embedding may be disabled.",
                )
            }
            message.autoplayBlocked?.let { next = next.copy(autoplayBlocked = it) }
            message.time?.let { time ->
                if (time.isFinite() && time >= 0) next = next.copy(position = time, hasReceivedPosition = true)
            }
            message.playing?.let { playing ->
                next = next.copy(isPlaying = playing, autoplayBlocked = next.autoplayBlocked && !playing)
            }
            next
        }
    }

    private fun command(script: String) {
        evaluate?.invoke(script)
    }

    private companion object {
        val parser = Json { ignoreUnknownKeys = true }
    }
}
