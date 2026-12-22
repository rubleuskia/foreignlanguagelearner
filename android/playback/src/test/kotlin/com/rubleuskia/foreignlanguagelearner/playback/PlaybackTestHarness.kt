package com.rubleuskia.foreignlanguagelearner.playback

import android.os.Looper
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import org.robolectric.Shadows.shadowOf
import java.io.IOException

/** The iOS `SuspendedAudioSession`: activation waits until the test completes or fails it. */
class SuspendedAudioSession : PlaybackAudioSession {
    private val pending = mutableListOf<CompletableDeferred<Unit>>()
    var activations = 0
        private set
    var deactivations = 0
        private set

    override suspend fun activate() {
        activations += 1
        val gate = CompletableDeferred<Unit>()
        pending += gate
        gate.await()
    }

    override suspend fun deactivate() {
        deactivations += 1
    }

    fun complete(failing: Boolean = false) {
        val gates = pending.toList()
        pending.clear()
        for (gate in gates) {
            if (failing) gate.completeExceptionally(IOException("cannot connect to host")) else gate.complete(Unit)
        }
    }
}

/** The controller's coroutines on a virtual clock plus the player's listener events on the Robolectric looper. */
@androidx.annotation.OptIn(UnstableApi::class)
class PlaybackTestHarness {
    val dispatcher: TestDispatcher = StandardTestDispatcher()
    val session = SuspendedAudioSession()

    fun scope(): CoroutineScope = CoroutineScope(SupervisorJob() + dispatcher)

    fun controller(player: FakePlayer = FakePlayer()): PlaybackController =
        PlaybackController(player, session, scope())

    /** Run what is due now: queued coroutines and queued player events, in both directions. */
    fun settle() {
        repeat(SETTLE_ROUNDS) {
            dispatcher.scheduler.runCurrent()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** One 200 ms position tick of the controllers. */
    fun tick() {
        dispatcher.scheduler.advanceTimeBy(TICK_MILLIS)
        settle()
    }

    fun advanceTime(millis: Long) {
        dispatcher.scheduler.advanceTimeBy(millis)
        settle()
    }

    private companion object {
        const val SETTLE_ROUNDS = 3
        const val TICK_MILLIS = 201L
    }
}
