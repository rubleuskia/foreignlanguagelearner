package com.rubleuskia.foreignlanguagelearner.playback

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import com.rubleuskia.foreignlanguagelearner.playback.session.PlaybackSessionService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * What a controller needs from the platform before sound comes out: on iOS the audio session, on Android audio
 * focus. `activate` may suspend; a controller keeps its play intent while it waits and gives up on failure.
 */
interface PlaybackAudioSession {
    /** Acquire the output; throws when the system refuses it. */
    suspend fun activate()

    /** Give the output back once no controller plays. */
    suspend fun deactivate()
}

class PlaybackAudioSessionException(message: String) : Exception(message)

/**
 * Audio focus for spoken media plus the two interruptions that pause the "now playing" owner: focus loss (a call,
 * another player) and `ACTION_AUDIO_BECOMING_NOISY` (headphones unplugged). Activation also starts the media
 * session service so the notification, lock screen and Bluetooth controls appear. One instance per process is
 * enough; the controllers of all screens share it as on iOS.
 */
class AndroidPlaybackAudioSession(context: Context) : PlaybackAudioSession {
    private val context = context.applicationContext
    private val audioManager = this.context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private var request: AudioFocusRequest? = null
    private var noisyReceiver: BroadcastReceiver? = null

    override suspend fun activate() = withContext(Dispatchers.Main.immediate) {
        val focusRequest = request ?: buildRequest().also { request = it }
        val result = audioManager.requestAudioFocus(focusRequest)
        if (result != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            throw PlaybackAudioSessionException("Audio focus was not granted ($result).")
        }
        registerNoisyReceiver()
        startSessionService()
    }

    override suspend fun deactivate() = withContext(Dispatchers.Main.immediate) {
        request?.let { audioManager.abandonAudioFocusRequest(it) }
        noisyReceiver?.let { context.unregisterReceiver(it) }
        noisyReceiver = null
    }

    private fun buildRequest(): AudioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .setWillPauseWhenDucked(false)
        .setAcceptsDelayedFocusGain(false)
        .setOnAudioFocusChangeListener(
            { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_LOSS,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK,
                    -> PlaybackController.performRemote(PlaybackController.RemoteAction.Pause)
                }
            },
            mainHandler,
        )
        .build()

    private fun registerNoisyReceiver() {
        if (noisyReceiver != null) return
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                    PlaybackController.performRemote(PlaybackController.RemoteAction.Pause)
                }
            }
        }
        ContextCompat.registerReceiver(
            context,
            receiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiver = receiver
    }

    private fun startSessionService() {
        // A play tap happens in the foreground; if the app is not, the service is already running from before. The
        // service promotes itself to the foreground (Media3 pairs `startForegroundService` with `startForeground`
        // once its controller sees the owner playing), so a plain start never owes the system a notification.
        runCatching { context.startService(Intent(context, PlaybackSessionService::class.java)) }
    }
}
